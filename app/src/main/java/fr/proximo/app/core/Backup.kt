package fr.proximo.app.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import fr.proximo.app.BuildConfig
import fr.proximo.app.game.GameDb
import fr.proximo.app.library.LibraryDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Sauvegarde et récupération du compte.
 * Toujours dedans : identité (clés, pseudo), photo, contacts, groupes, réglages, clé du super admin, mes pages, annonces,
 * points et compétences, abonnements. En option : les discussions avec leurs photos, vocaux et petits fichiers.
 * Jamais : les fichiers de la Bibliothèque et les gros fichiers des discussions (à récupérer de nouveau chez les voisins).
 *
 * La récupération se fait en deux temps : tout est lu et vérifié dans un dossier d'attente, puis mis en place, et
 * l'identité est écrite en dernier. Une récupération coupée au milieu ne laisse donc jamais un compte à moitié repris.
 */
object Backup {
    private const val TAG = "ProximoCompte"
    const val EXT = "proximo"
    const val MIN_PASSWORD = 8
    /** Ce qu'on affiche avant et après : à qui est le compte. */
    data class Info(val id: String, val name: String, val created: Long, val messages: Boolean, val contacts: Int)
    data class Job(val text: String, val percent: Int, val done: Boolean = false, val error: Boolean = false)
    /** Travail en cours, suivi par l'écran (il continue si on quitte l'écran). */
    val job = MutableStateFlow<Job?>(null)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val OWN_KINDS = "'page','post','com','ad','poi','skill'"
    private val SAFE = Regex("^[A-Za-z0-9._-]{1,80}$")
    /** Réglages propres à CE téléphone : ils ne voyagent pas. */
    private fun local(k: String) = k.startsWith("draft_") || k in setOf("lastOffered", "lastOfferedAt", "stopped", "wizzRestoreVolume", "batteryAsked", "movedAt", "backupLater", "serverMode")

    // =============== écriture ===============
    fun mediaDir(ctx: Context) = File(ctx.filesDir, "media").also { it.mkdirs() }
    /** Poids approximatif des discussions (photos, vocaux, petits fichiers). */
    fun mediaBytes(ctx: Context): Long = mediaDir(ctx).listFiles()?.sumOf { it.length() } ?: 0L

    /** Écrit le compte dans [out] (un coffre). Ne ferme pas [out]. */
    fun write(ctx: Context, out: OutputStream, messages: Boolean, progress: (Int) -> Unit = {}) {
        val db = Db.get(ctx); val lib = LibraryDb.get(ctx); val me = Identity.get(ctx)
        val zip = ZipOutputStream(out).apply { setLevel(1) }
        fun entry(name: String, body: (OutputStream) -> Unit) { zip.putNextEntry(ZipEntry(name)); body(zip); zip.closeEntry() }
        fun json(name: String, o: JSONObject) = entry(name) { it.write(o.toString().toByteArray()) }
        fun rows(name: String, fill: ((JSONObject) -> Unit) -> Unit) = entry(name) { z -> fill { z.write((it.toString() + "\n").toByteArray()) } }

        json("meta.json", JSONObject().put("v", 1).put("app", BuildConfig.VERSION_CODE).put("id", me.id).put("name", me.name)
            .put("created", System.currentTimeMillis()).put("messages", messages).put("contacts", db.acceptedContacts().size))
        json("identity.json", me.export())
        json("settings.json", Settings.get(ctx).export { !local(it) })
        val r = db.readableDatabase
        for (t in listOf("contacts", "pending_codes", "groups")) rows("db/$t") { w -> SqlDump.dump(r, "SELECT * FROM $t", row = w) }
        rows("db/kv") { w -> SqlDump.dump(r, "SELECT * FROM kv WHERE k='fmt2' OR k LIKE 'avatar_%'", row = w) }
        if (messages) {
            rows("db/messages") { w -> SqlDump.dump(r, "SELECT * FROM messages") { o ->
                // Le chemin complet n'a pas de sens sur un autre téléphone : seul le nom du fichier est gardé.
                if (o.has("file")) o.put("file", File(o.getString("file")).name)
                w(o)
            } }
            rows("db/reactions") { w -> SqlDump.dump(r, "SELECT * FROM reactions", row = w) }
        }
        val l = lib.readableDatabase
        rows("lib/records") { w -> SqlDump.dump(l, "SELECT * FROM records WHERE (author=? AND kind IN ($OWN_KINDS)) OR kind='mod'", me.id, row = w) }
        rows("lib/follows") { w -> SqlDump.dump(l, "SELECT * FROM follows", row = w) }
        if (messages) {
            rows("lib/chatfiles") { w -> SqlDump.dump(l, "SELECT * FROM chatfiles", row = w) }
            GameDb(ctx).use { g -> rows("games/games") { w -> SqlDump.dump(g.readableDatabase, "SELECT * FROM games", row = w) } }
        }
        val files = (File(ctx.filesDir, "avatars").listFiles().orEmpty().map { "avatars" to it } + (if (messages) mediaDir(ctx).listFiles().orEmpty().map { "media" to it } else emptyList())).filter { SAFE.matches(it.second.name) }
        val total = files.sumOf { it.second.length() }.coerceAtLeast(1); var sent = 0L; val buf = ByteArray(65536)
        for ((d, f) in files) {
            // Un message supprimé pendant la sauvegarde : son fichier n'est plus là, on passe au suivant.
            val inp = try { f.inputStream() } catch (_: java.io.FileNotFoundException) { continue }
            inp.use { i -> entry("$d/${f.name}") { z -> while (true) { val n = i.read(buf); if (n < 0) break; z.write(buf, 0, n); sent += n; progress((sent * 100 / total).toInt().coerceAtMost(100)) } } }
        }
        zip.finish()
        progress(100)
    }

