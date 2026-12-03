package fr.proximo.app.library

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import fr.proximo.app.core.B64
import fr.proximo.app.core.Crypto
import fr.proximo.app.core.Hex
import fr.proximo.app.core.Identity
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Une page du quartier (une par personne). */
data class LPage(val id: String, val author: String, val authorName: String, val title: String, val cat: String, val desc: String,
                 val contact: String, val place: String, val cover: ByteArray?, val time: Long, val recordId: String)
/** Un article d'une page. */
data class LPost(val id: String, val pageId: String, val author: String, val authorName: String, val title: String, val text: String,
                 val photos: List<ByteArray>, val time: Long, val deleted: Boolean, val recordId: String)
/** Un commentaire sous un article. */
data class LComment(val id: String, val postId: String, val author: String, val authorName: String, val text: String, val time: Long, val deleted: Boolean)

/**
 * Pages du quartier, comme les Skyblog d'avant : chacun a sa page (services, troc, infos, association, boutique, blog),
 * y publie des articles avec photos, et les autres commentent et s'abonnent.
 * Tout est signé par son auteur et circule de voisin en voisin avec les fiches de la Bibliothèque ;
 * une modification remplace l'ancienne version chez tout le monde ; la modération est la même.
 */
class Pages(private val ctx: Context, private val lib: Library) {
    private val me = Identity.get(ctx)
    val myPageId: String get() = LibRecords.pageIdOf(me.id)
    val myId: String get() = me.id

    // ---------- lecture (gardée en mémoire tant que les fiches ne changent pas) ----------
    private data class Snapshot(val pages: List<LPage>, val posts: List<LPost>, val comments: List<LComment>)
    @Volatile private var snap: Snapshot? = null
    @Volatile private var snapTick = -1L
    private val parsed = java.util.concurrent.ConcurrentHashMap<String, Any>()

    @Synchronized private fun all(): Snapshot {
        val t = lib.db.recordTick
        snap?.let { if (t == snapTick) return it }
        val heads = lib.db.heads().filter { it.kind == "page" || it.kind == "post" || it.kind == "com" }
        parsed.keys.retainAll(heads.map { it.id }.toSet())
        val pages = ArrayList<LPage>(); val posts = ArrayList<LPost>(); val coms = ArrayList<LComment>()
        for (h in heads) {
            val o = parsed[h.id] ?: lib.db.record(h.id)?.let { r -> parse(r) }?.also { parsed[h.id] = it } ?: continue
            when (o) { is LPage -> pages.add(o); is LPost -> posts.add(o); is LComment -> coms.add(o) }
        }
        return Snapshot(pages, posts.sortedByDescending { it.time }, coms.sortedBy { it.time }).also { snap = it; snapTick = t }
    }

    private fun parse(r: LibRecord): Any? = try {
        val d = LibRecords.data(r)
        when (r.kind) {
            "page" -> LPage(d.getString("pg"), r.author, d.optString("an", "?"), d.getString("n"), d.optString("c", "blog"), d.optString("ds"), d.optString("ct"),
                d.optString("li"), d.optString("cv").takeIf { it.isNotBlank() }?.let { runCatching { B64.dec(it) }.getOrNull() }, r.time, r.id)
            "post" -> LPost(d.getString("id"), d.getString("pg"), r.author, d.optString("an", "?"), d.optString("n"), d.optString("tx"),
                d.optJSONArray("ph")?.let { a -> (0 until a.length()).mapNotNull { runCatching { B64.dec(a.getString(it)) }.getOrNull() } } ?: emptyList(),
                r.time, d.optBoolean("del"), r.id)
            "com" -> LComment(d.getString("id"), d.getString("po"), r.author, d.optString("an", "?"), d.optString("tx"), r.time, d.optBoolean("del"))
            else -> null
        }
    } catch (e: Exception) { null }

    private fun visible(author: String, subject: String, m: ModState) = !m.isBanned(author) && !m.isHidden(subject)

    /** Les pages visibles, les plus actives d'abord (dernier article ou dernière modification). */
    fun pages(): List<LPage> {
        val s = all(); val m = lib.mod()
        val lastPost = s.posts.filter { !it.deleted }.groupBy { it.pageId }.mapValues { e -> e.value.maxOf { it.time } }
        return s.pages.filter { visible(it.author, it.id, m) }.sortedByDescending { maxOf(it.time, lastPost[it.id] ?: 0L) }
    }
    fun page(id: String): LPage? = all().pages.firstOrNull { it.id == id }?.takeIf { visible(it.author, it.id, lib.mod()) }
    fun myPage(): LPage? = all().pages.firstOrNull { it.author == me.id }
    /** Articles d'une page (ou de toutes si null), les plus récents d'abord. */
    fun posts(pageId: String? = null): List<LPost> {
        val s = all(); val m = lib.mod()
        return s.posts.filter { !it.deleted && (pageId == null || it.pageId == pageId) && visible(it.author, it.id, m) && !m.isHidden(it.pageId) }
    }
    fun post(id: String): LPost? = posts().firstOrNull { it.id == id }
    fun comments(postId: String): List<LComment> { val m = lib.mod(); return all().comments.filter { it.postId == postId && !it.deleted && visible(it.author, it.id, m) } }
    fun commentCount(postId: String): Int = comments(postId).size
    /** Fil : les derniers articles (de mes abonnements seulement si demandé). */
    fun feed(onlyFollowed: Boolean): List<LPost> { val f = follows(); return posts().filter { !onlyFollowed || it.author in f } }

