package fr.proximo.app.mesh

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.util.Log
import fr.proximo.app.core.Hex
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Transport par un Wi-Fi ordinaire : deux téléphones sur la même box (ou sur le partage de connexion de l'un des deux),
 * même sans Internet et même Bluetooth éteint.
 *  - Découverte : une petite annonce (identifiant + port) est criée sur le réseau local ; celui qui l'entend répond.
 *  - Liaison : le plus petit identifiant ouvre une prise TCP vers l'autre. Chacun prouve son identité (voir LinkAuth)
 *    avant la moindre trame ; sans preuve, la prise est fermée.
 *  - Certaines box (Wi-Fi « invité ») empêchent les appareils de se parler : rien ne s'ouvre, les autres réseaux continuent.
 */
class LanTransport(private val ctx: Context, private val myId: String, private val myName: () -> String, private val listener: TransportListener,
                   private val port: Int = PORT, /** Pour les essais : adresses où crier l'annonce. */ private val testTargets: (() -> List<InetSocketAddress>)? = null) : Transport {
    override val name = Modes.LAN
    override val fast = true
    override val bulkBudget: Int get() = 8_000_000
    private val tag = "ProximoLAN"
    private val auth = LinkAuth(ctx)
    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    /** Liaison ouverte et prouvée / liaison tombée : branchés sur le cœur par le service. */
    var onReady: (String) -> Unit = {}
    var onFailed: (String) -> Unit = {}

    private class Link(val id: String, val sock: Socket, val out: DataOutputStream, val net: Network?) {
        private val quick = LinkedBlockingDeque<ByteArray>()
        private val bulk = LinkedBlockingDeque<ByteArray>()
        private val ready = Semaphore(0)
        fun put(d: ByteArray) {
            val type = if (d.size > 3) d[3].toInt() and 0xff else 0
            when { type == Frame.SOS -> quick.offerFirst(d); type == Frame.LIB && d.size > 20_000 && !SendQueue.isList(d) -> bulk.offer(d); else -> quick.offer(d) }
            ready.release()
        }
        fun take(): ByteArray? = if (ready.tryAcquire(1, TimeUnit.SECONDS)) quick.poll() ?: bulk.poll() else null
        fun waiting(all: Boolean): Int = quick.sumOf { it.size } + if (all) bulk.sumOf { it.size } else 0
    }

    /** Une période de marche : tout ce qui appartient à un ancien démarrage est ignoré. */
    private inner class Run(val exec: ExecutorService, val udp: DatagramSocket, val tcp: ServerSocket) { @Volatile var alive = true }
    @Volatile private var run: Run? = null
    private val links = ConcurrentHashMap<String, Link>()
    private val nets = ConcurrentHashMap<Network, LinkProperties>()
    private val dialing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** voisin -> (échecs, heure avant laquelle on ne réessaie pas) */
    private val failures = ConcurrentHashMap<String, Pair<Int, Long>>()
    private val repliedAt = ConcurrentHashMap<String, Long>()
    private val handshakes = Semaphore(12)
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private var multicast: WifiManager.MulticastLock? = null
    @Volatile private var mode = Modes.NORMAL
    /** Jusqu'à cette heure, on s'annonce souvent (réseau qui vient d'arriver). */
    @Volatile private var eagerUntil = 0L

    @Synchronized override fun start() {
        if (run != null) return
        val r = try {
            val udp = DatagramSocket(null as java.net.SocketAddress?).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(this@LanTransport.port)) }
            try { Run(Executors.newCachedThreadPool(), udp, ServerSocket(0)) } catch (e: Exception) { udp.close(); throw e }
        } catch (e: Exception) { Log.w(tag, "démarrage", e); listener.onStatus(name, false, "Wi-Fi de la box indisponible"); return }
        run = r
        eagerUntil = System.currentTimeMillis() + 60_000
        watchNetworks()
        status()
        r.exec.execute { listen(r) }
        r.exec.execute { accept(r) }
        r.exec.execute { announce(r) }
    }

    @Synchronized override fun stop() {
        val r = run ?: return
        run = null; r.alive = false
        try { netCb?.let { cm?.unregisterNetworkCallback(it) } } catch (_: Exception) {}
        netCb = null
        try { r.udp.close() } catch (_: Exception) {}
        try { r.tcp.close() } catch (_: Exception) {}
        links.values.toList().forEach { drop(it) }
        r.exec.shutdownNow()
        nets.clear(); dialing.clear(); failures.clear(); repliedAt.clear()
        hold(false)
        listener.onStatus(name, false, "Wi-Fi de la box arrêté")
    }

    override fun setMode(mode: Int) { this.mode = mode; if (run != null) status() }
    override fun connectedPeers(): Set<String> = links.keys.toSet()
    override fun hasFastLink(peerId: String): Boolean = links.containsKey(peerId)
    override fun backlog(peerId: String): Int = links[peerId]?.waiting(false) ?: 0
    override fun bulkBacklog(peerId: String): Int = links[peerId]?.waiting(true) ?: 0
    override fun send(peerId: String, data: ByteArray): Boolean { (links[peerId] ?: return false).put(data); return true }

    // ---------------- réseaux ----------------
    private fun watchNetworks() {
        val c = cm ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) { if (netCb !== this) return; nets[network] = lp; soon(); status() }
            override fun onLost(network: Network) { nets.remove(network); links.values.filter { it.net == network }.forEach { drop(it) }; status() }
        }
        netCb = cb
        // Une box sans Internet compte aussi : c'est le Wi-Fi qui nous intéresse, pas ce qu'il y a derrière.
        try { c.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb) } catch (e: Exception) { netCb = null; Log.w(tag, "suivi du Wi-Fi", e) }
    }
    /** Nouveau réseau : on s'annonce tout de suite, et on oublie les échecs faits ailleurs. */
    private fun soon() { eagerUntil = System.currentTimeMillis() + 60_000; failures.clear() }
    private fun status() {
        val on = nets.isNotEmpty()
        hold(on && mode != Modes.BATTERIE)
        listener.onStatus(name, on, if (on) "Wi-Fi de la box actif" else "Pas connecté à une box")
    }
    /** Sans ce verrou, beaucoup de téléphones jettent les annonces reçues. (En « Priorité batterie », on compte sur les réponses directes.) */
    @Synchronized private fun hold(on: Boolean) {
        try {
            if (on && multicast == null) multicast = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.createMulticastLock("Proximo:box")?.also { it.setReferenceCounted(false); it.acquire() }
            else if (!on) { multicast?.let { if (it.isHeld) it.release() }; multicast = null }
        } catch (e: Exception) { Log.w(tag, "verrou", e) }
    }

    // ---------------- découverte ----------------
    private fun hello(r: Run, wantReply: Boolean): ByteArray =
        ByteBuffer.allocate(HELLO_SIZE).put(MAGIC).put(Hex.dec(myId)).putShort(r.tcp.localPort.toShort()).putShort(port.toShort()).put(if (wantReply) 1 else 0).array()

    private fun announce(r: Run) {
        while (r.alive) {
            try { shout(r) } catch (e: Exception) { Log.i(tag, "annonce : ${e.message}") }
            val now = System.currentTimeMillis()
            val wait = when { now < eagerUntil -> 4_000L; mode == Modes.BATTERIE -> 60_000L; else -> 20_000L }
            val end = now + wait
            try { while (r.alive && System.currentTimeMillis() < end && !(wait > 4_000 && System.currentTimeMillis() < eagerUntil)) Thread.sleep(500) } catch (_: InterruptedException) { return }
        }
    }
    private fun shout(r: Run) {
        val d = hello(r, true)
        testTargets?.let { t -> t().forEach { r.udp.send(DatagramPacket(d, d.size, it)) }; return }
        val known = HashSet<String>()
        for ((net, lp) in nets) {
            lp.interfaceName?.let { known.add(it) }
            for (a in lp.linkAddresses) {
                val ip = a.address as? Inet4Address ?: continue
                sendVia(net, d, InetSocketAddress(broadcastOf(ip, a.prefixLength), PORT))
            }
        }
        // Ce téléphone partage sa connexion ou a créé le Wi-Fi du quartier : ce réseau-là n'est pas dans la liste d'Android.
        for (i in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) try {
            if (i.name in known || !HOTSPOT.containsMatchIn(i.name) || !i.isUp) continue
            for (a in i.interfaceAddresses) { val b = a.broadcast ?: continue; if (a.address.isSiteLocalAddress) sendVia(null, d, InetSocketAddress(b, PORT)) }
        } catch (_: Exception) {}
    }
    private fun sendVia(net: Network?, d: ByteArray, to: InetSocketAddress) {
        try { DatagramSocket().use { s -> s.broadcast = true; net?.bindSocket(s); s.send(DatagramPacket(d, d.size, to)) } } catch (e: Exception) { Log.i(tag, "envoi vers $to : ${e.message}") }
    }
    private fun broadcastOf(ip: Inet4Address, prefix: Int): InetAddress {
        val v = ByteBuffer.wrap(ip.address).int
        val mask = if (prefix <= 0) 0 else -1 shl (32 - prefix)
        return InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(v or mask.inv()).array())
    }
    /** Le Wi-Fi par lequel joindre cette adresse (null : réseau créé par ce téléphone). */
    private fun netFor(ip: InetAddress): Network? = nets.entries.firstOrNull { (_, lp) ->
        lp.linkAddresses.any { a -> a.address is Inet4Address && ip is Inet4Address && broadcastOf(a.address as Inet4Address, a.prefixLength) == broadcastOf(ip, a.prefixLength) }
    }?.key

    private fun listen(r: Run) {
        val buf = ByteArray(64)
        while (r.alive) try {
            val p = DatagramPacket(buf, buf.size); r.udp.receive(p)
            if (p.length != HELLO_SIZE) continue
            val b = ByteBuffer.wrap(buf, 0, p.length)
            val m = ByteArray(MAGIC.size); b.get(m); if (!m.contentEquals(MAGIC)) continue
            val idb = ByteArray(8); b.get(idb); val id = Hex.enc(idb)
            val tcp = b.short.toInt() and 0xffff; val udp = b.short.toInt() and 0xffff; val wantReply = b.get().toInt() == 1
            val ip = p.address
            // Seulement le réseau local : une annonce ne peut pas nous envoyer frapper à une adresse d'Internet.
            if (id == myId || tcp == 0 || udp == 0 || !(ip.isSiteLocalAddress || ip.isLinkLocalAddress || (testTargets != null && ip.isLoopbackAddress))) continue
            if (links.containsKey(id)) continue
            if (wantReply) {
                val now = System.currentTimeMillis()
                if (repliedAt.size > 500) repliedAt.clear()
                if (now - (repliedAt[id] ?: 0L) > 2000) { repliedAt[id] = now; val d = hello(r, false); val to = InetSocketAddress(ip, udp); if (testTargets != null) r.udp.send(DatagramPacket(d, d.size, to)) else sendVia(netFor(ip), d, to) }
            }
            if (myId < id) dial(r, id, ip, tcp)
        } catch (e: Exception) { if (r.alive) { Log.i(tag, "écoute : ${e.message}"); try { Thread.sleep(500) } catch (_: InterruptedException) { return } } }
    }

    // ---------------- prise TCP ----------------
    private fun dial(r: Run, id: String, ip: InetAddress, tcp: Int) {
        if (links.size >= MAX_LINKS || System.currentTimeMillis() < (failures[id]?.second ?: 0L) || !handshakes.tryAcquire()) return
        if (!dialing.add(id)) { handshakes.release(); return }
        r.exec.execute {
            var ok = false
            try {
                val net = netFor(ip)
                val s = net?.socketFactory?.createSocket() ?: Socket()
                try { s.connect(InetSocketAddress(ip, tcp), 6000); ok = serve(r, s, id, net) } finally { if (!ok) try { s.close() } catch (_: Exception) {} }
            } catch (e: Exception) { Log.i(tag, "prise vers $ip : ${e.message}") }
            if (!ok) {
                handshakes.release(); dialing.remove(id)
                if (failures.size > 500) failures.clear()
                val n = (failures[id]?.first ?: 0) + 1
                failures[id] = n to System.currentTimeMillis() + when (n) { 1 -> 3_000L; 2 -> 10_000L; 3 -> 30_000L; else -> 120_000L }
            }
        }
    }
    private fun accept(r: Run) {
        while (r.alive) try {
            val s = r.tcp.accept()
            if (links.size >= MAX_LINKS || !handshakes.tryAcquire()) { s.close(); continue }
            r.exec.execute {
                val ok = try { serve(r, s, null, netFor(s.inetAddress)) } catch (e: Exception) { false }
                if (!ok) { handshakes.release(); try { s.close() } catch (_: Exception) {} }
            }
        } catch (e: Exception) { if (r.alive) try { Thread.sleep(500) } catch (_: InterruptedException) { return } }
    }

    /** Preuves d'identité, puis lecture jusqu'à la coupure. Rend faux si la liaison ne s'est pas ouverte. */
    private fun serve(r: Run, c: Socket, expected: String?, net: Network?): Boolean {
        c.tcpNoDelay = true; c.soTimeout = 8000
        val out = DataOutputStream(c.getOutputStream().buffered(64 * 1024)); val inp = DataInputStream(c.getInputStream().buffered(64 * 1024))
        val nonce = auth.newNonce()
        write(out, auth.challenge(nonce))
        var proven: String? = null; var asked: String? = null; var turns = 0
        while (proven == null || asked == null) {
            if (++turns > 6) return false
            val g = Frame.decode(read(inp, 1000) ?: return false) ?: return false
            if (auth.isChallenge(g) && asked == null) { if (expected != null && g.fromHex != expected) return false; write(out, auth.answer(g) ?: return false); asked = g.fromHex }
            else if (auth.isAnswer(g) && proven == null) { proven = auth.verify(g, nonce) ?: return false }
            else return false
        }
        val id = proven
        if (id != asked || (expected != null && id != expected)) return false
        write(out, Frame(Frame.HELLO, 0, 0, 0, Frame.newId(), Hex.dec(myId), Frame.BROADCAST, myName().toByteArray()).encode())
        c.soTimeout = SILENCE_MS
        val l = Link(id, c, out, net)
        synchronized(this) {
            if (run !== r || !r.alive) return false
            // Le voisin rouvre une prise : l'ancienne était morte de son côté.
            links[id]?.let { drop(it) }
            links[id] = l
        }
        // À partir d'ici la liaison est ouverte : la place d'ouverture est rendue, et le reste est rangé quoi qu'il arrive.
        handshakes.release(); dialing.remove(id); failures.remove(id)
        try {
            Log.i(tag, "relié à $id par la box")
            listener.onPeerSeen(id, null, name, 0)
            onReady(id)
            r.exec.execute { writeLoop(l) }
            while (true) {
                val d = read(inp, Frame.HEADER + Frame.MAX_PAYLOAD) ?: break
                when (if (d.size > 3) d[3].toInt() and 0xff else 0) {
                    Frame.PING, Frame.AUTH -> {}
                    Frame.HELLO -> Frame.decode(d)?.let { listener.onPeerSeen(id, String(it.payload).take(24), name, 0) }
                    else -> listener.onFrame(d, id, name, true)
                }
            }
        } catch (e: Exception) { Log.i(tag, "prise fermée : ${e.message}") }
        finally { drop(l) }
        return true
    }
    private fun writeLoop(l: Link) {
        val ping = Frame(Frame.PING, 0, 0, 0, Frame.newId(), Hex.dec(myId), Frame.BROADCAST, ByteArray(0)).encode()
        var last = System.currentTimeMillis()
        try {
            while (links[l.id] === l) {
                val d = l.take()
                if (d == null && System.currentTimeMillis() - last < PING_MS) continue
                write(l.out, d ?: ping); last = System.currentTimeMillis()
            }
        } catch (_: Exception) {}
        drop(l)
    }
    /** Ferme cette liaison ; ce qui n'était pas parti est redonné au cœur, qui prendra un autre réseau. */
    private fun drop(l: Link) {
        try { l.sock.close() } catch (_: Exception) {}
        if (links.remove(l.id, l)) { onFailed(l.id); listener.onPeerLost(l.id, name) }
    }
    private fun write(out: DataOutputStream, d: ByteArray) { out.writeInt(d.size); out.write(d); out.flush() }
    private fun read(inp: DataInputStream, max: Int): ByteArray? {
        val n = try { inp.readInt() } catch (_: java.io.IOException) { return null }
        if (n <= 0 || n > max) return null
        return try { ByteArray(n).also { inp.readFully(it) } } catch (_: java.io.IOException) { null }
    }

    companion object {
        const val PORT = 47474
        private val MAGIC = "PXL1".toByteArray()
        private const val HELLO_SIZE = 4 + 8 + 2 + 2 + 1
        private const val MAX_LINKS = 24
        private const val PING_MS = 10_000L
        private const val SILENCE_MS = 35_000
        /** Interfaces d'un partage de connexion ou d'un Wi-Fi créé par ce téléphone (jamais le Wi-Fi de secours, « p2p… »). */
        private val HOTSPOT = Regex("^(ap|swlan|softap|wlan)\\d")
    }
}
