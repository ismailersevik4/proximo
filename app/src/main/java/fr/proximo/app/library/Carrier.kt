package fr.proximo.app.library

import android.content.Context
import android.util.Log
import fr.proximo.app.core.Crypto
import fr.proximo.app.core.Hex
import fr.proximo.app.core.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Un gros fichier de discussion porté pour quelqu'un d'autre (ou, chez son expéditeur, confié à des porteurs).
 * Le porteur ne reçoit que des morceaux chiffrés et leurs empreintes : il peut vérifier qu'ils sont bons et les redonner,
 * jamais les ouvrir. Il ne sait ni le nom du fichier, ni pour qui il est.
 */
class Carry(
    val cid: String,
    /** Taille et découpage du vrai fichier (chiffré, chaque morceau fait 28 octets de plus). */
    val size: Long, val pieceSize: Int,
    /** Empreintes de la liste des morceaux chiffrés, et de la liste chiffrée des vrais morceaux (pour le destinataire). */
    val root: String, val lroot: String,
    /** Une empreinte par destinataire : quand tous les reçus correspondants sont connus, le fichier est arrivé partout. */
    val dones: List<String>,
    /** Passages déjà faits, et combien de porteurs ce téléphone peut encore créer. */
    val hop: Int, val budget: Int,
    val until: Long, val since: Long, val state: Int,
    /** Téléphones à qui je l'ai confié. */
    val given: Set<String> = emptySet(),
    /** Porteur à qui je passe ma place (ma copie part quand il a tout). */
    val moveTo: String = "",
) {
    val pieces = ChatFile.piecesFor(size)
    val cipherSize = size + pieces * OVERHEAD.toLong()
    val item: LibItem by lazy { LibItem("porte:$cid", cid, "Fichier porté", "", cipherSize, pieceSize + OVERHEAD, pieces, "application/octet-stream", "x.porte", "", "", "", since, LibScope.PRIVATE, null) }
    val holding get() = state == GETTING || state == HELD
    fun copy(budget: Int = this.budget, since: Long = this.since, state: Int = this.state, given: Set<String> = this.given, moveTo: String = this.moveTo) =
        Carry(cid, size, pieceSize, root, lroot, dones, hop, budget, until, since, state, given, moveTo)
    fun card(): JSONObject = JSONObject().put("id", cid).put("s", size).put("p", pieceSize).put("r", root).put("l", lroot).put("d", JSONArray(dones))

    companion object {
        const val OVERHEAD = 28
        const val GETTING = 0; const val HELD = 1; const val GONE = 2; const val SOURCE = 3
        const val MAX_HOPS = 50
        const val MAX_CARRIERS = 50
        const val LIFE = 8L * 24 * 3600_000
        private val HEX64 = Regex("^[0-9a-f]{64}$")
        /** Lit la fiche d'un fichier à porter ; null si elle ne tient pas debout. */
        fun read(j: JSONObject, hop: Int, budget: Int, left: Long, now: Long): Carry? = try {
            val d = j.getJSONArray("d"); val l = (0 until d.length()).map { d.getString(it) }; val s = j.getLong("s")
            require(LibRecords.HEX32.matches(j.getString("id")) && s > ChatFile.INLINE_MAX && s < Library.MAX_SANE && j.getInt("p") == ChatFile.pieceSizeFor(s) && HEX64.matches(j.getString("r")) && HEX64.matches(j.getString("l")))
            require(l.size in 1..256 && l.all { LibRecords.HEX32.matches(it) } && hop in 1..MAX_HOPS && budget in 0 until MAX_CARRIERS && left > 0)
            Carry(j.getString("id"), s, j.getInt("p"), j.getString("r"), j.getString("l"), l, hop, budget, now + minOf(left, LIFE), now, GETTING)
        } catch (e: Exception) { null }
        /** Droit de créer des porteurs donné au suivant : il en garde la plus grande part, pour que le fichier avance loin. */
        fun share(budget: Int): Int = (budget - 1) * 3 / 4
        /** Reçu d'un destinataire : seul quelqu'un qui a la clé du fichier (donc le message) peut le fabriquer. */
        fun receipt(key: ByteArray, cid: String, member: String): ByteArray = Crypto.hkdf(key, cid.toByteArray(), "proximo-recu|$member".toByteArray())
        fun receiptHash(r: ByteArray): String = Hex.enc(Crypto.sha256(r).copyOfRange(0, 16))
        /**
         * Chiffre un morceau toujours de la même façon (le nonce vient de la clé, du fichier et du numéro ; chaque fichier a
         * sa propre clé, donc un même nonce ne sert jamais à deux contenus). Un porteur a ainsi exactement les mêmes octets
         * que l'expéditeur, et ses empreintes sont vérifiables. Se lit comme avant avec [Crypto.aesDecrypt].
         */
        fun seal(key: ByteArray, cid: String, what: String, d: ByteArray): ByteArray {
            val iv = Crypto.hkdf(key, cid.toByteArray(), "proximo-morceau|$what".toByteArray(), 12)
            val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
            c.updateAAD("$cid|$what".toByteArray())
            return iv + c.doFinal(d)
        }
        /** Quels fichiers portés partent pour faire la place demandée (les plus vieux d'abord) ; null si même tout vider ne suffit pas. */
        fun evict(held: List<Triple<String, Long, Long>>, need: Long, quota: Long, free: Long, keepFree: Long): List<String>? {
            var used = held.sumOf { it.third }; var room = free
            val out = ArrayList<String>()
            val old = ArrayDeque(held.sortedBy { it.second })
            while (used + need > quota || room - need < keepFree) { val x = old.removeFirstOrNull() ?: return null; out.add(x.first); used -= x.third; room += x.third }
            return out
        }
    }
}

