package fr.proximo.app.mesh

import android.content.Context
import android.net.wifi.p2p.*
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fr.proximo.app.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemClock
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Le Wi-Fi direct d'Android, imité : les groupes ouverts « dans l'air », qu'on ne rejoint qu'avec le bon nom et le bon mot de passe. */
@Implements(WifiP2pManager::class)
class FakeP2p {
    class Net(val pass: String, val host: String)
    companion object { val air = ConcurrentHashMap<String, Net>(); var broken = false }
    var addr = "127.0.0.1"
    @Volatile var ssid: String? = null; @Volatile var owner = false
    @Implementation fun initialize(c: Context, l: Looper, x: WifiP2pManager.ChannelListener?): WifiP2pManager.Channel = Shadow.newInstanceOf(WifiP2pManager.Channel::class.java)
    @Implementation fun requestGroupInfo(c: WifiP2pManager.Channel, l: WifiP2pManager.GroupInfoListener) { val n = ssid; l.onGroupInfoAvailable(if (n == null) null else WifiP2pGroup().also { g ->
        WifiP2pGroup::class.java.getDeclaredField("mNetworkName").apply { isAccessible = true }.set(g, n); WifiP2pGroup::class.java.getMethod("setIsGroupOwner", Boolean::class.javaPrimitiveType).invoke(g, owner) }) }
    @Implementation fun createGroup(c: WifiP2pManager.Channel, cfg: WifiP2pConfig, l: WifiP2pManager.ActionListener?) { if (broken) { l?.onFailure(0); return }; ssid = cfg.networkName; owner = true; air[cfg.networkName!!] = Net(cfg.passphrase!!, addr); l?.onSuccess() }
    @Implementation fun connect(c: WifiP2pManager.Channel, cfg: WifiP2pConfig, l: WifiP2pManager.ActionListener?) { val n = air[cfg.networkName!!]; if (n != null && n.pass == cfg.passphrase) { ssid = cfg.networkName; owner = false }; l?.onSuccess() }
    @Implementation fun requestConnectionInfo(c: WifiP2pManager.Channel, l: WifiP2pManager.ConnectionInfoListener) { val n = ssid?.let { air[it] }; l.onConnectionInfoAvailable(WifiP2pInfo().also { if (n != null) { it.groupFormed = true; it.isGroupOwner = owner; it.groupOwnerAddress = InetAddress.getByName(n.host) } }) }
    @Implementation fun cancelConnect(c: WifiP2pManager.Channel, l: WifiP2pManager.ActionListener?) {}
    @Implementation fun removeGroup(c: WifiP2pManager.Channel, l: WifiP2pManager.ActionListener?) { if (owner) ssid?.let { air.remove(it) }; ssid = null; owner = false; l?.onSuccess() }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, shadows = [FakeP2p::class])
class RendezvousTest {
    // ---------- noms ----------
    @Test fun nomsEtMotsDePasse() {
        val a = ByteArray(32) { 1 }; val b = ByteArray(32) { 2 }
        val n = Rendezvous.name(a, false)
        assertTrue(n, Regex("DIRECT-[a-zA-Z0-9]{2}-Px[a-zA-Z0-9]{10}").matches(n)); assertEquals(n, Rendezvous.name(a, false))
        assertNotEquals(n, Rendezvous.name(a, true)); assertNotEquals(n, Rendezvous.name(b, false))
        assertEquals(24, Rendezvous.pass(a).length); assertNotEquals(Rendezvous.pass(a), Rendezvous.pass(b))
    }
    // ---------- décisions ----------
    private fun st(me: String = "m", btOff: Boolean = true, offFor: Long = 60_000, scan: Boolean = true, saver: Boolean = false, balise: Long? = null, forced: Boolean = false) = Rendezvous.State(me, btOff, offFor, scan, saver, false, balise, false, forced)
    private fun fr(id: String = "a", wants: Boolean = false, seen: Long = 60_000, spot: Boolean? = null, due: Boolean = true, met: Long = Long.MAX_VALUE, forced: Boolean = false) = Rendezvous.Friend(id, wants, seen, spot, forced, due, met)
    @Test fun quiRejoindre() {
        assertNull(Rendezvous.join(st(), listOf(fr()))); assertNull(Rendezvous.join(st(), listOf(fr(wants = true))))
        assertEquals("b", Rendezvous.join(st(), listOf(fr("a", spot = true), fr("b", wants = true, spot = false)))!!.first.id)
        assertNull("rien de neuf", Rendezvous.join(st(), listOf(fr(spot = false, met = 60_000)))); assertNull("essai trop récent", Rendezvous.join(st(), listOf(fr(wants = true, spot = true, due = false))))
        assertNull("vient de partir", Rendezvous.join(st(), listOf(fr(spot = true, met = 60_000))))
        // Face à face : un seul bouge, l'autre seulement si ça traîne.
        assertNotNull(Rendezvous.join(st("z", balise = 1000), listOf(fr(spot = true)))); assertNull(Rendezvous.join(st("0", balise = 1000), listOf(fr(spot = true)))); assertNotNull(Rendezvous.join(st("0", balise = 50_000), listOf(fr(spot = true))))
        // Sans voir les Wi-Fi autour : à l'aveugle, seulement si quelque chose attend.
        assertTrue(Rendezvous.join(st(scan = false), listOf(fr(wants = true)))!!.second); assertNull(Rendezvous.join(st(scan = false), listOf(fr()))); assertNull(Rendezvous.join(st(scan = false), listOf(fr(wants = true, seen = 9 * 3600_000L))))
    }
    @Test fun quandOuvrir() {
        assertFalse("jamais avec le Bluetooth allumé", Rendezvous.host(st(btOff = false), listOf(fr(wants = true)), 0)); assertFalse(Rendezvous.host(st(), emptyList(), 0))
        assertTrue(Rendezvous.host(st(btOff = false, forced = true), listOf(fr()), 0)); assertTrue(Rendezvous.host(st(), listOf(fr()), 100_000))
        assertFalse("par moments", Rendezvous.host(st(offFor = 3600_000), listOf(fr()), 100_000)); assertTrue(Rendezvous.host(st(offFor = 3600_000), listOf(fr()), 10_000))
        assertNull(Rendezvous.scanEvery(st(btOff = false), listOf(fr(seen = 48 * 3600_000L)))); assertEquals(32_000L, Rendezvous.scanEvery(st(btOff = false), listOf(fr(wants = true))))
    }