    /** Sauvegarde dans un fichier choisi par l'utilisateur, puis relit tout le fichier pour être sûr qu'il est bon. */
    fun save(ctx: Context, uri: Uri, password: String, messages: Boolean) {
        val app = ctx.applicationContext
        job.value = Job("Préparation…", 0)
        scope.launch {
            try {
                (app.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("ce dossier refuse l'écriture")).buffered(1 shl 16).use { o ->
                    val v = Vault.seal(o, password)
                    write(app, v, messages) { p -> job.value = Job("Sauvegarde…", p * 7 / 10) }
                    v.close()
                }
                job.value = Job("Vérification du fichier…", 75)
                val info = (app.contentResolver.openInputStream(uri) ?: throw java.io.IOException("fichier illisible")).buffered(1 shl 16).use { check(Vault.open(it, password)) }
                if (info.id != Identity.get(app).id) throw java.io.IOException("le fichier relu n'est pas le bon")
                Settings.get(app).apply { lastBackupAt = System.currentTimeMillis(); backupContacts = info.contacts }
                job.value = Job("Sauvegarde faite et vérifiée ✓", 100, done = true)
            } catch (e: Throwable) {
                Log.w(TAG, "sauvegarde", e)
                try { android.provider.DocumentsContract.deleteDocument(app.contentResolver, uri) } catch (_: Exception) {}
                job.value = Job("Sauvegarde impossible : ${say(e)}", 0, done = true, error = true)
            }
        }
    }
    fun say(e: Throwable): String = when (e) { is Vault.WrongKey -> "mot de passe incorrect"; is OutOfMemoryError -> "mémoire insuffisante"; else -> e.message ?: "erreur inconnue" }

    /** Lit un compte en entier sans rien garder : vérifie chaque tranche jusqu'à la dernière. */
    fun check(inp: InputStream): Info {
        var info: Info? = null
        val z = ZipInputStream(inp); val buf = ByteArray(65536)
        while (true) { val e = z.nextEntry ?: break; if (e.name == "meta.json") info = info(z.readBytes()) else while (z.read(buf) >= 0) {} }
        while (inp.read(buf) >= 0) {}
        return info ?: throw Vault.Damaged("sauvegarde sans compte")
    }
    private fun info(b: ByteArray): Info { val o = JSONObject(String(b)); if (o.optInt("v") > 1) throw Vault.Damaged("cette sauvegarde vient d'une version plus récente de Proximo : mets l'appli à jour d'abord"); return Info(o.getString("id"), o.getString("name"), o.getLong("created"), o.optBoolean("messages"), o.optInt("contacts")) }

    // =============== lecture ===============
    private fun staging(ctx: Context) = File(ctx.filesDir, "restauration")
    /** Déballe un compte dans le dossier d'attente. Rien n'est changé tant que tout n'est pas lu et vérifié. */
    fun stage(ctx: Context, inp: InputStream, progress: (Long) -> Unit = {}): Info {
        val dir = staging(ctx); dir.deleteRecursively(); dir.mkdirs()
        var info: Info? = null; var n = 0L; val buf = ByteArray(65536)
        val z = ZipInputStream(inp)
        while (true) {
            val e = z.nextEntry ?: break
            val p = e.name.split('/')
            if (p.size > 2 || p.any { !SAFE.matches(it) || it.startsWith(".") }) throw Vault.Damaged("sauvegarde abîmée")
            val f = File(dir, e.name); f.parentFile?.mkdirs()
            f.outputStream().buffered().use { o -> while (true) { val m = z.read(buf); if (m < 0) break; o.write(buf, 0, m); n += m; progress(n) } }
            if (e.name == "meta.json") info = info(f.readBytes())
        }
        while (inp.read(buf) >= 0) {} // jusqu'à la dernière tranche : un fichier coupé est refusé ici
        val i = info ?: throw Vault.Damaged("sauvegarde sans compte")
        // Les clés doivent bien être celles du compte annoncé.
        if (Identity.idFromExport(JSONObject(File(dir, "identity.json").readText())) != i.id) throw Vault.Damaged("sauvegarde abîmée")
        return i
    }
    /** Tout est lu et vérifié : la mise en place peut se faire (et se refaire, si l'appli est coupée au milieu). */
    fun markGo(ctx: Context, fromFile: Boolean) { File(staging(ctx), "go").writeText(if (fromFile) "fichier" else "qr") }
    /** Une mise en place a été commencée et pas finie. */
    fun pending(ctx: Context): Boolean = File(staging(ctx), "go").exists()
    /** Met le compte en place (données, puis identité). Rend le pseudo. Proximo doit redémarrer juste après. */
    @Synchronized fun complete(ctx: Context): String {
        val name = info(File(staging(ctx), "meta.json").readBytes()).name
        applyData(ctx, File(staging(ctx), "go").readText() == "fichier")
        applyIdentity(ctx)
        return name
    }

