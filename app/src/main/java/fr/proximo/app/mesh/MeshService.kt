package fr.proximo.app.mesh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.aware.WifiAwareManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import fr.proximo.app.MainActivity
import fr.proximo.app.R
import fr.proximo.app.call.CallManager
import fr.proximo.app.core.Identity
import fr.proximo.app.core.Settings
import fr.proximo.app.msg.Messenger
import fr.proximo.app.update.Updater

/** Service de premier plan : fait tourner le réseau même appli fermée. */
@OptIn(kotlinx.coroutines.FlowPreview::class)
class MeshService : Service() {
    lateinit var core: MeshCore
    lateinit var p2p: P2pTransport
    lateinit var messenger: Messenger
    lateinit var updater: Updater
    lateinit var calls: CallManager
    lateinit var library: fr.proximo.app.library.Library
    lateinit var server: fr.proximo.app.library.QuarterServer
    lateinit var games: fr.proximo.app.game.Games
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        createChannels(this)
        // Android peut refuser le premier plan (relance en arrière-plan sans exemption batterie) : on s'arrête proprement au lieu de planter.
        try { goForeground(NOTIF_ID, serviceNotification()) } catch (e: Exception) { android.util.Log.w("Proximo", "premier plan refusé", e); stopSelf(); return }
        // Relance d'Android (alarme, redémarrage automatique) alors que le compte est parti ou part sur un autre téléphone.
        if (Settings.get(this).movedAt > 0 || fr.proximo.app.core.Move.sending || !Identity.get(this).isReady) { stopSelf(); return }
        val me = Identity.get(this)
        val transports = ArrayList<Transport>()
        val holder = object : TransportListener {
            override fun onPeerSeen(peerId: String, name: String?, transport: String, rssi: Int) = core.onPeerSeen(peerId, name, transport, rssi)
            override fun onPeerLost(peerId: String, transport: String) = core.onPeerLost(peerId, transport)
            override fun onFrame(data: ByteArray, peerId: String, transport: String, proven: Boolean) = core.onFrame(data, peerId, transport, proven)
            override fun onStatus(transport: String, enabled: Boolean, detail: String) = core.onStatus(transport, enabled, detail)
        }
        transports.add(BleTransport(this, me.id, { me.name }, holder))
        val aware = AwareTransport(this, me.id, { me.name }, holder)
        transports.add(aware)
        p2p = P2pTransport(this, me.id, { me.name }, holder)
        transports.add(p2p)
        // En dernier : à choisir, le Wi-Fi direct passe avant la box (plus rapide, et rien ne dépend d'elle).
        val lan = LanTransport(this, me.id, { me.name }, holder)
        lan.onReady = { core.onLinkReady(it) }; lan.onFailed = { core.onDeliveryFailed(it) }
        transports.add(lan)
        core = MeshCore(this, transports)
        p2p.core = core
        p2p.hasAware = aware.available && Build.VERSION.SDK_INT >= 29
        p2p.pauseAware = { force ->
            if (!aware.available || (!force && aware.connectedPeers().any { aware.hasFastLink(it) })) false
            else { aware.stop(); core.onStatus(Modes.WIFI, true, "Wi-Fi de secours actif"); true }
        }
        p2p.resumeAware = { scope.launch { core.restart(Modes.WIFI) } } // sur le fil principal, comme les autres relances
        p2p.reserved = { if (server.state.value.hotspot != null) "le Wi-Fi du quartier est allumé sur ce téléphone" else null }
        p2p.callBusy = { calls.state.value.phase != fr.proximo.app.call.CallState.IDLE }
        core.wantFast = { id -> p2p.prefer(id) }
        core.onNeedFast = { id -> p2p.open(id, P2pTransport.VIDEO, auto = true) }
        messenger = Messenger(this, core)
        updater = Updater(this, core)
        calls = CallManager(this, core)
        library = fr.proximo.app.library.Library(this, core)
        p2p.watching = { id ->
            val c = if (fr.proximo.app.MainActivity.isForeground) messenger.openChat else null
            c != null && (c == id || c == fr.proximo.app.core.Db.ALL || (id != c && fr.proximo.app.core.Db.get(this).group(c)?.members?.contains(id) == true))
        }
        p2p.wantsMore = { id -> library.waitsFor(id) }
        server = fr.proximo.app.library.QuarterServer(this, library)
        games = fr.proximo.app.game.Games(this, messenger)
        Thread { games.resumeAll() }.start()
        core.handler = { f, from -> if (p2p.handle(f, from) || calls.handle(f, from) || updater.handle(f, from) || library.handle(f, from)) true else messenger.handle(f, from) }
        // Dès qu'une liaison de données est ouverte : échange des cartes (clés), offre de mise à jour et catalogue de la Bibliothèque.
        core.onLinkUp = { p -> p2p.sayCaps(p.id); messenger.onPeerAppeared(p); updater.onPeerAppeared(p); library.onPeerAppeared(p.id) }
        // Ancienne version à portée (pas de preuve d'identité) : on lui propose seulement la mise à jour.
        core.onLimited = { id -> updater.onOldPeer(id) }
        appliedMode = effectiveMode()
        core.setMode(appliedMode)
        core.start()
        // Un changement dans les réglages (mode de connexion, relais fixe) s'applique tout de suite, sans redémarrer le réseau.
        scope.launch { Settings.get(this@MeshService).changes.collect { val e = effectiveMode(); if (e != appliedMode) { appliedMode = e; core.setMode(e) }; applyWakeLock(); p2p.refresh(); kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { server.apply() } } }
        messenger.start()
        library.start()
        server.apply()
        updater.startPeriodicOffers()
        // Garde le processeur éveillé pour le Bluetooth quand l'écran est éteint (les vieux téléphones coupent sinon).
        // En « Priorité batterie » sur Android 12 et plus, il n'est gardé que lorsqu'un téléphone est à portée : seul, le téléphone peut dormir.
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Proximo:reseau").also { it.setReferenceCounted(false) }
        } catch (_: Exception) {}
        applyWakeLock()
        scope.launch { core.peers.collect { applyWakeLock() } }
        ContextCompat.registerReceiver(this, radioReceiver, IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(WifiAwareManager.ACTION_WIFI_AWARE_STATE_CHANGED)
            addAction(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        running.value = this
        // Notification vivante : nombre de téléphones à portée et messages en attente.
        scope.launch {
            kotlinx.coroutines.flow.combine(core.peers, core.pendingDetail) { p, d -> p.size to d.first }
                .debounce(1500)
                .collect { (nb, pending) -> try { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, serviceNotification(nb, pending)) } catch (_: Exception) {} }
        }
    }

    /** Bluetooth ou Wi-Fi rallumé ou éteint pendant que l'appli tourne : on relance le transport concerné. */
    private val radioReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                    if (st == BluetoothAdapter.STATE_ON || st == BluetoothAdapter.STATE_OFF) core.restart(Modes.BLE)
                }
                WifiAwareManager.ACTION_WIFI_AWARE_STATE_CHANGED -> if (p2p.active) p2p.awareChanged() else core.restart(Modes.WIFI)
                android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION -> p2p.refresh()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    /** L'utilisateur a balayé l'appli des récents : certains téléphones tuent le service, on le relance 3 s plus tard. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (Settings.get(this).stoppedManually) return
        try {
            val pi = PendingIntent.getForegroundService(this, 1, Intent(this, MeshService::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val am = getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + 3000, pi)
            else am.set(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + 3000, pi)
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        scope.cancel()
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        try { unregisterReceiver(radioReceiver) } catch (_: Exception) {}
        // Raccrocher AVANT d'arrêter le réseau, sinon le « raccroché » ne part jamais et l'autre reste en ligne.
        if (::calls.isInitialized) try { calls.hangup() } catch (_: Exception) {}
        if (::messenger.isInitialized) messenger.stop()
        if (::updater.isInitialized) updater.stop()
        if (::server.isInitialized) try { server.stop() } catch (_: Exception) {}
        if (::library.isInitialized) library.stop()
        if (::core.isInitialized) try { core.stop() } catch (_: Exception) {}
        if (running.value === this) running.value = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun updateMode(mode: Int) { val e = effectiveMode(); appliedMode = e; core.setMode(e); applyWakeLock() }

    private var appliedMode = Modes.NORMAL
    /** Le mode vraiment utilisé : en relais fixe, toujours « Priorité portée ». */
    private fun effectiveMode(): Int { val s = Settings.get(this); return if (s.relayMode) Modes.PORTEE else s.mode }

    private fun applyWakeLock() {
        val wl = wakeLock ?: return
        try {
            // Avant Android 12, on le garde toujours : les vieux téléphones arrêtent la recherche Bluetooth quand ils dorment.
            val keep = effectiveMode() != Modes.BATTERIE || Build.VERSION.SDK_INT < 31 || core.peers.value.isNotEmpty()
            if (keep && !wl.isHeld) wl.acquire() else if (!keep && wl.isHeld) wl.release()
        } catch (_: Exception) {}
    }

    private fun serviceNotification(nb: Int = -1, pending: Int = 0): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = when {
            nb < 0 -> getString(R.string.notif_running)
            nb == 0 -> "Personne à portée pour l'instant" + if (pending > 0) " · $pending de tes messages en attente" else ""
            else -> "$nb téléphone${if (nb > 1) "s" else ""} à portée" + if (pending > 0) " · $pending de tes messages en attente" else ""
        }
        return NotificationCompat.Builder(this, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Proximo" + if (nb > 0) " · réseau actif" else "")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(false) // balayable (Android 13+) : le service continue quand même
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .build()
    }

    private fun goForeground(id: Int, n: Notification) {
        if (Build.VERSION.SDK_INT < 29) { startForeground(id, n); return }
        // Android 10 et 11 : sans le type « localisation », la recherche Bluetooth ne remonte plus rien écran éteint.
        // Android 12 : il faut la localisation pour ouvrir le Wi-Fi de secours quand l'appli est en arrière-plan.
        if (Build.VERSION.SDK_INT <= 32) {
            try { startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION); return }
            catch (e: Exception) { android.util.Log.w("Proximo", "type localisation refusé", e) }
        }
        startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
    }

    /** Pendant un appel, le service déclare le micro : sans ça, Android coupe le micro dès que l'écran s'éteint (Android 11+). */
    fun setCallActive(on: Boolean) {
        if (Build.VERSION.SDK_INT < 30) return
        val micOk = ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            (if (on && micOk) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
            (if (Build.VERSION.SDK_INT in 30..32) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        try { startForeground(NOTIF_ID, serviceNotification(core.peers.value.size, core.pendingDetail.value.first), type) }
        catch (e: Exception) { android.util.Log.w("Proximo", "type micro refusé", e) }
    }

    companion object {
        const val NOTIF_ID = 1
        const val CH_SERVICE = "service"
        const val CH_MESSAGES = "messages"
        const val CH_SOS = "sos"
        const val CH_CALLS = "calls"
        /** Service en cours (null si arrêté) ; observable par l'interface. */
        val running = kotlinx.coroutines.flow.MutableStateFlow<MeshService?>(null)
        val instance: MeshService? get() = running.value

        fun start(ctx: Context) {
            // (Compte passé sur un autre téléphone, ou en train d'y passer : ici le réseau reste arrêté.)
            if (!Identity.get(ctx).isReady || Settings.get(ctx).stoppedManually || Settings.get(ctx).movedAt > 0 || fr.proximo.app.core.Move.sending) return
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, MeshService::class.java)) } catch (e: Exception) { android.util.Log.w("Proximo", "démarrage du service", e) }
        }
        fun stop(ctx: Context) { Settings.get(ctx).stoppedManually = true; ctx.stopService(Intent(ctx, MeshService::class.java)) }
        fun resume(ctx: Context) { Settings.get(ctx).stoppedManually = false; start(ctx) }

        fun createChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_SERVICE, ctx.getString(R.string.notif_channel_service), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_MESSAGES, ctx.getString(R.string.notif_channel_messages), NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
            nm.createNotificationChannel(NotificationChannel(CH_SOS, ctx.getString(R.string.notif_channel_sos), NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true); setBypassDnd(true) })
            nm.createNotificationChannel(NotificationChannel(CH_CALLS, ctx.getString(R.string.notif_channel_calls), NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
        }
    }
}

/** Relance le réseau au démarrage du téléphone. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Settings.get(context).autoStart) MeshService.start(context)
    }
}