    // ---------- deux téléphones, du Bluetooth au Wi-Fi ----------
    private val stops = ArrayList<() -> Unit>()
    @Before fun air() { FakeP2p.air.clear(); FakeP2p.broken = false }
    @After fun stop() { stops.forEach { it() } }
    /** Le temps d'Android avance au rythme du vrai. */
    private fun waitFor(what: String, ms: Long, ok: () -> Boolean): Long {
        val t = System.currentTimeMillis(); var last = t
        while (!ok()) { val n = System.currentTimeMillis(); if (n - t > ms) { println(P2pLog.text()); fail("trop long : $what") }; if (n > last) { ShadowSystemClock.advanceBy(Duration.ofMillis(n - last)); last = n }; Thread.sleep(10) }
        return System.currentTimeMillis() - t
    }
    private class Bt { val cores = ConcurrentHashMap<String, () -> MeshCore>(); @Volatile var on = true; @Volatile var deaf = false
        inner class T(val id: String) : Transport {
            override val name = Modes.BLE
            override fun start() {}
            override fun stop() {}
            override fun setMode(mode: Int) {}
            override fun connectedPeers() = if (on) cores.keys.filter { it != id }.toSet() else emptySet()
            private val ex = java.util.concurrent.Executors.newSingleThreadExecutor()
            override fun send(peerId: String, data: ByteArray): Boolean { if (!on) return false; if (!deaf) ex.execute { cores[peerId]!!().onFrame(data, id, name, true) }; return true }
        }
    }
    private inner class Tel(val tag: String, val bt: Bt, addr: String) {
        private val shadow: FakeP2p
        private val wm: WifiP2pManager = Shadow.newInstanceOf(WifiP2pManager::class.java).also { shadow = Shadow.extract(it); shadow.addr = addr }
        val ctx: Context = object : FakePhone(ApplicationProvider.getApplicationContext(), tag) { override fun getSystemService(name: String): Any? = if (name == Context.WIFI_P2P_SERVICE) wm else super.getSystemService(name) }.boot()
        val me = Identity.get(ctx).also { it.name = tag }
        val db = Db.get(ctx); val key = Settings.get(ctx).rdvKey
        val got = CopyOnWriteArrayList<Frame>()
        lateinit var core: MeshCore
        val l = object : TransportListener {
            override fun onPeerSeen(peerId: String, name: String?, transport: String, rssi: Int) = core.onPeerSeen(peerId, name, transport, rssi)
            override fun onPeerLost(peerId: String, transport: String) = core.onPeerLost(peerId, transport)
            override fun onFrame(data: ByteArray, peerId: String, transport: String, proven: Boolean) = core.onFrame(data, peerId, transport, proven)
            override fun onStatus(transport: String, enabled: Boolean, detail: String) {}
        }
        val p2p = P2pTransport(ctx, me.id, { tag }, l)
        init {
            core = MeshCore(ctx, listOf(bt.T(me.id), p2p)); bt.cores[me.id] = { core }; p2p.core = core
            p2p.rdvAddress = InetSocketAddress(addr, Rendezvous.PORT); p2p.bluetoothOn = { bt.on }
            p2p.around = { FakeP2p.air.keys.map { P2pTransport.Seen(it, 2437) } }
            core.handler = { f, from -> if (!p2p.handle(f, from)) got.add(f); true }
            stops.add { core.stop() }
        }
        fun knows(o: Tel, status: Int = 1) = db.saveContact(Card(o.me.id, o.tag, o.me.dhPub, o.me.sigPub, 0L, ByteArray(64)), status)
        fun send(to: Tel, size: Int = 300) = core.send(Frame(Frame.DM, 5, 0, 0, Frame.newId(), core.myIdBytes(), Hex.dec(to.me.id), ByteArray(size)))
        fun keyOf(o: Tel) = db.kv("rk_" + o.me.id)
    }
    private fun pair(): Triple<Bt, Tel, Tel> {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.NEARBY_WIFI_DEVICES, android.Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_WIFI_DIRECT, true)
        @Suppress("DEPRECATION") (app.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).isWifiEnabled = true
        val bt = Bt(); return Triple(bt, Tel("a", bt, "127.0.0.2"), Tel("b", bt, "127.0.0.3"))
    }
    private fun met(bt: Bt, a: Tel, b: Tel) {
        a.core.start(); b.core.start(); a.core.onLinkReady(b.me.id); b.core.onLinkReady(a.me.id)
        waitFor("clés échangées", 40_000) { a.keyOf(b) == b.key && b.keyOf(a) == a.key }
    }
    @After fun journal() { println(P2pLog.text()) }
    private fun cut(bt: Bt, a: Tel, b: Tel) { bt.on = false; a.core.onPeerLost(b.me.id, Modes.BLE); b.core.onPeerLost(a.me.id, Modes.BLE) }

    @Test fun retrouvaillesSansBluetooth() {
        val (bt, a, b) = pair(); a.knows(b); b.knows(a); met(bt, a, b); cut(bt, a, b)
        a.send(b, 200_000)
        println("sans Bluetooth, les deux éteints : message en ${waitFor("message", 90_000) { b.got.any { it.type == Frame.DM } }} ms")
        b.send(a); waitFor("réponse", 10_000) { a.got.any { it.type == Frame.DM } }
        assertTrue(a.p2p.hasFastLink(b.me.id))
    }
    @Test fun unSeulBluetoothEteint() {
        val (bt, a, b) = pair(); a.knows(b); b.knows(a); met(bt, a, b); cut(bt, a, b); a.p2p.bluetoothOn = { true }
        a.send(b); println("un seul éteint : message en ${waitFor("message", 90_000) { b.got.any { it.type == Frame.DM } }} ms")
    }
    @Test fun sansVoirLesWifiAutour() {
        val (bt, a, b) = pair(); a.knows(b); b.knows(a); met(bt, a, b); a.p2p.around = { null }; b.p2p.around = { null }; a.p2p.bluetoothOn = { true }; cut(bt, a, b)
        a.send(b); println("à l'aveugle : message en ${waitFor("message", 150_000) { b.got.any { it.type == Frame.DM } }} ms")
    }
    /** Le contact m'a accepté après moi : la clé finit quand même par passer dans les deux sens. */
    @Test fun acceptePlusTard() {
        val (bt, a, b) = pair(); a.knows(b); a.core.start(); b.core.start(); a.core.onLinkReady(b.me.id); b.core.onLinkReady(a.me.id)
        val t = System.currentTimeMillis(); waitFor("premier envoi", 30_000) { System.currentTimeMillis() - t > 12_000 }; assertNull(b.keyOf(a))
        b.knows(a); waitFor("clés échangées", 30_000) { a.keyOf(b) == b.key && b.keyOf(a) == a.key }
    }
    /** Un contact bloqué connaît encore mon petit Wi-Fi, mais n'obtient rien. */
    @Test fun contactBloqueRefuse() {
        val (bt, a, b) = pair(); a.knows(b); b.knows(a); met(bt, a, b); a.db.setBlocked(b.me.id, true); a.db.kv("rk_x", "x"); cut(bt, a, b); b.p2p.bluetoothOn = { true }
        // (Un autre contact, absent, fait ouvrir le petit Wi-Fi de « a ».)
        val c = Tel("c", Bt(), "127.0.0.4"); a.knows(c); a.db.kv("rk_" + c.me.id, c.key)
        b.send(a); waitFor("balise ouverte", 60_000) { FakeP2p.air.isNotEmpty() }
        val t = System.currentTimeMillis(); waitFor("rien", 60_000) { System.currentTimeMillis() - t > 25_000 }
        assertFalse(a.got.any { it.type == Frame.DM }); assertFalse(b.p2p.hasFastLink(a.me.id))
    }
}
