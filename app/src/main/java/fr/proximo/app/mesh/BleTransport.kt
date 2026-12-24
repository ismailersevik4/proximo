package fr.proximo.app.mesh

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import fr.proximo.app.core.Hex
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque

/**
 * Transport Bluetooth basse consommation.
 *  - Annonce : UUID du service + mon identifiant (8 octets) dans la réponse de scan.
 *  - Liaison : GATT. Le nœud dont l'identifiant est le plus petit se connecte à l'autre
 *    (évite deux connexions croisées). Les trames sont découpées en morceaux (MTU).
 */
@SuppressLint("MissingPermission")
class BleTransport(private val ctx: Context, private val myId: String, private val myName: () -> String, private val listener: TransportListener) : Transport {
    override val name = Modes.BLE
    private val tag = "ProximoBLE"
    private val handler = Handler(Looper.getMainLooper())
    private val auth = LinkAuth(ctx)
    private val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = manager.adapter

    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var server: BluetoothGattServer? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var mode = Modes.NORMAL
    @Volatile private var running = false

    /** Une liaison avec un voisin : soit je suis client (gatt != null), soit serveur (device côté serveur). */
    private inner class Link(val address: String) {
        var peerId: String? = null
        var gatt: BluetoothGatt? = null          // côté client
        var serverDevice: BluetoothDevice? = null // côté serveur
        var mtu = 23
        var ready = false
        /** Le voisin a prouvé son identité (voir LinkAuth). Sinon la liaison ne sert qu'aux mises à jour. */
        @Volatile var authed = false
        /** J'ai répondu à SA question : il peut me prouver à son tour. La liaison ne sert à émettre que si les deux preuves sont faites. */
        @Volatile var answered = false
        val usable get() = authed && answered
        /** Ma question pour ce voisin (null tant qu'elle n'est pas partie), sa trame (toujours la même aux relances) et l'heure du dernier envoi. */
        var nonce: ByteArray? = null
        var challenge: ByteArray? = null
        var lastAsk = 0L
        var asks = 0
        var limitedAnnounced = false
        val assembler = Fragmenter.Assembler()
        val queue = ConcurrentLinkedDeque<ByteArray>()
        /** Octets en attente dans la file (pour que le cœur n'empile pas toute sa file d'attente en mémoire). */
        val queued = java.util.concurrent.atomic.AtomicInteger(0)
        fun enqueue(c: ByteArray) { queue.add(c); queued.addAndGet(c.size) }
        /** Trame prioritaire (SOS) : ses morceaux passent devant tout ce qui attend, dans leur ordre. */
        fun enqueueFirst(chunks: List<ByteArray>) { for (c in chunks.asReversed()) { queue.addFirst(c); queued.addAndGet(c.size) } }
        fun clearQueue() { queue.clear(); queued.set(0) }
        @Volatile var writing = false
        /** Heure du dernier morceau confié à Android, tant qu'il n'a pas confirmé son départ. */
        @Volatile var writingAt = 0L
        /** Dernière réponse à un de mes battements de cœur : la preuve que ce que j'envoie arrive. */
        @Volatile var lastPong = System.currentTimeMillis()
        var retries = 0
        var lastSeen = System.currentTimeMillis()
        var lastRx = System.currentTimeMillis()   // dernière trame reçue (battement de cœur)
        var lastPing = 0L
        var rssi = 0
        val chunk get() = (mtu - 3).coerceIn(Fragmenter.HDR + 1, 509)
    }

    private val links = ConcurrentHashMap<String, Link>()          // par adresse
    private val seenAdv = ConcurrentHashMap<String, Long>()        // adresse -> dernière annonce
    private val idByAddress = ConcurrentHashMap<String, String>()  // adresse -> identifiant annoncé
    private val lastNotified = ConcurrentHashMap<String, Pair<Long, Int>>() // adresse -> (heure, rssi) de la dernière remontée
    private val connectFailures = ConcurrentHashMap<String, Pair<Int, Long>>() // adresse -> (échecs, heure du dernier)

