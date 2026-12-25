package fr.proximo.app.core

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import fr.proximo.app.library.ChatFile
import fr.proximo.app.library.LibraryDb
import fr.proximo.app.mesh.MeshService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream

/** Une photo, un GIF ou une vidéo d'une discussion, présent en entier sur ce téléphone. */
class MediaItem(
    val mid: String, val chat: String, val from: String, val fromName: String, val mine: Boolean, val time: Long, val kind: Int,
    val name: String, val mime: String, val size: Long,
    /** Dans la mémoire de Proximo ([path]), ou un original à moi resté là où il est ([uri]). */
    val path: String?, val uri: String?,
    val thumb: ByteArray?, val secs: Int,
    /** Fichier joint : identifiant pour le lecteur vidéo. */
    val cid: String?,
) {
    val isVideo get() = kind == VIDEO
    /** Place prise dans Proximo (mon original, resté dans ma galerie, n'en prend pas). */
    val taken get() = if (path != null) size else 0L
    fun open(ctx: Context): InputStream = if (path != null) FileInputStream(path) else ctx.contentResolver.openInputStream(Uri.parse(uri)) ?: throw java.io.IOException("fichier absent")

    companion object { const val PHOTO = 1; const val GIF = 2; const val VIDEO = 3 }
}

/** Galerie Proximo : rien n'est copié, elle montre ce que contiennent les discussions. */
object Gallery {
    /** Photos et vidéos d'une discussion ([chat]) ou de toutes, les plus récentes d'abord. */
    fun list(ctx: Context, chat: String? = null): List<MediaItem> {
        val db = Db.get(ctx); val lib = LibraryDb.get(ctx)
        val files by lazy { lib.chatFiles().associateBy { it.mid } }
        return db.mediaMessages(chat).mapNotNull { m -> item(m, if (m.kind == Message.FILE) files[m.mid] else null, lib) }
    }
    fun one(ctx: Context, mid: String): MediaItem? {
        val m = Db.get(ctx).message(mid) ?: return null; val lib = LibraryDb.get(ctx)
        return item(m, if (m.kind == Message.FILE) lib.chatFiles().firstOrNull { it.mid == mid } else null, lib)
    }
    private fun stamp(t: Long) = java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.FRANCE).format(java.util.Date(t))
    fun item(m: Message, f: ChatFile?, lib: LibraryDb): MediaItem? = when (m.kind) {
        Message.PHOTO, Message.VIDEO -> m.file?.let { File(it) }?.takeIf { it.exists() && it.length() > 0 }?.let { file ->
            val gif = file.extension == "gif"; val video = m.kind == Message.VIDEO
            MediaItem(m.mid, m.chat, m.from, m.senderName, m.mine, m.shownAt, if (video) MediaItem.VIDEO else if (gif) MediaItem.GIF else MediaItem.PHOTO,
                "Proximo ${stamp(m.time)} ${m.mid.take(4)}." + (if (video) "mp4" else if (gif) "gif" else "jpg"), if (video) "video/mp4" else if (gif) "image/gif" else "image/jpeg", file.length(), file.absolutePath, null, null, if (video) m.body.toIntOrNull() ?: 0 else 0, null)
        }
        Message.FILE -> f?.let { c ->
            val l = lib.local(c.cid)
            if ((!c.mime.startsWith("image/") && !c.mime.startsWith("video/")) || l == null || !(l.complete || l.own)) null
            else if (l.path != null && !File(l.path).exists()) null
            else MediaItem(m.mid, m.chat, m.from, m.senderName, m.mine, m.shownAt, if (c.mime.startsWith("video/")) MediaItem.VIDEO else if (c.isGif) MediaItem.GIF else MediaItem.PHOTO,
                c.name, c.mime, c.size, l.path, if (l.path == null) l.uri else null, c.thumb, c.secs, c.cid)
        }
        else -> null
    }

    /** Gros fichiers à moi, envoyés dans cette discussion, que quelqu'un n'a pas encore récupérés : si le message part, ils ne pourront plus l'être. */
    fun notFetched(ctx: Context, chat: String, mids: Set<String>? = null): Int {
        val db = Db.get(ctx); val me = Identity.get(ctx).id
        val targets = if (db.contact(chat) != null) listOf(chat) else db.group(chat)?.members?.filter { it != me } ?: return 0
        return LibraryDb.get(ctx).chatFiles().count { f -> f.chat == chat && f.mine && !f.inline && f.mid.isNotEmpty() && (mids == null || f.mid in mids) && targets.any { it !in f.got } }
    }
}

