package fr.proximo.app.library

import fr.proximo.app.core.B64
import fr.proximo.app.core.Crypto
import fr.proximo.app.core.Hex
import fr.proximo.app.core.Identity
import org.json.JSONObject

/** Catégories de la Bibliothèque (code court -> libellé). */
object LibCat {
    val ALL = listOf("film" to "Films", "serie" to "Séries", "musique" to "Musique", "revue" to "Revues", "livre" to "Livres", "cours" to "Cours", "appli" to "Applis", "autre" to "Autres")
    /** Sous-titres d'un film ou d'un épisode : rangés sous la vidéo, pas dans la liste principale. */
    const val SUB = "soustitre"
    /** Type d'une appli Android à installer (fichier .apk). */
    const val APK_MIME = "application/vnd.android.package-archive"
    fun label(c: String): String = if (c == SUB) "Sous-titres" else ALL.firstOrNull { it.first == c }?.second ?: "Autres"
    fun emoji(c: String): String = when (c) {
        SUB -> "💬" "film" -> "🎬"; "serie" -> "📺"; "musique" -> "🎵"; "revue" -> "📰"; "livre" -> "📚"; "cours" -> "🎓"; "appli" -> "📱"; else -> "📁" }
    /** Catégorie devinée d'après le type du fichier (modifiable avant de partager). */
    fun guess(mime: String?, name: String): String {
        val m = mime ?: ""; val n = name.lowercase()
        return when {
            m == APK_MIME || n.endsWith(".apk") -> "appli"
            m.startsWith("video/") -> "film"
            m.startsWith("audio/") -> "musique"
            m == "application/pdf" || n.endsWith(".pdf") || n.endsWith(".cbz") || n.endsWith(".cbr") -> "revue"
            m == "application/epub+zip" || n.endsWith(".epub") || n.endsWith(".mobi") -> "livre"
            else -> "autre"
        }
    }
}

/** Raisons proposées pour un signalement. */
object LibReasons {
    val ALL = listOf("Choquant ou violent", "Piratage (film, musique… du commerce)", "Arnaque ou faux contenu", "Autre")
}

/** Portée d'un partage : tout le monde, mes contacts seulement, ou rien que moi. */
object LibScope {
    const val ALL = "all"; const val CONTACTS = "c"; const val PRIVATE = "p"
    fun label(s: String) = when (s) { CONTACTS -> "Mes contacts"; PRIVATE -> "Privé (rien que moi)"; else -> "Tout le monde" }
}

/** Un fichier de la Bibliothèque, lu depuis sa fiche signée. */
data class LibItem(
    val recordId: String,
    /** Identifiant du contenu : empreinte de la liste des morceaux (deux fichiers identiques ont le même). */
    val cid: String,
    val title: String,
    val cat: String,
    val size: Long,
    val pieceSize: Int,
    val pieces: Int,
    val mime: String,
    val fileName: String,
    val desc: String,
    val author: String,
    val authorName: String,
    val time: Long,
    val scope: String,
    val thumb: ByteArray?,
    /** Sous-titres : identifiant de la vidéo qu'ils accompagnent (null pour un fichier normal). */
    val forCid: String? = null,
    /** Langue des sous-titres (« Français », « Türkçe »…). */
    val lang: String = "",
) {
    val isVideo get() = mime.startsWith("video/")
    val isAudio get() = mime.startsWith("audio/")
    /** Assez petit pour passer aussi en Bluetooth (sinon : Wi-Fi direct seulement). */
    val bleOk get() = size <= Library.BLE_MAX_BYTES
    /** Une appli Android à installer (Organic Maps…). */
    val isApk get() = mime == LibCat.APK_MIME || fileName.lowercase().endsWith(".apk")
    val ext: String get() = fileName.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.take(6).ifBlank { "bin" }
}

/** Fabrication et vérification des fiches signées. */
object LibRecords {
    private const val PREFIX = "proximo-lib-v1|"
    /** Clé publique du super admin (Ismail Ersevik). Seule la clé privée correspondante peut nommer des modérateurs. */
    const val ADMIN_PUB_B64 = "cwKDd9GdNf2at1KjvxlKe9ybW9a_0G-vzj1sXaeZpsY"
    val ADMIN_PUB: ByteArray by lazy { B64.dec(ADMIN_PUB_B64) }
    val ADMIN_ID: String by lazy { Identity.idOf(ADMIN_PUB) }

    fun signedBytes(kind: String, data: String) = (PREFIX + kind + "|" + data).toByteArray()
    fun idOf(kind: String, data: String, sig: ByteArray) = Hex.enc(Crypto.sha256(signedBytes(kind, data), sig).copyOfRange(0, 16))

