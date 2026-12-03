package fr.proximo.app.library

import android.content.Context
import fr.proximo.app.core.B64
import fr.proximo.app.core.Crypto
import fr.proximo.app.core.Hex
import fr.proximo.app.core.Identity
import org.json.JSONArray
import org.json.JSONObject

/** Une petite annonce (je donne, je cherche, j'échange…). */
data class LAd(val id: String, val author: String, val authorName: String, val cat: String, val title: String, val text: String, val contact: String,
               val photo: ByteArray?, val time: Long, val until: Long, val deleted: Boolean)
/** Un point de la carte partagée (eau, soins, abri, danger…). */
data class LPoi(val id: String, val author: String, val authorName: String, val cat: String, val name: String, val text: String,
                val lat: Double, val lon: Double, val time: Long, val until: Long, val deleted: Boolean)
/** Les compétences d'une personne. */
data class LSkill(val id: String, val author: String, val authorName: String, val cats: List<String>, val text: String, val contact: String, val time: Long)

/**
 * Le quartier : petites annonces, carte partagée et annuaire des compétences.
 * Comme les Pages : chaque fiche est signée par son auteur, circule de voisin en voisin avec la Bibliothèque,
 * une modification remplace l'ancienne version, et la modération est la même.
 * Annonces et points de carte ont une date de fin : passé cette date, ils disparaissent de tous les téléphones.
 */
class Quartier(private val ctx: Context, private val lib: Library) {
    private val me = Identity.get(ctx)
    val myId: String get() = me.id

    private data class Snapshot(val ads: List<LAd>, val pois: List<LPoi>, val skills: List<LSkill>)
    @Volatile private var snap: Snapshot? = null
    @Volatile private var snapTick = -1L
    private val parsed = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private val KINDS = setOf("ad", "poi", "skill")

    @Synchronized private fun all(): Snapshot {
        val t = lib.db.recordTick
        snap?.let { if (t == snapTick) return it }
        val heads = lib.db.heads().filter { it.kind in KINDS }
        parsed.keys.retainAll(heads.map { it.id }.toSet())
        val ads = ArrayList<LAd>(); val pois = ArrayList<LPoi>(); val skills = ArrayList<LSkill>()
        for (h in heads) {
            val o = parsed[h.id] ?: lib.db.record(h.id)?.let { r -> parse(r) }?.also { parsed[h.id] = it } ?: continue
            when (o) { is LAd -> ads.add(o); is LPoi -> pois.add(o); is LSkill -> skills.add(o) }
        }
        return Snapshot(ads.sortedByDescending { it.time }, pois.sortedByDescending { it.time }, skills.sortedBy { it.authorName.lowercase() }).also { snap = it; snapTick = t }
    }

    private fun parse(r: LibRecord): Any? = try {
        val d = LibRecords.data(r)
        when (r.kind) {
            "ad" -> LAd(d.getString("id"), r.author, d.optString("an", "?"), d.optString("c"), d.optString("n"), d.optString("tx"), d.optString("ct"),
                d.optString("ph").takeIf { it.isNotBlank() }?.let { runCatching { B64.dec(it) }.getOrNull() }, r.time, d.optLong("x"), d.optBoolean("del"))
            "poi" -> LPoi(d.getString("id"), r.author, d.optString("an", "?"), d.optString("c"), d.optString("n"), d.optString("tx"), d.getDouble("la"), d.getDouble("lo"), r.time, d.optLong("x"), d.optBoolean("del"))
            "skill" -> LSkill(d.getString("sk"), r.author, d.optString("an", "?"), d.optJSONArray("l")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(), d.optString("tx"), d.optString("ct"), r.time)
            else -> null
        }
    } catch (e: Exception) { null }

    private fun visible(author: String, subject: String, m: ModState) = !m.isBanned(author) && !m.isHidden(subject)

    /** Annonces en cours, les plus récentes d'abord. */
    fun ads(): List<LAd> { val m = lib.mod(); val now = System.currentTimeMillis(); return all().ads.filter { !it.deleted && it.until > now && visible(it.author, it.id, m) } }
    /** Points de carte en cours. */
    fun pois(): List<LPoi> { val m = lib.mod(); val now = System.currentTimeMillis(); return all().pois.filter { !it.deleted && it.until > now && visible(it.author, it.id, m) } }
    /** Personnes qui ont déclaré au moins une compétence. */
    fun skills(): List<LSkill> { val m = lib.mod(); return all().skills.filter { it.cats.isNotEmpty() && visible(it.author, it.id, m) } }
    fun mySkill(): LSkill? = all().skills.firstOrNull { it.author == me.id }