    private fun applyData(ctx: Context, fromFile: Boolean) {
        val dir = staging(ctx); val media = mediaDir(ctx); val avatars = File(ctx.filesDir, "avatars").also { it.mkdirs() }
        fun move(from: String, to: File) { for (f in File(dir, from).listFiles().orEmpty()) { val t = File(to, f.name); t.delete(); if (!f.renameTo(t)) f.copyTo(t, true) } }
        move("media", media); move("avatars", avatars)
        fun load(folder: String, tables: List<String>, db: android.database.sqlite.SQLiteDatabase, fix: (String, JSONObject) -> Unit = { _, _ -> }) {
            db.beginTransaction()
            try {
                for (t in tables) { val f = File(dir, "$folder/$t"); if (f.exists()) f.bufferedReader().useLines { s -> s.filter { it.isNotBlank() }.forEach { val o = JSONObject(it); fix(t, o); SqlDump.load(db, t, o) } } }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        load("db", listOf("contacts", "pending_codes", "groups", "kv", "messages", "reactions"), Db.get(ctx).writableDatabase) { t, o ->
            if (t == "messages") {
                if (o.has("file")) { val f = File(media, File(o.getString("file")).name); if (f.exists()) o.put("file", f.absolutePath) else o.remove("file") }
                // Un message qui n'était pas encore parti ne partira plus tout seul d'ici : « Échec », avec le bouton Renvoyer.
                if (o.optInt("mine") == 1 && o.optInt("status") == Message.PENDING) o.put("status", Message.FAILED)
            }
        }
        load("lib", listOf("records", "follows", "chatfiles"), LibraryDb.get(ctx).writableDatabase)
        GameDb(ctx).use { load("games", listOf("games"), it.writableDatabase) }
        Settings.get(ctx).import(JSONObject(File(dir, "settings.json").readText())) { !local(it) }
        // Un passage par QR code n'est pas une sauvegarde : la date de la dernière vraie sauvegarde reste celle de l'ancien téléphone.
        if (fromFile) { val i = info(File(dir, "meta.json").readBytes()); Settings.get(ctx).apply { lastBackupAt = i.created; backupContacts = i.contacts } }
    }
    /** Dernière étape : le téléphone devient ce compte. */
    private fun applyIdentity(ctx: Context) {
        val dir = staging(ctx)
        Identity.import(ctx, JSONObject(File(dir, "identity.json").readText()))
        dir.deleteRecursively()
    }
    fun discard(ctx: Context) { staging(ctx).deleteRecursively() }

    /** Récupère un compte depuis un fichier ; à la fin, Proximo redémarre avec ce compte. */
    fun restore(ctx: Context, uri: Uri, password: String) {
        val app = ctx.applicationContext
        job.value = Job("Ouverture du fichier…", 5)
        scope.launch {
            try {
                val size = try { app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L } catch (_: Exception) { -1L }
                val i = (app.contentResolver.openInputStream(uri) ?: throw java.io.IOException("fichier illisible")).buffered(1 shl 16).use { s ->
                    stage(app, Vault.open(s, password)) { n -> job.value = Job("Lecture de la sauvegarde…", if (size > 0) (10 + n * 70 / size).toInt().coerceAtMost(80) else 40) }
                }
                job.value = Job("Récupération de ${i.name}…", 85)
                markGo(app, fromFile = true); complete(app)
                job.value = Job("Compte de ${i.name} récupéré ✓ Proximo redémarre…", 100, done = true)
                kotlinx.coroutines.delay(1500)
                restart(app)
            } catch (e: Throwable) {
                Log.w(TAG, "récupération", e); if (!pending(app)) discard(app)
                job.value = Job("Récupération impossible : ${say(e)}", 0, done = true, error = true)
            }
        }
    }

    /** Redémarre Proximo : toutes les parties de l'appli relisent la nouvelle identité. */
    fun restart(ctx: Context) {
        try { ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.component?.let { ctx.startActivity(Intent.makeRestartActivityTask(it)) } } catch (e: Exception) { Log.w(TAG, "redémarrage", e) }
        Runtime.getRuntime().exit(0)
    }
}
