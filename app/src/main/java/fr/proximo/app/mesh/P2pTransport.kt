package fr.proximo.app.mesh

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
import androidx.core.content.ContextCompat
import fr.proximo.app.core.B64
import fr.proximo.app.core.Crypto
import fr.proximo.app.core.Db
import fr.proximo.app.core.Hex
import fr.proximo.app.core.Identity
import fr.proximo.app.core.Settings
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/**
 * Wi-Fi de secours : un petit Wi-Fi ouvert à la demande entre deux téléphones quand le Wi-Fi Aware manque à l'un des deux.
 *  - Android 10 et plus : un téléphone crée un groupe Wi-Fi P2P avec un nom et un mot de passe tirés au hasard, l'autre
 *    les reçoit chiffrés par la liaison déjà prouvée (Bluetooth) et s'y connecte. Personne n'a rien à accepter.
 *  - Ces codes partent AVANT l'ouverture du Wi-Fi, et on attend le « bien reçu » : ouvrir le Wi-Fi peut faire tomber le Bluetooth
 *    quelques secondes (une seule antenne pour les deux). Ensuite, plus rien d'indispensable ne passe par le Bluetooth.
 *  - Celui qui demande crée le Wi-Fi ; si ça échoue, on essaie une fois dans l'autre sens.
 *  - Fermé tout seul quand il ne sert plus.
 *  - À plusieurs (1.22.0) : le créateur est le « centre » ; jusqu'à 8 téléphones, lui compris. Il invite les suivants avec les
 *    mêmes codes, ou ils le trouvent seuls (voir Rendezvous). Il donne à chacun la liste des autres, qui se relient aussi
 *    directement entre eux ; sinon les messages passent par lui, comme par n'importe quel voisin. Chaque liaison est prouvée.
 *
 * Trames WLINK (directes) :
 *   {"c":"cap","ok":1,"aw":0,"v":2,"g":1,"b":80,"in":0}                        capacités, à l'ouverture d'une liaison et quand elles changent
 *   {"d":<scellé pour le destinataire>,"s":<signature>}  tout le reste ; dedans : join, go, fq, make, no, rk, lp, ros, on, ctr, mv
 *
 * Sans Bluetooth (1.21.0) ou trop loin pour lui (1.22.1), deux contacts qui se sont déjà reliés se retrouvent directement par le Wi-Fi : voir Rendezvous.
 */
@SuppressLint("MissingPermission", "NewApi")
class P2pTransport(private val ctx: Context, private val myId: String, private val myName: () -> String, private val listener: TransportListener) : Transport {
    override val name = NAME
    override val fast = true
    private val db = Db.get(ctx)
    init { P2pLog.init(ctx) }
    private val me = Identity.get(ctx)
    private val settings = Settings.get(ctx)
    private val auth = LinkAuth(ctx)
    private val exec = Executors.newCachedThreadPool()
    /** Tout l'état des liaisons vit sur ce fil (sauf la prise, protégée par le verrou de l'objet). */
    private val thread = HandlerThread("proximo-p2p").also { it.start() }
    private val h = Handler(thread.looper)
    private val mgr: WifiP2pManager? =
        if (Build.VERSION.SDK_INT >= 29 && ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) ctx.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager else null
    private val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    // ---- branchements posés par le service ----
    lateinit var core: MeshCore
    /** Raison pour laquelle le Wi-Fi de ce téléphone est réservé à autre chose (Wi-Fi du quartier allumé), sinon null. */
    var reserved: () -> String? = { null }
    /** Un appel est en cours ou sonne : la liaison ne doit pas se fermer, et un autre voisin ne peut pas la prendre. */
    var callBusy: () -> Boolean = { false }
    /** Ce téléphone a le Wi-Fi Aware. */
    var hasAware = false
    /** Met le Wi-Fi Aware en pause s'il ne sert à personne (la puce Wi-Fi ne sait souvent pas faire les deux). Rend vrai s'il a été arrêté. */
    var pauseAware: (Boolean) -> Boolean = { false }
    /** Une discussion avec ce contact est affichée en ce moment : la liaison reste ouverte. */
    var watching: (String) -> Boolean = { false }
    var resumeAware: () -> Unit = {}

    /** [group] : sait être à plusieurs. [score] : batterie (100 de plus sur secteur). [inside] : déjà dans un petit Wi-Fi. */
    private class Cap(val ok: Boolean, val aware: Boolean, val version: Int, val group: Boolean = false, val score: Int = 0, val inside: Boolean = false)
    private val caps = ConcurrentHashMap<String, Cap>()
    private val capSentAt = ConcurrentHashMap<String, Long>()
    private var lastReady: Boolean? = null

    /** [balise] : mon petit Wi-Fi ouvert sans savoir qui viendra (« peer » est vide jusque-là). [rdv] : liaison faite sans Bluetooth. */
    private inner class Session(val sid: String, @Volatile var peer: String, val why: String, val iAsked: Boolean, val balise: Boolean = false, val rdv: Boolean = balise, val gives: Boolean = false) {
        val started = System.currentTimeMillis()
        val waiters = ArrayList<(Boolean, String?) -> Unit>()
        var ssid = ""; var pass = ""
        /** À l'aveugle : son autre nom possible, pour l'essai suivant. */
        var other = ""
        /** Mon petit Wi-Fi (je suis le centre), et s'il est vraiment ouvert. */
        @Volatile var owner = false; @Volatile var up = false
        /** Ouvert en 2,4 GHz : moins rapide que le 5 GHz, mais porte plus loin et passe mieux les murs. */
        var low = false
        /** Codes tirés de ma clé de rendez-vous : mes autres contacts peuvent le trouver et le rejoindre. */
        @Volatile var open = balise
        /** Invitations en cours vers d'autres voisins. */
        val invites = ConcurrentHashMap<String, Invite>()
        /** Centre : prise d'écoute de chaque membre. Membre : les autres, donnés par le centre. */
        val ports = ConcurrentHashMap<String, Int>()
        @Volatile var roster: Set<String> = emptySet()
        val dialing: MutableSet<String> = ConcurrentHashMap.newKeySet()
        var portTold = false
        /** J'ai demandé d'entrée à l'autre de créer le Wi-Fi (sa batterie est meilleure). */
        var gaveUp = false
        /** Le sens a déjà été inversé une fois. */
        var swapped = false
        /** Numéro d'essai : un rappel d'Android en retard, venu d'un essai précédent, est ignoré. */
        var step = 0
        var connecting = false
        /** À quoi je réponds (join ou make), et si mon « non » est déjà parti. */
        var kind = "join"; var saidNo = false
        /** L'autre téléphone a bien reçu les codes. */
        var going = false
        /** Côté invité : à lancer dès que l'autre annonce que son Wi-Fi est ouvert. */
        var onOpen: (() -> Unit)? = null
        @Volatile var freq = 0
        var server: ServerSocket? = null
        val links = ConcurrentHashMap<String, Link>()
        val linked: Boolean get() = links.isNotEmpty()
        val lastUse: Long get() = links.values.maxOfOrNull { it.lastUse } ?: started
    }
    /** Une prise ouverte et prouvée avec un membre du petit Wi-Fi. */
    private class Link(val peer: String, val sock: Socket) {
        /** Deux files : les appels, messages et demandes passent toujours devant les morceaux de fichiers. */
        private val quick = LinkedBlockingDeque<ByteArray>()
        private val bulk = LinkedBlockingDeque<ByteArray>()
        private val ready = java.util.concurrent.Semaphore(0)
        fun put(d: ByteArray) {
            val type = if (d.size > 3) d[3].toInt() and 0xff else 0
            when { type == Frame.SOS -> quick.offerFirst(d); type == Frame.LIB && d.size > 20_000 && !SendQueue.isList(d) -> bulk.offer(d); else -> quick.offer(d) }
            ready.release()
        }
        /** Prochaine trame à écrire, ou null si rien n'arrive dans la seconde. */
        fun take(): ByteArray? = if (ready.tryAcquire(1, TimeUnit.SECONDS)) quick.poll() ?: bulk.poll() else null
        fun waiting(all: Boolean): Int = quick.sumOf { it.size } + if (all) bulk.sumOf { it.size } else 0
        @Volatile var lastUse = System.currentTimeMillis()
        val since = lastUse
        fun touch(data: ByteArray) { if (data.size > 600 || (data.size > 3 && (data[3].toInt() and 0xff) == Frame.CALL)) lastUse = System.currentTimeMillis() }
    }
    /** Un voisin de plus invité dans mon petit Wi-Fi. */
    private class Invite(val peer: String) { val waiters = ArrayList<(Boolean, String?) -> Unit>(); var going = false; val at = System.currentTimeMillis() }
    @Volatile private var session: Session? = null
    private var channel: WifiP2pManager.Channel? = null
    /** Fermeture d'un groupe en cours : la liaison suivante attend qu'elle soit finie. */
    @Volatile private var closing = false
    private var awarePaused = false
    private val seenMsgs = LinkedHashSet<String>()
    /** Raison du dernier échec avec chaque voisin, pour l'écran. */
    private val lastWhy = ConcurrentHashMap<String, String>()
    /** « Le Wi-Fi ne s'est pas ouvert (…) · nouvel essai dans 40 s », ou null si aucun échec récent avec ce voisin. */
    fun retryNote(peerId: String): String? {
        val left = ((nextAuto[peerId] ?: return null) - System.currentTimeMillis()) / 1000
        return if (left <= 0) null else "Le Wi-Fi ne s'est pas ouvert (${lastWhy[peerId] ?: "sans détail"}) · nouvel essai dans $left s"
    }
    /** L'utilisateur relance lui-même : on réessaie tout de suite. */
    fun retryNow() { nextAuto.clear(); failures.clear() }
    /** Demandes automatiques : après un échec, on attend 30 s, 1 puis 3 minutes avant de réessayer avec ce voisin. */
    private val failures = ConcurrentHashMap<String, Int>()
    private val nextAuto = ConcurrentHashMap<String, Long>()
    @Volatile private var running = false