/** Copie des photos et vidéos hors de Proximo : dans la galerie du téléphone (album « Proximo ») ou dans un dossier choisi. */
object Saver {
    const val ALBUM = "Proximo"
    /** Toujours laissé libre par l'enregistrement automatique / par un enregistrement demandé à la main. */
    private const val KEEP_AUTO = 2_000_000_000L
    private const val KEEP = 200_000_000L
    private val busy = Mutex()
    /** (faits, total) pendant un enregistrement demandé à la main. */
    val progress = MutableStateFlow<Pair<Int, Int>?>(null)

    fun free(): Long = try { Environment.getExternalStorageDirectory().usableSpace } catch (e: Exception) { 0L }
    fun fits(bytes: Long): Boolean = free() - bytes >= KEEP
    /** Avant Android 10, écrire dans la galerie demande une autorisation. */
    fun needsPermission(ctx: Context): Boolean = Build.VERSION.SDK_INT < 29 &&
        androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun say(ctx: Context, t: String) {
        MeshService.instance?.messenger?.let { it.event(t); return }
        android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(ctx.applicationContext, t, android.widget.Toast.LENGTH_LONG).show() }
    }

    /** [folder] : dossier choisi ; null : la galerie du téléphone. Continue même si on quitte l'écran. */
    fun save(ctx: Context, items: List<MediaItem>, folder: Uri?) = run(ctx, items, if (folder == null) "dans la galerie, album « $ALBUM »" else "dans le dossier choisi") { if (folder == null) toGallery(ctx, it) else toFolder(ctx, it, folder) }
    /** Une seule photo ou vidéo, à l'endroit et sous le nom choisis. */
    fun saveAs(ctx: Context, item: MediaItem, to: Uri) = run(ctx, listOf(item), "à l'endroit choisi") { m ->
        try { m.open(ctx).use { i -> (ctx.contentResolver.openOutputStream(to, "wt") ?: throw java.io.IOException("écriture refusée")).use { o -> copy(i, o, m.size) } } }
        catch (e: Exception) { try { DocumentsContract.deleteDocument(ctx.contentResolver, to) } catch (_: Exception) {}; throw e }
    }
    private fun run(ctx: Context, items: List<MediaItem>, where: String, one: (MediaItem) -> Unit) {
        if (items.isEmpty()) return
        Backup.scope.launch {
            busy.withLock {
                val n = items.size; var ok = 0; var full = false
                progress.value = 0 to n
                try {
                    if (items.sumOf { it.size } > 20_000_000) say(ctx, "Enregistrement en cours…")
                    for (m in items) {
                        if (!fits(m.size)) { full = true; continue }
                        try { one(m); ok++ } catch (e: Exception) { Log.w("Proximo", "enregistrement ${m.mid}", e) }
                        progress.value = ok to n
                    }
                } finally { progress.value = null }
                say(ctx, when {
                    ok == n -> (if (n == 1) (if (items[0].isVideo) "Vidéo enregistrée " else "Photo enregistrée ") else "$n éléments enregistrés ") + where
                    full -> "Plus assez de place : $ok sur $n enregistré${if (ok > 1) "s" else ""}"
                    else -> if (n == 1) "Enregistrement impossible" else "$ok sur $n enregistrés, les autres n'ont pas pu être copiés"
                })
            }
        }
    }

    private fun copy(i: InputStream, o: OutputStream, size: Long) {
        val n = i.copyTo(o, 1 shl 16); o.flush()
        if (n != size) throw java.io.IOException("copie incomplète : $n sur $size")
    }

    fun toGallery(ctx: Context, m: MediaItem) {
        if (Build.VERSION.SDK_INT >= 29) {
            val r = ctx.contentResolver
            val base = if (m.isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            // Photos et vidéos dans le même dossier, pour ne faire qu'un seul album.
            val u = r.insert(base, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, m.name); put(MediaStore.MediaColumns.MIME_TYPE, m.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/$ALBUM"); put(MediaStore.MediaColumns.DATE_TAKEN, m.time); put(MediaStore.MediaColumns.IS_PENDING, 1)
            }) ?: throw java.io.IOException("galerie indisponible")
            try {
                m.open(ctx).use { i -> (r.openOutputStream(u, "w") ?: throw java.io.IOException("écriture refusée")).use { o -> copy(i, o, m.size) } }
                r.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) { try { r.delete(u, null, null) } catch (_: Exception) {}; throw e }
        } else {
            @Suppress("DEPRECATION") val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), ALBUM)
            if (!dir.isDirectory && !dir.mkdirs()) throw java.io.IOException("dossier refusé")
            val f = freeName(dir, m.name)
            try { m.open(ctx).use { i -> f.outputStream().use { o -> copy(i, o, m.size) } } } catch (e: Exception) { f.delete(); throw e }
            android.media.MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf(m.mime), null)
        }
    }
    fun freeName(dir: File, name: String): File {
        val base = name.substringBeforeLast('.', name); val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var f = File(dir, name); var n = 1
        while (f.exists()) f = File(dir, "$base (${n++})$ext")
        return f
    }
    private fun toFolder(ctx: Context, m: MediaItem, tree: Uri) {
        val r = ctx.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val u = DocumentsContract.createDocument(r, parent, m.mime, m.name) ?: throw java.io.IOException("création refusée")
        try { m.open(ctx).use { i -> (r.openOutputStream(u, "w") ?: throw java.io.IOException("écriture refusée")).use { o -> copy(i, o, m.size) } } }
        catch (e: Exception) { try { DocumentsContract.deleteDocument(r, u) } catch (_: Exception) {}; throw e }
    }

    // ---------- enregistrement automatique (réglage, éteint au départ) ----------
    @Volatile private var toldFullAt = 0L
    /** Le réglage demande-t-il d'enregistrer ceci tout seul ? Jamais ce qui vient de « Tout le monde », ni ce que j'ai envoyé. */
    fun wanted(s: Settings, m: MediaItem, known: Boolean): Boolean =
        s.autoSave && !s.relayMode && known && !m.mine && m.chat != Db.ALL && (if (m.isVideo) s.autoSaveVideos else s.autoSavePhotos) && (s.autoSaveMb < 0 || m.size <= s.autoSaveMb * 1_000_000L)
    /** Une photo ou une vidéo vient d'arriver en entier. */
    fun arrived(ctx: Context, mid: String) {
        val s = Settings.get(ctx)
        if (!s.autoSave) return
        Backup.scope.launch {
            try {
                val m = Gallery.one(ctx, mid) ?: return@launch
                val db = Db.get(ctx)
                if (!wanted(s, m, db.group(m.chat) != null || db.contact(m.from)?.accepted == true)) return@launch
                busy.withLock {
                    if (free() - m.size < KEEP_AUTO) {
                        val now = System.currentTimeMillis()
                        if (now - toldFullAt > 3600_000) { toldFullAt = now; MeshService.instance?.messenger?.notifyInfo("Photos et vidéos plus enregistrées sur le téléphone", "Il reste moins de 2 Go. Elles sont toujours dans Proximo.") }
                    } else if (needsPermission(ctx)) say(ctx, "Enregistrement automatique impossible : autorise le stockage dans les réglages Android de Proximo")
                    else toGallery(ctx, m)
                }
            } catch (e: Exception) { Log.w("Proximo", "enregistrement automatique $mid", e) }
        }
    }
}