    override fun start() {
        if (running) return
        running = true
        val a = adapter
        if (a == null || !a.isEnabled) { listener.onStatus(name, false, "Bluetooth éteint"); return }
        // Avant Android 12, le scan Bluetooth exige que la localisation du téléphone soit activée.
        val locationOff = locationIsOff()
        lastLocationOff = locationOff
        try {
            startServer()
            startAdvertising()
            startScan()
            // Localisation coupée (avant Android 12) : le scan ne voit personne, on le dit au lieu d'afficher « actif ».
            // (Si le téléphone ne peut pas s'annoncer, startAdvertising l'a déjà dit : on ne l'écrase pas.)
            if (adapter?.bluetoothLeAdvertiser != null || locationOff) listener.onStatus(name, true, if (locationOff) LOCATION_HINT else "Bluetooth actif")
            handler.postDelayed(housekeeping, 15_000)
            handler.postDelayed(watchdog, 5_000)
        } catch (e: Exception) {
            Log.e(tag, "start", e); listener.onStatus(name, false, "Bluetooth : ${e.message}")
        }
    }

    @Volatile private var scanWarned = false
    private var lastLocationOff = false
    private fun locationIsOff(): Boolean {
        if (Build.VERSION.SDK_INT >= 31) return false
        return try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
            val on = lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
            !on
        } catch (e: Exception) { false }
    }

    /** Nombre d'arrêts : une relance prévue est abandonnée si un autre arrêt est passé après. */
    private var stops = 0
    override fun stop() {
        running = false; stops++
        handler.removeCallbacks(housekeeping)
        handler.removeCallbacks(watchdog)
        try { scanner?.stopScan(scanCb) } catch (_: Exception) {}
        try { advertiser?.stopAdvertising(advCb) } catch (_: Exception) {}
        links.values.forEach { l -> try { l.gatt?.disconnect(); l.gatt?.close() } catch (_: Exception) {} }
        val lost = (links.values.mapNotNull { it.peerId } + idByAddress.values).toSet()
        links.clear(); seenAdv.clear(); idByAddress.clear(); lastNotified.clear()
        lost.forEach { listener.onPeerLost(it, name) }
        try { server?.close() } catch (_: Exception) {}
        server = null
        listener.onStatus(name, false, "Bluetooth arrêté")
    }

    override fun setMode(mode: Int) {
        if (this.mode == mode) return
        this.mode = mode
        if (running) {
            try { scanner?.stopScan(scanCb) } catch (_: Exception) {}; startScan()
            // L'annonce suit aussi le mode (« Priorité batterie » ne ralentissait que la recherche).
            try { advertiser?.stopAdvertising(advCb); startAdvertising() } catch (e: Exception) { Log.w(tag, "annonce", e) }
        }
    }

    override fun backlog(peerId: String): Int = links.values.filter { it.peerId == peerId }.sumOf { it.queued.get() }

    override fun connectedPeers(): Set<String> = links.values.filter { it.ready && it.usable && it.peerId != null }.mapNotNull { it.peerId }.toSet()
    override fun limitedPeers(): Set<String> { val ok = connectedPeers(); return links.values.filter { it.ready && !it.authed && it.peerId != null }.mapNotNull { it.peerId }.filter { it !in ok }.toSet() }

    override fun send(peerId: String, data: ByteArray): Boolean {
        // Liaison prouvée d'abord. Sans preuve (ancienne version), seules les trames de mise à jour partent.
        val isApk = data.size > 3 && (data[3].toInt() and 0xff) == Frame.APK
        // (S'il y en a plusieurs, celle qui a donné signe de vie en dernier : une ancienne peut être morte sans qu'on le sache encore.)
        val link = links.values.filter { it.peerId == peerId && it.ready && it.usable }.maxByOrNull { it.lastRx }
            ?: (if (isApk) links.values.firstOrNull { it.peerId == peerId && it.ready } else null) ?: return false
        val chunks = Fragmenter.split(data, link.chunk)
        // Un SOS ne fait pas la queue derrière des photos : il part en premier.
        if (data.size > 3 && (data[3].toInt() and 0xff) == Frame.SOS) link.enqueueFirst(chunks) else for (c in chunks) link.enqueue(c)
        pump(link)
        return true
    }

    // ---------------- annonce et scan ----------------
    private fun startAdvertising() {
        advertiser = adapter?.bluetoothLeAdvertiser
        if (advertiser == null) { listener.onStatus(name, true, "Ce téléphone ne peut pas s'annoncer en Bluetooth (il voit les autres mais n'est pas vu)"); return }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(if (mode == Modes.BATTERIE) AdvertiseSettings.ADVERTISE_MODE_LOW_POWER else AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true).setTimeout(0).build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false).addServiceUuid(ParcelUuid(SERVICE)).build()
        val resp = AdvertiseData.Builder().setIncludeDeviceName(false).addServiceData(ParcelUuid(SERVICE), Hex.dec(myId)).build()
        advertiser?.startAdvertising(settings, data, resp, advCb)
    }

    private val advCb = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) return
            listener.onStatus(name, true, "Annonce Bluetooth refusée (code $errorCode)")
        }
    }

    private fun startScan() {
        scanner = adapter?.bluetoothLeScanner ?: return
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build())
        val scanMode = when (mode) { Modes.PORTEE -> ScanSettings.SCAN_MODE_LOW_LATENCY; Modes.BATTERIE -> ScanSettings.SCAN_MODE_LOW_POWER; else -> ScanSettings.SCAN_MODE_BALANCED }
        val settings = ScanSettings.Builder().setScanMode(scanMode).setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES).build()
        try { scanner?.startScan(filters, settings, scanCb) } catch (e: Exception) { listener.onStatus(name, false, "Scan Bluetooth impossible : ${e.message}") }
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) { handleAdv(result) }
        override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach { handleAdv(it) } }
        override fun onScanFailed(errorCode: Int) {
            if (errorCode == SCAN_FAILED_ALREADY_STARTED) return
            scanWarned = true; listener.onStatus(name, true, "Scan Bluetooth en erreur (code $errorCode)")
        }
    }

    private fun handleAdv(r: ScanResult) {
        val sd = r.scanRecord?.getServiceData(ParcelUuid(SERVICE)) ?: return
        if (sd.size != 8) return
        val peerId = Hex.enc(sd)
        if (peerId == myId) return
        val addr = r.device.address
        val now = System.currentTimeMillis()
        // La recherche remarche : l'avertissement « Scan en erreur » s'en va.
        if (scanWarned) { scanWarned = false; listener.onStatus(name, true, if (lastLocationOff) LOCATION_HINT else "Bluetooth actif") }
        seenAdv[addr] = now
        idByAddress[addr] = peerId
        links[addr]?.let { it.rssi = r.rssi; it.lastSeen = now; if (it.peerId == null) it.peerId = peerId }
        // On ne remonte pas chaque annonce (jusqu'à 10 par seconde) : toutes les 2 s ou si le signal a nettement bougé.
        val last = lastNotified[addr]
        if (last == null || now - last.first > 2000 || kotlin.math.abs(last.second - r.rssi) > 6) {
            lastNotified[addr] = now to r.rssi
            listener.onPeerSeen(peerId, null, name, r.rssi)
        }
        // Le plus petit identifiant se connecte à l'autre, avec un délai croissant après des échecs.
        // (L'adresse Bluetooth d'un téléphone change toutes les 15 min environ : on ne rouvre pas une 2e liaison vers un voisin déjà relié.)
        // Une liaison non prouvée (ancienne version) ne bloque pas la connexion au vrai voisin, mais on n'en empile pas plus de deux.
        val proven = links.values.any { it.peerId == peerId && it.ready && it.authed }
        val unproven = links.values.count { it.peerId == peerId && !it.authed }
        if (myId < peerId && links[addr] == null && !proven && unproven < 2) {
            val f = connectFailures[addr]
            val wait = when (f?.first ?: 0) { 0 -> 0L; 1 -> 10_000L; 2 -> 30_000L; else -> 60_000L }
            if (f == null || now - f.second > wait) connectTo(r.device, peerId)
        }
    }

    // ---------------- côté client ----------------
    private fun connectTo(device: BluetoothDevice, peerId: String) {
        if (links.size >= MAX_LINKS) return
        val link = Link(device.address).also { it.peerId = peerId }
        links[device.address] = link
        Log.i(tag, "connexion vers $peerId")
        val gatt = if (Build.VERSION.SDK_INT >= 23) device.connectGatt(ctx, false, clientCb, BluetoothDevice.TRANSPORT_LE) else device.connectGatt(ctx, false, clientCb)
        link.gatt = gatt
        handler.postDelayed({ if (!link.ready && links[device.address] === link) dropLink(link) }, 20_000)
    }

    private val clientCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val link = links[gatt.device.address] ?: return
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                try { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) } catch (_: Exception) {}
                if (!gatt.requestMtu(517)) gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) dropLink(link)
        }
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            links[gatt.device.address]?.mtu = mtu
            gatt.discoverServices()
        }
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val link = links[gatt.device.address] ?: return
            val svc = gatt.getService(SERVICE) ?: run { dropLink(link); return }
            val tx = svc.getCharacteristic(TX) ?: run { dropLink(link); return }
            gatt.setCharacteristicNotification(tx, true)
            val d = tx.getDescriptor(CCCD)
            if (d != null) {
                if (Build.VERSION.SDK_INT >= 33) gatt.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                else { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; gatt.writeDescriptor(d) }
            } else markReady(link)
        }
        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            links[gatt.device.address]?.let { markReady(it) }
        }
        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            links[gatt.device.address]?.let { synchronized(it) { it.writing = false }; pump(it) }
        }
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) { val v = characteristic.value ?: return; incoming(gatt.device.address, v) }
        }
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            incoming(gatt.device.address, value)
        }
    }

    private fun markReady(link: Link) {
        if (link.ready) return
        link.ready = true
        sendHello(link)
        startAuth(link)
        link.peerId?.let { listener.onPeerSeen(it, null, name, link.rssi) }
        // (La liaison n'est annoncée au cœur qu'une fois l'identité du voisin prouvée : voir incoming.)
    }

    /** Envoie ma question d'identité sur cette liaison (une seule fois). */
    private fun startAuth(link: Link) {
        if (link.nonce != null) return
        val n = auth.newNonce(); link.nonce = n
        val ch = auth.challenge(n); link.challenge = ch; link.lastAsk = System.currentTimeMillis()
        for (c in Fragmenter.split(ch, link.chunk)) link.enqueue(c)
        pump(link)
    }

    /** Battement de cœur : permet de voir en 30 s qu'un voisin s'est endormi (Samsung…) au lieu d'attendre 90 s. */
    private fun sendPing(link: Link, pong: Boolean) {
        val f = Frame(Frame.PING, 0, 0, 0, Frame.newId(), Hex.dec(myId), Frame.BROADCAST, byteArrayOf(if (pong) 1 else 0))
        link.enqueue(f.encode()); pump(link)
    }

    private fun sendHello(link: Link) {
        val f = Frame(Frame.HELLO, 0, 0, 0, Frame.newId(), Hex.dec(myId), Frame.BROADCAST, myName().toByteArray())
        for (c in Fragmenter.split(f.encode(), link.chunk)) link.enqueue(c)
        pump(link)
    }

    private fun dropLink(link: Link) {
        links.remove(link.address)
        if (!link.ready && link.gatt != null) { val f = connectFailures[link.address]; connectFailures[link.address] = ((f?.first ?: 0) + 1) to System.currentTimeMillis() }
        if (link.ready) connectFailures.remove(link.address)
        try { link.gatt?.disconnect(); link.gatt?.close() } catch (_: Exception) {}
        // Côté serveur aussi, on coupe vraiment la connexion (sinon elle reste ouverte chez Android sans servir).
        if (link.gatt == null) link.serverDevice?.let { try { server?.cancelConnection(it) } catch (_: Exception) {} }
        val pending = link.queue.isNotEmpty() || link.writing
        link.clearQueue()
        link.peerId?.let { id ->
            if (pending) MeshService.instance?.core?.onDeliveryFailed(id)
            if (links.values.none { it.peerId == id && it.ready }) listener.onPeerLost(id, name)
        }
    }

    // ---------------- côté serveur ----------------
    private fun startServer() {
        server = manager.openGattServer(ctx, serverCb) ?: return
        val svc = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val rx = BluetoothGattCharacteristic(RX, BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE, BluetoothGattCharacteristic.PERMISSION_WRITE)
        val tx = BluetoothGattCharacteristic(TX, BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ)
        tx.addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        svc.addCharacteristic(rx); svc.addCharacteristic(tx)
        txChar = tx
        server?.addService(svc)
    }

    private val serverCb = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                val link = links.getOrPut(device.address) { Link(device.address) }
                link.serverDevice = device
                link.peerId = idByAddress[device.address]
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                links[device.address]?.let { if (it.serverDevice != null) dropLink(it) }
            }
        }
        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) { links[device.address]?.mtu = mtu }
        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
            if (characteristic.uuid == RX && value != null) incoming(device.address, value)
        }
        override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
            val old = links[device.address]
            // Le voisin se réabonne alors que cette liaison était déjà prête : c'est une NOUVELLE connexion, et l'ancienne est restée
            // dans la liste sans qu'Android signale sa fin. On repart de zéro (sinon l'envoi peut rester bloqué pour toujours).
            if (old != null && old.ready && old.gatt == null) {
                P2pLog.add("Bluetooth : ancienne liaison remplacée")
                val fresh = Link(device.address).also { it.serverDevice = device; it.mtu = old.mtu; it.rssi = old.rssi; it.peerId = idByAddress[device.address] ?: old.peerId }
                links[device.address] = fresh
                val pending = old.queue.isNotEmpty() || old.writing
                old.clearQueue()
                if (pending) old.peerId?.let { MeshService.instance?.core?.onDeliveryFailed(it) }
            }
            val link = links.getOrPut(device.address) { Link(device.address).also { it.serverDevice = device } }
            link.serverDevice = device
            if (!link.ready) { link.ready = true; sendHello(link); startAuth(link); link.peerId?.let { listener.onPeerSeen(it, null, name, link.rssi) } }
        }
        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            links[device.address]?.let { synchronized(it) { it.writing = false }; pump(it) }
        }
    }

    // ---------------- envoi / réception ----------------
    private fun pump(link: Link) {
        if (links[link.address] !== link) { link.clearQueue(); return }
        val chunk: ByteArray
        synchronized(link) {
            if (link.writing) return
            // Le morceau est retiré de la file AVANT l'écriture : le rappel « écrit » d'Android peut arriver sur un autre fil
            // avant la fin de cette fonction, et il ne doit jamais retrouver le même morceau en tête (envoi en double, puis morceau suivant perdu).
            chunk = link.queue.poll() ?: return
            link.queued.addAndGet(-chunk.size)
            link.writingAt = System.currentTimeMillis(); link.writing = true
        }
        var ok = false
        try {
            val g = link.gatt
            if (g != null) {
                val rx = g.getService(SERVICE)?.getCharacteristic(RX)
                if (rx != null) {
                    ok = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(rx, chunk, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothGatt.GATT_SUCCESS
                    else { rx.value = chunk; rx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE; g.writeCharacteristic(rx) }
                }
            } else {
                val dev = link.serverDevice; val tx = txChar; val s = server
                if (dev != null && tx != null && s != null) {
                    ok = if (Build.VERSION.SDK_INT >= 33) s.notifyCharacteristicChanged(dev, tx, false, chunk) == BluetoothGatt.GATT_SUCCESS
                    else synchronized(txLock) { tx.value = chunk; s.notifyCharacteristicChanged(dev, tx, false) } // avant Android 13, la valeur est commune à tous les clients
                }
            }
        } catch (e: Exception) { Log.w(tag, "écriture", e) }
        if (ok) link.retries = 0 // le morceau est parti
        else {
            // Refusé : il retourne en tête de file et sera retenté.
            synchronized(link) { link.queue.addFirst(chunk); link.queued.addAndGet(chunk.size); link.writing = false }
            if (++link.retries > 200) { Log.w(tag, "écritures refusées en série : liaison coupée"); dropLink(link) }
            else handler.postDelayed({ pump(link) }, 50)
        }
    }

    private fun incoming(address: String, chunk: ByteArray) {
        val link = links[address] ?: return
        val now = System.currentTimeMillis()
        link.lastSeen = now; link.lastRx = now
        val full = link.assembler.feed(chunk) ?: return
        val f = Frame.decode(full) ?: return
        if (f.type == Frame.PING) {
            // 0 = ping -> on répond ; 1 = pong -> mes envois arrivent bien chez lui
            if (f.payload.isNotEmpty() && f.payload[0] == 0.toByte()) sendPing(link, pong = true) else link.lastPong = now
            return
        }
        if (f.type == Frame.HELLO) {
            // Identité déjà prouvée : un HELLO ne peut plus la changer (seul le pseudo est mis à jour).
            if (link.authed) { if (f.fromHex == link.peerId) listener.onPeerSeen(f.fromHex, String(f.payload), name, link.rssi); return }
            // Pas encore prouvée : l'identifiant annoncé est noté, et la preuve est demandée.
            val claimed = f.fromHex
            link.peerId = claimed
            link.ready = true
            startAuth(link)
            // (Le pseudo d'un voisin déjà prouvé ailleurs n'est pas changé par une liaison qui ne l'a pas prouvé.)
            listener.onPeerSeen(claimed, if (links.values.any { it.peerId == claimed && it.authed }) null else String(f.payload), name, link.rssi)
            // Toujours pas de preuve 6 s plus tard : c'est une ancienne version, on lui propose seulement la mise à jour.
            handler.postDelayed({
                if (links[address] === link && link.ready && !link.authed && !link.limitedAnnounced && link.peerId == claimed) {
                    link.limitedAnnounced = true
                    MeshService.instance?.core?.onLimitedLink(claimed)
                }
            }, 6000)
            return
        }
        if (f.type == Frame.AUTH) {
            if (auth.isChallenge(f)) {
                // Ma réponse passe devant tout le reste : elle doit arriver avant mes premiers messages.
                auth.answer(f)?.let { a ->
                    link.enqueueFirst(Fragmenter.split(a, link.chunk)); pump(link)
                    if (!link.answered) { link.answered = true; if (link.authed) link.peerId?.let { MeshService.instance?.core?.onLinkReady(it) } }
                }
            } else if (auth.isAnswer(f) && !link.authed) {
                val id = auth.verify(f, link.nonce)
                if (id == null) { Log.w(tag, "preuve d'identité fausse : liaison coupée"); dropLink(link); return }
                link.peerId = id; link.authed = true
                idByAddress[address] = id
                listener.onPeerSeen(id, null, name, link.rssi)
                // La liaison n'est ouverte aux messages que lorsque les deux côtés se sont prouvés.
                if (link.answered) MeshService.instance?.core?.onLinkReady(id)
            }
            return
        }
        // Sans preuve d'identité, seules les trames de mise à jour sont écoutées.
        if (!link.authed && f.type != Frame.APK) return
        val pid = link.peerId ?: return
        listener.onFrame(full, pid, name, link.authed)
    }

    /** Refait la liaison avec ce voisin (ce que j'envoie reste sans réponse). */
    fun reconnect(peerId: String) { handler.post { links.values.filter { it.peerId == peerId }.forEach { dropLink(it) } } }

    private var lastStuck = 0L
    private var lastRestart = 0L
    /**
     * Android confirme chaque morceau envoyé ; si cette confirmation se perd, la file du voisin restait bloquée pour toujours alors que
     * la liaison semblait bonne (il fallait couper et rallumer le Bluetooth à la main). Au bout de 10 s, on refait la liaison ;
     * si ça recommence dans les 2 minutes, on relance tout le Bluetooth de Proximo.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            val stuck = links.values.filter { it.writing && now - it.writingAt > 10_000 }
            if (stuck.isNotEmpty()) {
                val again = now - lastStuck < 120_000 && now - lastRestart > 180_000
                lastStuck = now
                stuck.forEach { dropLink(it) }
                if (again) {
                    lastRestart = now
                    P2pLog.add("Bluetooth : envoi encore bloqué, relance complète")
                    stop(); val mine = stops; handler.postDelayed({ if (stops == mine) start() }, 1500) // sauf si le réseau a été arrêté entre-temps
                    return
                }
                P2pLog.add("Bluetooth : envoi bloqué, liaison refaite")
            }
            handler.postDelayed(this, 5_000)
        }
    }

    private val txLock = Any()
    private var ticks = 0
    private val housekeeping = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            for (l in links.values.toList()) {
                // Liaison ouverte mais muette depuis 45 s malgré les pings : le voisin dort ou est parti.
                if (l.ready && now - l.lastRx > 45_000) { Log.i(tag, "liaison muette avec ${l.peerId} : coupée"); dropLink(l); continue }
                // Il me parle, mais ne répond plus à mes battements de cœur depuis 2 min : mes envois se perdent, on refait la liaison.
                if (l.ready && l.usable && now - l.lastPong > 120_000) { P2pLog.add("Bluetooth : mes envois n'arrivent plus, liaison refaite"); dropLink(l); continue }
                if (l.ready && now - l.lastPing > 15_000) { l.lastPing = now; sendPing(l, pong = false) }
                // Preuve d'identité toujours pas reçue (question perdue ?) : on la repose.
                // (La même trame à chaque fois ; toutes les 15 s trois fois, puis une fois par minute pour une ancienne version qui ne répondra pas.)
                if (l.ready && !l.authed && now - l.lastAsk > (if (l.asks >= 3) 60_000 else 14_000)) l.challenge?.let { ch -> l.lastAsk = now; l.asks++; for (c in Fragmenter.split(ch, l.chunk)) l.enqueue(c); pump(l) }
                // Voisins plus annoncés depuis 90 s : on coupe la liaison.
                val adv = seenAdv[l.address] ?: l.lastSeen
                if (now - maxOf(adv, l.lastSeen) > 90_000) dropLink(l)
            }
            for ((addr, t) in seenAdv.entries.toList()) if (now - t > 90_000) {
                seenAdv.remove(addr); idByAddress[addr]?.let { id -> if (links.values.none { it.peerId == id }) listener.onPeerLost(id, name) }
                // Les adresses Bluetooth changent sans cesse : on oublie les anciennes au lieu de les garder pour toujours.
                if (links[addr] == null) { idByAddress.remove(addr); lastNotified.remove(addr); connectFailures.remove(addr) }
            }
            // La localisation a été allumée ou éteinte entre-temps : l'avertissement suit.
            val off = locationIsOff()
            if (off != lastLocationOff) { lastLocationOff = off; listener.onStatus(name, true, if (off) LOCATION_HINT else "Bluetooth actif") }
            // Sur certains téléphones le scan s'arrête tout seul : on le relance de temps en temps (toutes les 30 s).
            if (++ticks % 2 == 0) { try { scanner?.stopScan(scanCb) } catch (_: Exception) {}; startScan() }
            handler.postDelayed(this, 15_000)
        }
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("7a1b0001-9b3e-4c2a-8f1d-70726f780001")
        val RX: UUID = UUID.fromString("7a1b0002-9b3e-4c2a-8f1d-70726f780001")
        val TX: UUID = UUID.fromString("7a1b0003-9b3e-4c2a-8f1d-70726f780001")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val MAX_LINKS = 7
        const val LOCATION_HINT = "Active la localisation du téléphone : Android l'exige pour que le Bluetooth trouve les voisins"
    }
}