    /** Une liaison de secours est ouverte ou en train de s'ouvrir ou de se fermer. */
    val active: Boolean get() = session != null || closing || awarePaused
    val linkedOrOpening: Boolean get() = session != null
    /** Android a signalé un changement du Wi-Fi Aware pendant la liaison : on le relancera à la fin. */
    fun awareChanged() { h.post { if (session != null || closing) awarePaused = true else scheduleAware() } }
    /** Voisin avec qui une liaison est en train de s'ouvrir (null sinon). */
    val openingWith: String? get() = session?.let { if (it.linked || it.balise) it.invites.values.firstOrNull()?.peer else it.peer }

    // ---------------- ce que ce téléphone sait faire ----------------
    private fun permitted(): Boolean = ContextCompat.checkSelfPermission(ctx, if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private fun wifiOn(): Boolean = try { wifi?.isWifiEnabled == true } catch (_: Exception) { false }
    /** Ce qui empêche CE téléphone d'ouvrir un Wi-Fi de secours, dit simplement (null = tout va bien). */
    fun localProblem(): String? = when {
        mgr == null -> if (Build.VERSION.SDK_INT < 29) "ton téléphone a un Android trop ancien (il faut Android 10)" else "ton téléphone ne sait pas créer de Wi-Fi direct"
        !settings.fallbackWifi -> "le Wi-Fi de secours est désactivé dans tes réglages Proximo"
        !permitted() -> if (Build.VERSION.SDK_INT >= 33) "autorise les « appareils à proximité » pour Proximo dans les réglages Android" else "autorise la position pour Proximo dans les réglages Android"
        !wifiOn() -> "allume le Wi-Fi de ton téléphone (pas besoin d'être connecté à une box)"
        else -> null
    }
    val ready: Boolean get() = running && localProblem() == null

    /** Pourquoi le Wi-Fi de secours est impossible avec ce voisin (null = possible). */
    fun whyNot(peerId: String): String? {
        localProblem()?.let { return it }
        val c = caps[peerId]
        return when {
            peerId !in core.connectedPeerIds() -> "il n'est pas relié pour l'instant"
            c == null || c.version < VERSION -> "l'autre téléphone doit avoir Proximo 1.17.1 ou plus récent"
            // (Le Wi-Fi Aware est en pause chez celui qui est déjà dans un petit Wi-Fi.)
            hasAware && c.aware && !c.inside && !(session?.linked == true) -> "la liaison Wi-Fi direct entre vous n'est pas encore ouverte"
            !c.ok -> "l'autre téléphone ne le permet pas (Wi-Fi éteint, réglage désactivé ou Android trop ancien)"
            db.contact(peerId)?.blocked == true -> "ce contact est bloqué"
            else -> null
        }
    }
    fun canOpen(peerId: String): Boolean = running && whyNot(peerId) == null

    /** Dit à ce voisin ce que ce téléphone sait faire (à l'ouverture d'une liaison). */
    fun sayCaps(peerId: String) {
        capSentAt[peerId] = System.currentTimeMillis()
        val j = JSONObject().put("c", "cap").put("ok", if (ready) 1 else 0).put("aw", if (hasAware) 1 else 0).put("v", VERSION)
            .put("g", 1).put("b", score()).put("in", if (session?.linked == true) 1 else 0)
        scoreTold[peerId] = j.getInt("b")
        core.sendTo(peerId, frame(peerId, j.toString().toByteArray()))
    }
    /** Wi-Fi allumé ou éteint, réglage changé : les voisins sont prévenus si ça change quelque chose. */
    fun refresh() { h.post {
        val r = ready
        val now = score() / 25 to (session?.linked == true)
        if (r == lastReady && now == lastSaid) return@post
        lastSaid = now
        if (r == lastReady) { for (p in core.connectedPeerIds()) if (caps[p]?.group == true) sayCaps(p); return@post }
        lastReady = r
        if (!r) session?.let { if (localProblem() != null) fail(it, localProblem()) }
        for (p in core.connectedPeerIds()) sayCaps(p)
    } }

    private var lastSaid: Pair<Int, Boolean>? = null
    /** Batterie de ce téléphone, 100 de plus sur secteur ; relue chaque minute. Sert à choisir le centre. */
    internal var score: () -> Int = {
        if (System.currentTimeMillis() - scoreAt > 60_000) { scoreAt = System.currentTimeMillis(); scoreNow = try {
            val i = ctx.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val pct = (i?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 50) ?: 50) * 100 / maxOf(1, i?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100) ?: 100)
            pct + if ((i?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0) 100 else 0
        } catch (_: Exception) { 50 } }
        scoreNow
    }
    @Volatile private var scoreAt = 0L; @Volatile private var scoreNow = 50
    private val scoreTold = ConcurrentHashMap<String, Int>()
    /** 1 : ce voisin ferait un bien meilleur centre que moi ; -1 : l'inverse ; 0 : pareil ou inconnu. (Même calcul des deux côtés.) */
    private fun better(peer: String): Int { val his = caps[peer]?.takeIf { it.group }?.score ?: return 0; val mine = scoreTold[peer] ?: return 0; return if (his >= mine + 30) 1 else if (mine >= his + 30) -1 else 0 }

    // ---------------- Transport ----------------
    override fun start() { running = true; h.postDelayed(tick, 10_000); h.postDelayed(rdvTick, 6_000) }
    override fun stop() {
        running = false
        h.removeCallbacks(tick); h.removeCallbacks(rdvTick)
        h.post { session?.let { end(it, null) } }
        h.postDelayed({ thread.quitSafely(); exec.shutdown() }, 4000)
    }
    override fun setMode(mode: Int) { saver = mode == Modes.BATTERIE }
    @Volatile private var saver = false
    override fun hasFastLink(peerId: String): Boolean = session?.links?.containsKey(peerId) == true
    override fun connectedPeers(): Set<String> = session?.links?.keys?.toSet() ?: emptySet()
    override fun backlog(peerId: String): Int = session?.links?.get(peerId)?.waiting(false) ?: 0
    override fun bulkBacklog(peerId: String): Int = session?.links?.get(peerId)?.waiting(true) ?: 0
    /** Partagé entre les membres : la mémoire du téléphone n'est pas plus grande à plusieurs. */
    override val bulkBudget: Int get() = 14_000_000 / maxOf(1, session?.links?.size ?: 1)
    override fun send(peerId: String, data: ByteArray): Boolean {
        val l = session?.links?.get(peerId) ?: return false
        l.touch(data)
        l.put(data)
        return true
    }

