package fr.proximo.app.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.core.content.ContextCompat
import fr.proximo.app.mesh.MeshService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.coroutines.resume

/**
 * Changement de téléphone par QR code.
 *
 * Le NOUVEAU ouvre un petit Wi-Fi à lui et montre un QR (nom et mot de passe de ce Wi-Fi, port, clé au hasard).
 * L'ANCIEN le scanne, s'y relie, et envoie le compte dans un coffre fermé par cette clé. Puis :
 *   nouveau : tout est lu et vérifié            -> « PRÊT »
 *   ancien  : il s'arrête pour de bon (écrit sur disque) -> « VAS-Y »
 *   nouveau : il prend le compte                -> « FAIT »
 * Le compte n'est donc jamais actif sur les deux. Si la liaison casse entre PRÊT et VAS-Y, le nouveau demande à
 * l'utilisateur ce que montre l'ancien, au lieu de deviner.
 */
@SuppressLint("MissingPermission", "NewApi")
object Move {
    private const val TAG = "ProximoCompte"
    const val PREFIX = "PXMOVE1:"
    /** Le QR n'est valable que ce temps-là, et une seule fois. */
    const val VALID_MS = 10 * 60_000L

    enum class Step { IDLE, PREPARING, SHOW, WORKING, UNSURE, DONE, ERROR }
    data class State(val step: Step = Step.IDLE, val text: String = "", val qr: String? = null, val percent: Int = -1, val until: Long = 0L)
    val state = MutableStateFlow(State())
    /** Pendant le passage, le réseau Proximo de l'ancien téléphone reste arrêté (rien ne change pendant la copie). */
    @Volatile var sending = false; private set
    private var job: Job? = null
    /** Redémarrage de l'appli à la fin (remplacé dans les essais). */
    internal var restart: (Context) -> Unit = { Backup.restart(it) }
    private val thread by lazy { HandlerThread("proximo-transfert").also { it.start() } }
    private val h by lazy { Handler(thread.looper) }

    data class Offer(val ssid: String, val pass: String, val port: Int, val key: ByteArray, val app: Int)
    fun parse(qr: String): Offer? = try {
        val o = JSONObject(String(B64.dec(qr.trim().also { require(it.startsWith(PREFIX)) }.removePrefix(PREFIX))))
        Offer(o.getString("s"), o.getString("p"), o.getInt("o"), B64.dec(o.getString("k")), o.getInt("v")).also { require(it.key.size == 32 && it.port in 1..65535 && it.ssid.startsWith("DIRECT-") && it.pass.length in 8..63) }
    } catch (e: Exception) { null }