    fun follows(): Set<String> = lib.db.follows()
    fun setFollow(author: String, on: Boolean) = lib.db.setFollow(author, on)

    /** Ce que décrit un identifiant (pour l'écran Modération) : « Page : … » ou « Article : … ». */
    fun describe(id: String): Pair<String, String>? {
        val s = all()
        s.pages.firstOrNull { it.id == id }?.let { return "Page : ${it.title}" to it.id }
        s.posts.firstOrNull { it.id == id }?.let { return "Article : ${it.title.ifBlank { it.text.take(40) }} (${it.authorName})" to it.pageId }
        s.comments.firstOrNull { it.id == id }?.let { c -> val p = s.posts.firstOrNull { it.id == c.postId }; return "Commentaire de ${c.authorName} : ${c.text.take(40)}" to (p?.pageId ?: "") }
        return null
    }

    // ---------- écriture ----------
    private fun sign(kind: String, d: JSONObject): Boolean {
        // Jamais avant ma version d'avant de la même fiche : une horloge qui a reculé donne quand même une version plus récente.
        val t = lib.nextTime(kind, d.optString(if (kind == "page") "pg" else "id"), maxOf(System.currentTimeMillis(), lastT + 1)).also { lastT = it }
        return lib.publish(LibRecords.make(kind, d.put("a", me.id).put("an", me.name).put("t", t), me.sigPriv, me.sigPub))
    }
    @Volatile private var lastT = 0L

    fun savePage(title: String, cat: String, desc: String, contact: String, place: String, cover: ByteArray?): Boolean {
        val d = JSONObject().put("pg", myPageId).put("n", title.trim().take(80)).put("c", cat).put("ds", desc.trim().take(3000)).put("ct", contact.trim().take(300)).put("li", place.trim().take(120))
        if (cover != null) d.put("cv", B64.enc(cover))
        return sign("page", d)
    }
    /** Nouvel article (id = null) ou modification d'un article. Rend son identifiant. */
    fun savePost(id: String?, title: String, text: String, photos: List<ByteArray>): String? {
        if (myPage() == null) return null
        val pid = id ?: Hex.enc(Crypto.random(16))
        val ph = JSONArray(); photos.take(3).forEach { ph.put(B64.enc(it)) }
        return if (sign("post", JSONObject().put("id", pid).put("pg", myPageId).put("n", title.trim().take(120)).put("tx", text.trim().take(6000)).put("ph", ph))) pid else null
    }
    fun deletePost(id: String): Boolean = sign("post", JSONObject().put("id", id).put("pg", myPageId).put("del", true))
    fun comment(postId: String, text: String): Boolean = text.isNotBlank() && sign("com", JSONObject().put("id", Hex.enc(Crypto.random(16))).put("po", postId).put("tx", text.trim().take(600)))
    fun deleteComment(c: LComment): Boolean = c.author == me.id && sign("com", JSONObject().put("id", c.id).put("po", c.postId).put("del", true))

    /** Un article vient d'arriver : si je suis abonné à son auteur, une notification. */
    fun onNewPost(r: LibRecord) {
        val p = parse(r) as? LPost ?: return
        if (p.deleted || p.author == me.id || p.author !in follows()) return
        if (System.currentTimeMillis() - p.time > 7 * 24 * 3600_000L) return // vieux article arrivé en retard : pas de notification
        if (fr.proximo.app.core.Settings.get(ctx).relayMode) return
        try {
            val i = Intent(ctx, fr.proximo.app.MainActivity::class.java).putExtra("chat", "page:${p.pageId}").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = android.app.PendingIntent.getActivity(ctx, p.pageId.hashCode(), i, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val n = androidx.core.app.NotificationCompat.Builder(ctx, fr.proximo.app.mesh.MeshService.CH_MESSAGES)
                .setSmallIcon(fr.proximo.app.R.drawable.ic_notif).setContentTitle("📄 ${p.authorName} a publié")
                .setContentText(p.title.ifBlank { p.text.take(80) }).setAutoCancel(true).setContentIntent(pi).build()
            androidx.core.app.NotificationManagerCompat.from(ctx).notify(p.pageId.hashCode(), n)
        } catch (_: SecurityException) {}
    }

    companion object {
        /** Photo d'une page ou d'un article : au plus 720 px et environ 45 Ko (elle circule aussi en Bluetooth). */
        fun smallPhoto(ctx: Context, uri: Uri, maxSide: Int = 720, target: Int = 45_000): ByteArray? = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > maxSide * 2 || bounds.outHeight / sample > maxSide * 2) sample *= 2
            var bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: throw IllegalStateException()
            val rot = try { ctx.contentResolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0 } catch (e: Exception) { 0 }
            if (rot != 0) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
            var side = maxSide.toFloat()
            var out: ByteArray
            do {
                val sc = minOf(1f, side / maxOf(bmp.width, bmp.height))
                val b = if (sc < 1f) Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * sc).toInt()), maxOf(1, (bmp.height * sc).toInt()), true) else bmp
                var q = 70
                do { val bos = ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.JPEG, q, bos); out = bos.toByteArray(); q -= 10 } while (out.size > target && q >= 30)
                side *= 0.75f
            } while (out.size > target && side > 200)
            out
        } catch (e: Exception) { null }
    }
}