    /** Fabrique une fiche signée avec cette clé. */
    fun make(kind: String, data: JSONObject, priv: ByteArray, pub: ByteArray): LibRecord {
        val d = data.toString()
        val sig = Crypto.sign(priv, signedBytes(kind, d))
        val json = JSONObject().put("k", kind).put("d", d).put("pk", B64.enc(pub)).put("s", B64.enc(sig)).toString()
        return LibRecord(idOf(kind, d, sig), kind, subjectOf(kind, data), data.optString("by", data.optString("a")), data.optLong("t"), json, if (kind == "item") data.optString("sc", LibScope.ALL) else "")
    }

    private fun subjectOf(kind: String, d: JSONObject) = when (kind) { "item", "del" -> d.optString("cid"); "rep" -> d.optString("c"); "page" -> d.optString("pg"); "post", "com", "ad", "poi" -> d.optString("id"); "skill" -> d.optString("sk"); else -> d.optString("s") }
    /** Identifiant de la page d'un téléphone (une page par personne, comme un Skyblog). */
    fun pageIdOf(authorId: String): String = Hex.enc(Crypto.sha256("proximo-page|$authorId".toByteArray()).copyOfRange(0, 16))
    /** Les fiches qui ont des versions : seule la plus récente de chaque auteur compte. */
    val VERSIONED = setOf("page", "post", "com", "ad", "poi", "skill")
    /** Identifiant de la fiche « compétences » d'un téléphone (une par personne). */
    fun skillIdOf(authorId: String): String = Hex.enc(Crypto.sha256("proximo-skill|$authorId".toByteArray()).copyOfRange(0, 16))
    /** Petites annonces. */
    val AD_CATS = listOf("donne" to "Je donne", "cherche" to "Je cherche", "echange" to "J'échange", "vends" to "Je vends", "service" to "Coup de main")
    /** Points de la carte partagée. */
    val POI_CATS = listOf("eau" to "Eau", "nourriture" to "Nourriture", "soins" to "Soins", "abri" to "Abri", "courant" to "Courant, recharge", "rdv" to "Point de rendez-vous", "danger" to "Danger", "autre" to "Autre")
    /** Annuaire des compétences. */
    val SKILL_CATS = listOf("sante" to "Santé, premiers secours", "elec" to "Électricité", "plomberie" to "Plomberie, eau", "meca" to "Mécanique", "batiment" to "Bâtiment, bricolage", "cuisine" to "Cuisine, conserves",
        "jardin" to "Jardin, potager", "radio" to "Radio, informatique", "enfants" to "Garde d'enfants, école", "langues" to "Langues, traduction", "transport" to "Transport, véhicule", "couture" to "Couture, réparation", "autre" to "Autre")
    const val AD_MAX_DAYS = 30; const val POI_MAX_DAYS = 90
    private const val DAY = 24 * 3600_000L
    val PAGE_CATS = listOf("services" to "Services", "troc" to "Troc et dons", "infos" to "Infos du quartier", "asso" to "Associations", "boutique" to "Boutiques", "blog" to "Blogs")
    private fun photosOk(a: org.json.JSONArray?, max: Int) = a == null || (a.length() <= max && (0 until a.length()).all { a.optString(it).length in 1..70_000 })

