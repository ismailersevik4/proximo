package fr.proximo.app.library

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import fr.proximo.app.core.B64
import fr.proximo.app.core.Crypto
import fr.proximo.app.core.Db
import fr.proximo.app.core.Hex
import fr.proximo.app.core.Identity
import fr.proximo.app.core.Settings
import fr.proximo.app.mesh.Frame
import fr.proximo.app.mesh.MeshCore
import fr.proximo.app.mesh.MeshService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/** Progression d'une réception pour l'écran. */
data class LibProgress(val have: Int, val total: Int, val bytesPerSec: Long, val sources: Int, val note: String?)

/** Une ligne de la Bibliothèque pour l'écran : le fichier, ce que j'en ai, et combien de voisins l'ont à portée. */
data class LibEntry(val item: LibItem, val local: LibLocal?, val sources: Int, val alsoBy: List<String>)

/**
 * La Bibliothèque : un « Internet de quartier » sans Internet.
 *  - Chacun ajoute ses fichiers (films, séries, musique, revues, livres, cours). Une fiche signée les décrit ;
 *    les fiches passent de voisin en voisin (catalogue), même en Bluetooth.
 *  - Le fichier lui-même reste chez ceux qui l'ont : on le récupère morceau par morceau chez les voisins à portée,
 *    en Wi-Fi direct (et aussi en Bluetooth pour les petits fichiers), avec reprise et plusieurs sources à la fois.
 *    Chaque morceau est vérifié avec son empreinte : un voisin ne peut pas glisser un faux morceau.
 *  - Modération : le super admin (clé unique) nomme des modérateurs ; eux et lui masquent un fichier ou bloquent
 *    un auteur pour tout le réseau. Leurs décisions signées circulent comme le reste.
 */
