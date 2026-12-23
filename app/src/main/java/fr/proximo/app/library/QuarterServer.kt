package fr.proximo.app.library

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import fr.proximo.app.core.Identity
import fr.proximo.app.core.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/** État du serveur de quartier pour l'écran. */
data class ServerState(
    val running: Boolean = false,
    val port: Int = 0,
    /** Adresses où le joindre : (nom de la connexion, adresse IP). */
    val addresses: List<Pair<String, String>> = emptyList(),
    /** Wi-Fi du quartier créé par ce téléphone : nom et mot de passe (null s'il n'est pas allumé). */
    val hotspot: Pair<String, String>? = null,
    val hotspotError: String? = null,
    val files: Int = 0,
)

/**
 * Serveur de quartier : ce téléphone montre la Bibliothèque comme un site web à tous ceux qui sont sur le même
 * Wi-Fi (le sien, ou un point d'accès), même sans Proximo et même sur iPhone.
 *  - Seuls les fichiers partagés avec « Tout le monde », entièrement sur ce téléphone, et non masqués sont visibles.
 *  - En option, il récupère tout seul les fichiers partagés par les voisins (dans la place réservée).
 * Même page et même adresses que le serveur Raspberry Pi (raspberry/).
 */
class QuarterServer(private val ctx: Context, private val lib: Library) {
    private val tag = "ProximoServeur"
    private val settings = Settings.get(ctx)
    private val me = Identity.get(ctx)
    private var scope = newScope()
    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Log.e(tag, "tâche de fond", e) })
    private var pool = Executors.newCachedThreadPool()
    @Volatile private var server: ServerSocket? = null
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    val state = MutableStateFlow(ServerState())
    /** Cartes hors ligne pour l'appli CoMaps, servies aux téléphones réglés sur ce serveur. */
    val maps = MapStore(ctx).also { it.lib = lib }
    /** Met la dernière appli CoMaps officielle dans la Bibliothèque (catégorie Applis). */
    fun fetchCoMaps() = maps.downloadApp(lib)

    /** Allume ou éteint selon le réglage (appelé au démarrage du réseau et à chaque changement de réglage). */
    @Synchronized fun apply() { if (settings.serverMode) start() else stop() }

    @Synchronized private fun start() {
        if (server != null) return
        if (pool.isShutdown) pool = Executors.newCachedThreadPool()
        scope = newScope()
        val s = listOf(8080, 8081, 8088, 0).firstNotNullOfOrNull { p -> try { ServerSocket(p, 50) } catch (e: Exception) { null } } ?: run { Log.w(tag, "aucun port libre"); return }
        server = s
        pool.execute { while (!s.isClosed) { val c = try { s.accept() } catch (e: Exception) { null } ?: break; try { pool.execute { serve(c) } } catch (e: Exception) { try { c.close() } catch (_: Exception) {} } } }
        state.value = state.value.copy(running = true, port = s.localPort)
        scope.launch {
            var n = 0
            while (true) {
                try { refresh() } catch (e: Exception) { Log.w(tag, "état", e) }
                if (n++ % 6 == 0 && settings.serverAutoFetch) try { autoFetch() } catch (e: Exception) { Log.w(tag, "récupération auto", e) }
                delay(10_000)
            }
        }
    }

    @Synchronized fun stop() {
        try { server?.close() } catch (_: Exception) {}
        server = null
        try { scope.cancel() } catch (_: Exception) {}
        stopHotspot()
        state.value = ServerState()
    }

    private fun refresh() {
        state.value = state.value.copy(addresses = addresses(), files = webItems().size)
    }

    /**
     * Adresses IPv4 du téléphone sur ses réseaux, la plus utile en premier : le Wi-Fi du quartier créé par Proximo, puis un autre
     * point d'accès du téléphone, puis le Wi-Fi, puis le reste. Les réseaux où personne ne peut venir (données mobiles, VPN, interface vide)
     * sont retirés ; le Wi-Fi direct reste affiché, en dernier, mais ne sert jamais d'adresse à donner (voir P2P_LABEL).
     */
    private fun addresses(): List<Pair<String, String>> = try {
        val mine = reservation != null
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { ni ->
            val n = ni.name.lowercase()
            val rank = when {
                n.startsWith("tun") || n.startsWith("dummy") || n.startsWith("rmnet") || n.startsWith("ccmni") -> -1
                n.startsWith("p2p") -> 4
                n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") || n.contains("wlan1") -> if (mine) 0 else 1
                n.startsWith("wlan") -> 2
                else -> 3
            }
            val label = when (rank) { 0 -> "Wi-Fi du quartier"; 1 -> "Point d'accès du téléphone"; 2 -> "Wi-Fi"; 4 -> P2P_LABEL; else -> ni.name }
            if (rank < 0) emptyList() else ni.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { !it.isLoopbackAddress }.map { a -> Triple(rank, label, a.hostAddress.orEmpty()) }
        }.filter { it.third.isNotBlank() }.sortedBy { it.first }.map { it.second to it.third }
    } catch (e: Exception) { emptyList() }

    // =============== Wi-Fi du quartier (point d'accès local d'Android) ===============
    /** Le téléphone crée son propre Wi-Fi ; Android choisit le nom et le mot de passe. */
    fun startHotspot(retry: Boolean = false) {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        if (reservation != null) return
        state.value = state.value.copy(hotspotError = null)
        // Le Wi-Fi de secours est ouvert avec un voisin : on le ferme d'abord, la puce Wi-Fi ne fait pas les deux.
        val w = fr.proximo.app.mesh.MeshService.instance?.p2p
        if (w?.linkedOrOpening == true && !retry) { w.closeNow(); Handler(Looper.getMainLooper()).postDelayed({ startHotspot(retry = true) }, 3000); return }
        try {
            wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    @Suppress("DEPRECATION")
                    val creds = if (Build.VERSION.SDK_INT >= 30) r.softApConfiguration.let { (it.ssid ?: "?") to (it.passphrase ?: "") }
                    else r.wifiConfiguration?.let { (it.SSID ?: "?") to (it.preSharedKey ?: "") } ?: ("?" to "")
                    state.value = state.value.copy(hotspot = creds.first.trim('"') to creds.second.trim('"'), hotspotError = null)
                    scope.launch { delay(1500); refresh() }
                }
                override fun onStopped() { reservation = null; state.value = state.value.copy(hotspot = null) }
                override fun onFailed(reason: Int) {
                    reservation = null
                    state.value = state.value.copy(hotspot = null, hotspotError = when (reason) {
                        ERROR_TETHERING_DISALLOWED -> "Ce téléphone ou son forfait interdit le partage de connexion"
                        ERROR_INCOMPATIBLE_MODE -> "Un point d'accès est déjà allumé sur ce téléphone : il suffit, garde-le"
                        ERROR_NO_CHANNEL -> "Aucun canal Wi-Fi n'est libre pour l'instant : réessaie dans un moment"
                        else -> "Le plus souvent, c'est parce que le Wi-Fi du téléphone est déjà occupé (connecté à une box, ou pris par le Wi-Fi direct de Proximo)"
                    })
                }
            }, Handler(Looper.getMainLooper()))
        } catch (e: SecurityException) { state.value = state.value.copy(hotspotError = "Il manque une autorisation : active la localisation du téléphone, puis réessaie") }
        catch (e: Exception) { state.value = state.value.copy(hotspotError = "Détail technique : ${e.message}") }
    }
    fun stopHotspot() {
        try { reservation?.close() } catch (_: Exception) {}
        reservation = null
        state.value = state.value.copy(hotspot = null)
    }

    // =============== récupération automatique ===============
    /** Serveur : il récupère tout seul les fichiers « Tout le monde » des voisins à portée, les plus petits d'abord, deux à la fois. */
    private fun autoFetch() {
        if (lib.activeCount() >= 2) return
        val todo = lib.catalogue().filter { it.local == null && it.sources > 0 && it.item.scope == LibScope.ALL }.sortedBy { it.item.size }
        var free = lib.quotaBytes() - lib.usedBytes()
        for (e in todo) {
            if (lib.activeCount() >= 2) break
            if (e.item.size > free) continue
            if (lib.download(e.item.cid) == null) free -= e.item.size
        }
        // Les sous-titres des vidéos que le serveur a : petits, récupérés aussi.
        for (e in lib.catalogue().filter { it.local?.complete == true || it.local?.own == true }) for (s in lib.subtitlesFor(e.item.cid)) {
            if (s.local == null && s.sources > 0 && s.item.scope == LibScope.ALL) lib.download(s.item.cid)
        }
    }

    // =============== site web ===============
    /** Fichiers visibles sur la page : « Tout le monde », entièrement sur ce téléphone, non masqués. */
    @Volatile private var webCache: Pair<Long, List<LibEntry>>? = null
    private fun webItems(): List<LibEntry> {
        val now = System.currentTimeMillis()
        webCache?.let { if (now - it.first < 3000) return it.second } // une page ouvre des dizaines de vignettes d'un coup
        val l = lib.catalogue().filter { it.item.scope == LibScope.ALL && (it.local?.complete == true || it.local?.own == true) }
        webCache = now to l
        return l
    }
    private fun webSubs(videoCid: String) = lib.subtitlesFor(videoCid).filter { it.item.scope == LibScope.ALL && (it.local?.complete == true || it.local?.own == true) }

    private fun serve(sock: Socket) {
        try {
            sock.soTimeout = 30_000
            val inp = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
            val line = inp.readLine() ?: return
            val parts = line.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            var range: String? = null
            while (true) { val h = inp.readLine() ?: break; if (h.isEmpty()) break; if (h.startsWith("Range:", ignoreCase = true)) range = h.substringAfter(':').trim() }
            val out = sock.getOutputStream()
            if (method != "GET" && method != "HEAD") { respond(out, "405 Method Not Allowed", "text/plain", ByteArray(0), method); return }
            val full = parts[1]
            val path = URLDecoder.decode(full.substringBefore('?'), "UTF-8")
            val query = full.substringAfter('?', "")
            // CoMaps réglé sur ce serveur : la liste des versions, puis ses cartes (avec reprise).
            maps.file(path)?.let { f -> sendRaw(out, f, range, method); return }
            // Carte ou liste absente : un vrai « introuvable », pas la page d'accueil (CoMaps la prendrait pour une carte).
            if (path.startsWith("/maps/") || path.startsWith("/meta/")) { respond(out, "404 Not Found", "text/plain", ByteArray(0), method); return }
            when {
                path == "/api/info" -> json(out, JSONObject().put("nom", "Serveur de quartier de ${me.name}").put("type", "android").put("fichiers", webItems().size).put("admin", false).put("pages", true).put("quartier", true), method)
                path == "/api/catalogue" -> {
                    val arr = JSONArray()
                    for (e in webItems()) {
                        val it = e.item
                        val st = JSONArray(); webSubs(it.cid).forEach { s -> st.put(JSONObject().put("id", s.item.cid).put("langue", s.item.lang.ifBlank { "Sous-titres" })) }
                        arr.put(JSONObject().put("id", it.cid).put("titre", it.title).put("cat", it.cat).put("taille", it.size).put("mime", it.mime)
                            .put("auteur", it.authorName).put("date", it.time).put("desc", it.desc).put("vignette", it.thumb != null).put("st", st))
                    }
                    json(out, JSONObject().put("items", arr), method)
                }
                path == "/api/pages" -> {
                    val pg = lib.pages
                    val arr = JSONArray()
                    for (p in pg.pages()) {
                        val posts = JSONArray()
                        for (a in pg.posts(p.id).take(50)) {
                            val coms = JSONArray(); pg.comments(a.id).forEach { c -> coms.put(JSONObject().put("auteur", c.authorName).put("texte", c.text).put("date", c.time)) }
                            posts.put(JSONObject().put("id", a.id).put("titre", a.title).put("texte", a.text).put("date", a.time).put("photos", a.photos.size).put("coms", coms))
                        }
                        arr.put(JSONObject().put("id", p.id).put("titre", p.title).put("cat", p.cat).put("lieu", p.place).put("contact", p.contact).put("desc", p.desc)
                            .put("auteur", p.authorName).put("date", p.time).put("couverture", p.cover != null).put("articles", posts))
                    }
                    json(out, JSONObject().put("pages", arr), method)
                }
                // Le quartier, en lecture : annonces, points de la carte, compétences.
                path == "/api/quartier" -> {
                    val qt = lib.quartier
                    val ads = JSONArray(); qt.ads().take(300).forEach { a -> ads.put(JSONObject().put("id", a.id).put("cat", a.cat).put("titre", a.title).put("texte", a.text).put("contact", a.contact)
                        .put("auteur", a.authorName).put("date", a.time).put("fin", a.until).put("photo", a.photo != null)) }
                    val pois = JSONArray(); qt.pois().take(500).forEach { p -> pois.put(JSONObject().put("id", p.id).put("cat", p.cat).put("nom", p.name).put("texte", p.text).put("lat", p.lat).put("lon", p.lon)
                        .put("auteur", p.authorName).put("date", p.time).put("fin", p.until)) }
                    val sk = JSONArray(); qt.skills().take(500).forEach { s -> sk.put(JSONObject().put("auteur", s.authorName).put("cats", JSONArray(s.cats)).put("texte", s.text).put("contact", s.contact).put("date", s.time)) }
                    json(out, JSONObject().put("annonces", ads).put("points", pois).put("competences", sk), method)
                }
                path.startsWith("/qa/") -> {
                    val id = path.removePrefix("/qa/")
                    val img = lib.quartier.ads().firstOrNull { it.id == id }?.photo
                    if (img == null) respond(out, "404 Not Found", "text/plain", ByteArray(0), method) else respond(out, "200 OK", "image/jpeg", img, method)
                }
                path.startsWith("/pc/") -> {
                    val img = lib.pages.page(path.removePrefix("/pc/"))?.cover
                    if (img == null) respond(out, "404 Not Found", "text/plain", ByteArray(0), method) else respond(out, "200 OK", "image/jpeg", img, method)
                }
                path.startsWith("/pp/") -> {
                    val parts2 = path.removePrefix("/pp/").split("/")
                    val img = lib.pages.post(parts2.getOrElse(0) { "" })?.photos?.getOrNull(parts2.getOrElse(1) { "0" }.toIntOrNull() ?: 0)
                    if (img == null) respond(out, "404 Not Found", "text/plain", ByteArray(0), method) else respond(out, "200 OK", "image/jpeg", img, method)
                }
                path.startsWith("/v/") -> {
                    val cid = path.removePrefix("/v/")
                    val th = webItems().firstOrNull { it.item.cid == cid }?.item?.thumb
                    if (th == null) respond(out, "404 Not Found", "text/plain", ByteArray(0), method) else respond(out, "200 OK", "image/jpeg", th, method)
                }
                path.startsWith("/s/") && path.endsWith(".vtt") -> {
                    val sid = path.removePrefix("/s/").removeSuffix(".vtt")
                    val ok = webItems().any { v -> webSubs(v.item.cid).any { it.item.cid == sid } }
                    val f = if (ok) lib.subtitleFile(sid) else null
                    if (f == null) respond(out, "404 Not Found", "text/plain", ByteArray(0), method)
                    else respond(out, "200 OK", "text/vtt; charset=utf-8", toVtt(String(Subs.toUtf8(f.readBytes().let { if (it.size > 3_000_000) it.copyOf(3_000_000) else it }), Charsets.UTF_8)).toByteArray(), method)
                }
                path.startsWith("/f/") -> {
                    val cid = path.removePrefix("/f/")
                    val e = webItems().firstOrNull { it.item.cid == cid }
                    if (e == null) respond(out, "404 Not Found", "text/plain", ByteArray(0), method)
                    else sendFile(out, e.item, range, if (query.split('&').contains("dl=1")) e.item.fileName else null, method)
                }
                // Tout le reste : la page de la Bibliothèque.
                else -> respond(out, "200 OK", "text/html; charset=utf-8", ctx.assets.open("web/index.html").use { it.readBytes() }, method)
            }
        } catch (e: Exception) { Log.i(tag, "visiteur : ${e.message}") }
        finally { try { sock.close() } catch (_: Exception) {} }
    }

    private fun toVtt(t: String): String {
        val s = t.replace("\r\n", "\n").replace('\r', '\n')
        if (s.trimStart().startsWith("WEBVTT")) return s
        return "WEBVTT\n\n" + Regex("(\\d{2}:\\d{2}:\\d{2}),(\\d{3})").replace(s, "$1.$2")
    }

    private fun json(out: OutputStream, o: JSONObject, method: String) = respond(out, "200 OK", "application/json; charset=utf-8", o.toString().toByteArray(), method)

    private fun respond(out: OutputStream, status: String, type: String, body: ByteArray, method: String) {
        out.write("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        if (method != "HEAD") out.write(body)
        out.flush()
    }

    /** Envoi d'un fichier du disque (cartes), avec les plages (Range) pour reprendre un téléchargement coupé. */
    private fun sendRaw(out: OutputStream, f: java.io.File, range: String?, method: String) {
        val size = f.length()
        var start = 0L; var end = size - 1
        range?.removePrefix("bytes=")?.split(",")?.firstOrNull()?.let { r ->
            val a = r.substringBefore('-').trim(); val b = r.substringAfter('-', "").trim()
            if (a.isEmpty() && b.isNotEmpty()) start = maxOf(0, size - (b.toLongOrNull() ?: 0))
            else { start = a.toLongOrNull() ?: 0; if (b.isNotEmpty()) end = minOf(size - 1, b.toLongOrNull() ?: end) }
        }
        if (size == 0L || start >= size || start > end) { out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return }
        val len = end - start + 1
        val h = StringBuilder(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        h.append("Content-Type: ${if (f.name.endsWith(".json")) "application/json" else "application/octet-stream"}\r\nAccept-Ranges: bytes\r\nContent-Length: $len\r\n")
        if (range != null) h.append("Content-Range: bytes $start-$end/$size\r\n")
        h.append("Connection: close\r\n\r\n")
        out.write(h.toString().toByteArray())
        if (method == "HEAD") { out.flush(); return }
        java.io.RandomAccessFile(f, "r").use { r ->
            r.seek(start)
            val buf = ByteArray(262_144); var left = len
            while (left > 0) { val n = r.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n <= 0) break; out.write(buf, 0, n); left -= n }
        }
        out.flush()
    }

    /** Envoi d'un fichier avec les plages (Range) : lecture et avance rapide dans le navigateur. */
    private fun sendFile(out: OutputStream, item: LibItem, range: String?, download: String?, method: String) {
        val size = item.size
        var start = 0L; var end = size - 1
        range?.removePrefix("bytes=")?.split(",")?.firstOrNull()?.let { r ->
            val a = r.substringBefore('-').trim(); val b = r.substringAfter('-', "").trim()
            if (a.isEmpty() && b.isNotEmpty()) start = maxOf(0, size - (b.toLongOrNull() ?: 0))
            else { start = a.toLongOrNull() ?: 0; if (b.isNotEmpty()) end = minOf(size - 1, b.toLongOrNull() ?: end) }
        }
        // Le fichier est ouvert AVANT d'annoncer « 200 » (même pour une demande HEAD) : s'il n'est plus lisible, le navigateur reçoit un vrai « 404 », pas un fichier vide.
        val rh = lib.openRead(item.cid)
        if (rh == null) { respond(out, "404 Not Found", "text/plain", ByteArray(0), method); return }
        rh.use { r ->
        if (start >= size || start > end) { out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return }
        val len = end - start + 1
        val h = StringBuilder(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        h.append("Content-Type: ${item.mime}\r\nAccept-Ranges: bytes\r\nContent-Length: $len\r\n")
        if (range != null) h.append("Content-Range: bytes $start-$end/$size\r\n")
        if (download != null) h.append("Content-Disposition: attachment; filename*=UTF-8''${java.net.URLEncoder.encode(download, "UTF-8").replace("+", "%20")}\r\n")
        h.append("Connection: close\r\n\r\n")
        out.write(h.toString().toByteArray())
        if (method == "HEAD") { out.flush(); return }
        val buf = ByteArray(262_144)
        var pos = start
        while (pos <= end) {
            val n = r.read(pos, buf, 0, minOf(buf.size.toLong(), end - pos + 1).toInt())
            if (n <= 0) break
            out.write(buf, 0, n); pos += n
        }
        }
        out.flush()
    }

    companion object {
        /** Nom affiché pour l'adresse du Wi-Fi direct : elle ne marche qu'entre téléphones Proximo reliés, jamais donnée dans le QR code ni l'aide CoMaps. */
        const val P2P_LABEL = "Wi-Fi direct (entre téléphones Proximo seulement)"
    }
}
