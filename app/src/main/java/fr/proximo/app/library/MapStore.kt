package fr.proximo.app.library

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/** Une série de cartes de CoMaps (une version de l'appli = une série). */
data class MapSeries(val id: String, val latest: String, val active: Boolean)
/** Une carte de région à télécharger. */
data class MapRegion(val id: String, val size: Long)
/** Ce que le serveur a déjà : la série, la version, les cartes, leur poids. */
data class MapSet(val series: String, val version: String, val maps: List<String>, val bytes: Long, /** Faux : le téléchargement de cette version n'est pas allé au bout. */ val complete: Boolean = true)
/** Téléchargement en cours. */
data class MapProgress(val running: Boolean = false, val done: Long = 0, val total: Long = 0, val current: String = "", val message: String = "")

/**
 * Cartes hors ligne pour l'appli CoMaps (jumelle libre d'Organic Maps), distribuées par le serveur de quartier.
 * CoMaps peut prendre ses cartes sur un « serveur de cartes personnalisé » au lieu d'Internet : il y cherche
 * /meta/maps.json (les versions) puis /maps/<série>/<version>/<carte>.mwm. Ce téléphone télécharge ces fichiers
 * une fois, tant qu'il y a Internet, puis les sert tels quels (seules les cartes officielles sont acceptées par CoMaps).
 */