/**
 * Le portage : confie les gros fichiers des discussions à des voisins quand leur destinataire est loin.
 * Règles : 50 passages, 50 porteurs en tout, 8 jours, place réglable (5 Go au moins), 2 Go toujours laissés libres,
 * en Wi-Fi, jamais sous 30 % de batterie (sauf branché), effacé dès que le reçu du destinataire arrive.
 */
class Carrier(private val ctx: Context, private val lib: Library, private val db: LibraryDb, private val settings: Settings, private val scope: CoroutineScope) {
    private val tag = "ProximoPortage"
    val dir = File(ctx.filesDir, "portage").also { it.mkdirs() }
    private val rows = ConcurrentHashMap<String, Carry>().apply { for (c in db.carries()) put(c.cid, c) }
    /** Reçus connus : « contenu|empreinte du reçu ». */
    private val receipts: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { addAll(db.receipts().map { (c, r) -> "$c|" + Carry.receiptHash(r) }) }
    /** Place que chaque voisin accepte de prêter (0 : aucune, ou version trop ancienne). */
    private val room = ConcurrentHashMap<String, Long>()
    private class Offer(val cid: String, val share: Int, val move: Boolean, val at: Long)
    private val offers = ConcurrentHashMap<String, Offer>()
    private val refused = ConcurrentHashMap<String, Long>()
    private val givenAt = ConcurrentHashMap<String, Long>()
    @Volatile private var building = false
    /** Remplacé dans les essais. */
    var batteryOk: () -> Boolean = { battery() }
    var handoverMs = 10 * 60_000L

    fun row(cid: String): Carry? = rows[cid]
    fun isCarried(cid: String) = rows[cid]?.holding == true
    fun givenTo(cid: String, peer: String) = rows[cid]?.let { it.state == Carry.SOURCE && peer in it.given } == true
    /** À combien de téléphones ce fichier à moi a été confié directement. */
    fun handed(cid: String): Int = rows[cid]?.given?.size ?: 0
    private fun put(c: Carry) { rows[c.cid] = c; db.saveCarry(c) }
    fun hashFile(cid: String) = File(dir, "$cid.chl")
    fun listFile(cid: String) = File(dir, "$cid.lhl")
    private fun partFile(cid: String) = File(dir, "$cid.part")
    fun usedBytes(): Long = rows.values.filter { it.holding }.sumOf { it.cipherSize }
    fun count(): Int = rows.values.count { it.holding }