    /**
     * Vérifie une fiche reçue : signature, auteur = empreinte de la clé jointe, champs attendus et tailles raisonnables.
     * Rend null si quelque chose ne va pas. (L'autorité d'un modérateur est vérifiée à part, dans [ModState].)
     */
    fun verify(json: String, now: Long): LibRecord? = try {
        if (json.length > 260_000) null else {
            val o = JSONObject(json)
            val kind = o.getString("k"); val d = o.getString("d")
            if (kind !in VERSIONED && json.length > 24_000) throw IllegalArgumentException("trop gros")
            val pub = B64.dec(o.getString("pk")); val sig = B64.dec(o.getString("s"))
            val data = JSONObject(d)
            val signer = Identity.idOf(pub)
            val t = data.optLong("t")
            val ok = pub.size == 32 && sig.size == 64 && t > 0 && t < now + 24 * 3600_000L && Crypto.verify(pub, signedBytes(kind, d), sig) && when (kind) {
                "item" -> data.optString("a") == signer && HEX32.matches(data.optString("cid")) && data.optLong("s") > 0 && data.optInt("np") > 0 &&
                    data.optInt("p") in 16_384..4_194_304 && data.optInt("np").toLong() == (data.optLong("s") + data.optInt("p") - 1) / data.optInt("p") &&
                    data.optString("n").isNotBlank() && data.optString("n").length <= 120 && data.optString("ds").length <= 600 && data.optString("sc", LibScope.ALL) != LibScope.PRIVATE &&
                    // Sous-titres : rattachés à une vidéo, et petits.
                    (!data.has("for") || (HEX32.matches(data.optString("for")) && data.optLong("s") <= Library.SUB_MAX_BYTES))
                "rep" -> data.optString("by") == signer && HEX32.matches(data.optString("c")) && data.optString("r").length <= 200
                // Retrait : l'auteur d'un fichier le retire de la Bibliothèque (ceux qui l'ont déjà en entier le gardent).
                "del" -> data.optString("a") == signer && HEX32.matches(data.optString("cid"))
                // Pages (Skyblog du quartier) : une page par téléphone, des articles et des commentaires, tous signés par leur auteur.
                "page" -> data.optString("a") == signer && data.optString("pg") == pageIdOf(signer) && data.optString("n").length in 1..80 &&
                    data.optString("ds").length <= 3000 && data.optString("ct").length <= 300 && data.optString("li").length <= 120 &&
                    PAGE_CATS.any { it.first == data.optString("c") } && (data.optString("cv").length <= 70_000)
                "post" -> data.optString("a") == signer && HEX32.matches(data.optString("id")) && data.optString("pg") == pageIdOf(signer) &&
                    data.optString("n").length <= 120 && data.optString("tx").length <= 6000 && photosOk(data.optJSONArray("ph"), 3)
                "com" -> data.optString("a") == signer && HEX32.matches(data.optString("id")) && HEX32.matches(data.optString("po")) && data.optString("tx").length <= 600
                // Quartier : annonces et points de carte (avec une date de fin), compétences (une fiche par personne).
                "ad" -> data.optString("a") == signer && HEX32.matches(data.optString("id")) && AD_CATS.any { it.first == data.optString("c") } && data.optString("n").length <= 100 &&
                    data.optString("tx").length <= 1500 && data.optString("ct").length <= 200 && data.optString("ph").length <= 70_000 &&
                    data.optLong("x") > t && data.optLong("x") <= t + AD_MAX_DAYS * DAY + 3600_000L && data.optLong("x") > now - DAY
                "poi" -> data.optString("a") == signer && HEX32.matches(data.optString("id")) && POI_CATS.any { it.first == data.optString("c") } && data.optString("n").length <= 80 &&
                    data.optString("tx").length <= 400 && data.optDouble("la", 999.0) in -90.0..90.0 && data.optDouble("lo", 999.0) in -180.0..180.0 &&
                    data.optLong("x") > t && data.optLong("x") <= t + POI_MAX_DAYS * DAY + 3600_000L && data.optLong("x") > now - DAY
                "skill" -> data.optString("a") == signer && data.optString("sk") == skillIdOf(signer) && data.optString("tx").length <= 400 && data.optString("ct").length <= 200 &&
                    (data.optJSONArray("l")?.let { a -> a.length() <= 13 && (0 until a.length()).all { i -> SKILL_CATS.any { it.first == a.optString(i) } } } ?: false)
                "mod" -> data.optString("by") == signer && data.optString("a") in ACTIONS && data.optString("s").isNotBlank() &&
                    (data.optString("a") !in ADMIN_ONLY || pub.contentEquals(ADMIN_PUB)) &&
                    // Nomination : la clé du modérateur est jointe, et son empreinte doit être l'identifiant nommé.
                    (data.optString("a") != "mod+" || runCatching { Identity.idOf(B64.dec(data.optString("mp"))) == data.optString("s") }.getOrDefault(false))
                else -> false
            }
            if (!ok) null else LibRecord(idOf(kind, d, sig), kind, subjectOf(kind, data), signer, t, json, if (kind == "item") data.optString("sc", LibScope.ALL) else "")
        }
    } catch (e: Exception) { null }

    fun data(r: LibRecord): JSONObject = try { JSONObject(JSONObject(r.json).getString("d")) } catch (e: Exception) { JSONObject() }

    fun item(r: LibRecord): LibItem? = try {
        val d = data(r)
        LibItem(r.id, d.getString("cid"), d.getString("n"), d.optString("c", "autre"), d.getLong("s"), d.getInt("p"), d.getInt("np"), d.optString("m", "application/octet-stream"),
            d.optString("f", "fichier"), d.optString("ds"), d.getString("a"), d.optString("an", "?"), d.getLong("t"), d.optString("sc", LibScope.ALL),
            d.optString("th").takeIf { it.isNotBlank() }?.let { runCatching { B64.dec(it) }.getOrNull() },
            d.optString("for").takeIf { HEX32.matches(it) }, d.optString("lg").take(30))
    } catch (e: Exception) { null }

    val HEX32 = Regex("^[0-9a-f]{32}$")
    val ACTIONS = setOf("hide", "unhide", "ban", "unban", "dismiss", "mod+", "mod-")
    val ADMIN_ONLY = setOf("mod+", "mod-")
}