class MapStore(private val ctx: Context) {
    private val tag = "ProximoCartes"
    val root = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "cartes")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null
    val progress = MutableStateFlow(MapProgress())
    val changes = MutableStateFlow(0L)

    private fun open(url: String, from: Long = 0): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Proximo-serveur-de-quartier")
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        return c
    }
    private fun text(url: String): String { val c = open(url); try { return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } } finally { c.disconnect() } }

    /** Les séries de cartes (réseau). */
    fun series(): List<MapSeries> {
        val m = JSONObject(text(META + "meta/maps.json")).getJSONObject("map-series")
        return m.keys().asSequence().map { k -> val o = m.getJSONObject(k); MapSeries(k, o.get("latest").toString(), o.optString("status") != "EOL") }.sortedByDescending { it.id }.toList()
    }
    private fun server(version: String): String = try { org.json.JSONArray(text(META + "servers?version=$version")).getString(0) } catch (e: Exception) { META }

    /** Les cartes d'une série, avec leur poids (réseau). Rend aussi le texte brut de la liste, à garder pour CoMaps. */
    private fun countries(base: String, s: MapSeries): Pair<String, List<MapRegion>> {
        val raw = text("${base}maps/${s.id}/${s.latest}/countries.txt")
        val out = ArrayList<MapRegion>()
        fun read(o: JSONObject) { val g = o.optJSONArray("g"); if (g != null) for (i in 0 until g.length()) read(g.getJSONObject(i)) else if (o.has("id")) out.add(MapRegion(o.getString("id"), o.optLong("s"))) }
        read(JSONObject(raw))
        // La liste officielle contient quelques noms en double (Crimea, Jerusalem…) : un seul de chaque.
        return raw to out.distinctBy { it.id }
    }
    fun regions(s: MapSeries): List<MapRegion> = countries(server(s.latest), s).second.filter { it.id !in ALWAYS }.sortedBy { it.id }

    /**
     * Ce qui est déjà sur ce téléphone. Une version est « complète » quand son téléchargement est allé au bout (petit fichier « .complet »),
     * ou, pour les cartes prises avant ce fichier, quand c'est elle que la liste donnée à CoMaps annonce.
     */
    fun local(): List<MapSet> {
        val out = ArrayList<MapSet>()
        val told = try { JSONObject(File(root, "meta/maps.json").readText()).getJSONObject("map-series") } catch (e: Exception) { null }
        File(root, "maps").listFiles()?.sortedBy { it.name }?.forEach { s -> s.listFiles()?.sortedBy { it.name }?.forEach { v ->
            val files = v.listFiles { f -> f.name.endsWith(".mwm") }?.toList() ?: emptyList()
            val complete = File(v, DONE).exists() || told?.optJSONObject(s.name)?.opt("latest")?.toString() == v.name
            if (files.isNotEmpty()) out.add(MapSet(s.name, v.name, files.map { it.name.removeSuffix(".mwm") }.sorted(), files.sumOf { it.length() }, complete))
        } }
        return out
    }
    fun freeBytes(): Long = try { root.mkdirs(); root.usableSpace } catch (e: Exception) { 0L }

    /** Fichier à servir pour un chemin demandé par CoMaps (« /maps/… » ou « /meta/maps.json »), ou null. */
    fun file(path: String): File? {
        if (path != "/meta/maps.json" && !path.startsWith("/maps/")) return null
        val f = File(root, path.trimStart('/'))
        return try { f.takeIf { it.canonicalPath.startsWith(root.canonicalPath + File.separator) && it.isFile && !it.name.endsWith(".part") && !it.name.startsWith(".") } } catch (e: Exception) { null }
    }

    /** Lance le téléchargement de ces cartes (plus la carte du monde, que CoMaps demande en premier). Reprend là où il s'était arrêté. */
    @Synchronized fun download(s: MapSeries, ids: List<String>) {
        if (job?.isActive == true) return
        progress.value = MapProgress(true, message = "Préparation…")
        job = scope.launch {
            try {
                // La liste des versions est prise une seule fois, au début : si Internet tombe juste après la dernière carte, on peut quand même finir.
                val meta = text(META + "meta/maps.json")
                val base = server(s.latest)
                val (raw, all) = countries(base, s)
                val wanted = all.filter { it.id in ALWAYS } + all.filter { it.id in ids }
                val total = wanted.sumOf { it.size }
                val dir = File(root, "maps/${s.id}/${s.latest}").apply { mkdirs() }
                File(root, "meta").mkdirs()
                val missing = wanted.filter { File(dir, it.id + ".mwm").length() != it.size }.sumOf { it.size }
                if (missing > root.usableSpace) { progress.value = MapProgress(false, message = "Pas assez de place sur ce téléphone"); return@launch }
                File(dir, "countries.txt").writeText(raw)
                try { val c = open("${base}maps/${s.id}/${s.latest}/countries.txt.sig"); try { File(dir, "countries.txt.sig").writeBytes(c.inputStream.use { it.readBytes() }) } finally { c.disconnect() } } catch (_: Exception) {}
                var done = 0L
                for (r in wanted) {
                    val f = File(dir, r.id + ".mwm")
                    if (f.length() != r.size) fetch("${base}maps/${s.id}/${s.latest}/${java.net.URLEncoder.encode(r.id, "UTF-8").replace("+", "%20")}.mwm", f, r, { isActive }) { n -> progress.value = MapProgress(true, done + n, total, r.id) }
                    if (!isActive) { progress.value = MapProgress(false, done, total, message = "Arrêté : relance pour reprendre"); return@launch }
                    done += r.size
                    progress.value = MapProgress(true, done, total, r.id)
                }
                // Tout est là : la version est marquée complète, et seulement maintenant annoncée à CoMaps.
                File(dir, DONE).writeText("")
                writeMeta(meta)
                // Les anciennes versions de la même série ne servent plus.
                dir.parentFile?.listFiles()?.filter { it.name != s.latest }?.forEach { it.deleteRecursively() }
                progress.value = MapProgress(false, total, total, message = "Cartes prêtes")
            } catch (e: Exception) {
                Log.w(tag, "téléchargement", e)
                progress.value = progress.value.copy(running = false, message = if (!isActive) "Arrêté : relance pour reprendre" else "Coupé (pas d'Internet ?) : relance pour reprendre")
            } finally { changes.value = System.currentTimeMillis() }
        }
    }
    fun cancel() { job?.cancel() }

    /** Un fichier, avec reprise : la partie déjà reçue est gardée dans « .part ». */
    private fun fetch(url: String, target: File, r: MapRegion, active: () -> Boolean, onBytes: (Long) -> Unit) {
        val part = File(target.path + ".part")
        var have = if (part.exists()) part.length() else 0L
        if (have > r.size) { part.delete(); have = 0 }
        if (have < r.size) {
            val c = open(url, have)
            try {
                if (c.responseCode != 206) have = 0
                RandomAccessFile(part, "rw").use { out ->
                    out.setLength(have); out.seek(have)
                    c.inputStream.use { inp ->
                        val buf = ByteArray(262_144); var last = 0L
                        while (true) {
                            if (!active()) return
                            val n = inp.read(buf); if (n <= 0) break
                            out.write(buf, 0, n); have += n
                            val now = System.currentTimeMillis(); if (now - last > 400) { last = now; onBytes(have) }
                        }
                    }
                }
            } finally { c.disconnect() }
        }
        if (part.length() != r.size) throw java.io.IOException("fichier incomplet : ${r.id}")
        target.delete(); if (!part.renameTo(target)) throw java.io.IOException("renommage impossible")
    }

    /** La liste des versions donnée à CoMaps (« meta » = la liste officielle, déjà téléchargée) : pour chaque série présente ici, la version complète que ce téléphone a vraiment. */
    private fun writeMeta(meta: String) {
        val m = JSONObject(meta)
        val ser = m.getJSONObject("map-series")
        for (l in local()) if (l.complete && ser.has(l.series)) ser.getJSONObject(l.series).put("latest", l.version.toIntOrNull() ?: continue)
        File(root, "meta/maps.json").writeText(m.toString())
    }

    // ---------- l'appli CoMaps elle-même ----------
    /** L'appli CoMaps déjà mise dans la Bibliothèque par ce téléphone : (version, série de cartes), ou null. */
    fun app(): Pair<String, String>? = try {
        val o = JSONObject(File(appDir, "app.json").readText())
        // Retirée de la Bibliothèque depuis : on l'oublie, et son fichier est effacé.
        if (lib?.sharesOwnFile(o.optString("file")) == false) { appDir.deleteRecursively(); null } else o.getString("tag") to o.optString("series")
    } catch (e: Exception) { null }
    /** La Bibliothèque de ce téléphone (pour savoir si l'appli CoMaps y est toujours). */
    @Volatile var lib: Library? = null
    private val appDir = File(ctx.filesDir, "applis")

    /**
     * Télécharge la dernière appli CoMaps officielle (page des versions sur Codeberg) et la range dans la Bibliothèque,
     * catégorie Applis : les téléphones autour la prennent et l'installent sans Internet.
     * La série de cartes de cette version est lue dans l'appli téléchargée (à défaut, déduite de sa date).
     */
    @Synchronized fun downloadApp(lib: Library) {
        if (job?.isActive == true) return
        progress.value = MapProgress(true, message = "Recherche de l'appli CoMaps…")
        job = scope.launch {
            try {
                val rel = org.json.JSONArray(text(RELEASES))
                var tag = ""; var name = ""; var url = ""; var size = 0L
                for (i in 0 until rel.length()) {
                    val r = rel.getJSONObject(i); if (r.optBoolean("prerelease") || r.optBoolean("draft")) continue
                    val assets = r.optJSONArray("assets") ?: continue
                    for (k in 0 until assets.length()) { val a = assets.getJSONObject(k); val n = a.optString("name")
                        if (n.startsWith("CoMaps-") && n.endsWith("-main-release.apk")) { tag = r.optString("tag_name"); name = n; url = a.optString("browser_download_url"); size = a.optLong("size") } }
                    if (url.isNotBlank()) break
                }
                if (url.isBlank() || size <= 0) { progress.value = MapProgress(false, message = "Appli CoMaps introuvable sur sa page de téléchargement"); return@launch }
                // « v2026.11.07-16 » -> 2026.11.07 ; sa série de cartes : la plus récente sortie avant cette date.
                val date = tag.removePrefix("v").take(10)
                val guess = try { series().map { it.id }.filter { it <= date }.maxOrNull() ?: "" } catch (e: Exception) { "" }
                if (app()?.first == tag && File(appDir, name).length() == size) { progress.value = MapProgress(false, message = "CoMaps $tag est déjà dans la Bibliothèque"); return@launch }
                appDir.mkdirs()
                val f = File(appDir, name)
                if (f.length() != size) fetch(url, f, MapRegion("Appli CoMaps", size), { isActive }) { n -> progress.value = MapProgress(true, n, size, "Appli CoMaps") }
                if (!isActive) { progress.value = MapProgress(false, message = "Arrêté : relance pour reprendre"); return@launch }
                // La série de cartes est écrite dans l'appli elle-même (assets/countries.txt) : c'est elle qui fait foi.
                val series = try { java.util.zip.ZipFile(f).use { z -> z.getEntry("assets/countries.txt")?.let { e -> z.getInputStream(e).use { inp -> val b = ByteArray(4000); val n = inp.read(b); if (n > 0) String(b, 0, n) else "" } } }
                    ?.let { Regex("\"map_series\"\\s*:\\s*\"([0-9.]+)\"").find(it)?.groupValues?.get(1) } } catch (e: Exception) { null } ?: guess
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                val desc = "Appli de cartes gratuite qui marche sans Internet : rues, chemins, guidage." + (if (series.isNotBlank()) " Série de cartes : $series." else "") +
                    " Après l'installation : Paramètres → Avancé → Serveur de cartes personnalisées → l'adresse du serveur de quartier."
                val msg = lib.add(uri, "CoMaps $tag (cartes sans Internet)", "appli", desc, LibScope.ALL)
                if (listOf("illisible", "interrompue", "trop gros", "impossible").any { msg.contains(it, ignoreCase = true) }) { progress.value = MapProgress(false, message = "Appli CoMaps : $msg"); return@launch }
                File(appDir, "app.json").writeText(JSONObject().put("tag", tag).put("series", series).put("file", name).toString())
                // L'ancienne appli : sa fiche est retirée de la Bibliothèque avant d'effacer son fichier (sinon elle resterait affichée, sans fichier derrière).
                appDir.listFiles()?.filter { it.name.endsWith(".apk") && it.name != name }?.forEach { old ->
                    try { lib.catalogue().filter { it.local?.own == true && it.item.fileName == old.name }.forEach { lib.remove(it.item.cid) } } catch (e: Exception) { Log.w(tag, "ancienne appli CoMaps", e) }
                    old.delete()
                }
                progress.value = MapProgress(false, size, size, message = "CoMaps $tag est dans la Bibliothèque, catégorie Applis")
            } catch (e: Exception) {
                Log.w(tag, "appli CoMaps", e)
                progress.value = progress.value.copy(running = false, message = if (!isActive) "Arrêté : relance pour reprendre" else "Coupé (pas d'Internet ?) : relance pour reprendre")
            } finally { changes.value = System.currentTimeMillis() }
        }
    }

    /** Efface toutes les cartes de ce téléphone serveur. */
    fun clear() { cancel(); root.deleteRecursively(); progress.value = MapProgress(); changes.value = System.currentTimeMillis() }

    companion object {
        const val META = "https://cdn-us-1.comaps.app/"
        /** Les versions officielles de l'appli CoMaps (fichiers APK). */
        const val RELEASES = "https://codeberg.org/api/v1/repos/comaps/comaps/releases?limit=10"
        /** La carte du monde et les côtes : toujours prises avec les régions. */
        val ALWAYS = setOf("World", "WorldCoasts")
        /** Petit fichier posé dans le dossier d'une version quand toutes ses cartes sont arrivées. */
        const val DONE = ".complet"
    }
}