    /** Ce que décrit un identifiant (pour l'écran Modération). */
    fun describe(id: String): Pair<String, String>? {
        val s = all()
        s.ads.firstOrNull { it.id == id }?.let { return (if (it.deleted) "Annonce de ${it.authorName} (supprimée par son auteur)" else "Annonce de ${it.authorName} : ${it.title} — ${it.text.take(120)}") to "" }
        s.pois.firstOrNull { it.id == id }?.let { return (if (it.deleted) "Point de carte de ${it.authorName} (supprimé par son auteur)" else "Point de carte de ${it.authorName} : ${it.name} — ${it.text.take(120)}") to "" }
        s.skills.firstOrNull { it.id == id }?.let { return "Compétences de ${it.authorName} : ${it.text.take(160)}" to "" }
        return null
    }

    // ---------- écriture ----------
    @Volatile private var lastT = 0L
    private fun sign(kind: String, d: JSONObject, t: Long): Boolean {
        val r = LibRecords.make(kind, d.put("a", me.id).put("an", me.name).put("t", t), me.sigPriv, me.sigPub)
        // Même contrôle que chez les voisins : une fiche qu'ils refuseraient n'est pas publiée (photo trop lourde, date du
        // téléphone fausse…). Le « false » remonte jusqu'à l'écran, qui le dit.
        if (LibRecords.verify(r.json, System.currentTimeMillis()) == null) return false
        return lib.publish(r)
    }
    @Synchronized private fun stamp(): Long = maxOf(System.currentTimeMillis(), lastT + 1).also { lastT = it }
    /** Heure d'une nouvelle version d'une fiche à moi : après la version d'avant, même si l'horloge du téléphone a reculé. */
    private fun stamp(kind: String, subject: String): Long = lib.nextTime(kind, subject, stamp())
    private fun newId() = Hex.enc(Crypto.random(16))

    /** Publie une annonce pour `days` jours. Rend son identifiant, ou null. */
    fun saveAd(cat: String, title: String, text: String, contact: String, photo: ByteArray?, days: Int): String? {
        if (title.isBlank() || LibRecords.AD_CATS.none { it.first == cat }) return null
        val t = stamp(); val id = newId()
        val d = JSONObject().put("id", id).put("c", cat).put("n", title.trim().take(100)).put("tx", text.trim().take(1500)).put("ct", contact.trim().take(200)).put("x", t + days.coerceIn(1, LibRecords.AD_MAX_DAYS) * DAY)
        if (photo != null) d.put("ph", B64.enc(photo))
        return if (sign("ad", d, t)) id else null
    }
    /** Retire mon annonce partout (la fiche vide remplace l'annonce jusqu'à sa date de fin). */
    fun deleteAd(a: LAd): Boolean { if (a.author != me.id) return false; val t = stamp("ad", a.id); return sign("ad", JSONObject().put("id", a.id).put("c", a.cat).put("del", true).put("x", maxOf(a.until, t + DAY)), t) }

    /** Pose un point sur la carte pour `days` jours. */
    fun savePoi(cat: String, name: String, text: String, lat: Double, lon: Double, days: Int): String? {
        if (name.isBlank() || LibRecords.POI_CATS.none { it.first == cat } || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val t = stamp(); val id = newId()
        // 5 décimales : environ un mètre, bien assez pour retrouver un endroit.
        val d = JSONObject().put("id", id).put("c", cat).put("n", name.trim().take(80)).put("tx", text.trim().take(400)).put("la", Math.round(lat * 1e5) / 1e5).put("lo", Math.round(lon * 1e5) / 1e5)
            .put("x", t + days.coerceIn(1, LibRecords.POI_MAX_DAYS) * DAY)
        return if (sign("poi", d, t)) id else null
    }
    fun deletePoi(p: LPoi): Boolean { if (p.author != me.id) return false; val t = stamp("poi", p.id)
        return sign("poi", JSONObject().put("id", p.id).put("c", p.cat).put("la", p.lat).put("lo", p.lon).put("del", true).put("x", maxOf(p.until, t + DAY)), t) }

    /** Mes compétences (liste vide = je me retire de l'annuaire). */
    fun saveSkills(cats: List<String>, text: String, contact: String): Boolean {
        val l = JSONArray(); cats.distinct().filter { c -> LibRecords.SKILL_CATS.any { it.first == c } }.forEach { l.put(it) }
        return sign("skill", JSONObject().put("sk", LibRecords.skillIdOf(me.id)).put("l", l).put("tx", if (l.length() == 0) "" else text.trim().take(400)).put("ct", if (l.length() == 0) "" else contact.trim().take(200)), stamp("skill", LibRecords.skillIdOf(me.id)))
    }

    /** Ménage : les annonces et les points dont la date de fin est passée depuis un jour sont effacés de ce téléphone. */
    fun purgeExpired() {
        val limit = System.currentTimeMillis() - DAY; val s = all()
        val dead = s.ads.filter { it.until < limit }.map { it.id }.toSet() + s.pois.filter { it.until < limit }.map { it.id }.toSet()
        if (dead.isEmpty()) return
        lib.db.heads().filter { (it.kind == "ad" || it.kind == "poi") && it.subject in dead }.forEach { lib.db.removeRecord(it.id) }
    }

    companion object { private const val DAY = 24 * 3600_000L }
}