    private fun battery(): Boolean = try {
        val i = ctx.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val plugged = (i?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val l = i?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1; val s = i?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100) ?: 100
        plugged || l < 0 || l * 100 / maxOf(1, s) >= 30
    } catch (e: Exception) { true }
    @Volatile private var batOk = true; private var batAt = 0L
    /** Batterie suffisante (relue toutes les 30 s). */
    fun powered(): Boolean {
        val now = System.currentTimeMillis()
        if (now - batAt > 30_000) { batAt = now; val b = batteryOk(); if (b != batOk) { batOk = b; lib.announceHaveSoon() } }
        return batOk
    }
    private fun quota(): Long = if (settings.carryGb <= 0) Long.MAX_VALUE / 4 else settings.carryGb * 1_000_000_000L
    /** Place vraiment libre, une fois finies les réceptions en cours (leurs fichiers ne prennent la place qu'au fur et à mesure). */
    private fun free(): Long = dir.usableSpace - lib.pendingBytes()
    /** Place annoncée aux voisins : le plus gros fichier que je pourrais prendre. */
    fun offered(): Long = if (!powered()) 0L else minOf(quota(), free() + usedBytes() - KEEP_FREE).coerceAtLeast(0L)
    fun onRoom(peer: String, bytes: Long) { room[peer] = bytes }

    // =============== tour régulier (toutes les 4 s) ===============
    fun tick(linked: Set<String>) {
        val now = System.currentTimeMillis()
        for (c in rows.values) when {
            now > c.until + 24 * 3600_000L -> { clean(c.cid); rows.remove(c.cid); db.removeCarry(c.cid) }
            c.state != Carry.GONE && (now > c.until || delivered(c)) -> drop(c.cid)
        }
        // Plus assez de place libre, ou place prêtée réduite dans les réglages : le plus vieux part.
        if (dir.usableSpace < KEEP_FREE || usedBytes() > quota()) rows.values.filter { it.holding }.minByOrNull { it.since }?.let { Log.i(tag, "place : ${it.cid} part"); drop(it.cid) }
        room.keys.retainAll(linked); offers.entries.removeAll { now - it.value.at > 20_000 || it.key !in linked }
        if (refused.size > 2000) refused.clear()
        if (!powered() || linked.isEmpty()) return
        prepare(linked, now)
        for (c in rows.values.sortedBy { it.size }) {
            if (c.state != Carry.SOURCE && c.state != Carry.HELD) continue
            if (c.hop >= Carry.MAX_HOPS || c.moveTo.isNotEmpty()) continue
            val move = c.budget <= 0
            if (move && (c.state != Carry.HELD || now - c.since < handoverMs)) continue
            if (offers.values.any { it.cid == c.cid }) continue
            // Un porteur à la fois : tant qu'un voisin relié est en train de le prendre, on attend.
            if (c.given.any { it in linked && !lib.peerHas(it, c.cid) && now - (givenAt["$it|${c.cid}"] ?: 0L) < 30 * 60_000L }) continue
            if (c.state == Carry.SOURCE && lib.waiting(c.cid).let { w -> w.isEmpty() || w.any { it in linked } }) continue
            val p = linked.firstOrNull { p -> (room[p] ?: 0L) >= c.cipherSize && p !in c.given && !offers.containsKey(p) && !lib.peerHas(p, c.cid) && !lib.isMember(c.cid, p) && (refused["$p|${c.cid}"] ?: 0L) < now } ?: continue
            val share = if (move) 0 else Carry.share(c.budget)
            offers[p] = Offer(c.cid, share, move, now)
            lib.send(p, JSONObject().put("c", "cof").put("id", c.cid).put("j", c.card()).put("b", share).put("h", c.hop + 1).put("x", c.until - now))
        }
    }

    /** Un de mes gros fichiers attend un destinataire absent, et un voisin peut le porter : je prépare ses empreintes chiffrées (une fois). */
    private fun prepare(linked: Set<String>, now: Long) {
        if (building) return
        val f = lib.outgoing().firstOrNull { f ->
            rows[f.cid] == null && now - f.added in 0..Carry.LIFE && f.size > ChatFile.INLINE_MAX &&
                lib.waiting(f.cid).let { w -> w.isNotEmpty() && w.none { it in linked } } && linked.any { p -> (room[p] ?: 0L) >= f.size + ChatFile.piecesFor(f.size) * Carry.OVERHEAD.toLong() && !lib.isMember(f.cid, p) }
        } ?: return
        building = true
        scope.launch { try { build(f) } catch (e: Exception) { Log.w(tag, "préparation", e) } finally { building = false } }
    }
    fun build(f: ChatFile): Carry? {
        val list = Carry.seal(f.key, f.cid, "hl", lib.hashes(f.cid) ?: return null)
        val h = java.io.ByteArrayOutputStream(f.pieces * 32)
        for (i in 0 until f.pieces) h.write(Crypto.sha256(Carry.seal(f.key, f.cid, i.toString(), lib.plainPiece(f.cid, i) ?: return null)))
        hashFile(f.cid).writeBytes(h.toByteArray()); listFile(f.cid).writeBytes(list)
        val dones = lib.targets(f).take(256).map { Carry.receiptHash(Carry.receipt(f.key, f.cid, it)) }
        if (dones.isEmpty()) return null
        return Carry(f.cid, f.size, f.pieceSize, Hex.enc(Crypto.sha256(h.toByteArray())), Hex.enc(Crypto.sha256(list)), dones, 0, Carry.MAX_CARRIERS, f.added + Carry.LIFE, System.currentTimeMillis(), Carry.SOURCE).also { put(it) }
    }