class Library(private val ctx: Context, private val core: MeshCore) {
    private val tag = "ProximoBiblio"
    val db = LibraryDb.get(ctx)
    private val msgDb = Db.get(ctx)
    private val me = Identity.get(ctx)
    private val settings = Settings.get(ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Log.e(tag, "tâche de fond", e) })
    /** Deux envois de morceaux à la fois au plus : la lecture du disque ne bloque pas le reste. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val serveDispatcher = Dispatchers.IO.limitedParallelism(2)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val gossipDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val dir = File(ctx.filesDir, "library").also { it.mkdirs() }
    /** Serveur local qui donne les fichiers au lecteur VLC, même pendant la réception. */
    val stream = LocalStream(this)

    /** Réceptions en cours : identifiant du contenu -> progression. */
    val progress = MutableStateFlow<Map<String, LibProgress>>(emptyMap())
    /** Change quand la liste des voisins qui ont des fichiers change (pour l'écran). */
    val availTick = MutableStateFlow(0L)
    /** Ajout en cours (calcul des empreintes d'un gros fichier) : texte et pourcentage. */
    val adding = MutableStateFlow<Pair<String, Int>?>(null)

    fun start() {
        scope.launch {
            // Un fichier porté devenu le mien, dont l'ouverture a été coupée (appli fermée) : on la refait avant tout.
            for (f in chatFiles.values) if (carrier.isCarried(f.cid)) try { settle(f, true) } catch (e: Exception) { Log.e(tag, "fichier porté", e) }
            try { sweepChatFiles(); applyModeration(); resumeDownloads(); retractOrphans() } catch (e: Exception) { Log.e(tag, "démarrage", e) }
            var n = 0
            while (true) {
                delay(400)
                try { tickDownloads() } catch (e: Exception) { Log.e(tag, "réceptions", e) }
                if (++n % 1500 == 0) try { quartier.purgeExpired(); db.purge(System.currentTimeMillis(), me.id) } catch (e: Exception) { Log.e(tag, "ménage", e) } // toutes les 10 min
                if (n % 25 == 0) cleanAvailability()
                if (n % 10 == 0) try { carrier.tick(core.connectedPeerIds()) } catch (e: Exception) { Log.e(tag, "portage", e) }
                if (n % 25 == 0 && (sweptAt != msgDb.deletions || n % 1500 == 0)) try { sweepChatFiles() } catch (e: Exception) { Log.e(tag, "ménage des discussions", e) }
            }
        }
    }
    fun stop() {
        try { scope.cancel() } catch (_: Exception) {}
        try { stream.stop() } catch (_: Exception) {}
        for (d in active.values) try { synchronized(d) { db.saveBits(d.item.cid, d.bits); d.raf.close() } } catch (_: Exception) {}
        active.clear()
    }

    // =============== identité et modération ===============
    private fun adminPriv(): ByteArray? = settings.adminKey?.let { k ->
        try { val priv = B64.dec(k.removePrefix("PXADMIN1:").trim()); if (priv.size == 32 && Crypto.signingPublic(priv).contentEquals(LibRecords.ADMIN_PUB)) priv else null } catch (e: Exception) { null }
    }
    val isAdmin: Boolean get() = adminPriv() != null
    /** Importe la clé du super admin (texte « PXADMIN1:… »). Rend false si ce n'est pas la bonne clé. */
    fun importAdminKey(text: String): Boolean {
        val t = text.trim()
        val ok = try { val priv = B64.dec(t.removePrefix("PXADMIN1:").trim()); priv.size == 32 && Crypto.signingPublic(priv).contentEquals(LibRecords.ADMIN_PUB) } catch (e: Exception) { false }
        if (ok) settings.adminKey = t
        return ok
    }
    fun removeAdminKey() { settings.adminKey = null }

    @Volatile private var modCache: ModState? = null
    @Volatile private var modTick = -1L
    /** État de la modération (recalculé seulement quand la base a changé). */
    fun mod(): ModState {
        val t = db.recordTick
        modCache?.let { if (modTick == t) return it }
        val s = ModState(db.records("mod"), db.records("rep"))
        modCache = s; modTick = t
        return s
    }
    fun canModerate(): Boolean = isAdmin || mod().isModerator(me.id)
    /** Mes contacts acceptés (candidats au rôle de modérateur). */
    fun contacts(): List<fr.proximo.app.core.Contact> = msgDb.acceptedContacts()

    // =============== catalogue ===============
    private val itemCache = ConcurrentHashMap<String, LibItem>()
    @Volatile private var itemsList: List<LibItem> = emptyList()
    @Volatile private var itemsByCid: Map<String, List<LibItem>> = emptyMap()
    @Volatile private var itemsTick = -1L
    /**
     * Toutes les fiches de fichiers connues (y compris masquées), gardées en mémoire : seules les fiches nouvelles
     * sont relues dans la base (une demande de morceau ne relit plus tout le catalogue).
     */
    @Synchronized fun allItems(): List<LibItem> {
        val t = db.recordTick
        if (t == itemsTick) return itemsList
        val ids = db.heads().filter { it.kind == "item" }.map { it.id }
        val keep = ids.toHashSet()
        itemCache.keys.retainAll(keep)
        val out = ArrayList<LibItem>(ids.size)
        for (id in ids) {
            val it = itemCache[id] ?: db.record(id)?.let { r -> LibRecords.item(r) }?.also { x -> itemCache[id] = x }
            if (it != null) out.add(it)
        }
        itemsList = out; itemsByCid = out.groupBy { it.cid }; itemsTick = t
        return out
    }
    private fun itemsOf(cid: String): List<LibItem> { allItems(); return itemsByCid[cid] ?: emptyList() }
    /** Fiches dont un vrai morceau a prouvé qu'elles mentent sur la taille ou les morceaux (oubliées au redémarrage, puis reprouvées). */
    private val lying: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private fun pieceSizeFor(size: Long) = ChatFile.pieceSizeFor(size)
    /**
     * La fiche à suivre pour ce contenu : la plus ancienne, sans celles des auteurs bloqués.
     * Si des fiches ne sont pas d'accord sur la taille ou les morceaux (fausse fiche glissée par quelqu'un), on garde
     * celle qui colle à la liste d'empreintes connue, puis ma propre fiche, puis celle qui colle à ce que j'ai déjà.
     */
    fun itemFor(cid: String): LibItem? {
        chatFiles[cid]?.let { return it.item }
        carrier.row(cid)?.let { if (it.holding) return it.item }
        val m = mod()
        val l = itemsOf(cid).filter { !m.isBanned(it.author) && it.recordId !in lying }.sortedBy { it.time }
        val first = l.firstOrNull() ?: return null
        if (l.all { it.size == first.size && it.pieceSize == first.pieceSize }) return first
        val loc = db.local(cid); val np = File(dir, "$cid.hl").length() / 32
        fun score(i: LibItem) = (if (np > 0 && i.pieces.toLong() == np) 8 else 0) + (if (loc?.own == true && i.author == me.id) 4 else 0) +
            (if (loc != null && i.size == loc.size && i.pieces == loc.pieces) 2 else 0) + (if (i.pieceSize == pieceSizeFor(i.size)) 1 else 0)
        return l.maxByOrNull { score(it) } // à égalité : la plus ancienne
    }
    /**
     * Preuve qu'une fiche ment : un morceau vrai (bonne empreinte) n'a pas la taille annoncée, ou la vraie liste
     * d'empreintes n'a pas le nombre de morceaux annoncé. Elle est mise de côté et la réception repart avec une autre
     * fiche du même contenu s'il y en a une (sinon la réception est abandonnée).
     */
    @Synchronized private fun dropLying(cid: String, bad: LibItem) {
        fun same(i: LibItem) = i.size == bad.size && i.pieceSize == bad.pieceSize
        if (active[cid]?.item?.let { same(it) } == false) return // déjà reparti avec une autre fiche
        if (carrier.isCarried(cid)) { carrier.drop(cid); return }
        if (isChat(cid)) { pause(cid); return } // fichier de discussion : une seule fiche, celle du message
        itemsOf(cid).filter { same(it) }.forEach { lying.add(it.recordId) }
        active.remove(cid)?.let { d -> synchronized(d) { db.saveBits(cid, d.bits); try { d.raf.close() } catch (_: Exception) {} } }
        val l = db.local(cid)?.takeIf { !it.own && !it.complete } ?: return
        val item = itemFor(cid)
        // Même découpage (seule la taille était fausse) : les morceaux déjà reçus restent bons.
        val keep = item != null && item.pieceSize == bad.pieceSize && item.pieces == bad.pieces
        if (!keep) l.path?.let { File(it).delete() }
        if (item == null) { db.removeLocal(cid); progress.value = progress.value - cid; return }
        val nl = l.copy(size = item.size, pieces = item.pieces, bits = if (keep) l.bits else ByteArray((item.pieces + 7) / 8))
        db.saveLocal(nl)
        if (!nl.paused) resume(nl, item)
    }

    /**
     * Le catalogue affiché : une ligne par contenu (doublons réunis), sans les fichiers masqués ni ceux d'auteurs bloqués.
     * Les fichiers « Mes contacts » ne sont visibles que si je suis en contact avec leur auteur (ou si c'est moi).
     */
    fun catalogue(): List<LibEntry> {
        val m = mod()
        val locals = db.locals().associateBy { it.cid }
        val contacts = msgDb.acceptedContacts().map { it.id }.toSet()
        val byCid = allItems().filter { it.forCid == null && visible(it, m, contacts) }.groupBy { it.cid }
        val linked = core.connectedPeerIds()
        return byCid.filterKeys { !m.isHidden(it) }.map { (cid, l) ->
            // Ma propre fiche d'abord (je vois et je change ma portée), sinon la fiche suivie pour la réception.
            val first = l.firstOrNull { it.author == me.id } ?: itemFor(cid)?.takeIf { f -> l.any { it.recordId == f.recordId } } ?: l.minBy { it.time }
            LibEntry(first, locals[cid], sourcesFor(cid, linked).size, l.filter { it.recordId != first.recordId }.map { it.authorName }.distinct())
        }.sortedByDescending { it.item.time }
    }

    private fun visible(it: LibItem, m: ModState, contacts: Set<String>) =
        !m.isBanned(it.author) && (it.scope == LibScope.ALL || it.author == me.id || (it.scope == LibScope.CONTACTS && it.author in contacts))

    /** Sous-titres connus pour une vidéo (sur le téléphone ou chez les voisins). */
    fun subtitlesFor(videoCid: String): List<LibEntry> {
        val m = mod()
        val locals = db.locals().associateBy { it.cid }
        val contacts = msgDb.acceptedContacts().map { it.id }.toSet()
        val linked = core.connectedPeerIds()
        return allItems().filter { it.forCid == videoCid && visible(it, m, contacts) && !m.isHidden(it.cid) }.groupBy { it.cid }
            .map { (cid, l) -> val f = l.minBy { it.time }; LibEntry(f, locals[cid], sourcesFor(cid, linked).size, emptyList()) }
            .sortedBy { it.item.lang.lowercase() }
    }
    /** Fichier de sous-titres reçu (ou à moi) prêt à donner au lecteur. */
    fun subtitleFile(cid: String): File? {
        val l = db.local(cid) ?: return null
        if (l.own) {
            // Mon fichier d'origine : copié une fois dans l'appli (le lecteur lit un vrai fichier).
            val item = itemFor(cid) ?: return null
            val f = File(dir, "$cid.${item.ext}")
            if (!f.exists()) try { ctx.contentResolver.openInputStream(Uri.parse(l.uri))?.use { i -> f.outputStream().use { o -> i.copyTo(o) } } } catch (e: Exception) { return null }
            return f
        }
        return if (l.complete) l.path?.let { File(it) } else null
    }

    /** Place prise par les fichiers reçus (mes propres fichiers partagés et ceux que je porte pour les autres ne comptent pas). */
    fun usedBytes(): Long = db.locals().filter { !it.own && !carrier.isCarried(it.cid) }.sumOf { it.size }
    fun quotaBytes(): Long = settings.libraryQuotaGb.toLong() * 1_000_000_000L

    // =============== ajout d'un fichier ===============
    /**
     * Ajoute un fichier de mon téléphone : calcul des empreintes (morceau par morceau), vignette, fiche signée.
     * Le fichier n'est pas recopié : il est lu là où il est quand un voisin le demande.
     * Rend un message pour l'écran.
     */
    suspend fun add(uri: Uri, title: String, cat: String, desc: String, sc: String, forCid: String? = null, lang: String = ""): String {
        try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        var size = -1L; var name = "fichier"
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) { if (!c.isNull(0)) size = c.getLong(0); c.getString(1)?.let { name = it } }
            }
        } catch (_: Exception) {}
        if (size <= 0) size = try { ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L } catch (e: Exception) { -1L }
        if (name == "fichier") uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { name = it }
        if (size <= 0) return "Fichier illisible"
        if (size > MAX_SANE) return "Fichier trop gros"
        if (forCid != null && size > SUB_MAX_BYTES) return "Fichier de sous-titres trop gros (2 Mo au maximum)"
        val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
        val p = pieceSizeFor(size)
        val np = ((size + p - 1) / p).toInt()
        val hl = ByteArrayOutputStream(np * 32)
        val shortTitle = title.trim().take(120).ifBlank { name }
        try {
            adding.value = shortTitle to 0
            ctx.contentResolver.openInputStream(uri)?.use { inp ->
                val buf = ByteArray(p)
                var read = 0L
                for (i in 0 until np) {
                    val want = minOf(p.toLong(), size - read).toInt()
                    var got = 0
                    while (got < want) { val n = inp.read(buf, got, want - got); if (n < 0) break; got += n }
                    if (got != want) return "Lecture du fichier interrompue"
                    val md = java.security.MessageDigest.getInstance("SHA-256"); md.update(buf, 0, got)
                    hl.write(md.digest())
                    read += got
                    if (i % 8 == 0) adding.value = shortTitle to (read * 100 / size).toInt()
                }
            } ?: return "Fichier illisible"
        } catch (e: Exception) { Log.w(tag, "empreintes", e); return "Fichier illisible : ${e.message}" }
        finally { adding.value = null }
        val hashes = hl.toByteArray()
        val cid = Hex.enc(Crypto.sha256(hashes).copyOfRange(0, 16))
        File(dir, "$cid.hl").writeBytes(hashes)
        val existingLocal = db.local(cid)
        // Déjà à moi seulement si ma fiche existe aussi (sinon : fichier « fantôme » sans fiche, on refait la fiche).
        if (existingLocal?.own == true && itemsOf(cid).any { it.author == me.id }) return "Ce fichier est déjà dans ta bibliothèque"
        // Ma copie reçue de ce fichier est remplacée par mon original (même contenu) : la place est libérée.
        if (existingLocal != null && !existingLocal.own) { active.remove(cid)?.let { d -> synchronized(d) { try { d.raf.close() } catch (_: Exception) {} } }; existingLocal.path?.let { File(it).delete() } }
        db.saveLocal(LibLocal(cid, null, uri.toString(), size, np, ByteArray(0), true, System.currentTimeMillis(), false))
        if (itemsOf(cid).any { it.author == me.id }) { announceHaveSoon(); return "Ce fichier est déjà dans ta bibliothèque" }
        // Quelqu'un d'autre le partage déjà : je fais quand même ma fiche (si la sienne est retirée, mon fichier ne reste
        // pas sans fiche ; et si je l'ajoute en privé, ma fiche privée dit à mon téléphone de ne pas le donner).
        val existing = itemsOf(cid).filter { it.scope == LibScope.ALL }.minByOrNull { it.time }
        val thumb = if (forCid != null) null else try { Thumbs.make(ctx, uri, mime) } catch (e: Exception) { null }
        val data = JSONObject().put("cid", cid).put("n", shortTitle).put("c", cat).put("s", size).put("p", p).put("np", np).put("m", mime)
            .put("f", name.take(120)).put("ds", desc.trim().take(600)).put("a", me.id).put("an", me.name).put("t", System.currentTimeMillis()).put("sc", sc)
        if (thumb != null) data.put("th", B64.enc(thumb))
        if (forCid != null) data.put("for", forCid).put("lg", lang.trim().take(30))
        val rec = LibRecords.make("item", data, me.sigPriv, me.sigPub)
        db.saveRecord(rec)
        if (sc != LibScope.PRIVATE) spread(listOf(rec), except = null)
        announceHaveSoon()
        if (existing != null) return if (sc == LibScope.PRIVATE) "Ajouté à ta bibliothèque (privé). Ce fichier est aussi dans la Bibliothèque de tout le monde (partagé par ${existing.authorName}) : ton téléphone ne le donne pas."
            else "Ce fichier existe déjà dans la Bibliothèque (partagé par ${existing.authorName}) : ton téléphone le partage aussi maintenant."
        if (forCid != null) return "Sous-titres partagés avec la vidéo"
        return when (sc) { LibScope.PRIVATE -> "Ajouté à ta bibliothèque (privé)"; LibScope.CONTACTS -> "Partagé avec tes contacts"; else -> "Partagé avec tout le monde" }
    }

    /** Ajout lancé en tâche de fond de la Bibliothèque : il continue même si on quitte l'écran ; le résultat s'affiche en bandeau. */
    fun startAdd(uri: Uri, title: String, cat: String, desc: String, sc: String, forCid: String? = null, lang: String = "") {
        scope.launch {
            val m = try { add(uri, title, cat, desc, sc, forCid, lang) } catch (e: Exception) { Log.w(tag, "ajout", e); "Ajout impossible : ${e.message}" }
            fr.proximo.app.mesh.MeshService.instance?.messenger?.event(m)
        }
    }

    /** Change la portée d'un de mes fichiers (nouvelle fiche signée, l'ancienne est retirée de chez moi). */
    fun changeScope(cid: String, sc: String) {
        val old = itemsOf(cid).firstOrNull { it.author == me.id } ?: return
        if (old.scope == sc) return
        val d = LibRecords.data(db.record(old.recordId) ?: return).put("sc", sc).put("t", System.currentTimeMillis())
        // Le fichier quitte « Tout le monde » : un retrait signé efface l'ancienne fiche publique chez les voisins qui
        // n'ont pas le fichier (sinon ils la renvoient et le fichier redevient public). Comme sur Internet, ceux qui
        // l'ont déjà en entier le gardent, avec sa fiche.
        val now = maxOf(System.currentTimeMillis(), old.time + 1)
        if (old.scope == LibScope.ALL) { val del = LibRecords.make("del", JSONObject().put("a", me.id).put("cid", cid).put("t", now), me.sigPriv, me.sigPub); if (db.saveRecord(del)) spread(listOf(del), except = null) }
        d.put("t", now + 1)
        val rec = LibRecords.make("item", d, me.sigPriv, me.sigPub)
        db.removeRecord(old.recordId); itemCache.remove(old.recordId)
        db.saveRecord(rec)
        if (sc != LibScope.PRIVATE) spread(listOf(rec), except = null)
        announceHaveSoon()
    }

    // =============== fichiers joints aux discussions ===============
    /** Tous les fichiers joints connus (peu nombreux), gardés en mémoire. */
    private val chatFiles = ConcurrentHashMap<String, ChatFile>().apply { for (f in db.chatFiles()) put(f.cid, f) }
    private val mediaDir = fr.proximo.app.core.Backup.mediaDir(ctx)
    fun isChat(cid: String) = chatFiles.containsKey(cid)
    fun chatFile(mid: String): ChatFile? = chatFiles.values.firstOrNull { it.mid == mid }
    private fun putChat(f: ChatFile) { db.saveChatFile(f); chatFiles[f.cid] = f }
    /** Chiffre (ou ouvre) un morceau d'un fichier de discussion ; un fichier de la Bibliothèque passe tel quel. */
    private fun lock(cid: String, what: String, d: ByteArray): ByteArray = chatFiles[cid]?.let { Carry.seal(it.key, cid, what, d) } ?: d
    private fun unlock(cid: String, what: String, d: ByteArray): ByteArray? { val f = chatFiles[cid] ?: return d; return if (d.size < 28) null else Crypto.aesDecrypt(f.key, d, "$cid|$what".toByteArray()) }
    private fun inlineFile(f: ChatFile) = File(mediaDir, "${f.cid}.${f.item.ext}")
    private fun localOf(f: ChatFile, path: String?, uri: String?) = LibLocal(f.cid, path, uri, f.size, f.pieces, ByteArray(0), true, System.currentTimeMillis(), false)

    /**
     * Prépare un fichier à joindre : petit, il part dans le message ; gros, ses empreintes sont calculées et il reste
     * lu là où il est. Rend la fiche et le contenu à joindre au message. Lance une erreur dite simplement sinon.
     * [own] : fichier fabriqué par Proximo (vidéo filmée), à garder dans l'appli.
     */
    fun prepareChatFile(chat: String, uri: Uri?, own: File?): Pair<ChatFile, ByteArray> {
        fun bad(m: String): Nothing = throw java.io.IOException(m)
        val src = uri ?: Uri.fromFile(own!!)
        var size = own?.length() ?: -1L; var name = own?.name ?: ""
        if (uri != null) try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) { if (!c.isNull(0)) size = c.getLong(0); name = c.getString(1) ?: "" } }
        } catch (_: Exception) {}
        if (size <= 0) size = try { ctx.contentResolver.openAssetFileDescriptor(src, "r")?.use { it.length } ?: -1L } catch (e: Exception) { -1L }
        if (size <= 0) bad("fichier vide ou illisible")
        if (size > MAX_SANE) bad("fichier trop gros")
        val clean = ChatFile.cleanName(name.ifBlank { uri?.lastPathSegment?.substringAfterLast('/') ?: "" })
        val mime = ChatFile.cleanMime(if (own != null) (if (own.name.endsWith(".gif")) "image/gif" else "video/mp4") else ctx.contentResolver.getType(src) ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(clean.substringAfterLast('.', "").lowercase()))
        val thumb = try { Thumbs.make(ctx, src, mime) } catch (e: Throwable) { null }
        val secs = if (mime.startsWith("video/") || mime.startsWith("audio/")) try {
            val r = android.media.MediaMetadataRetriever()
            try { r.setDataSource(ctx, src); ((r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000).toInt() } finally { r.release() }
        } catch (e: Exception) { 0 } else 0
        val key = Crypto.random(32); val p = ChatFile.pieceSizeFor(size); val np = ChatFile.piecesFor(size)
        val inline = size <= ChatFile.INLINE_MAX
        var data: ByteArray? = null
        val hl = ByteArrayOutputStream(np * 32)
        try {
            adding.value = clean to 0
            (ctx.contentResolver.openInputStream(src) ?: bad("fichier illisible")).use { inp ->
                if (inline) { val b = inp.readBytes(); if (b.size.toLong() != size) bad("lecture du fichier interrompue"); data = b }
                else {
                    val buf = ByteArray(p); var read = 0L
                    for (i in 0 until np) {
                        val want = minOf(p.toLong(), size - read).toInt(); var got = 0
                        while (got < want) { val n = inp.read(buf, got, want - got); if (n < 0) break; got += n }
                        if (got != want) bad("lecture du fichier interrompue")
                        hl.write(java.security.MessageDigest.getInstance("SHA-256").apply { update(buf, 0, got) }.digest()); read += got
                        if (i % 8 == 0) adding.value = clean to (read * 100 / size).toInt()
                    }
                }
            }
        } finally { adding.value = null }
        val cid = if (inline) Hex.enc(Crypto.random(16)) else ChatFile.idOf(key, hl.toByteArray())
        val f = ChatFile(cid, "", chat, true, clean, mime, size, p, np, key, secs, thumb, inline, me.id, me.name, System.currentTimeMillis())
        val path: File? = when {
            inline -> inlineFile(f).also { it.writeBytes(data!!); own?.delete() }
            own != null -> File(dir, "$cid.${f.item.ext}").also { if (!own.renameTo(it)) { own.copyTo(it, true); own.delete() } }
            else -> null
        }
        if (!inline) File(dir, "$cid.hl").writeBytes(hl.toByteArray())
        if (path == null) try { ctx.contentResolver.takePersistableUriPermission(src, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { Log.w(tag, "accès durable refusé", e); bad("Android ne laisse pas Proximo garder l'accès à ce fichier : copie-le d'abord dans tes Téléchargements") }
        db.saveLocal(localOf(f, path?.absolutePath, if (path == null) src.toString() else null))
        putChat(f)
        return f to f.pack(data)
    }
    /** Le message est parti : le fichier lui est rattaché et proposé aux membres à portée. */
    fun attach(cid: String, mid: String) { chatFiles[cid]?.let { putChat(it.copy(mid = mid, added = System.currentTimeMillis())) }; announceHaveSoon() }
    /** Contenu d'un petit fichier à renvoyer (null s'il n'est plus là). */
    fun repack(f: ChatFile): ByteArray? { val d = if (f.inline) try { inlineFile(f).readBytes() } catch (e: Exception) { return null } else null; return if (f.inline || db.local(f.cid) != null) f.pack(d) else null }

    /** Fichier joint reçu avec un message. [auto] : petit ou moyen fichier de quelqu'un que je connais, récupéré tout seul. */
    fun onChatFile(blob: ByteArray, mid: String, chat: String, from: String, name: String, auto: Boolean): Boolean {
        val (f, data) = ChatFile.unpack(blob, mid, chat, from, name, System.currentTimeMillis()) ?: return false
        if (chatFiles.containsKey(f.cid)) return false
        // Je le portais déjà sans le savoir : il était pour moi.
        val carried = carrier.isCarried(f.cid)
        if (carried) stopCarry(f.cid)
        if (data != null) { inlineFile(f).writeBytes(data); db.saveLocal(localOf(f, inlineFile(f).absolutePath, null)) }
        putChat(f)
        val max = settings.autoGetMb
        // Tout seul : jusqu'à la taille réglée, et seulement s'il reste ensuite 2 Go libres sur le téléphone.
        val go = auto && (max < 0 || f.size <= max * 1_000_000L) && dir.usableSpace - pendingBytes() - f.size >= Carrier.KEEP_FREE
        if (carried) scope.launch { settle(f, go) } else if (data == null && go) scope.launch { download(f.cid) }
        return true
    }
    // ---------- portage des gros fichiers par les voisins ----------
    val carrier: Carrier by lazy { Carrier(ctx, this, db, settings, scope) }
    /** Octets encore à écrire pour les réceptions commencées. */
    fun pendingBytes(): Long = active.values.sumOf { (it.item.pieces - it.have).toLong() * it.item.pieceSize }
    fun peerHas(peer: String, cid: String) = avail[peer]?.complete?.contains(cid) == true
    fun isMember(cid: String, peer: String) = chatFiles[cid]?.let { member(it, peer) } == true
    /** Mes fichiers envoyés dans des discussions. */
    fun outgoing(): List<ChatFile> = chatFiles.values.filter { it.mine && !it.inline && it.mid.isNotEmpty() }.sortedBy { it.size }
    /** À qui ce fichier est destiné. */
    fun targets(f: ChatFile): List<String> = if (msgDb.contact(f.chat) != null) listOf(f.chat) else msgDb.group(f.chat)?.members?.filter { it != me.id } ?: emptyList()
    /** Destinataires qui ne l'ont pas encore. */
    fun waiting(cid: String): List<String> = chatFiles[cid]?.let { f -> targets(f).filter { it !in f.got } } ?: emptyList()
    fun hashes(cid: String): ByteArray? = File(dir, "$cid.hl").takeIf { it.exists() }?.readBytes()
    fun plainPiece(cid: String, i: Int): ByteArray? { val l = db.local(cid) ?: return null; return readPiece(l, chatFiles[cid]?.item ?: return null, i) }
    fun startCarry(c: Carry, path: String) {
        val l = LibLocal(c.cid, path, null, c.cipherSize, c.pieces, ByteArray((c.pieces + 7) / 8), false, System.currentTimeMillis(), false)
        db.saveLocal(l); resume(l, c.item)
    }
    fun stopCarry(cid: String) { active.remove(cid)?.let { d -> synchronized(d) { db.saveBits(cid, d.bits); try { d.raf.close() } catch (_: Exception) {} } } }
    /** Ouvre le fichier que je portais et qui m'était destiné, puis termine sa réception s'il manque des morceaux. */
    private fun settle(f: ChatFile, auto: Boolean) {
        val part = File(dir, "${f.cid}.part")
        val r = carrier.adopt(f, part)
        if (r == null) { part.delete(); if (auto) download(f.cid); return }
        File(dir, "${f.cid}.hl").writeBytes(r.second)
        val l = LibLocal(f.cid, part.absolutePath, null, f.size, f.pieces, r.first, false, System.currentTimeMillis(), false)
        db.saveLocal(l); resume(l, f.item)
    }
    /** Le reçu d'un destinataire prouve qu'il a mon fichier, même reçu par un porteur. */
    fun onReceipt(cid: String, r: ByteArray) {
        val f = chatFiles[cid]?.takeIf { it.mine } ?: return
        for (m in targets(f)) if (m !in f.got && Carry.receipt(f.key, cid, m).contentEquals(r)) { putChat(f.copy(got = f.got + m)); return }
    }
    fun spreadReceipts(bin: ByteArray, except: String?) { scope.launch(gossipDispatcher) { for (p in core.connectedPeerIds()) if (p != except) send(p, JSONObject().put("c", "cdn"), bin) } }

    /** Combien de voisins reliés ont ce fichier (en entier ou en partie). */
    fun near(cid: String): Int = sourcesFor(cid).size
    /** Copie d'un fichier reçu vers un endroit choisi par l'utilisateur. */
    fun copyTo(cid: String, uri: Uri) {
        val h = openRead(cid) ?: throw java.io.IOException("fichier absent")
        h.use { r -> (ctx.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("écriture refusée")).use { o ->
            val buf = ByteArray(1 shl 16); var pos = 0L
            while (true) { val n = r.read(pos, buf, 0, buf.size); if (n <= 0) break; o.write(buf, 0, n); pos += n }
        } }
    }
    private fun member(f: ChatFile, peerId: String): Boolean {
        if (msgDb.contact(peerId)?.blocked == true) return false
        return if (msgDb.contact(f.chat) != null) f.chat == peerId else msgDb.group(f.chat)?.members?.contains(peerId) == true
    }
    private var sweptAt = -1L
    /** Message supprimé, discussion vidée, groupe quitté : son fichier part de ce téléphone (jamais mon original). */
    private fun sweepChatFiles() {
        sweptAt = msgDb.deletions
        val now = System.currentTimeMillis()
        for (f in chatFiles.values) if (now - f.added > 120_000 && (f.mid.isEmpty() || msgDb.message(f.mid) == null)) { carrier.forget(f.cid); remove(f.cid); chatFiles.remove(f.cid); db.removeChatFile(f.cid) }
        // Compte récupéré : les petits fichiers sont revenus avec les discussions, on les retrouve ici.
        for (f in chatFiles.values) if (f.inline && db.local(f.cid) == null && inlineFile(f).exists()) db.saveLocal(localOf(f, inlineFile(f).absolutePath, null))
    }

    // =============== réception d'un fichier ===============
    private class Dl(val item: LibItem, val raf: RandomAccessFile, val bits: ByteArray, var hl: ByteArray?) {
        val inflight = HashMap<Int, Pair<String, Long>>()
        var have = 0
        var lastSave = 0L
        var lastHlAsk = 0L
        /** Dernière demande de Wi-Fi de secours pour ce fichier. */
        var lastWifiAsk = 0L
        val focus = ArrayDeque<Int>()
        var bytesWindow = 0L
        var windowStart = System.currentTimeMillis()
        var rate = 0L
        /** Pour la vitesse moyenne annoncée à la fin : octets reçus, temps vraiment passé à recevoir. */
        var got = 0L
        var gotMs = 0L
        var lastGot = 0L
        fun has(i: Int) = (bits[i / 8].toInt() and (1 shl (i % 8))) != 0
    }
    private val active = ConcurrentHashMap<String, Dl>()
    /** Morceaux demandés à chaque voisin et pas encore arrivés (toutes réceptions confondues). */
    private val peerInflight = ConcurrentHashMap<String, Int>()
    private fun dec(peer: String) { peerInflight.computeIfPresent(peer) { _, v -> if (v <= 1) null else v - 1 } }
    /** Dernière demande de carte des morceaux d'un voisin qui n'a qu'une partie du fichier. */
    private val bitsAskedAt = ConcurrentHashMap<String, Long>()

    /** Les Pages du quartier (Skyblog) : pages, articles, commentaires, abonnements. */
    val pages = Pages(ctx, this)
    /** Le quartier : petites annonces, carte partagée, annuaire des compétences. */
    val quartier = Quartier(ctx, this)

    /**
     * Enregistre une fiche. Pour une page, un article ou un commentaire, seule la version la plus récente de son
     * auteur est gardée (une version plus ancienne qui arrive en retard est ignorée). Rend vrai si elle est nouvelle.
     */
    fun saveVersioned(r: LibRecord): Boolean {
        if (r.kind !in LibRecords.VERSIONED) return db.saveRecord(r)
        val old = db.versions(r.kind, r.subject, r.author)
        if (old.any { it.second >= r.time }) return false
        if (!db.saveRecord(r)) return false
        old.forEach { db.removeRecord(it.first) }
        return true
    }
    /** Heure d'une nouvelle version à moi : toujours après ma version d'avant, même si l'horloge du téléphone a reculé. */
    fun nextTime(kind: String, subject: String, floor: Long): Long = maxOf(floor, (db.versions(kind, subject, me.id).maxOfOrNull { it.second } ?: 0L) + 1)
    /** Publie une fiche que je viens de signer : enregistrée chez moi et donnée aux voisins. */
    fun publish(r: LibRecord): Boolean { val ok = saveVersioned(r); if (ok) spread(listOf(r), except = null); return ok }

    /** Nombre de réceptions en cours. */
    fun activeCount(): Int = active.keys.count { !carrier.isCarried(it) }

    /** Un fichier de cette discussion privée est en cours de réception : ce contact doit revenir pour que ça continue. */
    fun waitsFor(peer: String): Boolean = active.keys.any { c -> chatFiles[c]?.let { it.chat == peer || it.author == peer } == true }
    /** « Récupérer » : rend un message d'erreur, ou null si la réception commence. */
    fun download(cid: String): String? {
        val item = itemFor(cid) ?: return "Fichier inconnu"
        if (mod().isHidden(cid)) return "Ce fichier a été masqué par la modération"
        val l = db.local(cid)
        if (l?.complete == true) return "Déjà sur ton téléphone"
        if (l != null || !settings.serverMode) MeshService.instance?.p2p?.retryNow() // demandé à la main : pas d'attente après un échec
        if (l != null) { db.saveLocal(l.copy(paused = false)); resume(l, item); return null }
        if (usedBytes() + item.size > quotaBytes()) return "Place de la Bibliothèque pleine (${settings.libraryQuotaGb} Go) : supprime des fichiers reçus ou augmente la place dans les réglages"
        if (dir.usableSpace < item.size + 300_000_000L) return "Pas assez de place sur le téléphone"
        val path = File(dir, "$cid.part").absolutePath
        val nl = LibLocal(cid, path, null, item.size, item.pieces, ByteArray((item.pieces + 7) / 8), false, System.currentTimeMillis(), false)
        db.saveLocal(nl)
        resume(nl, item)
        announceHaveSoon()
        return null
    }
    fun pause(cid: String) {
        active.remove(cid)?.let { d -> synchronized(d) { db.saveBits(cid, d.bits); try { d.raf.close() } catch (_: Exception) {} } }
        db.local(cid)?.let { db.saveLocal(it.copy(paused = true)) }
        progress.value = progress.value - cid
    }
    /** Supprime de mon téléphone : la copie reçue est effacée ; mon propre fichier n'est plus partagé (il n'est pas effacé). */
    fun remove(cid: String) {
        active.remove(cid)?.let { d -> synchronized(d) { try { d.raf.close() } catch (_: Exception) {} } }
        val l = db.local(cid)
        l?.path?.let { File(it).delete(); File(File(it).parentFile, "$cid.part").delete() }
        // (Le même original peut être partagé ailleurs, dans la Bibliothèque ou une autre discussion : l'accès reste alors.)
        if (l?.own == true && db.locals().none { it.cid != cid && it.uri == l.uri }) try { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(l.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        File(dir, "$cid.hl").delete()
        db.removeLocal(cid)
        // Mon propre fichier : sa fiche part avec lui, et un retrait signé le fait disparaître aussi chez les autres
        // (sinon il resterait affiché partout, « pas à portée », sans que personne puisse le récupérer).
        val mine = itemsOf(cid).filter { it.author == me.id }
        // « had » : le fichier était à moi, ou je l'avais en entier et je le partageais à mon tour.
        val had = l?.own == true || l?.complete == true
        if (had && mine.any { it.scope != LibScope.PRIVATE }) {
            val del = LibRecords.make("del", JSONObject().put("a", me.id).put("cid", cid).put("t", maxOf(System.currentTimeMillis(), mine.maxOf { it.time } + 1)), me.sigPriv, me.sigPub)
            if (db.saveRecord(del)) spread(listOf(del), except = null)
        }
        if (had || mine.all { it.scope == LibScope.PRIVATE }) mine.forEach { db.removeRecord(it.recordId); itemCache.remove(it.recordId) }
        // Je n'ai plus le fichier : les fiches que leur auteur avait retirées (gardées tant que je l'avais) partent aussi.
        dropRetracted(cid)
        progress.value = progress.value - cid
        announceHaveSoon()
    }

    private fun resume(l: LibLocal, item: LibItem) {
        if (active.containsKey(l.cid) || l.complete || l.path == null) return
        try {
            val f = File(l.path)
            val raf = RandomAccessFile(f, "rw")
            if (raf.length() != item.size) raf.setLength(item.size)
            val bits = if (l.bits.size == (item.pieces + 7) / 8) l.bits.copyOf() else ByteArray((item.pieces + 7) / 8)
            val hlFile = if (carrier.isCarried(l.cid)) carrier.hashFile(l.cid) else File(dir, "${l.cid}.hl")
            val d = Dl(item, raf, bits, hlFile.takeIf { it.exists() }?.readBytes()?.takeIf { it.size == item.pieces * 32 })
            d.have = (0 until item.pieces).count { d.has(it) }
            active[l.cid] = d
            // Tous les morceaux sont là mais le fichier n'avait pas été marqué complet (appli coupée au mauvais moment) : on termine.
            if (d.have >= item.pieces) finish(l.cid, d)
        } catch (e: Exception) { Log.w(tag, "reprise ${l.cid}", e) }
    }
    private fun resumeDownloads() {
        for (l in db.locals()) if (!l.complete && !l.paused && !l.own) itemFor(l.cid)?.let { resume(l, it) }
    }

    /** Voisins reliés qui ont ce fichier (en entier ou en partie). */
    private fun sourcesFor(cid: String, linked: Set<String> = core.connectedPeerIds()): List<String> =
        linked.filter { p -> avail[p]?.let { cid in it.complete || cid in it.partial } == true && (strikes["$p|$cid"] ?: 0) < 3 }
    /** Morceaux faux donnés par un voisin pour un contenu : au troisième, on ne le lui demande plus. */
    private val strikes = ConcurrentHashMap<String, Int>()
    private fun strike(from: String, cid: String) { strikes.merge("$from|$cid", 1, Int::plus) }

    private fun tickDownloads() {
        if (active.isEmpty()) { if (progress.value.isNotEmpty()) progress.value = emptyMap(); return }
        val now = System.currentTimeMillis()
        val linked = core.connectedPeerIds()
        val prog = HashMap<String, LibProgress>()
        // Mes réceptions d'abord ; ce que je porte pour les autres ensuite, les plus petits d'abord, et seulement si rien à moi n'attend le Wi-Fi.
        var mineWaits = false
        for ((cid, d) in active.entries.sortedBy { if (carrier.isCarried(it.key)) it.value.item.size else 0L }.map { it.key to it.value }) synchronized(d) {
            val carried = carrier.isCarried(cid)
            if (carried && active[cid] !== d) return@synchronized
            if (mod().isHidden(cid)) { active.remove(cid); try { d.raf.close() } catch (_: Exception) {}; return@synchronized }
            // Demandes restées sans réponse : on les reposera (à ce voisin ou à un autre).
            val it = d.inflight.entries.iterator()
            while (it.hasNext()) {
                val (i, pr) = it.next().let { e -> e.key to e.value }
                val wifi = core.hasWifiLink(pr.first)
                if (i < 0 || pr.first !in linked || now - pr.second > (if (wifi) 25_000 else 150_000)) { it.remove(); dec(pr.first) }
            }
            if (carried) {
                if (d.have >= d.item.pieces) { finish(cid, d); return@synchronized } // il manquait seulement la liste chiffrée
                if (mineWaits || !carrier.powered()) return@synchronized
            }
            var sources = sourcesFor(cid, linked).filter { (d.item.bleOk && !carried) || core.hasWifiLink(it) }
            var note: String? = null
            if (sources.isEmpty()) note = if (sourcesFor(cid, linked).isNotEmpty()) "Le voisin qui l'a n'est relié qu'en Bluetooth : ce fichier est trop gros, il faut le Wi-Fi" else "En attente d'un voisin qui a ce fichier"
            // Personne en Wi-Fi alors qu'il reste plus de 100 Ko : on ouvre le Wi-Fi de secours avec un voisin qui a le fichier.
            val left = (d.item.pieces - d.have).toLong() * d.item.pieceSize
            if (left > 100_000L || carried) MeshService.instance?.p2p?.let { w ->
                val all = sourcesFor(cid, linked)
                if (all.isNotEmpty() && all.none { core.hasWifiLink(it) }) {
                    val opening = w.openingWith
                    if (opening != null && opening in all) note = "Ouverture du Wi-Fi avec ce voisin…"
                    else if (now - d.lastWifiAsk > 15_000) {
                        d.lastWifiAsk = now
                        all.filter { w.canOpen(it) }.let { l -> l.firstOrNull { avail[it]?.complete?.contains(cid) == true } ?: l.firstOrNull() }
                            ?.let { w.open(it, fr.proximo.app.mesh.P2pTransport.LIB, auto = true) }
                    }
                    if (note != null && opening == null && !d.item.bleOk) (w.whyNot(all.first())?.let { "Trop gros pour le Bluetooth, il faut le Wi-Fi : $it" } ?: all.firstNotNullOfOrNull { w.retryNote(it) })?.let { note = it }
                }
            }
            if (!carried && sources.isEmpty() && sourcesFor(cid, linked).isNotEmpty()) mineWaits = true
            // Liste des empreintes des morceaux : demandée une fois au premier voisin qui a le fichier.
            if (d.hl == null) {
                if (sources.isNotEmpty() && now - d.lastHlAsk > 10_000) {
                    d.lastHlAsk = now
                    val src = sources.firstOrNull { avail[it]?.complete?.contains(cid) == true } ?: sources.first()
                    send(src, JSONObject().put("c", if (carried) "chl?" else "hl?").put("id", cid))
                }
                if (!carried) prog[cid] = LibProgress(d.have, d.item.pieces, 0, sources.size, note ?: "Préparation…")
                return@synchronized
            }
            // Voisins qui n'ont qu'une partie : on leur demande leur carte des morceaux toutes les 20 s.
            for (s in sources) if (avail[s]?.complete?.contains(cid) != true) {
                val k = "$s|$cid"
                if (now - (bitsAskedAt[k] ?: 0L) > 20_000) { bitsAskedAt[k] = now; send(s, JSONObject().put("c", "bits?").put("id", cid)) }
            }
            sources = sources.sortedByDescending { core.hasWifiLink(it) }
            for (s in sources) {
                requestPieces(cid, d, s, now)
            }
            if (now - d.windowStart > 2000) { d.rate = d.bytesWindow * 1000 / (now - d.windowStart); d.bytesWindow = 0; d.windowStart = now }
            if (now - d.lastSave > 3000) { d.lastSave = now; db.saveBits(cid, d.bits) }
            if (!carried) prog[cid] = LibProgress(d.have, d.item.pieces, d.rate, sources.size, note)
            else if (!carrier.listFile(cid).exists() && now - d.lastHlAsk > 10_000) sources.firstOrNull()?.let { d.lastHlAsk = now; send(it, JSONObject().put("c", "chl?").put("id", cid)) }
        }
        progress.value = prog
    }

    /** Combien de morceaux on demande d'avance à ce voisin : un en Bluetooth ; en Wi-Fi, environ deux secondes de réception (12 Mo au plus). */
    private fun windowFor(d: Dl, s: String): Int = when {
        !core.hasWifiLink(s) -> 1
        // Très gros fichier (morceaux de 4 Mo) : deux ou trois d'avance suffisent à remplir la liaison.
        d.item.pieceSize > 2_000_000 -> if (core.bulkBudgetOf(s) <= 2_000_000) 1 else 3
        core.bulkBudgetOf(s) <= 2_000_000 -> 6
        else -> maxOf(6, ((d.rate * 2).coerceIn(4_000_000L, 12_000_000L) / d.item.pieceSize).toInt())
    }

    /** Demande à ce voisin autant de morceaux que sa fenêtre le permet. À appeler sous le verrou de [d]. */
    private fun requestPieces(cid: String, d: Dl, s: String, now: Long) {
        if ((busyUntil[s] ?: 0L) > now) return
        val complete = avail[s]?.complete?.contains(cid) == true
        val peerBits = if (complete) null else peerBitmaps["$s|$cid"]
        if (!complete && peerBits == null) return
        val window = windowFor(d, s)
        while ((peerInflight[s] ?: 0) < window) {
            val i = nextPiece(d) { idx -> complete || (peerBits != null && idx / 8 < peerBits.size && (peerBits[idx / 8].toInt() and (1 shl (idx % 8))) != 0) } ?: break
            d.inflight[i] = s to now
            peerInflight.merge(s, 1, Int::plus)
            send(s, JSONObject().put("c", "get").put("id", cid).put("i", i))
        }
    }

    /** Prochain morceau à demander : ceux que le lecteur attend d'abord, puis dans l'ordre. */
    private fun nextPiece(d: Dl, sourceHas: (Int) -> Boolean): Int? {
        while (d.focus.isNotEmpty() && (d.focus.first() >= d.item.pieces || d.has(d.focus.first()))) d.focus.removeFirst()
        for (i in d.focus) if (!d.has(i) && i !in d.inflight && sourceHas(i)) return i
        for (i in 0 until d.item.pieces) if (!d.has(i) && i !in d.inflight && sourceHas(i)) return i
        return null
    }

    private fun onPiece(cid: String, i: Int, wire: ByteArray, from: String) {
        val d = active[cid] ?: return
        var finished = false
        val data = unlock(cid, i.toString(), wire) ?: run { strike(from, cid); synchronized(d) { d.inflight.remove(i)?.let { dec(it.first) } }; return }
        val sum = Crypto.sha256(data) // hors du verrou : deux morceaux peuvent être vérifiés en même temps
        synchronized(d) {
            val hl = d.hl ?: return
            if (i < 0 || i >= d.item.pieces || d.has(i)) { d.inflight.remove(i)?.let { dec(it.first) }; return }
            val expected = if (i == d.item.pieces - 1) (d.item.size - i.toLong() * d.item.pieceSize).toInt() else d.item.pieceSize
            val hashOk = sum.contentEquals(hl.copyOfRange(i * 32, i * 32 + 32))
            val ok = data.size == expected && hashOk
            d.inflight.remove(i)?.let { dec(it.first) }
            // Bonne empreinte mais pas la taille annoncée : c'est la fiche qui ment, pas le voisin.
            if (!ok) { Log.w(tag, "morceau $i faux de $from"); if (!hashOk) strike(from, cid); if (hashOk) scope.launch { dropLying(cid, d.item) }; return }
            if (!active.containsKey(cid)) return // mis en pause ou supprimé pendant la vérification
            d.raf.seek(i.toLong() * d.item.pieceSize); d.raf.write(data)
            d.bits[i / 8] = (d.bits[i / 8].toInt() or (1 shl (i % 8))).toByte()
            d.have++; d.bytesWindow += data.size
            if (d.have == 1) announceHaveSoon() // je deviens une source partielle pour les autres
            val now = System.currentTimeMillis()
            if (now - d.lastGot < 3000) d.gotMs += now - d.lastGot
            d.lastGot = now; d.got += data.size
            if (d.have >= d.item.pieces) finished = true
            // En Wi-Fi, le morceau suivant est demandé tout de suite, sans attendre le prochain tour (0,4 s).
            else if (core.hasWifiLink(from) && !mod().isHidden(cid)) requestPieces(cid, d, from, now)
        }
        if (finished) finish(cid, d)
    }

    /** « (8,2 Mo/s en moyenne) » pour un fichier assez gros, sinon rien ; noté aussi dans le journal du Wi-Fi de secours. */
    private fun speed(d: Dl): String {
        if (d.got < 5_000_000 || d.gotMs < 500) return ""
        val v = String.format(java.util.Locale.FRANCE, "%.1f", d.got / 1000.0 / d.gotMs)
        fr.proximo.app.mesh.P2pLog.add("fichier reçu : ${d.got / 1_000_000} Mo à $v Mo/s en moyenne")
        return " ($v Mo/s en moyenne)"
    }

    private fun finish(cid: String, d: Dl) {
        if (carrier.isCarried(cid)) {
            if (!carrier.listFile(cid).exists()) return // demandée au prochain tour
            synchronized(d) { if (active.remove(cid) == null) return; try { d.raf.close() } catch (_: Exception) {} }
            db.local(cid)?.let { db.saveLocal(it.copy(complete = true, bits = ByteArray(0))) }
            carrier.onComplete(cid); announceHaveSoon()
            return
        }
        synchronized(d) { try { d.raf.close() } catch (_: Exception) {} }
        active.remove(cid)
        val l = db.local(cid) ?: return
        val part = File(l.path ?: return)
        val final = File(dir, "$cid.${d.item.ext}")
        if (!part.renameTo(final)) { Log.w(tag, "renommage $cid"); return }
        db.saveLocal(l.copy(path = final.absolutePath, complete = true, bits = ByteArray(0)))
        progress.value = progress.value - cid
        announceHaveSoon()
        chatFiles[cid]?.let { if (!it.mine) { carrier.arrived(it, me.id); fr.proximo.app.core.Saver.arrived(ctx, it.mid) } }
        fr.proximo.app.mesh.MeshService.instance?.messenger?.event((if (isChat(cid)) "Fichier reçu : « ${d.item.title} »" else "Bibliothèque : « ${d.item.title} » est sur ton téléphone") + speed(d))
    }

    // ---------- lecture pendant la réception ----------
    /** Le lecteur a besoin de ce morceau : il passe en tête des demandes. Rend vrai quand il est là. */
    fun want(cid: String, piece: Int): Boolean {
        val l = db.local(cid) ?: return false
        if (l.complete || l.own) return true
        val d = active[cid] ?: return false
        synchronized(d) {
            if (d.has(piece)) return true
            d.focus.remove(piece)
            // Le morceau demandé puis les trois suivants (le lecteur lit dans l'ordre).
            for (k in 3 downTo 0) if (piece + k < d.item.pieces && !d.has(piece + k)) { d.focus.remove(piece + k); d.focus.addFirst(piece + k) }
        }
        return false
    }
    fun hasPiece(cid: String, piece: Int): Boolean {
        val d = active[cid]
        if (d != null) synchronized(d) { return d.has(piece) }
        return db.local(cid)?.has(piece) == true
    }
    /** Fichier à lire pour un contenu (fichier reçu, en cours, ou mon original). */
    fun openRead(cid: String): ReadHandle? {
        val l = db.local(cid) ?: return null
        return try {
            if (l.own) { val pfd = ctx.contentResolver.openFileDescriptor(Uri.parse(l.uri), "r") ?: return null; ReadHandle(FileInputStream(pfd.fileDescriptor).channel, pfd) }
            else ReadHandle(RandomAccessFile(File(l.path ?: return null), "r").channel, null)
        } catch (e: Exception) { Log.w(tag, "lecture $cid", e); null }
    }
    class ReadHandle(val ch: java.nio.channels.FileChannel, private val pfd: android.os.ParcelFileDescriptor?) : java.io.Closeable {
        fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int = ch.read(ByteBuffer.wrap(buf, off, len), pos)
        override fun close() { try { ch.close() } catch (_: Exception) {}; try { pfd?.close() } catch (_: Exception) {} }
    }

    /** Lien à donner à une autre appli (lecteur PDF, livres…) pour un fichier entièrement sur le téléphone. */
    fun shareUri(cid: String): Uri? {
        val l = db.local(cid) ?: return null
        if (l.own) return Uri.parse(l.uri)
        if (!l.complete) return null
        return androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(l.path ?: return null))
    }

    // =============== modération ===============
    private fun signMod(action: String, subject: String, reason: String = "", subjectName: String = "", extra: (JSONObject) -> Unit = {}): LibRecord? {
        val admin = adminPriv()
        val (priv, pub, by) = if (admin != null) Triple(admin, LibRecords.ADMIN_PUB, LibRecords.ADMIN_ID) else Triple(me.sigPriv, me.sigPub, me.id)
        if (admin == null && (action in LibRecords.ADMIN_ONLY || !mod().isModerator(me.id))) return null
        val d = JSONObject().put("a", action).put("s", subject).put("r", reason.take(200)).put("t", System.currentTimeMillis()).put("by", by)
            .put("n", if (admin != null) "Super admin" else me.name).put("sn", subjectName.take(40))
        extra(d)
        val rec = LibRecords.make("mod", d, priv, pub)
        db.saveRecord(rec)
        spread(listOf(rec), except = null)
        applyModeration()
        return rec
    }
    fun hide(cid: String, reason: String): Boolean = signMod("hide", cid, reason) != null
    fun unhide(cid: String): Boolean = signMod("unhide", cid) != null
    fun dismiss(cid: String): Boolean = signMod("dismiss", cid) != null
    fun ban(authorId: String, name: String): Boolean = authorId != me.id && authorId != LibRecords.ADMIN_ID && signMod("ban", authorId, subjectName = name) != null
    fun unban(authorId: String): Boolean = signMod("unban", authorId) != null
    /** Nommer un modérateur (super admin seulement) : un contact dont on a la clé. */
    fun nominate(contactId: String): Boolean {
        val c = msgDb.contact(contactId)?.takeIf { it.sigPub.size == 32 } ?: return false
        return signMod("mod+", c.id, subjectName = c.name) { it.put("mp", B64.enc(c.sigPub)) } != null
    }
    fun revoke(modId: String): Boolean = signMod("mod-", modId) != null

    /** Signaler un fichier : le signalement signé part vers le super admin et les modérateurs. */
    fun report(cid: String, reason: String) {
        val d = JSONObject().put("c", cid).put("r", reason.take(200)).put("t", System.currentTimeMillis()).put("by", me.id).put("n", me.name)
        val rec = LibRecords.make("rep", d, me.sigPriv, me.sigPub)
        db.saveRecord(rec)
        spread(listOf(rec), except = null)
    }

    /** Fichier masqué : les copies reçues sont effacées partout (mon propre original n'est jamais effacé, seulement plus partagé). */
    private fun applyModeration() {
        val m = mod()
        for (l in db.locals()) if (!l.own && m.isHidden(l.cid)) remove(l.cid)
    }

    // =============== échanges avec les voisins ===============
    /** Disponibilités annoncées par chaque voisin relié : contenus complets et partiels. */
    private class Avail(val complete: Set<String>, val partial: Set<String>)
    private val avail = ConcurrentHashMap<String, Avail>()
    private val peerBitmaps = ConcurrentHashMap<String, ByteArray>()
    /** Voisins dont la file d'envoi est pleine : on ne leur demande rien jusqu'à cette heure. */
    private val busyUntil = ConcurrentHashMap<String, Long>()

    /** Où en est la réception des fiches d'un voisin (fichiers, pages, annonces…). */
    private class Sync { @Volatile var done = false; @Volatile var doneAt = 0L; @Volatile var lastRx = 0L; @Volatile var speaksFin = false; val busy = java.util.concurrent.atomic.AtomicBoolean(false) }
    private val syncs = ConcurrentHashMap<String, Sync>()
    fun onPeerAppeared(peerId: String) {
        scope.launch {
            delay(300)
            try {
                sendHave(peerId)
                carrier.recent().let { if (it.isNotEmpty()) send(peerId, JSONObject().put("c", "cdn"), it) }
                syncWith(peerId)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(tag, "voisin $peerId", e) }
        }
    }
    /**
     * Demande ses fiches à un voisin, et recommence si la réponse se perd (liaison coupée, trame perdue). Le voisin dit
     * « fin » quand il a tout donné ; une version plus ancienne ne le dit pas : on s'arrête alors quand ses fiches n'arrivent plus.
     */
    private suspend fun syncWith(peerId: String) {
        val s = syncs.getOrPut(peerId) { Sync() }
        if (System.currentTimeMillis() - s.doneAt < 180_000 || !s.busy.compareAndSet(false, true)) return
        try {
            s.done = false
            for (wait in SYNC_WAITS) {
                if (peerId !in core.connectedPeerIds()) return // la prochaine liaison recommencera aussitôt
                val from = System.currentTimeMillis()
                val sent = sendSummary(peerId)
                val asked = System.currentTimeMillis()
                while (sent && !s.done && System.currentTimeMillis() - maxOf(asked, s.lastRx) < wait) { delay(250); if (peerId !in core.connectedPeerIds()) return }
                if (s.done || (!s.speaksFin && s.lastRx >= from)) { s.doneAt = System.currentTimeMillis(); return }
                if (!sent) delay(2000)
            }
            // Ancienne version qui n'avait rien à donner (elle ne répond pas) : inutile d'insister avant un moment.
            if (!s.speaksFin) s.doneAt = System.currentTimeMillis()
        } finally { s.busy.set(false) }
    }
    private fun cleanAvailability() {
        val linked = core.connectedPeerIds()
        val gone = avail.keys.filter { it !in linked }
        if (gone.isNotEmpty()) { gone.forEach { avail.remove(it) }; peerBitmaps.keys.removeAll { k -> gone.any { k.startsWith("$it|") } }; availTick.value++ }
    }

    /** Puis-je donner cette fiche à ce voisin ? (portée « Mes contacts » : seulement par son auteur, à ses contacts ; « Privé » : jamais.) */
    private fun pushable(h: LibRecordHead, peerId: String, m: ModState): Boolean = when (h.kind) {
        "item" -> when (h.scope) {
            LibScope.PRIVATE -> false
            LibScope.CONTACTS -> h.author == me.id && msgDb.contact(peerId)?.accepted == true
            // Une fiche retirée par son auteur, que je garde avec ma copie, n'est plus proposée : les autres la refuseraient à chaque fois.
            else -> !m.isHidden(h.subject) && !m.isBanned(h.author) && (h.author == me.id || db.record(h.id)?.let { r -> db.versions("del", h.subject, h.author).none { it.second >= r.time } } != false)
        }
        "page", "post", "com", "ad", "poi", "skill" -> !m.isHidden(h.subject) && !m.isBanned(h.author)
        // Les décisions d'un modérateur renvoyé ne circulent plus.
        "mod" -> h.author == LibRecords.ADMIN_ID || !m.isRevoked(h.author)
        else -> true
    }
    private fun pushable(r: LibRecord, peerId: String, m: ModState) = pushable(LibRecordHead(r.id, r.kind, r.subject, r.author, r.scope), peerId, m)

    /**
     * Sommaire : les 8 premiers octets de chacune de mes fiches. Il me renverra celles que je n'ai pas.
     * Envoyé en parts de 1 500 fiches (12 Ko), une à la fois, pour laisser passer les messages entre deux en Bluetooth.
     */
    private suspend fun sendSummary(peerId: String): Boolean {
        val ids = db.heads().map { it.id }.take(LibraryDb.MAX_RECORDS)
        val parts = maxOf(1, (ids.size + SUM_PART - 1) / SUM_PART)
        for (k in 0 until parts) {
            if (!waitRoom(peerId)) return false
            val bin = ByteArrayOutputStream(SUM_PART * 8)
            for (id in ids.subList(k * SUM_PART, minOf(ids.size, (k + 1) * SUM_PART))) bin.write(Hex.dec(id.take(16)))
            if (!send(peerId, JSONObject().put("c", "sum").put("k", k).put("of", parts), bin.toByteArray(), Frame.FLAG_LIST)) return false
        }
        return true
    }
    /** Sommaires en cours de réception, par voisin. */
    private val sumParts = ConcurrentHashMap<String, Pair<HashSet<String>, HashSet<Int>>>()
    private fun onSummary(peerId: String, k: Int, of: Int, bin: ByteArray) {
        if (of !in 1..(LibraryDb.MAX_RECORDS / SUM_PART + 2) || k !in 0 until of) return
        val acc = if (k == 0) (HashSet<String>() to HashSet<Int>()).also { sumParts[peerId] = it } else sumParts[peerId] ?: return
        for (x in 0 until bin.size / 8) acc.first.add(Hex.enc(bin.copyOfRange(x * 8, x * 8 + 8)))
        acc.second.add(k)
        if (acc.second.size < of) return
        sumParts.remove(peerId)
        val theirs = acc.first
        val m = mod()
        val missing = db.heads().filter { it.id.take(16) !in theirs && pushable(it, peerId, m) }
        // Les décisions de modération et les retraits d'abord (ils masquent peut-être des fichiers de la liste), puis les fichiers,
        // puis le reste (pages et articles, dont les photos pèsent bien plus lourd).
        val ids = missing.sortedBy { when (it.kind) { "mod" -> 0; "del" -> 1; "item" -> 2; else -> 3 } }.map { it.id }
        // Il redemande : l'envoi précédent, calculé sur une liste dépassée, laisse la place à celui-ci.
        serving.put(peerId, scope.launch {
            try { if (sendRecords(peerId, ids) && waitRoom(peerId)) send(peerId, JSONObject().put("c", "fin"), flags = Frame.FLAG_LIST) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(tag, "fiches pour $peerId", e) }
        })?.cancel()
    }
    private val serving = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    /**
     * Attend que les listes déjà confiées à la liaison soient presque parties (Bluetooth lent) ; les photos et les fichiers
     * en attente ne comptent pas, ils passent après. Rend false s'il est parti, ou si plus rien n'avance depuis 30 s.
     */
    private suspend fun waitRoom(peerId: String): Boolean {
        var last = Int.MAX_VALUE; var moved = System.currentTimeMillis()
        while (true) {
            val n = core.listBacklogOf(peerId)
            if (peerId !in core.connectedPeerIds()) return false
            if (n <= 6000) return true
            val now = System.currentTimeMillis()
            if (n < last) moved = now else if (now - moved > 30_000) return false
            last = n
            delay(50)
        }
    }
    /** Envoie des fiches par paquets : ~120 Ko en Wi-Fi direct, ~12 Ko en Bluetooth (un paquet à la fois). */
    private suspend fun sendRecords(peerId: String, ids: List<String>): Boolean {
        var batch = JSONArray(); var bytes = 0
        suspend fun flush(): Boolean {
            if (batch.length() == 0) return true
            if (!waitRoom(peerId)) return false
            if (!send(peerId, JSONObject().put("c", "rec"), batch.toString().toByteArray(), Frame.FLAG_LIST)) return false
            batch = JSONArray(); bytes = 0
            return true
        }
        var left = db.jsonBytes(ids)
        for (id in ids) {
            val j = db.json(id) ?: continue
            // (Relu à chaque fois : un Wi-Fi peut s'ouvrir ou se fermer en cours de route.)
            val limit = if (core.hasWifiLink(peerId)) 120_000 else 12_000
            if (bytes > 0 && bytes + j.length > limit && !flush()) return false
            // Longue liste : le Wi-Fi s'ouvre ; le Bluetooth commence sans attendre, et la suite passe par le Wi-Fi dès qu'il est là.
            if (bytes == 0) core.heavyFor(peerId, left)
            batch.put(j); bytes += j.length; left -= j.length
        }
        return flush()
    }
    /** Fiches nouvelles (les miennes ou reçues) : données tout de suite aux voisins reliés, qui feront de même. */
    private fun spread(recs: List<LibRecord>, except: String?) {
        if (recs.isEmpty()) return
        scope.launch(gossipDispatcher) {
            val m = mod()
            for (p in core.connectedPeerIds()) {
                if (p == except) continue
                val l = recs.filter { pushable(it, p, m) }
                // Chacun son envoi : un voisin lent ne retarde pas les autres.
                if (l.isNotEmpty()) scope.launch { sendRecords(p, l.map { it.id }) }
            }
        }
    }
    /**
     * Réparation : un fichier que j'avais partagé puis supprimé avec une ancienne version restait affiché partout
     * (« partagé par toi, pas à portée »). Ses fiches sont retirées ici et chez les autres.
     */
    private fun retractOrphans() {
        val orphans = allItems().filter { it.author == me.id && db.local(it.cid)?.let { l -> l.own || l.complete } != true }
        for ((cid, l) in orphans.groupBy { it.cid }) {
            if (l.any { it.scope != LibScope.PRIVATE }) {
                val del = LibRecords.make("del", JSONObject().put("a", me.id).put("cid", cid).put("t", maxOf(System.currentTimeMillis(), l.maxOf { it.time } + 1)), me.sigPriv, me.sigPub)
                if (db.saveRecord(del)) spread(listOf(del), except = null)
            }
            l.forEach { db.removeRecord(it.recordId); itemCache.remove(it.recordId) }
        }
    }

    private val QUARTIER_KINDS = setOf("ad", "poi", "skill")
    /**
     * Un auteur a retiré son fichier. Comme sur Internet : si j'ai déjà le fichier en entier, je le garde avec sa fiche
     * (il reste lisible et je peux continuer à le donner). Sinon sa fiche disparaît d'ici, avec la réception commencée.
     */
    private fun retract(del: LibRecord) {
        val cid = del.subject
        if (db.local(cid)?.let { it.complete || it.own } == true) {
            // Comme sur Internet : j'ai déjà le fichier en entier, je le garde et je peux continuer à le donner.
            // La fiche de l'auteur s'en va (il l'a retirée) ; à sa place, une fiche à mon nom : c'est moi qui le partage désormais.
            val gone = itemsOf(cid).filter { it.author == del.author && it.time <= del.time }
            if (gone.isEmpty()) return
            if (itemsOf(cid).none { it.author == me.id }) try {
                val d = LibRecords.data(db.record(gone.first().recordId) ?: return).put("a", me.id).put("an", me.name).put("t", System.currentTimeMillis()).put("sc", LibScope.ALL)
                val rec = LibRecords.make("item", d, me.sigPriv, me.sigPub)
                if (LibRecords.verify(rec.json, System.currentTimeMillis()) != null && db.saveRecord(rec)) spread(listOf(rec), except = null)
            } catch (e: Exception) { Log.w(tag, "reprise du partage", e); return }
            if (itemsOf(cid).any { it.author == me.id }) gone.forEach { db.removeRecord(it.recordId); itemCache.remove(it.recordId) }
            return
        }
        dropRetracted(cid)
        if (itemsOf(cid).isEmpty() && db.local(cid) != null) remove(cid)
    }
    /**
     * Enlève d'ici les fiches de ce contenu retirées par leur auteur (à appeler seulement quand je n'ai pas le fichier en entier).
     * S'il ne reste aucune fiche d'une vidéo, ses sous-titres que je n'ai pas partent avec elle.
     */
    private fun dropRetracted(cid: String) {
        val gone = itemsOf(cid).filter { i -> db.versions("del", cid, i.author).any { it.second >= i.time } }
        if (gone.isEmpty()) return
        gone.forEach { db.removeRecord(it.recordId); itemCache.remove(it.recordId) }
        if (itemsOf(cid).isNotEmpty()) return
        for (s in allItems().filter { it.forCid == cid }) {
            val sl = db.local(s.cid)
            if (sl != null && (sl.complete || sl.own)) continue
            db.removeRecord(s.recordId); itemCache.remove(s.recordId)
            if (sl != null) remove(s.cid)
        }
    }
    /** Ce téléphone partage-t-il lui-même un fichier de ce nom ? (pour l'appli CoMaps mise par le serveur) */
    fun sharesOwnFile(fileName: String): Boolean = fileName.isNotBlank() && db.locals().any { it.own && Uri.decode(it.uri ?: "").endsWith("/$fileName") }

    private fun onRecords(peerId: String, bin: ByteArray) {
        val arr = try { JSONArray(String(bin)) } catch (e: Exception) { return }
        val now = System.currentTimeMillis()
        val fresh = ArrayList<LibRecord>()
        var modChanged = false; var newReports = 0
        for (k in 0 until minOf(arr.length(), 2000)) {
            val r = LibRecords.verify(arr.optString(k), now) ?: continue
            if (db.hasRecord(r.id)) continue
            // Une fiche « Mes contacts » ne vient que de son auteur, en direct.
            if (r.kind == "item" && r.scope == LibScope.CONTACTS && r.author != peerId) continue
            // Auteur bloqué par la modération : ses annonces, points et fiches ne sont ni gardés ni relayés.
            if (r.kind in QUARTIER_KINDS && mod().isBanned(r.author)) continue
            // Modérateur renvoyé par le super admin : ses décisions ne sont plus acceptées, quelle que soit l'heure qu'il y
            // écrit (il pourrait la reculer pour faire croire qu'elles datent de son mandat).
            if (r.kind == "mod" && r.author != LibRecords.ADMIN_ID && mod().isRevoked(r.author)) continue
            // Fichier retiré par son auteur : sa fiche d'avant le retrait n'est plus acceptée (une fiche déjà gardée ici,
            // parce que j'ai le fichier, n'est pas touchée : cette règle ne regarde que les fiches qui arrivent).
            if (r.kind == "item" && db.versions("del", r.subject, r.author).any { it.second >= r.time }) continue
            if (saveVersioned(r)) {
                fresh.add(r)
                if (r.kind == "mod") modChanged = true
                if (r.kind == "rep") newReports++
                if (r.kind == "post") pages.onNewPost(r)
                if (r.kind == "del") retract(r)
            }
        }
        if (modChanged) applyModeration()
        if (newReports > 0 && canModerate()) notifyReports()
        // Les fiches « Mes contacts » ne sont jamais redonnées par quelqu'un d'autre que leur auteur.
        spread(fresh.filter { !(it.kind == "item" && it.scope == LibScope.CONTACTS) }, except = peerId)
    }

    // ---------- disponibilités ----------
    @Volatile private var haveQueued = false
    fun announceHaveSoon() {
        if (haveQueued) return
        haveQueued = true
        scope.launch(gossipDispatcher) { delay(2000); haveQueued = false; for (p in core.connectedPeerIds()) try { sendHave(p) } catch (_: Exception) {} }
    }
    /** Ce que je peux lui fournir : contenus complets, puis contenus partiels (16 octets chacun). */
    private fun sendHave(peerId: String) {
        val complete = ArrayList<String>(); val partial = ArrayList<String>()
        for (l in db.locals()) {
            if (!canServe(l.cid, peerId)) continue
            if (l.complete || l.own) complete.add(l.cid) else if (l.count() > 0) partial.add(l.cid)
        }
        val bin = ByteArrayOutputStream((complete.size + partial.size) * 16)
        for (c in complete + partial) bin.write(Hex.dec(c))
        send(peerId, JSONObject().put("c", "have").put("nc", complete.size).put("cy", carrier.offered()), bin.toByteArray(), Frame.FLAG_LIST)
    }
    private fun onHave(peerId: String, nc: Int, bin: ByteArray) {
        val all = (0 until bin.size / 16).map { Hex.enc(bin.copyOfRange(it * 16, it * 16 + 16)) }
        avail[peerId] = Avail(all.take(nc).toHashSet(), all.drop(nc).toHashSet())
        for (c in all.take(nc)) carrier.onPeerComplete(peerId, c)
        // Un membre annonce qu'il a en entier un fichier que j'ai envoyé : je le note (« Récupéré »).
        for (c in all.take(nc)) chatFiles[c]?.let { if (it.mine && peerId !in it.got && member(it, peerId)) putChat(it.copy(got = it.got + peerId)) }
        availTick.value++
    }

    /** Puis-je donner ce contenu à ce voisin ? */
    private fun canServe(cid: String, peerId: String): Boolean {
        chatFiles[cid]?.let { return !it.inline && it.mid.isNotEmpty() && (member(it, peerId) || carrier.givenTo(cid, peerId)) }
        // Un fichier que je porte : ses morceaux sont chiffrés, je les donne à qui les demande (seul le destinataire pourra les ouvrir).
        if (carrier.isCarried(cid)) return true
        val m = mod()
        if (m.isHidden(cid)) return false
        // Une fiche retirée par son auteur (ou repassée en privé) : je garde ma copie, mais je ne la redonne plus à personne.
        val items = itemsOf(cid).filter { i -> i.author == me.id || db.versions("del", cid, i.author).none { it.second >= i.time } }
        if (items.isEmpty()) return false
        // Ma propre fiche est privée : je ne le donne à personne, même si quelqu'un d'autre le partage à tout le monde.
        val mine = items.filter { it.author == me.id }
        if (mine.isNotEmpty() && mine.all { it.scope == LibScope.PRIVATE }) return false
        // Public (au moins une fiche « Tout le monde » d'un auteur non bloqué) : tout le monde peut le récupérer.
        if (items.any { it.scope == LibScope.ALL && !m.isBanned(it.author) }) return true
        // « Mes contacts » : seulement moi, l'auteur, à mes contacts.
        return items.any { it.scope == LibScope.CONTACTS && it.author == me.id } && msgDb.contact(peerId)?.accepted == true
    }

    private fun readPiece(l: LibLocal, item: LibItem, i: Int): ByteArray? {
        val len = if (i == item.pieces - 1) (item.size - i.toLong() * item.pieceSize).toInt() else item.pieceSize
        val h = openRead(l.cid) ?: return null
        return h.use { r ->
            val buf = ByteArray(len); var got = 0
            while (got < len) { val n = r.read(i.toLong() * item.pieceSize + got, buf, got, len - got); if (n <= 0) break; got += n }
            if (got == len) buf else null
        }
    }

    // =============== trames ===============
    /** Charge utile : [longueur de l'en-tête sur 2 octets][en-tête JSON][données]. */
    fun send(peerId: String, head: JSONObject, bin: ByteArray = ByteArray(0), flags: Int = 0): Boolean {
        val h = head.toString().toByteArray()
        val payload = ByteArray(2 + h.size + bin.size)
        payload[0] = (h.size shr 8).toByte(); payload[1] = h.size.toByte()
        System.arraycopy(h, 0, payload, 2, h.size); System.arraycopy(bin, 0, payload, 2 + h.size, bin.size)
        return core.sendTo(peerId, Frame(Frame.LIB, 0, 0, flags, Frame.newId(), core.myIdBytes(), Hex.dec(peerId), payload).encode())
    }

    /** Rend true si la trame était pour la Bibliothèque. Le travail lourd part en tâche de fond (la réception des messages n'attend pas). */
    fun handle(f: Frame, fromPeer: String): Boolean {
        if (f.type != Frame.LIB) return false
        val p = f.payload
        if (p.size < 2) return true
        val len = ((p[0].toInt() and 0xff) shl 8) or (p[1].toInt() and 0xff)
        if (len <= 0 || 2 + len > p.size) return true
        val head = try { JSONObject(String(p, 2, len)) } catch (e: Exception) { return true }
        val bin = p.copyOfRange(2 + len, p.size)
        val from = f.fromHex
        val id = head.optString("id")
        when (head.optString("c")) {
            "sum" -> scope.launch(gossipDispatcher) { onSummary(from, head.optInt("k", 0), head.optInt("of", 1), bin) }
            "rec" -> { syncs.getOrPut(from) { Sync() }.lastRx = System.currentTimeMillis(); scope.launch(gossipDispatcher) { onRecords(from, bin) } }
            "fin" -> syncs.getOrPut(from) { Sync() }.let { it.speaksFin = true; it.done = true }
            "have" -> { carrier.onRoom(from, head.optLong("cy")); onHave(from, head.optInt("nc"), bin) }
            // Portage : proposition, réponse, empreintes des morceaux chiffrés, reçus des destinataires.
            "cof" -> scope.launch(gossipDispatcher) { carrier.onOffer(from, head) }
            "cok" -> scope.launch(gossipDispatcher) { carrier.onAccepted(from, id) }
            "cno" -> carrier.onRefused(from, id, head.optString("why"))
            "cdn" -> scope.launch(gossipDispatcher) { carrier.onReceipts(from, bin) }
            "chl?" -> scope.launch(serveDispatcher) {
                if (!LibRecords.HEX32.matches(id) || !canServe(id, from) || carrier.row(id) == null) return@launch
                for ((c, file) in listOf("lhl" to carrier.listFile(id), "chl" to carrier.hashFile(id))) if (file.exists()) file.readBytes().let { send(from, JSONObject().put("c", c).put("id", id), it, if (it.size > 600_000) Frame.FLAG_WIFI_ONLY else 0) }
            }
            "chl", "lhl" -> {
                val d = active[id] ?: return true
                val c = carrier.row(id)?.takeIf { it.holding } ?: return true
                val list = head.optString("c") == "lhl"
                if (Hex.enc(Crypto.sha256(bin)) != (if (list) c.lroot else c.root)) { strike(from, id); return true }
                synchronized(d) {
                    val file = if (list) carrier.listFile(id) else carrier.hashFile(id)
                    if (!file.exists()) file.writeBytes(bin)
                    if (!list && d.hl == null) { if (bin.size == d.item.pieces * 32) d.hl = bin else scope.launch { carrier.drop(id) } }
                }
            }
            "hl?" -> scope.launch(serveDispatcher) {
                if (!canServe(id, from)) return@launch
                // Porteur : la liste des vrais morceaux, telle qu'il l'a reçue (chiffrée pour le destinataire).
                if (!isChat(id) && carrier.isCarried(id)) { carrier.listFile(id).takeIf { it.exists() }?.readBytes()?.let { send(from, JSONObject().put("c", "hl").put("id", id), it, if (it.size > 600_000) Frame.FLAG_WIFI_ONLY else 0) }; return@launch }
                val hl = File(dir, "$id.hl").takeIf { it.exists() }?.readBytes() ?: return@launch
                send(from, JSONObject().put("c", "hl").put("id", id), lock(id, "hl", hl), if (hl.size > 600_000) Frame.FLAG_WIFI_ONLY else 0)
            }
            "hl" -> {
                val d = active[id] ?: return true
                var lie = false
                if (carrier.isCarried(id)) return true
                val list = unlock(id, "hl", bin) ?: run { strike(from, id); return true }
                val good = list.isNotEmpty() && (chatFiles[id]?.let { ChatFile.idOf(it.key, list) } ?: Hex.enc(Crypto.sha256(list).copyOfRange(0, 16))) == id
                synchronized(d) {
                    // L'identifiant du contenu est l'empreinte de cette liste : si elle colle, la liste est la vraie.
                    if (d.hl == null && good) {
                        try { File(dir, "$id.hl").writeBytes(list) } catch (_: Exception) {}
                        if (list.size == d.item.pieces * 32) d.hl = list else lie = true
                    }
                }
                // La vraie liste n'a pas le nombre de morceaux de la fiche suivie : cette fiche est fausse.
                if (lie) scope.launch { dropLying(id, d.item) }
            }
            "bits?" -> scope.launch(serveDispatcher) {
                val l = db.local(id) ?: return@launch
                if (!canServe(id, from)) return@launch
                val d = active[id]
                val bits = if (d != null) synchronized(d) { d.bits.copyOf() } else if (l.complete || l.own) ByteArray((l.pieces + 7) / 8) { -1 } else l.bits
                send(from, JSONObject().put("c", "bits").put("id", id), bits)
            }
            "bits" -> { peerBitmaps["$from|$id"] = bin }
            "get" -> scope.launch(serveDispatcher) { serve(from, id, head.optInt("i", -1)) }
            "pc" -> scope.launch { onPiece(id, head.optInt("i", -1), bin, from) }
            "pcs" -> onSlice(from, id, head.optInt("i", -1), head.optInt("o", -1), head.optInt("n", -1), bin)
            "no" -> {
                val d = active[id] ?: return true
                val i = head.optInt("i", -1)
                synchronized(d) { d.inflight.remove(i)?.let { dec(it.first) } }
                when (head.optString("why")) {
                    // Il n'a plus ce fichier : on l'oublie comme source jusqu'à sa prochaine annonce.
                    "gone" -> avail[from]?.let { a -> avail[from] = Avail(a.complete - id, a.partial - id) }
                    // Sa file d'envoi est pleine : on lui laisse 3 s.
                    "busy" -> busyUntil[from] = System.currentTimeMillis() + 3000
                    // Il n'a pas (encore) ce morceau : sa carte des morceaux est corrigée pour ne pas le lui redemander en boucle.
                    else -> {
                        val k = "$from|$id"
                        val b = peerBitmaps[k]
                        if (b != null && i >= 0 && i / 8 < b.size) { val c = b.copyOf(); c[i / 8] = (c[i / 8].toInt() and (1 shl (i % 8)).inv()).toByte(); peerBitmaps[k] = c }
                        else if (avail[from]?.complete?.contains(id) == true) avail[from]?.let { a -> avail[from] = Avail(a.complete - id, a.partial + id) }
                    }
                }
            }
        }
        return true
    }

    private fun serve(peerId: String, cid: String, i: Int) {
        val l = db.local(cid)
        val item = itemFor(cid)
        if (l == null || item == null || i < 0 || i >= item.pieces || !canServe(cid, peerId)) { send(peerId, JSONObject().put("c", "no").put("id", cid).put("i", i).put("why", "gone")); return }
        if (!hasPiece(cid, i)) { send(peerId, JSONObject().put("c", "no").put("id", cid).put("i", i)); return }
        // Frein : pas plus de 2 Mo d'avance dans la file d'un voisin (Bluetooth lent), 14 Mo par le Wi-Fi de secours.
        if (core.bulkBacklogOf(peerId) > core.bulkBudgetOf(peerId)) { send(peerId, JSONObject().put("c", "no").put("id", cid).put("i", i).put("why", "busy")); return }
        val data = readPiece(l, item, i)?.let { lock(cid, i.toString(), it) } ?: run { send(peerId, JSONObject().put("c", "no").put("id", cid).put("i", i).put("why", "gone")); return }
        if (core.hasWifiLink(peerId) || !item.bleOk) { send(peerId, JSONObject().put("c", "pc").put("id", cid).put("i", i), data, if (item.bleOk) 0 else Frame.FLAG_WIFI_ONLY); return }
        // Bluetooth seul : le morceau part en tranches de 24 Ko, une à la fois, pour que les messages passent entre deux
        // (sinon un texte attendait derrière tout le morceau).
        var off = 0
        val deadline = System.currentTimeMillis() + 180_000
        while (off < data.size) {
            while (core.backlogOf(peerId) > 6000) { if (System.currentTimeMillis() > deadline || peerId !in core.connectedPeerIds()) return; Thread.sleep(80) }
            val end = minOf(data.size, off + SLICE)
            if (!send(peerId, JSONObject().put("c", "pcs").put("id", cid).put("i", i).put("o", off).put("n", data.size), data.copyOfRange(off, end))) return
            off = end
        }
    }

    /** Tranches de morceaux reçues en Bluetooth, recollées ici : voisin|contenu|morceau -> (données, octets reçus, heure). */
    private class Slices(val buf: ByteArray) { var got = 0; var last = System.currentTimeMillis(); val offsets = HashSet<Int>() }
    private val slices = ConcurrentHashMap<String, Slices>()
    private fun onSlice(from: String, cid: String, i: Int, off: Int, total: Int, data: ByteArray) {
        val d = active[cid] ?: return
        if (total <= 0 || total > d.item.pieceSize + 28 || off < 0 || off + data.size > total || data.isEmpty()) return
        val now = System.currentTimeMillis()
        slices.entries.removeAll { now - it.value.last > 180_000 }
        val k = "$from|$cid|$i"
        if (!slices.containsKey(k) && slices.size >= 8) return
        val sl = slices.getOrPut(k) { Slices(ByteArray(total)) }
        if (sl.buf.size != total) { slices.remove(k); return }
        var done: ByteArray? = null
        synchronized(sl) {
            if (sl.offsets.add(off)) { System.arraycopy(data, 0, sl.buf, off, data.size); sl.got += data.size }
            sl.last = now
            if (sl.got >= total) { slices.remove(k); done = sl.buf }
        }
        done?.let { onPiece(cid, i, it, from) }
    }

    private fun notifyReports() {
        if (settings.relayMode) return
        try {
            val i = Intent(ctx, fr.proximo.app.MainActivity::class.java).putExtra("chat", "moderation").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = android.app.PendingIntent.getActivity(ctx, 77, i, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val n = androidx.core.app.NotificationCompat.Builder(ctx, fr.proximo.app.mesh.MeshService.CH_MESSAGES)
                .setSmallIcon(fr.proximo.app.R.drawable.ic_notif).setContentTitle("Bibliothèque : nouveau signalement")
                .setContentText("${mod().pending.size} fichier(s) signalé(s) à vérifier").setAutoCancel(true).setContentIntent(pi).build()
            androidx.core.app.NotificationManagerCompat.from(ctx).notify(77, n)
        } catch (_: SecurityException) {}
    }

    companion object {
        /** Au-delà, un fichier ne passe qu'en Wi-Fi direct (le Bluetooth serait beaucoup trop lent). */
        const val BLE_MAX_BYTES = 15_000_000L
        /** Pas une limite d'usage : au-delà (500 Go), la liste des empreintes ne tiendrait plus dans un seul envoi. */
        const val MAX_SANE = 500_000_000_000L
        const val SUB_MAX_BYTES = 2_000_000L
        /** Taille d'une tranche de morceau en Bluetooth. */
        const val SLICE = 24_576
        /** Fiches par part de sommaire. */
        const val SUM_PART = 1500
        /** Silence accepté avant de redemander ses fiches à un voisin, essai après essai. */
        private val SYNC_WAITS = longArrayOf(6_000, 12_000, 25_000, 60_000)
    }
}

/** Petite vignette (≈ 6 Ko) jointe à la fiche : image de la vidéo, pochette, première page du PDF, photo. */
object Thumbs {
    fun make(ctx: Context, uri: Uri, mime: String): ByteArray? {
        val bmp: Bitmap? = when {
            mime.startsWith("video/") -> android.media.MediaMetadataRetriever().let { r ->
                try { r.setDataSource(ctx, uri); r.getFrameAtTime(5_000_000) ?: r.frameAtTime } finally { try { r.release() } catch (_: Exception) {} }
            }
            mime.startsWith("audio/") -> android.media.MediaMetadataRetriever().let { r ->
                try { r.setDataSource(ctx, uri); r.embeddedPicture?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) } } finally { try { r.release() } catch (_: Exception) {} }
            }
            mime == "application/pdf" -> ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                android.graphics.pdf.PdfRenderer(pfd).use { pr ->
                    if (pr.pageCount == 0) null else pr.openPage(0).use { pg ->
                        val w = 240; val h = (w * pg.height / maxOf(1, pg.width)).coerceIn(1, 480)
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b -> b.eraseColor(android.graphics.Color.WHITE); pg.render(b, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                    }
                }
            }
            mime.startsWith("image/") -> ctx.contentResolver.openInputStream(uri)?.use { s ->
                android.graphics.BitmapFactory.decodeStream(s, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 })
            }
            else -> null
        }
        bmp ?: return null
        val scale = minOf(1f, 200f / maxOf(bmp.width, bmp.height))
        val small = if (scale < 1f) Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * scale).toInt()), maxOf(1, (bmp.height * scale).toInt()), true) else bmp
        var q = 60; var out: ByteArray
        do { val bos = ByteArrayOutputStream(); small.compress(Bitmap.CompressFormat.JPEG, q, bos); out = bos.toByteArray(); q -= 10 } while (out.size > 7000 && q >= 20)
        return if (out.size <= 9000) out else null
    }
}