/** Un modérateur et ses périodes de mandat. */
data class Moderator(val id: String, val name: String, val since: Long, val until: Long?)

/** Un signalement en attente, regroupé par fichier. */
data class PendingReport(val cid: String, val reasons: List<Pair<String, String>>, val last: Long)

/**
 * État de la modération, recalculé à partir des fiches « mod » et « rep ».
 * La décision la plus récente l'emporte, pour chaque fichier et chaque téléphone.
 * Une décision ne compte que si elle vient du super admin, ou d'un modérateur encore en fonction aujourd'hui.
 * L'heure d'une fiche est écrite par celui qui la signe : un modérateur renvoyé pourrait la reculer pour faire croire
 * qu'une décision date de son mandat. Règle simple et sûre : dès que le super admin renvoie un modérateur, TOUTES les
 * décisions de ce modérateur sont ignorées (masquages et blocages compris) ; au super admin ou à un autre modérateur
 * de refaire celles qu'il veut garder. S'il est renommé plus tard, seules ses décisions d'après la nouvelle nomination comptent.
 */
class ModState(mods: List<LibRecord>, reports: List<LibRecord>) {
    private val intervals = HashMap<String, MutableList<LongArray>>() // id -> [début, fin (Long.MAX = en cours)]
    private val names = HashMap<String, String>()
    val hidden = HashMap<String, Pair<Long, String>>()   // cid -> (heure, raison)
    val banned = HashMap<String, Pair<Long, String>>()   // téléphone -> (heure, nom)
    private val dismissed = HashMap<String, Long>()
    val pending: List<PendingReport>

    init {
        val sorted = mods.sortedBy { it.time }
        for (r in sorted) {
            val d = LibRecords.data(r); val a = d.optString("a"); val s = d.optString("s")
            if (r.author != LibRecords.ADMIN_ID) continue
            when (a) {
                "mod+" -> { val l = intervals.getOrPut(s) { ArrayList() }; if (l.none { it[1] == Long.MAX_VALUE }) l.add(longArrayOf(r.time, Long.MAX_VALUE)); names[s] = d.optString("sn", names[s] ?: "Modérateur") }
                "mod-" -> intervals[s]?.forEach { if (it[1] == Long.MAX_VALUE) it[1] = r.time }
            }
        }
        val lastHide = HashMap<String, Long>(); val lastBan = HashMap<String, Long>()
        for (r in sorted) {
            val d = LibRecords.data(r); val a = d.optString("a"); val s = d.optString("s")
            if (a in LibRecords.ADMIN_ONLY || !authority(r.author, r.time)) continue
            when (a) {
                "hide", "unhide" -> if (r.time >= (lastHide[s] ?: 0L)) { lastHide[s] = r.time; if (a == "hide") hidden[s] = r.time to d.optString("r") else hidden.remove(s) }
                "ban", "unban" -> if (r.time >= (lastBan[s] ?: 0L)) { lastBan[s] = r.time; if (a == "ban") banned[s] = r.time to d.optString("sn", "?") else banned.remove(s) }
                "dismiss" -> if (r.time > (dismissed[s] ?: 0L)) dismissed[s] = r.time
            }
        }
        pending = reports.filter { it.subject !in hidden && it.time > (dismissed[it.subject] ?: 0L) }
            .groupBy { it.subject }
            .map { (cid, l) -> PendingReport(cid, l.sortedByDescending { it.time }.map { val d = LibRecords.data(it); d.optString("n", "?") to d.optString("r") }, l.maxOf { it.time }) }
            .sortedByDescending { it.last }
    }

    /** Le super admin, ou un modérateur encore en fonction, pour une décision prise depuis sa nomination en cours. */
    fun authority(id: String, t: Long): Boolean = id == LibRecords.ADMIN_ID || intervals[id]?.any { it[1] == Long.MAX_VALUE && t >= it[0] } == true
    /** A été modérateur, et le super admin l'a renvoyé. */
    fun isRevoked(id: String): Boolean = intervals[id]?.let { l -> l.isNotEmpty() && l.none { it[1] == Long.MAX_VALUE } } == true
    fun isModerator(id: String): Boolean = intervals[id]?.any { it[1] == Long.MAX_VALUE } == true
    fun moderators(): List<Moderator> = intervals.mapNotNull { (id, l) -> l.lastOrNull()?.let { Moderator(id, names[id] ?: "Modérateur", it[0], it[1].takeIf { e -> e != Long.MAX_VALUE }) } }
        .filter { it.until == null }.sortedBy { it.name.lowercase() }
    fun isHidden(cid: String) = cid in hidden
    fun isBanned(id: String) = id in banned
}