    fun permission(): String = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
    fun permitted(ctx: Context) = ContextCompat.checkSelfPermission(ctx, permission()) == PackageManager.PERMISSION_GRANTED
    /** Ce qui empêche ce téléphone de le faire (null = tout va bien). */
    fun problem(ctx: Context): String? {
        val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        return when {
            Build.VERSION.SDK_INT < 29 || ctx.getSystemService(Context.WIFI_P2P_SERVICE) == null || !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT) -> "Ce téléphone ne peut pas le faire (il faut Android 10 ou plus récent). Utilise la sauvegarde par fichier."
            wifi?.isWifiEnabled != true -> "Allume le Wi-Fi de ce téléphone (pas besoin d'être connecté à une box), puis réessaie."
            Build.VERSION.SDK_INT <= 32 && (ctx.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager)?.isLocationEnabled == false -> "Allume la position (GPS) de ce téléphone le temps du transfert : Android l'exige pour le Wi-Fi direct."
            !permitted(ctx) -> if (Build.VERSION.SDK_INT >= 33) "Autorise les « appareils à proximité » pour Proximo, puis réessaie." else "Autorise la position pour Proximo, puis réessaie."
            else -> null
        }
    }

    private fun token(key: ByteArray, word: String) = Crypto.sha256(key, "proximo-move|$word".toByteArray())
    private fun expect(inp: DataInputStream, key: ByteArray, word: String) { val b = ByteArray(32); inp.readFully(b); if (!java.security.MessageDigest.isEqual(b, token(key, word))) throw java.io.IOException("réponse inattendue") }

    // =============== petit Wi-Fi ===============
    private class P2p(ctx: Context) {
        val m = ctx.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
        val ch: WifiP2pManager.Channel = m.initialize(ctx, thread.looper, null) ?: throw java.io.IOException("le Wi-Fi direct ne répond pas")
        suspend fun act(f: (WifiP2pManager.ActionListener) -> Unit): Boolean = kotlinx.coroutines.withTimeoutOrNull(5000) {
            suspendCancellableCoroutine { c -> f(object : WifiP2pManager.ActionListener {
                override fun onSuccess() { if (c.isActive) c.resume(true) }
                override fun onFailure(r: Int) { Log.i(TAG, "wifi direct : refus $r"); if (c.isActive) c.resume(false) }
            }) }
        } ?: false
        suspend fun drop() { act { m.cancelConnect(ch, it) }; act { m.removeGroup(ch, it) }; delay(600) }
        suspend fun own(ssid: String): Boolean = kotlinx.coroutines.withTimeoutOrNull(3000) { suspendCancellableCoroutine<Boolean> { c -> m.requestGroupInfo(ch) { g -> if (c.isActive) c.resume(g != null && g.isGroupOwner && g.networkName == ssid) } } } ?: false
        suspend fun owner(): InetAddress? = kotlinx.coroutines.withTimeoutOrNull(3000) { suspendCancellableCoroutine<InetAddress?> { c -> m.requestConnectionInfo(ch) { i -> if (c.isActive) c.resume(if (i != null && i.groupFormed && !i.isGroupOwner) i.groupOwnerAddress else null) } } }
        fun close() { try { m.cancelConnect(ch, null); m.removeGroup(ch, null) } catch (_: Exception) {}; h.postDelayed({ try { ch.close() } catch (_: Exception) {} }, 1500) }
    }
    private fun config(ssid: String, pass: String) = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).build()
    private fun rnd(n: Int): String { val abc = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"; val b = Crypto.random(n); return String(CharArray(n) { abc[(b[it].toInt() and 0xff) % abc.length] }) }

    // =============== nouveau téléphone ===============
    @Volatile private var server: ServerSocket? = null
    fun receive(ctx: Context) {
        val app = ctx.applicationContext
        problem(app)?.let { state.value = State(Step.ERROR, it); return }
        stop()
        state.value = State(Step.PREPARING, "Préparation du QR code…")
        job = Backup.scope.launch {
            var p2p: P2p? = null
            try {
                val w = P2p(app).also { p2p = it }
                w.drop()
                val ssid = "DIRECT-${rnd(2)}-Px${rnd(6)}"; val pass = rnd(16); val key = Crypto.random(32)
                var ok = false
                for (n in 1..3) { if (w.act { w.m.createGroup(w.ch, config(ssid, pass), it) }) { for (k in 1..30) { if (w.own(ssid)) { ok = true; break }; delay(400) } }; if (ok) break; w.drop(); delay(1000) }
                if (!ok) throw java.io.IOException("le petit Wi-Fi ne s'ouvre pas : éteins et rallume le Wi-Fi, puis réessaie")
                val sv = ServerSocket(0).also { server = it; it.soTimeout = 2000 }
                val until = System.currentTimeMillis() + VALID_MS
                val qr = PREFIX + B64.enc(JSONObject().put("s", ssid).put("p", pass).put("o", sv.localPort).put("k", B64.enc(key)).put("v", fr.proximo.app.BuildConfig.VERSION_CODE).toString().toByteArray())
                state.value = State(Step.SHOW, "", qr, until = until)
                var done = false
                while (isActive && !done) {
                    if (System.currentTimeMillis() > until) throw java.io.IOException("ce QR code n'est plus valable (10 minutes) : refais-en un")
                    val s = try { sv.accept() } catch (_: java.net.SocketTimeoutException) { continue }
                    done = s.use { talk(app, it, key, qr, until) }
                }
            } catch (e: Throwable) {
                if (e !is kotlinx.coroutines.CancellationException && state.value.step != Step.UNSURE) { Log.w(TAG, "nouveau", e); state.value = State(Step.ERROR, "Transfert impossible : ${Backup.say(e)}.") }
            } finally { try { server?.close() } catch (_: Exception) {}; server = null; p2p?.close() }
        }
    }
    /** Dialogue avec l'ancien téléphone. Rend faux si le visiteur n'avait pas la clé, ou si l'envoi a cassé avant « PRÊT » (le QR reste valable). */
    internal suspend fun talk(app: Context, s: Socket, key: ByteArray, qr: String, until: Long): Boolean {
        val inp = DataInputStream(s.getInputStream().buffered(1 shl 16)); val out = s.getOutputStream()
        s.soTimeout = 30_000
        try { expect(inp, key, "bonjour") } catch (e: java.io.IOException) { Log.i(TAG, "visiteur sans la clé"); return false }
        val info = try {
            val total = inp.readLong().coerceAtLeast(1)
            state.value = State(Step.WORKING, "Réception du compte…", percent = 0)
            Backup.stage(app, Vault.open(inp, key)) { n -> val pc = (n * 100 / total).toInt().coerceIn(0, 99); if (pc != state.value.percent) state.value = State(Step.WORKING, "Réception du compte…", percent = pc) }
        } catch (e: Throwable) {
            Backup.discard(app)
            if (e is Vault.Damaged && e !is java.io.EOFException && e.message?.contains("plus récente") == true) throw e
            Log.w(TAG, "réception coupée", e)
            state.value = State(Step.SHOW, "La liaison a été coupée (${Backup.say(e)}). Rien n'a changé : scanne de nouveau.", qr, until = until)
            return false
        }
        state.value = State(Step.WORKING, "Tout est arrivé. L'ancien téléphone s'arrête…", percent = 100)
        try {
            out.write(token(key, "pret")); out.flush()
            s.soTimeout = 60_000
            expect(inp, key, "vas-y")
        } catch (e: java.io.IOException) {
            Log.w(TAG, "sans réponse après PRÊT", e)
            state.value = State(Step.UNSURE, info.name); return true
        }
        // L'ancien est arrêté : même coupé maintenant, Proximo finira de prendre le compte à la prochaine ouverture.
        Backup.markGo(app, fromFile = false)
        try { out.write(token(key, "fait")); out.flush(); delay(500) } catch (_: Exception) {}
        finish(app)
        return true
    }
    private suspend fun finish(app: Context) {
        state.value = State(Step.WORKING, "Mise en place du compte…", percent = 100)
        val name = Backup.complete(app)
        state.value = State(Step.DONE, "Compte de $name repris ✓ Proximo redémarre…")
        delay(2000)
        restart(app)
    }
    /** Réponse de l'utilisateur quand la liaison a cassé au dernier moment. */
    fun answer(ctx: Context, oldIsStopped: Boolean) {
        val app = ctx.applicationContext
        if (state.value.step != Step.UNSURE) return
        if (!oldIsStopped) { Backup.discard(app); state.value = State(); return }
        state.value = State(Step.WORKING, "Mise en place du compte…")
        Backup.markGo(app, fromFile = false)
        Backup.scope.launch { try { finish(app) } catch (e: Throwable) { Log.w(TAG, "mise en place", e); state.value = State(Step.ERROR, "Mise en place impossible : ${Backup.say(e)}. Ferme et rouvre Proximo : il réessaiera.") } }
    }

    // =============== ancien téléphone ===============
    /** Dialogue avec le nouveau téléphone ; [onStopped] est appelé dès que celui-ci est arrêté pour de bon. */
    internal fun give(app: Context, s: Socket, key: ByteArray, messages: Boolean, onStopped: () -> Unit) {
        s.soTimeout = 300_000; s.tcpNoDelay = true
        val inp = DataInputStream(s.getInputStream()); val out = java.io.DataOutputStream(s.getOutputStream().buffered(1 shl 17))
        out.write(token(key, "bonjour")); out.writeLong(if (messages) Backup.mediaBytes(app) + 200_000 else 200_000)
        val v = Vault.seal(out, key)
        Backup.write(app, v, messages) { p -> if (p != state.value.percent) state.value = State(Step.WORKING, "Envoi du compte…", percent = p) }
        v.close(); out.flush()
        state.value = State(Step.WORKING, "Vérification par le nouveau téléphone…", percent = 100)
        expect(inp, key, "pret")
        // À partir d'ici, ce téléphone est arrêté pour de bon : c'est écrit sur le disque AVANT de donner le feu vert.
        Settings.get(app).movedAt = System.currentTimeMillis(); onStopped()
        out.write(token(key, "vas-y")); out.flush()
        try { s.soTimeout = 30_000; expect(inp, key, "fait") } catch (_: java.io.IOException) {}
    }
    fun send(ctx: Context, o: Offer, messages: Boolean) {
        val app = ctx.applicationContext
        problem(app)?.let { state.value = State(Step.ERROR, it); return }
        if (sending) return
        stop(); sending = true
        state.value = State(Step.WORKING, "Arrêt du réseau Proximo pendant la copie…")
        job = Backup.scope.launch {
            var p2p: P2p? = null; var moved = false
            try {
                app.stopService(android.content.Intent(app, MeshService::class.java))
                for (n in 1..25) { if (MeshService.instance == null) break; delay(200) }
                delay(1500) // le temps qu'Android libère le Wi-Fi direct
                val w = P2p(app).also { p2p = it }
                var sock: Socket? = null
                for (n in 1..4) {
                    state.value = State(Step.WORKING, "Liaison avec le nouveau téléphone…" + if (n > 1) " (essai $n)" else "")
                    w.drop()
                    if (!w.act { w.m.connect(w.ch, config(o.ssid, o.pass), it) }) { delay(1200); continue }
                    var a: InetAddress? = null
                    for (k in 1..30) { a = w.owner(); if (a != null) break; delay(400) }
                    val addr = a ?: continue
                    for (k in 1..6) { val c = Socket(); try { c.connect(InetSocketAddress(addr, o.port), 4000); sock = c; break } catch (e: java.io.IOException) { try { c.close() } catch (_: Exception) {}; delay(700) } }
                    if (sock != null) break
                }
                val s = sock ?: throw java.io.IOException("les deux téléphones ne se sont pas trouvés. Rapproche-les, vérifie que le QR est encore affiché, et réessaie")
                s.use { give(app, it, o.key, messages) { moved = true } }
                state.value = State(Step.DONE)
            } catch (e: Throwable) {
                Log.w(TAG, "ancien", e)
                state.value = if (moved) State(Step.DONE) else State(Step.ERROR, "Transfert impossible : ${Backup.say(e)}. Rien n'a changé, ton compte est toujours ici.")
            } finally {
                p2p?.close(); sending = false
                if (!moved) { delay(1000); MeshService.start(app) }
            }
        }
    }

    /** Ferme le QR ou l'écran d'erreur (jamais au milieu d'un envoi). */
    fun stop() {
        if (sending || state.value.step == Step.WORKING) return
        try { server?.close() } catch (_: Exception) {}
        job?.cancel(); job = null
        state.value = State()
    }
}