    /** Pendant l'ouverture, note dans le journal si le Bluetooth avec lui tombe ou revient. */
    private fun watchBle(s: Session, last: Boolean?) {
        if (session !== s || s.linked) return
        val on = core.hasBleLink(s.peer)
        if (on != last) P2pLog.add(if (on) "Bluetooth relié" else "Bluetooth coupé")
        h.postDelayed({ watchBle(s, on) }, 500)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            session?.let { s ->
                if (s.linked) {
                    for (p in s.links.keys) listener.onPeerSeen(p, null, Modes.WIFI, 0)
                    keepOpen(s, now)
                    tellPort(s)
                    // Sans Bluetooth, le rouvrir serait long : il reste ouvert plus longtemps. Un membre suit le centre : il ne part pas avant lui.
                    val ble = if (s.owner) s.links.keys.all { core.hasBleLink(it) } else core.hasBleLink(s.peer)
                    val idle = if (ble) IDLE_MS else if (saver) 90_000L else if (s.owner) 240_000L else 300_000L
                    if (now - s.lastUse > idle && !callBusy()) { P2pLog.add("plus utilisé : fermeture"); nearTried = false; end(s, null) }
                    else if (s.owner) handOver(s, now)
                } else if (!s.balise && now - s.started > TOTAL_MS) fail(s, "ça a pris trop de temps")
            }
            refresh()
            h.postDelayed(this, 10_000)
        }
    }

    private var keptAt = 0L
    /** Une discussion est à l'écran avec un membre, ou deux membres s'échangent quelque chose sans passer par le centre : il reste ouvert. */
    private fun keepOpen(s: Session, now: Long) {
        if (now - keptAt < 18_000) return
        val on = s.links.keys.filterTo(HashSet()) { watching(it) }
        if (!s.owner && s.peer !in on && (on.isNotEmpty() || s.links.values.any { it.peer != s.peer && now - it.lastUse < 20_000 })) on.add(s.peer)
        if (on.isEmpty()) return
        keptAt = now
        // (Assez long pour compter comme une vraie utilisation chez l'autre, ancienne version comprise.)
        for (p in on) tell(p, JSONObject().put("c", "on").put("x", "0".repeat(600)))
    }
    /** Membre : dit au centre où les autres peuvent me joindre. */
    private fun tellPort(s: Session) {
        if (s.owner || s.portTold || s.links[s.peer] == null) return
        if (s.server == null && !listen(s)) return
        s.portTold = tell(s.peer, JSONObject().put("c", "lp").put("p", s.server?.localPort ?: 0))
    }
    /** Centre : donne à chacun la liste des membres. */
    private fun sendRoster(s: Session) {
        if (session !== s || !s.owner || s.ports.size < 2) return
        val a = org.json.JSONArray()
        for ((p, port) in s.ports) s.links[p]?.let { a.put(JSONObject().put("i", p).put("a", it.sock.inetAddress.hostAddress).put("p", port)) }
        for (p in s.ports.keys) if (s.links.containsKey(p)) tell(p, JSONObject().put("c", "ros").put("l", a))
    }
    /** Membre : se relie aux autres (le plus petit identifiant appelle). */
    private fun onRoster(s: Session, l: org.json.JSONArray) {
        val all = (0 until minOf(l.length(), MAX_PHONES)).map { l.getJSONObject(it) }
        s.roster = all.map { it.getString("i") }.toSet()
        for (o in all) {
            val id = o.getString("i"); val port = o.optInt("p"); val a = o.optString("a")
            if (id == myId || myId > id || s.links.containsKey(id) || port !in 1..65535 || !IP_OK.matches(a) || db.contact(id)?.blocked == true || !s.dialing.add(id)) continue
            exec.execute {
                try {
                    for (n in 1..2) {
                        if (session !== s || s.links.containsKey(id)) break
                        val c = Socket()
                        try { c.connect(InetSocketAddress(InetAddress.getByName(a), port), 4000) } catch (_: Exception) { try { c.close() } catch (_: Exception) {}; Thread.sleep(1500); continue }
                        serve(c, s, id); break
                    }
                } finally { s.dialing.remove(id) }
            }
        }
    }
    private var handedAt = 0L
    /** Centre presque à plat : un membre bien mieux chargé prend la place, les autres le retrouvent. */
    private fun handOver(s: Session, now: Long) {
        if (score() > 20 || now - handedAt < 600_000 || now - s.lastUse < 15_000 || callBusy()) return
        val keys = rkeys()
        val m = s.links.keys.filter { keys.containsKey(it) && better(it) == 1 }.maxByOrNull { caps[it]?.score ?: 0 } ?: return
        handedAt = now
        P2pLog.add("batterie faible : un autre téléphone devient le centre")
        for (p in s.links.keys) if (p != m) tell(p, JSONObject().put("c", "mv").put("o", m))
        tell(m, JSONObject().put("c", "ctr"))
        forced[m] = now + 75_000
        h.postDelayed({ end(s, null) }, 1500)
    }

    // ---------------- plusieurs téléphones dans mon petit Wi-Fi ----------------
    /** Ce voisin peut-il venir dans le petit Wi-Fi que je tiens déjà ? */
    private fun canInvite(s: Session?, peer: String): Boolean = s != null && s.owner && s.up && s.open && s.links.size + s.invites.size < MAX_PHONES - 1 && caps[peer]?.group == true && db.contact(peer)?.accepted == true
    private fun invite(s: Session, peer: String, sid: String, why: String, done: ((Boolean, String?) -> Unit)?) {
        s.invites.values.firstOrNull { it.peer == peer }?.let { i -> done?.let { i.waiters.add(it) }; return }
        val i = Invite(peer); done?.let { i.waiters.add(it) }; s.invites[sid] = i
        P2pLog.add("j'invite un téléphone de plus (${s.links.size + 1} déjà)")
        val j = JSONObject().put("c", "join").put("sid", sid).put("why", why).put("n", s.ssid).put("p", s.pass).put("port", s.server?.localPort ?: 0)
        fun again(n: Int) {
            if (session !== s || s.invites[sid] !== i || i.going) return
            if (n > 8) { inviteFailed(s, sid, "l'autre téléphone ne répond pas en Bluetooth"); return }
            tell(peer, j); h.postDelayed({ again(n + 1) }, 2500)
        }
        again(1)
        h.postDelayed({ if (session === s && s.invites[sid] === i) inviteFailed(s, sid, reason("fail")) }, 60_000)
    }
    private fun inviteFailed(s: Session, sid: String, why: String) {
        val i = s.invites.remove(sid) ?: return
        P2pLog.add("invitation sans suite : $why")
        val n = (failures[i.peer] ?: 0) + 1; failures[i.peer] = n
        nextAuto[i.peer] = System.currentTimeMillis() + when (n) { 1 -> 30_000L; 2 -> 60_000L; else -> 180_000L }
        lastWhy[i.peer] = why
        i.waiters.forEach { it(false, why) }
    }

    // ---------------- demande d'ouverture ----------------
    /**
     * Ouvre un Wi-Fi de secours avec ce voisin. [auto] : demande faite par l'appli elle-même (téléchargement, vidéo en attente),
     * espacée après un échec. [done] est appelé une fois : (ouvert, raison de l'échec à afficher ou null).
     */
    fun open(peerId: String, why: String, auto: Boolean, done: (Boolean, String?) -> Unit = { _, _ -> }) { h.post { openNow(peerId, why, auto, 0, done) } }

    private fun openNow(peerId: String, why: String, auto: Boolean, tries: Int, done: (Boolean, String?) -> Unit) {
        if (core.hasWifiLink(peerId)) { done(true, null); return }
        if (!running) { done(false, null); return }
        whyNot(peerId)?.let { done(false, it); return }
        reserved()?.let { done(false, it); return }
        if (auto && System.currentTimeMillis() < (nextAuto[peerId] ?: 0L)) { done(false, null); return }
        val cur = session
        if (cur != null && cur.peer == peerId) { cur.waiters.add(done); return }
        // Je tiens déjà un petit Wi-Fi : il vient dedans, personne n'est mis dehors.
        if (cur != null && canInvite(cur, peerId) && !(caps[peerId]?.inside == true && auto)) { invite(cur, peerId, Hex.enc(Crypto.random(8)), why, done); return }
        if (cur != null && cur.links.size > 1 && auto) { done(false, null); return }
        if (auto && callBusy()) { done(false, null); return } // un téléchargement ne dérange pas un appel en cours
        if (cur != null && inUse(cur)) { done(false, "ton téléphone est déjà en Wi-Fi de secours avec quelqu'un d'autre, ou le petit Wi-Fi est plein"); return }
        if (cur != null || closing) {
            if (tries > 12) { done(false, "le Wi-Fi est encore occupé, réessaie dans un instant"); return }
            if (cur != null) end(cur, null)
            h.postDelayed({ openNow(peerId, why, auto, tries + 1, done) }, 500); return
        }
        if (keys(peerId) == null) { done(false, "la clé de ce téléphone n'est pas encore arrivée, réessaie dans un instant"); return }
        val s = Session(Hex.enc(Crypto.random(8)), peerId, why, true)
        s.waiters.add(done)
        session = s
        P2pLog.add("— ouverture demandée ($why)")
        watchBle(s, null)
        // Sa batterie est bien meilleure que la mienne : c'est lui qui crée le Wi-Fi.
        if (better(peerId) == 1 && failures[peerId] == null) { s.gaveUp = true; swap(s) } else prepare(s) { offer(s) }
    }

    private val preferAskedAt = ConcurrentHashMap<String, Long>()
    /**
     * Wi-Fi d'abord : il y a du lourd (photos, liste de la Bibliothèque) pour ce voisin relié seulement en Bluetooth.
     * Demande l'ouverture si elle est possible, et rend vrai tant qu'elle est en bonne voie (40 s au plus). Faux : le Bluetooth fait tout.
     */
    fun prefer(peerId: String): Boolean {
        if (!running || core.hasWifiLink(peerId)) return false
        val now = System.currentTimeMillis()
        val s = session
        if (s != null && s.peer == peerId) return !s.linked && now - s.started < 40_000
        if (now < (nextAuto[peerId] ?: 0L) || whyNot(peerId) != null || reserved() != null || callBusy() || closing) return false
        if (keys(peerId) == null) return false
        if (s != null) {
            s.invites.values.firstOrNull { it.peer == peerId }?.let { return now - it.at < 40_000 }
            if (caps[peerId]?.inside == true && s.linked) return false // chacun dans le sien : le Bluetooth fait le lien
            if (!canInvite(s, peerId) && (inUse(s) || s.links.size > 1)) return false
        }
        val ago = now - (preferAskedAt[peerId] ?: 0L)
        if (ago < 10_000) return ago < 2000 // demandé à l'instant : la liaison est en train de se préparer
        preferAskedAt[peerId] = now
        open(peerId, LIB, auto = true)
        return true
    }

    /** Une liaison encore utile (en ouverture, appel en cours, ou transfert dans les 15 dernières secondes) n'est pas prise par un autre. */
    private fun inUse(s: Session) = if (!s.linked) !s.balise else s.invites.isNotEmpty() || s.links.keys.any { watching(it) } || callBusy() || System.currentTimeMillis() - s.lastUse < 15_000

    /** Ferme tout de suite la liaison de secours (le téléphone a besoin de son Wi-Fi pour autre chose). */
    fun closeNow() { rdvPause = System.currentTimeMillis() + 20_000; h.post { session?.let { end(it, "le Wi-Fi sert à autre chose") } } }

    // ---------------- messages entre les deux téléphones ----------------
    private fun frame(to: String, payload: ByteArray) = Frame(Frame.WLINK, 0, 0, 0, Frame.newId(), core.myIdBytes(), Hex.dec(to), payload).encode()

    /** (clé de chiffrement, clé de signature) de ce voisin : contact, sinon carte signée reçue à l'ouverture de la liaison. */
    private fun keys(peerId: String): Pair<ByteArray, ByteArray>? {
        db.contact(peerId)?.let { if (it.dhPub.size == 32 && it.sigPub.size == 32) return it.dhPub to it.sigPub }
        return MeshService.instance?.messenger?.cards?.get(peerId)?.let { it.dhPub to it.sigPub }
    }
    private fun tell(peerId: String, j: JSONObject): Boolean {
        val k = keys(peerId) ?: return false
        val head = AAD + Hex.dec(myId) + Hex.dec(peerId)
        val d = Crypto.sealFor(k.first, j.toString().toByteArray(), head)
        val out = JSONObject().put("d", B64.enc(d)).put("s", B64.enc(Crypto.sign(me.sigPriv, head + d)))
        return core.sendTo(peerId, frame(peerId, out.toString().toByteArray()))
    }
    private fun open(f: Frame, j: JSONObject): JSONObject? {
        val k = keys(f.fromHex) ?: return null
        val head = AAD + f.from + Hex.dec(myId)
        val d = B64.dec(j.getString("d"))
        if (!Crypto.verify(k.second, head + d, B64.dec(j.getString("s")))) { P2pLog.add("message mal signé"); return null }
        return Crypto.openWith(me.dhPriv, me.dhPub, d, head)?.let { JSONObject(String(it)) }
    }

    /** Rend true si la trame était pour le Wi-Fi de secours. */
    fun handle(f: Frame, fromPeer: String): Boolean {
        if (f.type != Frame.WLINK) return false
        val from = f.fromHex
        if (from != fromPeer) return true
        try {
            val j = JSONObject(String(f.payload))
            if (j.optString("c") == "cap") {
                caps[from] = Cap(j.optInt("ok") == 1, j.optInt("aw") == 1, j.optInt("v", 1), j.optInt("g") == 1, j.optInt("b"), j.optInt("in") == 1)
                if (awareKnown(from) != (j.optInt("aw") == 1)) { awareOf[from] = j.optInt("aw") == 1; db.kv(AW + from, j.optInt("aw").toString()) }
                if (System.currentTimeMillis() - (capSentAt[from] ?: 0L) > 60_000) sayCaps(from)
                return true
            }
            val m = open(f, j) ?: return true
            h.post { try { onMessage(from, m) } catch (e: Exception) { P2pLog.add("message" + " : $e") } }
        } catch (e: Exception) { P2pLog.add("trame" + " : $e") }
        return true
    }

    private fun onMessage(from: String, m: JSONObject) {
        val c = m.optString("c"); val sid = m.optString("sid")
        if (c == "rk") { // clé de rendez-vous d'un contact
            val k = m.optString("k")
            if (db.contact(from)?.accepted != true || B64.dec(k).size != 32) return
            if (db.kv(RK + from) != k) { db.kv(RK + from, k); rkeys = null; P2pLog.add("clé de rendez-vous reçue") }
            // Il a la mienne : c'est fini. Sinon (il vient de m'accepter, ou la mienne s'est perdue), je la redonne tout de suite.
            if (m.optInt("got") == 1) rkTold[from] = Told(System.currentTimeMillis(), 1, true) else if ((rkTold[from]?.n ?: 0) < 10) rkTold[from] = Told(0, rkTold[from]?.n ?: 0, false)
            return
        }
        when (c) {
            "lp" -> { val g = session; val p = m.optInt("p"); if (g != null && g.owner && g.links.containsKey(from) && p in 1..65535) { g.ports[from] = p; sendRoster(g) }; return }
            "ros" -> { val g = session; if (g != null && !g.owner && g.peer == from) onRoster(g, m.getJSONArray("l")); return }
            // Le centre n'a plus de batterie : je prends sa place, ou je rejoins celui qui la prend.
            "ctr" -> { if (session?.peer == from && session?.owner == false) baliseUntil = System.currentTimeMillis() + 75_000; return }
            "mv" -> { val o = m.optString("o"); if (session?.peer == from && rkeys()[o] != null) forced[o] = System.currentTimeMillis() + 75_000; return }
        }
        if (sid.length != 16) return
        // Réponse d'un voisin que j'invite dans mon petit Wi-Fi.
        session?.let { g -> val i = g.invites[sid]; if (i != null && i.peer == from) {
            if (c == "go" && !i.going) { i.going = true; tell(from, JSONObject().put("c", "fq").put("sid", sid).put("f", g.freq)) }
            else if (c == "no") inviteFailed(g, sid, reason(m.optString("r")))
            if (c != "make") return
        } }
        val s = session?.takeIf { it.sid == sid && it.peer == from }
        when (c) {
            // Il a bien reçu mes codes : je peux ouvrir le Wi-Fi.
            "go" -> if (s != null && !s.going) { P2pLog.add("codes bien reçus par l'autre"); s.going = true; launchGroup(s) }
            // Fréquence du Wi-Fi ouvert : aide à le trouver plus vite, pas indispensable.
            "fq" -> if (s != null) { s.freq = m.optInt("f"); s.onOpen?.invoke() }
            "no" -> if (s != null && !s.linked) {
                // Un « non » en retard, venu d'avant le changement de sens, ne compte plus.
                if (s.iAsked && (m.optString("k") == "make") != s.swapped) return
                val r = m.optString("r")
                if (r == "fail" && s.iAsked && !s.swapped) swap(s) else fail(s, reason(r))
            }
            "join", "make" -> {
                // Chaque invitation ne sert qu'une fois (elle peut arriver deux fois : la première réponse s'est perdue).
                if (!seenMsgs.add("$c|$sid")) { if (c == "join" && s != null && s.connecting) tell(from, JSONObject().put("c", "go").put("sid", sid)); return }
                while (seenMsgs.size > 500) seenMsgs.remove(seenMsgs.first())
                incoming(from, m, c, sid, 0)
            }
        }
    }

    private fun reason(r: String): String = when (r) {
        "off" -> "l'autre téléphone ne le permet pas (Wi-Fi éteint ou réglage désactivé)"
        "busy" -> "l'autre téléphone utilise déjà son Wi-Fi pour autre chose"
        "contact" -> "il faut être dans ses contacts"
        else -> "les deux téléphones n'ont pas réussi à se relier en Wi-Fi"
    }

    /** Invitation d'un voisin : rejoindre son Wi-Fi (join) ou créer le mien pour lui (make). */
    private fun incoming(from: String, m: JSONObject, c: String, sid: String, tries: Int) {
        fun no(r: String) {
            tell(from, JSONObject().put("c", "no").put("sid", sid).put("r", r).put("k", c))
            if (session == null) { val w = ArrayList(carried); carried.clear(); w.forEach { it(false, null) } }
        }
        val why = m.optString("why")
        val contact = db.contact(from)
        val cur = session
        // Suite de MA demande : l'autre a créé le Wi-Fi à ma place.
        if (c == "join" && cur != null && cur.sid == sid && cur.peer == from) { if (cur.iAsked && cur.swapped && !cur.linked) join(cur, m); return }
        when {
            !ready || contact?.blocked == true -> { no("off"); return }
            reserved() != null -> { no("busy"); return }
            why != LIB && why != APK && contact?.accepted != true -> { no("contact"); return }
            // Je tiens déjà un petit Wi-Fi : c'est lui qui vient dans le mien (« non, crée-le toi-même » le fait redemander dans ce sens).
            cur != null && canInvite(cur, from) && !(caps[from]?.inside == true && !inUse(cur) && cur.links.size < 2) -> { if (c == "make") invite(cur, from, sid, why, null) else no("fail"); return }
            cur != null && cur.links.size > 1 -> { no("busy"); return }
            // En appel avec quelqu'un d'autre (par le Wi-Fi Aware) : on ne touche pas au Wi-Fi. (Sauf si on s'appelait l'un l'autre au même moment.)
            callBusy() && cur?.peer != from && carried.isEmpty() -> { no("busy"); return }
        }
        if (cur != null && cur.peer == from && !cur.linked) {
            // Demandes croisées : celle du plus petit identifiant gagne, l'autre téléphone suit.
            if (cur.iAsked && myId < from) return
        } else if (cur != null && inUse(cur)) { no("busy"); return }
        if (cur != null || closing) {
            if (tries > 12) { no("busy"); return }
            val pending = if (cur != null && cur.peer == from) ArrayList(cur.waiters).also { cur.waiters.clear() } else null
            if (cur != null) end(cur, null)
            if (pending != null) carried.addAll(pending)
            h.postDelayed({ incoming(from, m, c, sid, tries + 1) }, 500); return
        }
        val s = Session(sid, from, why, false)
        s.kind = c
        s.waiters.addAll(carried); carried.clear()
        session = s
        P2pLog.add("— invitation reçue ($why, $c)")
        watchBle(s, null)
        if (c == "join") join(s, m)
        else prepare(s) { offer(s) }
    }
    /** Ceux qui attendaient ma demande, abandonnée au profit de celle de l'autre téléphone. */
    private val carried = ArrayList<(Boolean, String?) -> Unit>()

    /** Je serai le créateur : les codes partent d'abord (répétés jusqu'au « bien reçu »), le Wi-Fi s'ouvre ensuite. */
    private fun offer(s: Session) {
        val step = ++s.step
        s.going = false
        // Avec un contact qui sait être à plusieurs : les codes que mes autres contacts reconnaissent. Sinon, des codes au hasard.
        s.open = caps[s.peer]?.group == true && db.contact(s.peer)?.accepted == true
        if (s.open) { val k = myKey(); s.ssid = Rendezvous.name(k, pending.isNotEmpty()); s.pass = Rendezvous.pass(k) }
        else { s.ssid = "DIRECT-" + rnd(2) + MARK + rnd(4); s.pass = rnd(20) }
        if (!listen(s)) {
            if (!s.open) { fail(s, null); return }
            // Mon adresse habituelle est prise : codes au hasard, rien que pour lui.
            s.open = false; s.ssid = "DIRECT-" + rnd(2) + MARK + rnd(4); s.pass = rnd(20)
            if (!listen(s)) { fail(s, null); return }
        }
        val j = JSONObject().put("c", "join").put("sid", s.sid).put("why", s.why).put("n", s.ssid).put("p", s.pass).put("port", s.server?.localPort ?: 0)
        fun again(n: Int) {
            if (session !== s || s.step != step || s.going) return
            if (n > 12) { fail(s, "l'autre téléphone ne répond pas en Bluetooth"); return }
            // Trois envois sans réponse : la liaison Bluetooth est sans doute morte sans le savoir, on la refait (une fois) et on continue.
            if (n == 4) { P2pLog.add("aucune réponse : je refais la liaison Bluetooth"); core.reconnectBle(s.peer) }
            val sent = tell(s.peer, j)
            P2pLog.add("envoi des codes, essai $n" + if (sent) "" else " : Bluetooth pas relié")
            h.postDelayed({ again(n + 1) }, 2500)
        }
        again(1)
    }

    private fun launchGroup(s: Session) {
        val step = s.step
        // Tout juste à portée du Bluetooth : le 5 GHz risque de ne pas aller jusqu'à lui.
        s.low = (core.peer(s.peer)?.rssi ?: 0) in -127..-88
        createGroup(s) { ok ->
            if (session !== s || s.step != step || s.linked) return@createGroup
            if (!ok) { if (s.iAsked) swap(s) else fail(s, null); return@createGroup }
            P2pLog.add("petit Wi-Fi ouvert (${s.freq} MHz), j'attends l'autre")
            tell(s.peer, JSONObject().put("c", "fq").put("sid", s.sid).put("f", s.freq))
            h.postDelayed({ if (session === s && s.step == step && !s.linked) { P2pLog.add("l'autre n'est pas arrivé"); if (s.iAsked) swap(s) else fail(s, null) } }, 36_000)
        }
    }

    /** La création ou la connexion a échoué : on demande une fois à l'autre téléphone de créer le Wi-Fi à ma place. */
    private fun swap(s: Session) {
        if (session !== s || s.linked) return
        if (s.swapped) { fail(s, reason("fail")); return }
        s.swapped = true; s.step++
        val step = s.step
        try { s.server?.close() } catch (_: Exception) {}
        s.server = null
        P2pLog.add(if (s.gaveUp) "l'autre a plus de batterie : il crée le Wi-Fi" else "essai dans l'autre sens")
        val j = JSONObject().put("c", "make").put("sid", s.sid).put("why", s.why)
        // Répété : le Bluetooth a pu tomber et met quelques secondes à revenir.
        fun again(n: Int) {
            if (session !== s || s.step != step || s.connecting) return
            if (n > 10) { fail(s, reason("fail")); return }
            tell(s.peer, j)
            h.postDelayed({ again(n + 1) }, 3000)
        }
        dropGroup { again(1) }
    }

    // ---------------- groupe Wi-Fi P2P ----------------
    /** Prépare la puce Wi-Fi : Wi-Fi Aware en pause s'il ne sert pas, et vérifie qu'aucune autre fonction n'occupe le Wi-Fi direct. */
    private fun prepare(s: Session, then: () -> Unit) {
        h.removeCallbacks(resume)
        // (Forcé après un échec : la puce ne sait sans doute pas faire les deux.)
        val stopped = try { pauseAware(!callBusy() && ((s.balise && baliseFails > 0) || (failures[s.peer] ?: 0) > 0 || (rdvNext[s.peer]?.first ?: 0) > 0)) } catch (e: Exception) { false }
        if (stopped) awarePaused = true
        h.postDelayed({
            if (session !== s) return@postDelayed
            val m = mgr ?: return@postDelayed fail(s, null)
            val ch = channel ?: try { m.initialize(ctx, thread.looper) { channel = null; session?.let { x -> if (!x.linked) fail(x, reason("fail")) } } } catch (e: Exception) { null }
            if (ch == null) { fail(s, reason("fail")); return@postDelayed }
            channel = ch
            try {
                m.requestGroupInfo(ch) { g ->
                    if (session !== s) return@requestGroupInfo
                    if (g != null && g.networkName?.contains(MARK) != true) {
                        // Diffusion d'écran, imprimante… : on n'y touche pas.
                        refuse(s, "busy")
                        fail(s, "le Wi-Fi direct du téléphone sert déjà à autre chose (diffusion d'écran, imprimante…)")
                    } else if (g != null) dropGroup { if (session === s) then() }
                    else then()
                }
            } catch (e: Exception) { P2pLog.add("préparation" + " : $e"); fail(s, reason("fail")) }
        }, if (stopped) 1200 else 0)
    }

    private fun createGroup(s: Session, cb: (Boolean) -> Unit) {
        val m = mgr; val ch = channel
        if (m == null || ch == null) { cb(false); return }
        val step = s.step
        val until = System.currentTimeMillis() + 12_000
        fun alive() = session === s && s.step == step
        fun poll() {
            if (!alive()) return
            m.requestGroupInfo(ch) { g ->
                if (!alive()) return@requestGroupInfo
                if (g != null && g.isGroupOwner && g.networkName == s.ssid) {
                    s.freq = if (Build.VERSION.SDK_INT >= 29) g.frequency else 0
                    s.owner = true; s.up = true
                    cb(true)
                } else if (System.currentTimeMillis() < until) h.postDelayed({ poll() }, 400)
                else { P2pLog.add("groupe jamais prêt"); cb(false) }
            }
        }
        fun attempt(n: Int) {
            if (!alive()) return
            try {
                val b = WifiP2pConfig.Builder().setNetworkName(s.ssid).setPassphrase(s.pass)
                // (Si le téléphone refuse le 2,4 GHz, relié à une box en 5 GHz par exemple, Android choisit.)
                if (s.low && n == 1) b.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ)
                val cfg = b.build()
                m.createGroup(ch, cfg, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { poll() }
                    override fun onFailure(reason: Int) {
                        P2pLog.add("création refusée ($reason), essai $n")
                        if (!alive()) return
                        if (n < 3 && reason != WifiP2pManager.P2P_UNSUPPORTED) h.postDelayed({ attempt(n + 1) }, 1500) else cb(false)
                    }
                })
            } catch (e: Exception) { P2pLog.add("création" + " : $e"); cb(false) }
        }
        attempt(1)
    }

    /** Côté créateur : attend la prise de l'autre téléphone. */
    private fun listen(s: Session): Boolean = try {
        val sv = if (s.open) ServerSocket().apply { reuseAddress = true; bind(rdvAddress) } else ServerSocket(0)
        s.server = sv
        exec.execute {
            while (session === s) {
                val c = try { sv.accept() } catch (_: Exception) { null } ?: break
                exec.execute { serve(c, s, null) }
            }
        }
        true
    } catch (e: Exception) { P2pLog.add("écoute" + " : $e"); false }

    /** Côté invité : rejoint le Wi-Fi dont le nom et le mot de passe viennent d'arriver. */
    private fun join(s: Session, m: JSONObject) {
        val ssid = m.optString("n"); val pass = m.optString("p"); val port = m.optInt("port")
        if (!SSID_OK.matches(ssid) || pass.length !in 8..63 || port !in 1..65535) { fail(s, null); return }
        s.ssid = ssid; s.pass = pass; s.connecting = true; s.open = false
        val step = ++s.step
        P2pLog.add("codes reçus, je préviens l'autre puis je rejoins son Wi-Fi")
        tell(s.peer, JSONObject().put("c", "go").put("sid", s.sid))
        // Je pars dès que l'autre annonce que son Wi-Fi est ouvert ; sans nouvelles (Bluetooth tombé), au bout de 6 s quand même.
        val begin = { if (session === s && s.step == step && s.onOpen != null) { s.onOpen = null; prepare(s) { if (s.step == step) connect(s, port, 1) } } }
        s.onOpen = begin
        h.postDelayed(begin, 6000)
    }

    /** Trois essais : le Wi-Fi de l'autre peut mettre quelques secondes à apparaître. */
    private fun connect(s: Session, port: Int, n: Int) {
        val m = mgr; val ch = channel
        val step = ++s.step
        // Fréquence annoncée aux essais 1 et 3 si elle est arrivée, recherche complète sinon.
        val freq = if (n % 2 == 1) s.freq else 0
        fun alive() = session === s && s.step == step
        fun failed() {
            if (!alive()) return
            if (s.other.isNotEmpty()) { val o = s.other; s.other = s.ssid; s.ssid = o }
            if (n < 3) dropGroup { if (alive()) connect(s, port, n + 1) } else fail(s, reason("fail"))
        }
        if (m == null || ch == null) { fail(s, reason("fail")); return }
        P2pLog.add("connexion, essai $n" + if (freq > 0) " ($freq MHz)" else "")
        val until = System.currentTimeMillis() + 11_000
        fun poll() {
            if (!alive()) return
            m.requestConnectionInfo(ch) { i ->
                if (!alive()) return@requestConnectionInfo
                val a = i?.groupOwnerAddress
                if (i != null && i.groupFormed && !i.isGroupOwner && a != null) { P2pLog.add("relié au petit Wi-Fi, ouverture de la prise"); exec.execute { dial(s, step, a, port) { h.post { failed() } } } }
                else if (System.currentTimeMillis() < until) h.postDelayed({ poll() }, 400)
                else { P2pLog.add("connexion trop longue (fréquence $freq)"); failed() }
            }
        }
        try {
            val b = WifiP2pConfig.Builder().setNetworkName(s.ssid).setPassphrase(s.pass)
            if (freq > 0) b.setGroupOperatingFrequency(freq)
            m.connect(ch, b.build(), object : WifiP2pManager.ActionListener {
                override fun onSuccess() { poll() }
                override fun onFailure(reason: Int) { P2pLog.add("connexion refusée ($reason)"); h.postDelayed({ failed() }, 1000) }
            })
        } catch (e: Exception) { P2pLog.add("connexion" + " : $e"); h.post { failed() } }
    }

    private fun dial(s: Session, step: Int, addr: InetAddress, port: Int, failed: () -> Unit) {
        for (n in 1..5) {
            if (session !== s || s.step != step) return
            val c = Socket()
            try { c.connect(InetSocketAddress(addr, port), 4000) }
            catch (e: Exception) { P2pLog.add("prise pas encore prête : ${e.message}"); try { c.close() } catch (_: Exception) {}; Thread.sleep(700); continue }
            if (!serve(c, s, s.peer)) failed()
            return
        }
        failed()
    }

    // ---------------- prise TCP ----------------
    /** Preuve d'identité, puis lecture des trames jusqu'à la coupure. Rend faux si la preuve n'a pas abouti. */
    /** Qui peut se relier dans ce petit Wi-Fi : celui pour qui il est ouvert, les invités, mes contacts ; chez un membre, ceux que le centre annonce. */
    private fun welcome(s: Session, id: String): Boolean {
        val c = db.contact(id)
        if (c?.blocked == true || id == myId) return false
        if (!s.links.containsKey(id) && s.links.size >= MAX_PHONES - 1) { P2pLog.add("petit Wi-Fi plein"); return false }
        return id == s.peer || c?.accepted == true || s.invites.values.any { it.peer == id } || (!s.owner && id in s.roster)
    }
    /** [expect] : celui que j'appelle ; null quand c'est lui qui vient. */
    private fun serve(c: Socket, s: Session, expect: String?): Boolean {
        var link: Link? = null
        try {
            c.tcpNoDelay = true; c.soTimeout = 8000
            val out = DataOutputStream(c.getOutputStream().buffered(64 * 1024)); val inp = DataInputStream(c.getInputStream().buffered(64 * 1024))
            val nonce = auth.newNonce()
            write(out, auth.challenge(nonce))
            // L'autre doit prouver qui il est, et être attendu ici (voir welcome). Il faut aussi que j'aie répondu à sa question.
            var who = expect
            var proven = false; var answered = false; var turns = 0
            while (!proven || !answered) {
                if (++turns > 6) return false
                val g = Frame.decode(read(inp) ?: return false) ?: return false
                if (auth.isChallenge(g) && !answered) { if (who == null) who = g.fromHex; if (g.fromHex != who || !welcome(s, who)) return false; write(out, auth.answer(g) ?: return false); answered = true }
                else if (auth.isAnswer(g)) { if (who == null) who = g.fromHex; if (auth.verify(g, nonce) != who) { P2pLog.add("preuve d'identité fausse"); return false }; proven = true }
                else return false
            }
            val id = who ?: return false
            val l = Link(id, c)
            val old: Link?
            synchronized(this) {
                if (session !== s || !running || !welcome(s, id)) return false
                old = s.links.put(id, l); link = l
                if (s.peer.isEmpty()) s.peer = id
            }
            if (old != null) try { old.sock.close() } catch (_: Exception) {} // il revient après une coupure que je n'avais pas encore vue
            c.soTimeout = 20_000 // l'autre se signale toutes les 5 s : 20 s de silence = il est parti
            P2pLog.add("Wi-Fi de secours ouvert ✓" + (if (s.rdv) " (retrouvé par le Wi-Fi)" else "") + if (s.links.size > 1) " · ${s.links.size + 1} téléphones" else "")
            rdvMet[id] = System.currentTimeMillis()
            listener.onPeerSeen(id, null, Modes.WIFI, 0)
            core.onLinkReady(id)
            h.post {
                failures.remove(id); nextAuto.remove(id); rdvNext.remove(id)
                val w = ArrayList<(Boolean, String?) -> Unit>()
                if (id == s.peer) { w.addAll(s.waiters); s.waiters.clear() }
                for ((sid, i) in s.invites) if (i.peer == id) { s.invites.remove(sid); w.addAll(i.waiters) }
                w.forEach { it(true, null) }
                refresh()
            }
            if (!s.owner && id == s.peer) h.postDelayed({ if (session === s) tellPort(s) }, 700)
            exec.execute {
                val ping = Frame(Frame.PING, 0, 0, 0, Frame.newId(), Hex.dec(myId), Frame.BROADCAST, ByteArray(0)).encode()
                var last = System.currentTimeMillis()
                try {
                    while (s.links[id] === l && !c.isClosed) {
                        val d = l.take()
                        if (d == null && System.currentTimeMillis() - last < 5000) continue
                        write(out, d ?: ping); last = System.currentTimeMillis()
                        if (d != null) l.touch(d) // vraiment parti : un gros envoi lent compte comme utilisé jusqu'au bout
                    }
                } catch (_: Exception) { try { c.close() } catch (_: Exception) {} }
            }
            while (true) {
                val d = read(inp) ?: break
                val type = if (d.size > 3) d[3].toInt() and 0xff else 0
                if (type == Frame.PING || type == Frame.AUTH) continue
                l.touch(d)
                listener.onFrame(d, id, Modes.WIFI, true)
            }
        } catch (e: Exception) { P2pLog.add("prise fermée : ${e.message}") }
        finally {
            try { c.close() } catch (_: Exception) {}
            link?.let { l -> h.post { lost(s, l) } }
        }
        return link != null
    }
    /** Un membre est parti. Le petit Wi-Fi continue pour les autres ; il se ferme avec le dernier, ou avec le centre. */
    private fun lost(s: Session, l: Link) {
        if (session !== s || !s.links.remove(l.peer, l)) return
        nearTried = true // la liaison est tombée toute seule : il s'éloigne peut-être, le prochain petit Wi-Fi sera en 2,4 GHz
        s.ports.remove(l.peer)
        gone(s, l.peer)
        if (s.links.isEmpty() || (!s.owner && l.peer == s.peer)) end(s, null)
        else { P2pLog.add("un téléphone est parti · ${s.links.size + 1} téléphones"); if (s.peer == l.peer) s.peer = s.links.keys.first(); sendRoster(s) }
    }
    private fun gone(s: Session, peer: String) {
        // Une rencontre finie n'est pas refaite dans la foulée.
        val t = System.currentTimeMillis(); rdvMet[peer] = t
        if (s.rdv) { rdvNext[peer] = 0 to t + 20_000; if (!s.owner && peer == s.peer && forced[peer] != null) forced.remove(peer) }
        core.onDeliveryFailed(peer); listener.onPeerLost(peer, Modes.WIFI)
    }
    private fun write(out: DataOutputStream, d: ByteArray) { out.writeInt(d.size); out.write(d); out.flush() }
    private fun read(inp: DataInputStream): ByteArray? {
        val n = try { inp.readInt() } catch (_: java.io.IOException) { return null }
        if (n <= 0 || n > Frame.HEADER + Frame.MAX_PAYLOAD) return null
        return try { ByteArray(n).also { inp.readFully(it) } } catch (_: java.io.IOException) { null }
    }

    // ---------------- se retrouver sans Bluetooth ----------------
    /** Un petit Wi-Fi vu autour : son nom et sa fréquence. */
    class Seen(val ssid: String, val freq: Int)
    // (Remplacés dans les essais.)
    internal var rdvAddress = InetSocketAddress(Rendezvous.PORT)
    internal var bluetoothOn: () -> Boolean = { try { (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter?.isEnabled == true } catch (_: Exception) { false } }
    internal var around: () -> List<Seen>? = { readAround() }
    /** Un fichier de discussion attend ce contact pour continuer (branché sur la Bibliothèque par le service). */
    var wantsMore: (String) -> Boolean = { false }

    /** Clés de rendez-vous de mes contacts (relues quand l'une d'elles arrive, et de temps en temps). */
    @Volatile private var rkeys: Map<String, ByteArray>? = null
    private fun rkeys(): Map<String, ByteArray> = rkeys ?: db.acceptedContacts().filter { !it.blocked }.mapNotNull { c -> db.kv(RK + c.id)?.let { k -> try { B64.dec(k).takeIf { it.size == 32 }?.let { b -> c.id to b } } catch (_: Exception) { null } } }.toMap().also { rkeys = it }
    /** Quand et combien de fois ma clé a été donnée à ce contact, et s'il a dit l'avoir. */
    private class Told(val at: Long, val n: Int, val got: Boolean)
    private val rkTold = ConcurrentHashMap<String, Told>()
    private val rdvSeen = ConcurrentHashMap<String, Long>()
    private val rdvMet = ConcurrentHashMap<String, Long>()
    /** voisin -> (échecs de suite, heure avant laquelle on ne réessaie pas) */
    private val rdvNext = ConcurrentHashMap<String, Pair<Int, Long>>()
    /** Contacts à rejoindre même si le Bluetooth les dit reliés (il ne répond plus). */
    private val forced = ConcurrentHashMap<String, Long>()
    @Volatile private var baliseUntil = 0L
    @Volatile private var rdvPause = 0L
    private var btOffSince = 0L
    private var lastScanAsk = 0L
    private var pending: Set<String> = emptySet(); private var pendingAt = 0L

    private fun locationOk() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private fun locationOn(): Boolean = try { (ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager).isLocationEnabled } catch (_: Exception) { false }
    /** Ce qui empêche ce téléphone de voir les petits Wi-Fi autour (null = rien). */
    fun aroundProblem(): String? = when { !locationOk() -> "autorise la position pour Proximo"; !locationOn() -> "allume la position (localisation) du téléphone"; else -> null }
    /** Contacts qui sauraient me retrouver sans Bluetooth. */
    fun rdvContacts(): Int = if (localProblem() != null) 0 else rkeys().size

    /** Les Wi-Fi vus ces 40 dernières secondes ; null si Android ne laisse rien voir (ou plus rien de récent). */
    private fun readAround(): List<Seen>? {
        if (!locationOk() || !locationOn()) return null
        @Suppress("DEPRECATION") val l = try { wifi?.scanResults } catch (_: Exception) { null }
        if (l.isNullOrEmpty()) return null
        val now = android.os.SystemClock.elapsedRealtime() * 1000
        @Suppress("DEPRECATION") return l.filter { now - it.timestamp < 40_000_000L }.map { Seen(it.SSID ?: "", it.frequency) }.ifEmpty { null }
    }

    private val rdvTick = object : Runnable {
        override fun run() {
            if (!running) return
            try { rendezvous() } catch (e: Exception) { P2pLog.add("rendez-vous : $e") }
            h.postDelayed(this, 4000)
        }
    }

    private fun rendezvous() {
        val now = System.currentTimeMillis()
        val linked = core.connectedPeerIds()
        for (p in linked) rdvSeen[p] = now
        // Ma clé est donnée à chaque contact relié, et redonnée chaque minute tant qu'il n'a pas dit l'avoir (10 fois au plus), puis toutes les 6 h.
        for (p in linked) {
            val t = rkTold[p]
            if (t != null && now - t.at < (if (t.got || t.n >= 10) 6 * 3600_000L else 60_000L)) continue
            if (db.contact(p)?.accepted != true) continue
            if (tell(p, JSONObject().put("c", "rk").put("k", B64.enc(myKey())).put("got", if (db.kv(RK + p) != null) 1 else 0))) rkTold[p] = Told(now, (t?.n ?: 0) + 1, t?.got == true)
        }
        val btOff = !bluetoothOn()
        if (!btOff) btOffSince = 0L else if (btOffSince == 0L) { btOffSince = now; nearTried = false }
        if (!ready || reserved() != null || now < rdvPause || callBusy() || closing) { session?.let { if (it.balise && !it.linked && !closing) end(it, null) }; return }
        val s = session
        if (s != null && ((!s.linked && !s.balise) || s.invites.isNotEmpty())) return // une liaison s'ouvre
        val group = s?.takeIf { it.linked }
        if (group != null && (now - group.lastUse < 20_000 || group.links.keys.any { watching(it) })) return // il sert
        val keys = rkeys()
        if (now - pendingAt > 8000) {
            pendingAt = now
            rkeys = null // contact ajouté, bloqué ou supprimé entre-temps
            val away = keys.keys.filter { it !in linked }
            val (mine, relay) = if (away.isEmpty()) emptySet<String>() to emptySet<String>() else core.pendingFor(away)
            pending = mine + away.filter { wantsMore(it) }; relays = relay - pending
        }
        forced.entries.removeAll { it.value < now }
        val spots = around()
        val visible = HashMap<String, Pair<Boolean, Seen>>()
        if (!spots.isNullOrEmpty()) { val by = spots.associateBy { it.ssid }; for ((id, k) in keys) { by[Rendezvous.name(k, true)]?.let { visible[id] = true to it } ?: by[Rendezvous.name(k, false)]?.let { visible[id] = false to it } } }
        val friends = keys.keys.filter { forced.containsKey(it) || it !in linked }.map { id ->
            Rendezvous.Friend(id, wants = id in pending, seenAgo = now - maxOf(rdvSeen[id] ?: 0L, db.contact(id)?.lastSeen ?: 0L), spot = visible[id]?.first, forced = forced.containsKey(id),
                due = now >= (rdvNext[id]?.second ?: 0L), metAgo = now - (rdvMet[id] ?: 0L), relay = id in relays,
                // Deux téléphones qui ont le Wi-Fi Aware se retrouvent déjà par lui ; sauf si l'un est dans un petit Wi-Fi, qui se voit.
                aware = hasAware && awareKnown(id) == true, better = if ((rdvNext[id]?.first ?: 0) > 0) 0 else better(id), shown = watching(id))
        }
        fun look() { val every = Rendezvous.scanEvery(st(btOff, now, spots != null, null), friends); if (every != null && now - lastScanAsk > every && locationOk()) { lastScanAsk = now; @Suppress("DEPRECATION") try { wifi?.startScan() } catch (_: Exception) {} } }
        if (group != null) {
            // Dans un petit Wi-Fi qui ne sert plus à rien, avec quelque chose à donner à un contact d'un autre groupe : j'y vais.
            val to = Rendezvous.hop(friends, member = !group.owner, alone = group.links.size == 1, quiet = now - group.lastUse, lately = now - hoppedAt > 300_000)
            if (to != null) { hoppedAt = now; P2pLog.add("quelque chose attend pour un contact d'ailleurs : je quitte ce petit Wi-Fi"); end(group, null) }
            else if (pending.isNotEmpty() || relays.isNotEmpty()) look()
            return
        }
        val st = st(btOff, now, spots != null, s)
        Rendezvous.join(st, friends)?.let { (f, blind) ->
            if (s != null) { end(s, null); return } // ma balise se ferme d'abord ; on y va au passage suivant
            val k = keys[f.id] ?: return
            goTo(f.id, k, visible[f.id]?.first ?: false, if (blind) 0 else visible[f.id]!!.second.freq, blind); return
        }
        if (Rendezvous.host(st, friends, now)) {
            val gives = friends.any { it.wants || it.relay }
            // Bluetooth allumé mais trop loin : 2,4 GHz. Bluetooth éteint : Android choisit d'abord (vite, s'il est à côté), puis 2,4 GHz si personne n'est venu en 40 s.
            // (Après une ouverture ratée, une fois sur deux sans l'imposer.)
            val low = (!btOff || nearTried) && baliseFails % 2 == 0
            if (s == null) { if (now >= baliseRetry) openBalise(gives, low) } else if (!s.low && now - s.started > 40_000) { nearTried = true; end(s, null) } else if (s.gives != gives && now - s.started > 12_000) end(s, null)
        } else if (s != null && now - s.started > 20_000) { nearTried = true; end(s, null) }
        look()
    }
    private fun st(btOff: Boolean, now: Long, canScan: Boolean, s: Session?) = Rendezvous.State(myId, btOff, if (btOff) now - btOffSince else 0L, canScan = canScan, saver = saver, front = fr.proximo.app.MainActivity.isForeground,
        balise = s?.let { now - it.started }, baliseGives = s?.gives == true, baliseForced = now < baliseUntil, hasAware = hasAware)
    private var hoppedAt = 0L
    /** Contacts pour qui je porte seulement les messages des autres. */
    private var relays: Set<String> = emptySet()
    private val awareOf = ConcurrentHashMap<String, Boolean>()
    /** Ce contact a-t-il le Wi-Fi Aware ? (retenu d'une fois sur l'autre ; null = pas encore su) */
    private fun awareKnown(id: String): Boolean? = awareOf[id] ?: db.kv(AW + id)?.let { (it == "1").also { b -> awareOf[id] = b } }
    private fun myKey(): ByteArray = B64.dec(settings.rdvKey)

    @Volatile private var baliseRetry = 0L
    private var baliseFails = 0
    /** Personne n'est venu dans mon petit Wi-Fi rapide, ou la liaison est tombée : le contact est sans doute loin. */
    @Volatile private var nearTried = false
    /** Ouvre mon petit Wi-Fi et attend qu'un contact vienne. */
    private fun openBalise(gives: Boolean, low: Boolean) {
        val k = myKey()
        val s = Session(Hex.enc(Crypto.random(8)), "", RDV, iAsked = false, balise = true, gives = gives)
        s.low = low
        s.ssid = Rendezvous.name(k, gives); s.pass = Rendezvous.pass(k)
        session = s
        prepare(s) {
            if (!listen(s)) fail(s, "port occupé")
            else createGroup(s) { ok -> if (session === s && !s.linked) { if (ok) { baliseFails = 0; P2pLog.add("par le Wi-Fi : mon petit Wi-Fi attend un contact" + (if (gives) " (j'ai quelque chose à donner)" else "") + " (${s.freq} MHz)") } else fail(s, "création impossible") } }
        }
    }
    /** Rejoint le petit Wi-Fi d'un contact. */
    private fun goTo(id: String, key: ByteArray, gives: Boolean, freq: Int, blind: Boolean) {
        val s = Session(Hex.enc(Crypto.random(8)), id, RDV, iAsked = true, rdv = true)
        s.ssid = Rendezvous.name(key, gives); s.pass = Rendezvous.pass(key); s.freq = freq; s.connecting = true
        session = s
        if (blind) s.other = Rendezvous.name(key, !gives)
        P2pLog.add("par le Wi-Fi : " + if (blind) "je cherche un contact par le Wi-Fi" else "petit Wi-Fi d'un contact trouvé, je le rejoins")
        prepare(s) { connect(s, Rendezvous.PORT, if (blind) 2 else 1) }
    }
    private fun rdvFailed(s: Session, why: String?) {
        val now = System.currentTimeMillis()
        if (s.balise) { baliseFails++; baliseRetry = now + minOf(20_000L shl minOf(baliseFails, 5), 300_000L); P2pLog.add("par le Wi-Fi : je n'ai pas pu ouvrir mon petit Wi-Fi (${why ?: "sans détail"})") }
        else { val n = (rdvNext[s.peer]?.first ?: 0) + 1; rdvNext[s.peer] = n to now + minOf(10_000L shl minOf(n, 5), 300_000L); P2pLog.add("par le Wi-Fi : contact pas trouvé (essai $n)") }
        end(s, why)
    }

    // ---------------- fin ----------------
    private fun fail(s: Session, why: String?) {
        if (session !== s) return
        if (s.rdv) { rdvFailed(s, why); return }
        P2pLog.add("échec : ${why ?: "sans détail"}")
        nearTried = true
        // Il devait créer le Wi-Fi à ma place et n'y arrive pas : je le fais moi-même, comme d'habitude.
        if (s.gaveUp && localProblem() == null) {
            failures[s.peer] = 1
            val w = ArrayList(s.waiters); s.waiters.clear(); end(s, why)
            w.forEach { openNow(s.peer, s.why, false, 0, it) }
            return
        }
        refuse(s, "fail")
        // Le Bluetooth ne répond plus dans un sens : on essaie de se retrouver sans lui (celui qui demandait ouvre, l'autre cherche).
        if (rkeys()[s.peer] != null) { val until = System.currentTimeMillis() + 75_000; if (s.iAsked) baliseUntil = until else forced[s.peer] = until }
        val n = (failures[s.peer] ?: 0) + 1
        failures[s.peer] = n
        nextAuto[s.peer] = System.currentTimeMillis() + when (n) { 1 -> 30_000L; 2 -> 60_000L; else -> 180_000L }
        lastWhy[s.peer] = why ?: reason("fail")
        end(s, why)
    }

    /** Dit une seule fois à l'autre téléphone que ça n'a pas marché de mon côté (il peut alors essayer dans l'autre sens). */
    private fun refuse(s: Session, r: String) {
        if (s.linked || s.saidNo || s.rdv) return
        s.saidNo = true
        tell(s.peer, JSONObject().put("c", "no").put("sid", s.sid).put("r", r).put("k", s.kind))
    }

    /** Ferme la prise et le petit Wi-Fi, prévient ceux qui attendaient, puis rend la puce au Wi-Fi Aware. */
    private fun end(s: Session, why: String?) {
        val was: List<Link>
        synchronized(this) { if (session !== s) return; session = null; was = s.links.values.toList(); s.links.clear() }
        s.step++
        try { s.server?.close() } catch (_: Exception) {}
        for (l in was) { try { l.sock.close() } catch (_: Exception) {}; gone(s, l.peer) }
        closing = true
        dropGroup {
            if (session == null) { try { channel?.close() } catch (_: Exception) {}; channel = null }
            closing = false
            scheduleAware()
        }
        val w = ArrayList(s.waiters); s.waiters.clear()
        s.invites.values.forEach { w.addAll(it.waiters) }; s.invites.clear()
        w.forEach { try { it(false, why) } catch (e: Exception) { P2pLog.add("attente" + " : $e") } }
    }
    private val resume = Runnable { if (session == null && !closing && awarePaused) { awarePaused = false; if (running) try { resumeAware() } catch (e: Exception) { P2pLog.add("Wi-Fi Aware" + " : $e") } } }
    /** Le Wi-Fi Aware revient quelques secondes après (un essai dans l'autre sens arrive souvent juste derrière). */
    private fun scheduleAware() { h.removeCallbacks(resume); h.postDelayed(resume, 5000) }

    /** Quitte ou supprime mon groupe ; continue au plus tard après 3 s même si Android ne répond pas. */
    private fun dropGroup(then: () -> Unit) {
        val m = mgr; val ch = channel
        if (m == null || ch == null) { h.post { then() }; return }
        var fired = false
        fun go() { if (!fired) { fired = true; h.postDelayed({ then() }, 400) } }
        val l = object : WifiP2pManager.ActionListener { override fun onSuccess() = go(); override fun onFailure(reason: Int) = go() }
        try { m.cancelConnect(ch, null); m.removeGroup(ch, l) } catch (e: Exception) { P2pLog.add("fermeture" + " : $e"); go() }
        h.postDelayed({ go() }, 3000)
    }

    private fun rnd(n: Int): String { val b = Crypto.random(n); return String(CharArray(n) { ABC[(b[it].toInt() and 0xff) % ABC.length] }) }

    companion object {
        const val NAME = "p2p"
        /** Version de cet échange : 2 = les codes partent avant l'ouverture du Wi-Fi (1.17.1). */
        private const val VERSION = 2
        /** Raisons d'une demande : les appels et vidéos sont réservés aux contacts. */
        private const val RDV = "rdv"; private const val RK = "rk_"; private const val AW = "aw_"
        /** Téléphones dans un même petit Wi-Fi, centre compris. */
        const val MAX_PHONES = 8
        private val IP_OK = Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")
        const val CALL = "call"; const val VIDEO = "video"; const val LIB = "lib"; const val APK = "apk"
        private const val MARK = "-Px"
        private const val IDLE_MS = 45_000L
        private const val TOTAL_MS = 130_000L
        private const val ABC = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val SSID_OK = Regex("DIRECT-[a-zA-Z0-9]{2}-Px[a-zA-Z0-9]{4,12}")
        private val AAD = "proximo-wlink-v1|".toByteArray()
    }
}