    // =============== échanges ===============
    /** Un voisin me demande de porter un fichier. */
    @Synchronized fun onOffer(from: String, h: JSONObject) {
        val now = System.currentTimeMillis(); val id = h.optString("id")
        fun no(why: String) { lib.send(from, JSONObject().put("c", "cno").put("id", id).put("why", why)) }
        val c = Carry.read(h.optJSONObject("j") ?: return no("fiche"), h.optInt("h"), h.optInt("b", -1), h.optLong("x"), now) ?: return no("fiche")
        if (c.cid != id) return no("fiche")
        // Déjà porté une fois (même effacé depuis), ou c'est un fichier de mes discussions : pas deux fois.
        if (rows[id] != null || lib.isChat(id) || db.local(id) != null) return no("deja")
        if (delivered(c)) { lib.send(from, JSONObject().put("c", "cdn"), db.receipts().filter { it.first == id }.fold(ByteArray(0)) { a, (x, r) -> a + Hex.dec(x) + r }); return no("arrive") }
        if (!powered()) return no("batterie")
        if (rows.values.count { it.state == Carry.GETTING } >= 3) return no("occupe")
        val out = Carry.evict(rows.values.filter { it.holding }.map { Triple(it.cid, it.since, it.cipherSize) }, c.cipherSize, quota(), free(), KEEP_FREE) ?: return no("place")
        out.forEach { drop(it) }
        put(c)
        lib.startCarry(c, partFile(id).absolutePath)
        lib.send(from, JSONObject().put("c", "cok").put("id", id))
    }
    @Synchronized fun onAccepted(from: String, id: String) {
        val o = offers.remove(from)?.takeIf { it.cid == id } ?: return
        val c = rows[id] ?: return
        givenAt["$from|$id"] = System.currentTimeMillis()
        put(if (o.move) c.copy(given = c.given + from, moveTo = from) else c.copy(given = c.given + from, budget = (c.budget - 1 - o.share).coerceAtLeast(0)))
        db.bump()
        lib.announceHaveSoon()
    }
    fun onRefused(from: String, id: String, why: String) {
        if (offers[from]?.cid == id) offers.remove(from)
        refused["$from|$id"] = System.currentTimeMillis() + if (why == "occupe" || why == "place" || why == "batterie") 5 * 60_000L else 24 * 3600_000L
    }
    /** Tous les morceaux sont là et vérifiés. */
    fun onComplete(cid: String) { rows[cid]?.let { put(it.copy(state = Carry.HELD, since = System.currentTimeMillis())) } }
    /** Ce voisin a le fichier en entier : si je lui passais ma place, ma copie s'en va. */
    fun onPeerComplete(peer: String, cid: String) { rows[cid]?.let { if (it.moveTo == peer && it.state == Carry.HELD) drop(cid) } }

