package fr.proximo.app.mesh

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import fr.proximo.app.core.*
import fr.proximo.app.library.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** Un téléphone simulé : ses dossiers, ses réglages, ses bases. */
internal open class FakePhone(base: Context, val tag: String) : ContextWrapper(base) {
    private val root = Files.createTempDirectory("tel-$tag").toFile()
    override fun getApplicationContext(): Context = this
    override fun getFilesDir() = File(root, "files").also { it.mkdirs() }
    override fun getCacheDir() = File(root, "cache").also { it.mkdirs() }
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = super.getSharedPreferences("$tag-${root.name}-$name", mode)
    override fun getDatabasePath(name: String) = File(root, "db/$name").also { it.parentFile!!.mkdirs() }
    override fun openOrCreateDatabase(name: String, mode: Int, f: SQLiteDatabase.CursorFactory?) = SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), f)
    override fun openOrCreateDatabase(name: String, mode: Int, f: SQLiteDatabase.CursorFactory?, e: DatabaseErrorHandler?) = SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, f, e)
    fun boot(): FakePhone { for (c in listOf(Identity::class.java, Settings::class.java, Db::class.java, LibraryDb::class.java)) c.getDeclaredField("inst").apply { isAccessible = true }.set(null, null); Identity.get(this); return this }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LanTest {
    private val stops = ArrayList<() -> Unit>()
    @After fun stop() { stops.forEach { it() } }
    private fun waitFor(what: String, ms: Long = 20_000, ok: () -> Boolean): Long { val t = System.currentTimeMillis(); while (!ok()) { if (System.currentTimeMillis() - t > ms) fail("trop long : $what"); Thread.sleep(20) }; return System.currentTimeMillis() - t }

    private inner class Phone(tag: String, extra: ((String) -> Transport)? = null, make: (Context, String, TransportListener, () -> MeshCore) -> Transport) {
        val ctx = FakePhone(ApplicationProvider.getApplicationContext(), tag).boot()
        val me = Identity.get(ctx).also { it.name = tag }
        val got = CopyOnWriteArrayList<Frame>()
        lateinit var core: MeshCore
        val transport = make(ctx, me.id, object : TransportListener {
            override fun onPeerSeen(peerId: String, name: String?, transport: String, rssi: Int) = core.onPeerSeen(peerId, name, transport, rssi)
            override fun onPeerLost(peerId: String, transport: String) = core.onPeerLost(peerId, transport)
            override fun onFrame(data: ByteArray, peerId: String, transport: String, proven: Boolean) = core.onFrame(data, peerId, transport, proven)
            override fun onStatus(transport: String, enabled: Boolean, detail: String) = core.onStatus(transport, enabled, detail)
        }) { core }
        val lib: Library
        init {
            core = MeshCore(ctx, listOfNotNull(transport, extra?.invoke(me.id))); lib = Library(ctx, core)
            core.handler = { f, from -> if (!lib.handle(f, from)) got.add(f); true }
            core.onLinkUp = { lib.onPeerAppeared(it.id) }
            stops.add { lib.stop(); core.stop() }
        }
        /** [n] fichiers partagés avec tout le monde, avec une petite image comme en vrai. */
        fun share(n: Int) { for (i in 0 until n) lib.db.saveRecord(LibRecords.make("item", JSONObject().put("cid", "%032x".format(i + 1)).put("n", "Film $i").put("c", "film").put("s", 1000).put("p", 262144).put("np", 1).put("m", "video/mp4")
            .put("f", "f$i.mp4").put("a", me.id).put("an", me.name).put("t", System.currentTimeMillis() - i).put("sc", "all").put("th", B64.enc(Random(i).nextBytes(6000))), me.sigPriv, me.sigPub)) }
        fun send(type: Int, to: String, size: Int) = core.send(Frame(type, 50, 0, 0, Frame.newId(), core.myIdBytes(), Hex.dec(to), ByteArray(size)))
    }
    private fun lan(tag: String, port: Int, others: List<Int>) = Phone(tag) { c, id, l, core ->
        LanTransport(c, id, { tag }, l, port) { others.map { InetSocketAddress("127.0.0.1", it) } }.also { t -> t.onReady = { core().onLinkReady(it) }; t.onFailed = { core().onDeliveryFailed(it) } }
    }

    /** Aucun Bluetooth : la demande de contact et la Bibliothèque passent par la box. */
    @Test fun toutPasseParLaBox() {
        val a = lan("a", 47501, listOf(47502)); val b = lan("b", 47502, listOf(47501)); a.share(60)
        a.send(Frame.CONTACT_REQ, b.me.id, 420) // demandée avant d'être à portée
        a.core.start(); b.core.start()
        println("box : liaison en ${waitFor("liaison") { b.me.id in a.core.connectedPeerIds() && a.me.id in b.core.connectedPeerIds() }} ms")
        waitFor("demande de contact") { b.got.any { it.type == Frame.CONTACT_REQ } }
        println("box : bibliothèque en ${waitFor("bibliothèque") { b.lib.catalogue().size == 60 }} ms de plus")
        assertTrue(a.core.hasWifiLink(b.me.id)); assertTrue(a.core.peer(b.me.id)!!.lan); assertFalse(a.core.peer(b.me.id)!!.ble); assertEquals("b", a.core.peer(b.me.id)!!.name)
        // Gros message dans l'autre sens, puis coupure et retour : tout repart.
        b.send(Frame.DM, a.me.id, 3_000_000); waitFor("gros message") { a.got.any { it.type == Frame.DM } }
        b.transport.stop(); waitFor("coupure vue") { a.core.connectedPeerIds().isEmpty() && a.core.peer(b.me.id) == null }
        a.send(Frame.DM, b.me.id, 500); b.transport.start()
        waitFor("retour") { b.got.any { it.type == Frame.DM } }
    }
    @Test fun troisTelephones() {
        val p = listOf(47511, 47512, 47513); val l = p.map { x -> lan("t$x", x, p - x) }; l[0].share(5); l.forEach { it.core.start() }
        waitFor("tous reliés") { l.all { it.core.connectedPeerIds().size == 2 } }
        waitFor("bibliothèque partout") { l.all { it.lib.catalogue().size == 5 } }
    }
    /** Quelqu'un qui ment sur son identité, ou qui se tait, n'obtient rien. */
    @Test fun menteurRefuse() {
        val a = lan("a", 47521, emptyList()); a.core.start()
        val r = LanTransport::class.java.getDeclaredField("run").apply { isAccessible = true }.get(a.transport)!!
        val tcp = (r.javaClass.getMethod("getTcp").invoke(r) as java.net.ServerSocket).localPort
        java.net.Socket("127.0.0.1", tcp).use { s ->
            s.soTimeout = 5000; val o = java.io.DataOutputStream(s.getOutputStream()); val i = java.io.DataInputStream(s.getInputStream())
            i.readFully(ByteArray(i.readInt()))
            val f = Frame(Frame.CONTACT_REQ, 5, 0, 0, Frame.newId(), Random.nextBytes(8), Frame.BROADCAST, ByteArray(10)).encode(); o.writeInt(f.size); o.write(f)
            assertEquals(-1, i.read())
        }
        assertTrue(a.core.connectedPeerIds().isEmpty()); assertTrue(a.got.isEmpty())
    }

    /** Bluetooth simulé : lent, une file par liaison. [lose] : nombre de premières listes perdues en route. */
    private class Slow(val lanes: Boolean, @Volatile var lose: Int, val bytesPerSec: Int = 60_000) {
        val cores = ConcurrentHashMap<String, () -> MeshCore>()
        inner class T(val id: String) : Transport {
            override val name = Modes.BLE
            val q = ConcurrentHashMap<String, SendQueue>(); @Volatile var on = true
            override fun start() {}
            override fun stop() { on = false }
            override fun setMode(mode: Int) {}
            override fun connectedPeers() = cores.keys.filter { it != id }.toSet()
            override fun backlog(peerId: String) = q[peerId]?.bytes() ?: 0
            override fun listBacklog(peerId: String) = if (lanes) q[peerId]?.listBytes() ?: 0 else backlog(peerId)
            override fun send(peerId: String, data: ByteArray): Boolean {
                if (data[3].toInt() == Frame.LIB && String(data.copyOfRange(Frame.HEADER, minOf(data.size, Frame.HEADER + 40))).contains("\"sum\"")) synchronized(this@Slow) { if (lose > 0) { lose--; return true } }
                q.getOrPut(peerId) { SendQueue().also { sq -> Thread {
                    val asm = Fragmenter.Assembler()
                    while (on) { val i = sq.poll(); if (i == null) { Thread.sleep(2); continue }; Thread.sleep(i.chunk.size * 1000L / bytesPerSec); asm.feed(i.chunk)?.let { cores[peerId]!!().onFrame(it, id, name, true) } }
                }.apply { isDaemon = true }.start() } }.add(if (lanes) SendQueue.laneOf(data) else 3, Fragmenter.split(data, 500))
                return true
            }
        }
    }
    private fun meet(lanes: Boolean, lose: Int): Pair<Long, Long> {
        val w = Slow(lanes, lose)
        fun p(tag: String) = Phone(tag) { _, id, _, core -> w.T(id).also { w.cores[id] = core } }
        val a = p("a"); val b = p("b"); a.share(40)
        a.core.start(); b.core.start() // le passage régulier redonne les photos qui dépassaient l'avance permise
        repeat(6) { a.send(Frame.PUBLIC, Hex.enc(Frame.BROADCAST), 150_000) } // vieilles photos de « Tout le monde »
        Thread.sleep(300); a.send(Frame.CONTACT_REQ, b.me.id, 420)
        val t = System.currentTimeMillis(); a.core.onLinkReady(b.me.id); b.core.onLinkReady(a.me.id)
        waitFor("demande de contact", 90_000) { b.got.any { it.type == Frame.CONTACT_REQ } }; val c = System.currentTimeMillis() - t
        waitFor("bibliothèque", 90_000) { b.lib.catalogue().size == 40 }; val l = System.currentTimeMillis() - t
        println("Bluetooth lent, par urgence=$lanes, listes perdues=$lose : contact $c ms, bibliothèque $l ms")
        if (lanes && lose == 0) { waitFor("photos quand même", 60_000) { b.got.count { it.type == Frame.PUBLIC } == 6 } }
        return c to l
    }
    @Test fun premiereRencontreEnBluetooth() {
        val old = meet(false, 0); val new = meet(true, 0)
        assertTrue("contact trop lent : ${new.first}", new.first < 4000); assertTrue("bibliothèque trop lente : ${new.second}", new.second < 15_000)
        assertTrue(new.second < old.second)
    }
    @Test fun listePerdueRedemandee() { val (_, l) = meet(true, 2); assertTrue("$l", l < 40_000) }

    /** Petit Wi-Fi entre deux téléphones : s'ouvre [delayMs] après la demande (jamais si négatif), 5 Mo/s. */
    private class Direct(val delayMs: Long) {
        val cores = ConcurrentHashMap<String, () -> MeshCore>(); @Volatile var askedAt = 0L; @Volatile var open = false; @Volatile var bytes = 0L
        fun want(): Boolean {
            if (askedAt == 0L) { askedAt = System.currentTimeMillis(); if (delayMs >= 0) Thread { Thread.sleep(delayMs); open = true; val ids = cores.keys.toList(); cores[ids[0]]!!().onLinkReady(ids[1]); cores[ids[1]]!!().onLinkReady(ids[0]) }.start() }
            return !open && System.currentTimeMillis() - askedAt < 8000
        }
        inner class T(val id: String) : Transport {
            override val name = "p2p"; override val fast = true
            val q = java.util.concurrent.LinkedBlockingQueue<Pair<String, ByteArray>>(); val n = java.util.concurrent.atomic.AtomicInteger()
            init { Thread { while (true) { val (p, d) = q.take(); Thread.sleep(d.size / 5000L); n.addAndGet(-d.size); cores[p]!!().onFrame(d, id, name, true) } }.apply { isDaemon = true }.start() }
            override fun start() {}
            override fun stop() {}
            override fun setMode(mode: Int) {}
            override fun connectedPeers() = if (open) cores.keys.filter { it != id }.toSet() else emptySet()
            override fun hasFastLink(peerId: String) = open && peerId != id
            override fun backlog(peerId: String) = n.get()
            override fun send(peerId: String, data: ByteArray): Boolean { if (!open) return false; bytes += data.size; n.addAndGet(data.size); q.add(peerId to data); return true }
        }
    }
    private fun meetWifi(delayMs: Long, small: Boolean = false): Pair<Long, Direct> {
        val w = Slow(true, 0); val d = Direct(delayMs)
        fun p(tag: String) = Phone(tag, { d.T(it) }) { _, id, _, core -> w.T(id).also { w.cores[id] = core; d.cores[id] = core } }.also { it.core.wantFast = { d.want() } }
        val a = p("a"); val b = p("b"); a.share(if (small) 2 else 150); a.core.start(); b.core.start()
        val photos = if (small) 0 else 20
        repeat(photos) { a.send(Frame.PUBLIC, Hex.enc(Frame.BROADCAST), 150_000) } // 3 Mo de photos
        Thread.sleep(500); val t = System.currentTimeMillis(); a.core.onLinkReady(b.me.id); b.core.onLinkReady(a.me.id)
        waitFor("bibliothèque", 100_000) { b.lib.catalogue().size == (if (small) 2 else 150) }; val l = System.currentTimeMillis() - t
        waitFor("photos", 100_000) { b.got.count { it.type == Frame.PUBLIC } == photos }
        println("Wi-Fi ouvert après $delayMs ms : bibliothèque $l ms, tout en ${System.currentTimeMillis() - t} ms, ${d.bytes / 1000} Ko en Wi-Fi")
        return System.currentTimeMillis() - t to d
    }
    @Test fun wifiDAbord() {
        val (fast, d) = meetWifi(4000); assertTrue("trop lent : $fast", fast < 12_000); assertTrue(d.bytes > 3_000_000)
        val (_, none) = meetWifi(-1); assertEquals("le Bluetooth fait tout si le Wi-Fi ne s'ouvre pas", 0, none.bytes)
    }
    @Test fun petiteListeSansOuvrirLeWifi() { val (_, d) = meetWifi(1000, small = true); assertEquals(0L, d.askedAt) }
}