    // ---------- reçus ----------
    private fun delivered(c: Carry) = c.dones.all { "${c.cid}|$it" in receipts }
    /** Reçus arrivés d'un voisin (16 octets de contenu + 32 de reçu, à la suite) : retenus, transmis, et appliqués. */
    fun onReceipts(from: String?, bin: ByteArray) {
        val fresh = java.io.ByteArrayOutputStream()
        for (k in 0 until minOf(bin.size / 48, 1000)) {
            val cid = Hex.enc(bin.copyOfRange(k * 48, k * 48 + 16)); val r = bin.copyOfRange(k * 48 + 16, k * 48 + 48)
            if (!receipts.add("$cid|" + Carry.receiptHash(r))) continue
            db.saveReceipt(cid, r); fresh.write(bin, k * 48, 48)
            lib.onReceipt(cid, r)
            rows[cid]?.let { if (it.state != Carry.GONE && delivered(it)) drop(cid) }
        }
        if (fresh.size() > 0) lib.spreadReceipts(fresh.toByteArray(), from)
    }
    /** J'ai reçu un fichier de discussion en entier : mon reçu part vers les porteurs et l'expéditeur. */
    fun arrived(f: ChatFile, me: String) = onReceipts(null, Hex.dec(f.cid) + Carry.receipt(f.key, f.cid, me))
    /** Derniers reçus connus, donnés à un voisin qui apparaît. */
    fun recent(): ByteArray = db.receipts().take(200).fold(java.io.ByteArrayOutputStream()) { o, (c, r) -> o.write(Hex.dec(c)); o.write(r); o }.toByteArray()

    // ---------- fin ----------
    private fun clean(cid: String) { hashFile(cid).delete(); listFile(cid).delete(); partFile(cid).delete() }
    /** Ce téléphone ne le porte plus (arrivé, trop vieux, ou plus de place). On se souvient de lui pour ne pas le reprendre. */
    @Synchronized fun drop(cid: String) {
        val c = rows[cid] ?: return
        if (c.holding) { lib.stopCarry(cid); db.removeLocal(cid) }
        clean(cid); put(c.copy(state = Carry.GONE)); lib.announceHaveSoon()
    }
    /** Mon message a été supprimé : je ne propose plus son fichier. */
    fun forget(cid: String) { if (rows[cid]?.state == Carry.SOURCE) { clean(cid); rows.remove(cid); db.removeCarry(cid) } }

    /**
     * Le fichier que je portais était pour moi (le message arrive après lui) : je l'ouvre avec la clé du message.
     * Rend la réception à reprendre, avec les morceaux déjà bons, ou null si rien n'est récupérable.
     */
    @Synchronized fun adopt(f: ChatFile, target: File): Pair<ByteArray, ByteArray>? {
        val c = rows[f.cid]?.takeIf { it.holding } ?: return null
        val l = db.local(f.cid); lib.stopCarry(f.cid)
        val bits = (db.local(f.cid) ?: l)?.let { x -> if (x.complete) ByteArray((f.pieces + 7) / 8) { -1 } else x.bits } ?: ByteArray(0)
        rows[f.cid] = c.copy(state = Carry.GONE); db.saveCarry(rows[f.cid]!!); db.removeLocal(f.cid)
        try {
            val src = File(l?.path ?: return null)
            val list = try { Crypto.aesDecrypt(f.key, listFile(f.cid).readBytes(), "${f.cid}|hl".toByteArray()) } catch (e: Exception) { null } ?: return null
            if (ChatFile.idOf(f.key, list) != f.cid || list.size != f.pieces * 32 || dir.usableSpace < f.size + 300_000_000L) return null
            val good = ByteArray((f.pieces + 7) / 8)
            java.io.RandomAccessFile(src, "r").use { r -> java.io.RandomAccessFile(target, "rw").use { o ->
                o.setLength(f.size)
                val ps = f.pieceSize + Carry.OVERHEAD
                for (i in 0 until f.pieces) {
                    if (i / 8 >= bits.size || (bits[i / 8].toInt() and (1 shl (i % 8))) == 0) continue
                    val n = if (i == f.pieces - 1) (c.cipherSize - i.toLong() * ps).toInt() else ps
                    val b = ByteArray(n); r.seek(i.toLong() * ps); r.readFully(b)
                    val p = Crypto.aesDecrypt(f.key, b, "${f.cid}|$i".toByteArray()) ?: continue
                    if (!Crypto.sha256(p).contentEquals(list.copyOfRange(i * 32, i * 32 + 32))) continue
                    o.seek(i.toLong() * f.pieceSize); o.write(p); good[i / 8] = (good[i / 8].toInt() or (1 shl (i % 8))).toByte()
                }
            } }
            return good to list
        } catch (e: Exception) { Log.w(tag, "ouverture du fichier porté", e); return null } finally { clean(f.cid) }
    }

    companion object {
        /** Place que Proximo ne prend jamais avec les fichiers des autres. */
        const val KEEP_FREE = 2_000_000_000L
    }
}
