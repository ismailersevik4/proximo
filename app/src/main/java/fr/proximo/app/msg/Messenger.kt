package fr.proximo.app.msg

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import fr.proximo.app.MainActivity
import fr.proximo.app.R
import fr.proximo.app.core.B64
import fr.proximo.app.core.Card
import fr.proximo.app.core.Contact
import fr.proximo.app.core.Crypto
import fr.proximo.app.core.Db
import fr.proximo.app.core.Group
import fr.proximo.app.core.Hex
import fr.proximo.app.core.Identity
import fr.proximo.app.core.Message
import fr.proximo.app.core.Outbox
import fr.proximo.app.core.Settings
import fr.proximo.app.mesh.Frame
import fr.proximo.app.mesh.MeshCore
import fr.proximo.app.mesh.MeshService
import fr.proximo.app.mesh.Peer
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * La messagerie : fabrique les trames à partir de ce que fait l'utilisateur,
 * et range dans la base ce qui arrive du réseau.
 */
class Messenger(private val ctx: Context, private val core: MeshCore) {
    init {
        // L'appli s'est arrêtée pendant la sonnerie d'un wizz ou la sirène d'un SOS : le volume d'alarme est remis comme il était.
        try {
            val v = Settings.get(ctx).wizzRestoreVolume
            if (v >= 0) { (ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.setStreamVolume(AudioManager.STREAM_ALARM, v, 0); Settings.get(ctx).wizzRestoreVolume = -1 }
        } catch (_: Exception) {}
    }
    companion object {
        /** Chiffres des réponses d'un sondage : un vote est une réaction avec l'un d'eux. */
        val POLL_KEYS = listOf("1️⃣", "2️⃣", "3️⃣", "4️⃣", "5️⃣", "6️⃣")
        /** Lit un sondage : la question et ses réponses ; null si le texte n'en est pas un. */
        fun parsePoll(body: String): Pair<String, List<String>>? {
            val lines = body.lines().filter { it.isNotBlank() }
            if (lines.size < 3 || !lines[0].startsWith("📊 ")) return null
            val opts = lines.drop(1).take(POLL_KEYS.size).mapIndexed { i, l -> if (l.startsWith(POLL_KEYS[i] + " ")) l.removePrefix(POLL_KEYS[i] + " ") else return null }
            return lines[0].removePrefix("📊 ") to opts
        }
        /** Un wizz toutes les 30 s au plus vers un même contact. */
        const val WIZZ_EVERY_MS = 30_000L
        const val SOSOK_TEXT = "✅ Je vais bien : mon SOS est terminé."
        /** Un SOS déclenche la sirène jusqu'à 24 h après son envoi (il peut mettre des heures à arriver par les porteurs). */
        const val SOS_SIREN_MS = 24 * 3600_000L
        /** « · il y a 40 min » ; rien pour un SOS tout frais (ou si l'horloge de l'expéditeur est en avance). */
        fun ageLabel(ms: Long): String { val m = ms / 60_000; return when { m < 2 -> ""; m < 60 -> " · il y a $m min"; m < 48 * 60 -> " · il y a ${m / 60} h"; else -> " · il y a ${m / 1440} jours" } }
        /** Au-delà de 10 min de retard, un wizz s'affiche sans sonner. */
        const val WIZZ_FRESH_MS = 10 * 60_000L
        /** Côté réception : pas deux sonneries du même contact à moins de 20 s. */
        const val WIZZ_RING_GAP_MS = 20_000L
        private const val GINV = "ginv"
        /** « Tu as été retiré du groupe » (envoyé par le créateur du groupe). */
        private const val GBYE = "gbye"
        private val READ_PREFIX = "proximo-read-v1|".toByteArray()

        /** Texte caché dans des caractères invisibles (une ancienne version n'affiche que la phrase lisible qui précède). */
        fun hide(hex: String): String = buildString { for (ch in hex) { val v = "0123456789abcdef".indexOf(ch); if (v < 0) return ""; for (b in 3 downTo 0) append(if ((v shr b) and 1 == 1) '\u200C' else '\u200B') } }
        fun unhide(text: String): String? {
            val bits = text.takeLastWhile { it == '\u200B' || it == '\u200C' }
            if (bits.isEmpty() || bits.length % 4 != 0) return null
            return buildString { for (i in bits.indices step 4) { var v = 0; for (k in 0 until 4) v = (v shl 1) or (if (bits[i + k] == '\u200C') 1 else 0); append("0123456789abcdef"[v]) } }
        }
        /** Aperçu d'un message sur une ligne (pour une réponse ou une réaction). */
        fun previewOf(m: Message): String = when (m.kind) {
            Message.PHOTO -> "📷 Photo"; Message.VOICE -> "🎤 Vocal"; Message.VIDEO -> "🎬 Vidéo"; Message.LOC -> "📍 Position"; Message.SOS -> "🆘 SOS"; Message.WIZZ -> "👋 Wizz"; Message.FILE -> fileLine(m.body); Message.POLL -> "📊 " + m.body.lineSequence().first().removePrefix("📊 "); Message.GAME -> "🎮 Jeu"
            else -> (splitQuote(m.body)?.second ?: m.body).replace('\n', ' ').trim()
        }.let { if (it.length > 70) cut(it, 70) + "…" else it }
        /** Coupe un texte sans casser un émoji en deux. */
        fun cut(s: String, n: Int): String { if (s.length <= n) return s; val t = s.take(n); return if (t.isNotEmpty() && Character.isHighSurrogate(t.last())) t.dropLast(1) else t }
        /** « 📎 rapport.pdf (1,2 Mo) » : première ligne d'un message avec fichier (la suite ne sert qu'aux anciennes versions). */
        fun fileLine(body: String): String = body.lineSequence().first()
        /** Première ligne d'un message qui répond à un autre : « ↪ Nom : aperçu ». */
        fun quoteLine(name: String, m: Message): String = "↪ $name : ${previewOf(m)}"
        /** (ligne citée, texte) si ce message est une réponse, sinon null. */
        fun splitQuote(body: String): Pair<String, String>? {
            if (!body.startsWith("↪ ")) return null
            val nl = body.indexOf('\n'); if (nl < 3 || nl > 200) return null
            return body.substring(2, nl) to body.substring(nl + 1)
        }
        private const val CTX_ALL = "all"; private const val CTX_DM = "dm:"; private const val CTX_GROUP = "grp:"
        private val HEX16 = Regex("^[0-9a-f]{16}$")
    }
    private val tag = "ProximoMsg"
    private val db = Db.get(ctx)
    private val me = Identity.get(ctx)
    private val settings = Settings.get(ctx)
    private val mediaDir = File(ctx.filesDir, "media").also { it.mkdirs() }
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Log.e(tag, "tâche de fond", e) })
    /** Démarrage du réseau : tâches de fond de la messagerie (appelé une fois le service prêt). */
    fun start() { scope.launch { try { migrateToFormat2() } catch (e: Exception) { Log.e(tag, "passage au format 2", e) } } }
    /** Arrêt du réseau : plus aucune tâche de fond de cette messagerie. */
    fun stop() { try { scope.cancel() } catch (_: Exception) {} }

    /** Cartes (clés publiques) des téléphones vus, même pas encore contacts. */
    val cards = ConcurrentHashMap<String, Card>()
    /** Voisins pour qui on a demandé l'ajout avant d'avoir leur carte. */
    private val wantContact = ConcurrentHashMap.newKeySet<String>()
    /** Discussion ouverte à l'écran (pas de notification pour elle). */
    @Volatile var openChat: String? = null
        set(v) { field = v; if (v != null) try { NotificationManagerCompat.from(ctx).cancel(v.hashCode()); if (v == Db.ALL) { sosNotifs.forEach { NotificationManagerCompat.from(ctx).cancel(it) }; sosNotifs.clear() } } catch (_: Exception) {} } // discussion ouverte : sa notification s'en va
    /** La discussion est-elle vraiment sous les yeux de l'utilisateur ? (ouverte ET appli au premier plan, écran allumé) */
    private fun isShowing(chat: String) = openChat == chat && MainActivity.isForeground
    /** Dernier événement à afficher en bandeau (ex. demande de contact). Le numéro évite qu'un même texte répété soit ignoré. */
    data class Event(val n: Long, val text: String)
    val events = MutableStateFlow<Event?>(null)
    private var eventCounter = 0L
    fun event(text: String) { events.value = Event(++eventCounter, text) }

    // =============== côté utilisateur ===============

    fun sendText(chat: String, text: String) = sendMessage(chat, Message.TEXT, text.trim().take(4000), null)
    /** Coup de jeu : chiffré, relayé et accusé comme un message ; `text` s'affiche seulement sur les versions trop anciennes pour jouer. */
    fun sendGame(chat: String, text: String, data: ByteArray) = sendMessage(chat, Message.GAME, text, data)
    /** Notification pour une partie de jeu (ouvre la partie). */
    fun notifyGame(title: String, text: String, gameId: String) = notify(title, text, "game:$gameId", false)
    fun sendPhoto(chat: String, jpeg: ByteArray) = sendMessage(chat, Message.PHOTO, "", jpeg)
    fun sendVoice(chat: String, audio: ByteArray, seconds: Int) = sendMessage(chat, Message.VOICE, seconds.toString(), audio)
    /**
     * Joindre un fichier (discussion privée ou groupe) : [uri] choisi sur le téléphone, ou [own] fabriqué par Proximo.
     * Petit, il part dans le message ; gros, le message porte sa clé et les morceaux suivent dès que l'autre est à portée.
     */
    fun sendFile(chat: String, uri: Uri?, own: File? = null) {
        val lib = MeshService.instance?.library ?: return
        if (chat == Db.ALL) { event("Dans « Tout le monde », partage tes fichiers avec la Bibliothèque"); return }
        scope.launch { files.withLock { sendFileNow(lib, chat, uri, own) } }
    }
    /** Un seul fichier préparé à la fois : ils partent dans l'ordre où on les a choisis. */
    private val files = kotlinx.coroutines.sync.Mutex()
    private fun sendFileNow(lib: fr.proximo.app.library.Library, chat: String, uri: Uri?, own: File?): Boolean = try {
        val (f, blob) = lib.prepareChatFile(chat, uri, own)
        sendMessageNow(chat, Message.FILE, f.body(), blob, 0, Frame.DEFAULT_TTL, fileCid = f.cid)
    } catch (e: Throwable) { Log.w(tag, "fichier joint", e); event("Envoi impossible : ${if (e is OutOfMemoryError) "mémoire insuffisante" else e.message}"); false }

    /** Envoi de plusieurs éléments choisis : (numéro en cours, total). */
    val batch = MutableStateFlow<Pair<Int, Int>?>(null)
    /**
     * Envoie des photos, vidéos et fichiers choisis sur le téléphone, l'un après l'autre et dans l'ordre. Une photo est réduite
     * ([light] : davantage, en Bluetooth) et un GIF part tel quel ; le reste part en fichier joint. [asFiles] : tout part tel quel.
     */
    fun sendMany(chat: String, uris: List<Uri>, light: Boolean, asFiles: Boolean = false) {
        if (uris.isEmpty()) return
        // L'accès à un fichier choisi ne dure que le temps de l'écran : il est gardé tout de suite, pour ceux qui attendent leur tour.
        val kept = uris.filter { try { ctx.contentResolver.takePersistableUriPermission(it, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION); true } catch (e: Exception) { false } }
        scope.launch {
            files.withLock {
                val used = HashSet<Uri>(); var ok = 0
                try {
                    uris.forEachIndexed { i, u ->
                        if (uris.size > 1) batch.value = i + 1 to uris.size
                        val type = try { ctx.contentResolver.getType(u) } catch (e: Exception) { null } ?: ""
                        val sent = try { if (!asFiles && type.startsWith("image/")) sendImageNow(chat, u, light) else sendOther(chat, u).also { if (it) used.add(u) } }
                            catch (e: Throwable) { Log.w(tag, "envoi $i", e); false }
                        if (sent) ok++
                    }
                } finally {
                    batch.value = null
                    // Une photo a été recopiée dans le message : l'accès à l'original ne sert plus (sauf s'il est partagé ailleurs).
                    val busy = try { fr.proximo.app.library.LibraryDb.get(ctx).locals().mapNotNull { it.uri }.toSet() } catch (e: Exception) { null }
                    if (busy != null) for (u in kept) if (u !in used && u.toString() !in busy) try { ctx.contentResolver.releasePersistableUriPermission(u, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                }
                if (uris.size > 1) event(if (ok == uris.size) "$ok éléments envoyés" else "$ok sur ${uris.size} envoyés")
            }
        }
    }
    private fun sendImageNow(chat: String, uri: Uri, light: Boolean): Boolean {
        val photos = fr.proximo.app.ui.Photos
        // Un GIF part tel quel, pour qu'il bouge encore : dans le message s'il est petit, sinon comme un fichier joint.
        if (photos.isGif(ctx, uri)) {
            photos.raw(ctx, uri, fr.proximo.app.library.ChatFile.INLINE_MAX)?.let { return sendMessageNow(chat, Message.PHOTO, "", it, 0, Frame.DEFAULT_TTL) }
            if (chat == Db.ALL) { event("GIF trop lourd pour « Tout le monde » (0,9 Mo au maximum)"); return false }
            val f = File(ctx.cacheDir, "Animation-${System.currentTimeMillis() % 100000}.gif")
            return try {
                ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                sendFileNow(MeshService.instance?.library ?: return false, chat, null, f)
            } catch (e: Exception) { event("GIF illisible"); false } finally { f.delete() }
        }
        val b = photos.compress(ctx, uri, light) ?: run { event("Photo illisible"); return false }
        return sendMessageNow(chat, Message.PHOTO, "", b, 0, Frame.DEFAULT_TTL)
    }
    private fun sendOther(chat: String, uri: Uri): Boolean {
        if (chat != Db.ALL) return sendFileNow(MeshService.instance?.library ?: return false, chat, uri, null)
        val (res, err) = fr.proximo.app.ui.Videos.load(ctx, uri)
        if (res == null) { event(err ?: "Vidéo illisible"); return false }
        return sendMessageNow(chat, Message.VIDEO, res.second.toString(), res.first, Frame.FLAG_WIFI_ONLY, Frame.DEFAULT_TTL)
    }
    /** Petite notification d'information (ouvre l'appli). */
    fun notifyInfo(title: String, text: String) = notify(title, text, "gallery", false)
    /** Vidéo courte dans « Tout le monde » : uniquement par Wi-Fi, comme les autres messages pour les relais. (En privé et en groupe, une vidéo est un fichier joint.) */
    fun sendVideo(chat: String, mp4: ByteArray, seconds: Int) = sendMessage(chat, Message.VIDEO, seconds.toString(), mp4, flags = Frame.FLAG_WIFI_ONLY)

    /** Peut-on envoyer une vidéo vers cette discussion maintenant ? (il faut une prise Wi-Fi direct) */
    fun canSendVideo(chat: String): Boolean = when {
        chat == Db.ALL || db.group(chat) != null -> core.wifiLinkedPeers().isNotEmpty()
        else -> core.hasWifiLink(chat) || core.wifiLinkedPeers().isNotEmpty() || (db.contact(chat)?.accepted == true && MeshService.instance?.p2p?.canOpen(chat) == true)
    }
    fun sendLocation(chat: String, lat: Double, lon: Double) = sendMessage(chat, Message.LOC, "$lat,$lon", null)

    // ---- wizz ----
    /** Un wizz à afficher à l'écran (la discussion ouverte tremble). */
    data class Wizz(val n: Long, val chat: String, val at: Long)
    val wizz = MutableStateFlow<Wizz?>(null)
    private var wizzCounter = 0L
    private val wizzSentAt = ConcurrentHashMap<String, Long>()
    private val wizzRungAt = ConcurrentHashMap<String, Long>()
    private fun shake(chat: String) { wizz.value = Wizz(++wizzCounter, chat, System.currentTimeMillis()) }

    /** Wizz : uniquement en privé, un toutes les 30 s par contact. Le texte « Wizz ! » reste lisible sur une ancienne version. */
    fun sendWizz(chat: String) {
        if (chat == Db.ALL || db.group(chat) != null) { event("Le wizz ne marche qu'en discussion privée"); return }
        if (db.contact(chat)?.accepted != true) { event("Le wizz marchera quand le contact aura accepté"); return }
        // Horloge « depuis l'allumage » : la limite de 30 s ne se dérègle pas si l'heure du téléphone change.
        val now = android.os.SystemClock.elapsedRealtime()
        val last = wizzSentAt[chat]
        val wait = if (last == null) 0L else WIZZ_EVERY_MS - (now - last)
        if (wait > 0) { event("Attends encore ${(wait + 999) / 1000} s avant un nouveau wizz"); return }
        wizzSentAt[chat] = now
        sendMessage(chat, Message.WIZZ, "Wizz !", null)
        shake(chat)
        event(if (core.peer(chat)?.linked == true) "Wizz envoyé" else "Wizz en attente : il ne sonnera que s'il arrive dans les 10 minutes")
    }

    /** Sondage : une question et 2 à 6 réponses. Le texte reste lisible sur une version plus ancienne. */
    fun sendPoll(chat: String, question: String, options: List<String>): Boolean {
        val q = question.trim().replace('\n', ' ').take(200); val o = options.map { it.trim().replace('\n', ' ').take(80) }.filter { it.isNotBlank() }.take(POLL_KEYS.size)
        if (q.isBlank() || o.size < 2) return false
        sendMessage(chat, Message.POLL, "📊 $q\n" + o.withIndex().joinToString("\n") { (i, t) -> "${POLL_KEYS[i]} $t" }, null)
        return true
    }
    val myId: String get() = me.id

    // ---------- sirène SOS ----------
    /** Numéros des notifications de SOS affichées (une par personne) : elles s'en vont quand on ouvre « Tout le monde ». */
    private val sosNotifs: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var sirenUntil = 0L
    @Volatile private var sirenFrom = ""
    private val sirenRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val sirenTimes = java.util.concurrent.CopyOnWriteArrayList<Long>()
    private val lastSiren = java.util.concurrent.ConcurrentHashMap<String, Long>()
    // Volume d'alarme partagé entre le wizz et la sirène : le vrai volume d'avant est noté une seule fois (sur disque,
    // au cas où l'appli s'arrête en pleine sonnerie) et remis quand plus rien ne sonne. L'un ne prend jamais le volume monté par l'autre pour « l'ancien ».
    private val alarmLock = Any()
    private var alarmUsers = 0
    private fun raiseAlarm(am: AudioManager?, want: (Int) -> Int) { synchronized(alarmLock) {
        alarmUsers++
        try {
            if (am != null) {
                val cur = am.getStreamVolume(AudioManager.STREAM_ALARM); val w = want(am.getStreamMaxVolume(AudioManager.STREAM_ALARM))
                if (cur < w) { if (settings.wizzRestoreVolume < 0) settings.wizzRestoreVolume = cur; am.setStreamVolume(AudioManager.STREAM_ALARM, w, 0) }
            }
        } catch (e: Exception) { Log.w(tag, "volume alarme", e) }
    } }
    private fun releaseAlarm(am: AudioManager?) { synchronized(alarmLock) {
        alarmUsers = (alarmUsers - 1).coerceAtLeast(0)
        if (alarmUsers == 0) {
            val v = settings.wizzRestoreVolume
            if (v >= 0) { try { am?.setStreamVolume(AudioManager.STREAM_ALARM, v, 0) } catch (_: Exception) {}; settings.wizzRestoreVolume = -1 }
        }
    } }

    /** Sirène d'un SOS : 15 secondes sur le volume des alarmes (elle sonne même en mode silencieux). Une par personne toutes les 2 minutes. Réglage « Sirène des SOS ». */
    private fun siren(from: String) {
        val now = System.currentTimeMillis()
        if (!settings.sosSiren || settings.relayMode || now - (lastSiren[from] ?: 0L) < 120_000) return
        // Une seule sirène à la fois (deux en même temps se rendraient un mauvais volume), et 3 au plus en 10 minutes.
        sirenTimes.removeAll { now - it > 600_000 }
        if (sirenTimes.size >= 3 || !sirenRunning.compareAndSet(false, true)) return
        sirenTimes.add(now); if (lastSiren.size > 500) lastSiren.clear()
        // Proximo déjà ouvert sous les yeux : 4 secondes suffisent, l'alerte est à l'écran.
        lastSiren[from] = now; sirenFrom = from; sirenUntil = now + if (fr.proximo.app.MainActivity.isForeground) 4_000 else 15_000
        Thread {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            var tg: ToneGenerator? = null
            raiseAlarm(am) { max -> max }
            try {
                tg = ToneGenerator(AudioManager.STREAM_ALARM, 100)
                var high = true
                while (System.currentTimeMillis() < sirenUntil) { tg.startTone(if (high) ToneGenerator.TONE_CDMA_HIGH_L else ToneGenerator.TONE_CDMA_LOW_L, 450); high = !high; Thread.sleep(470) }
            } catch (e: Exception) { Log.w(tag, "sirène", e) } finally {
                try { tg?.release() } catch (_: Exception) {}
                releaseAlarm(am)
                sirenRunning.set(false)
            }
        }.start()
    }
    /** Coupe la sirène (dès qu'on ouvre Proximo). */
    fun stopSiren() { sirenUntil = 0L }

    /** SOS : à tout le monde, prioritaire, avec ma position si on l'a. */
    fun sendSos(text: String, lat: Double?, lon: Double?) {
        val body = JSONObject().put("t", text.trim().take(500)).apply { if (lat != null && lon != null) put("lat", lat).put("lon", lon) }.toString()
        sendMessage(Db.ALL, Message.SOS, body, null)
    }
    /** « Je vais bien » : termine mes SOS chez tous ceux à qui il arrive (signé, comme le SOS : personne d'autre ne peut le faire). */
    fun endSos() {
        val now = System.currentTimeMillis()
        if (db.endSos(me.id, now)) sendMessage(Db.ALL, Message.SOSOK, SOSOK_TEXT, null, time = now)
    }

    /** Chiffrement et écriture des fichiers hors du fil de l'interface (une vidéo de 4 Mo gèlerait l'écran). */
    private fun sendMessage(chat: String, kind: String, body: String, blob: ByteArray?, flags: Int = 0, ttl: Int = Frame.DEFAULT_TTL, time: Long = System.currentTimeMillis()) {
        scope.launch { try { sendMessageNow(chat, kind, body, blob, flags, ttl, time) } catch (e: Exception) { Log.e(tag, "envoi", e); event("Envoi impossible : ${e.message}") } }
    }

    /** Rend faux si le message n'a pas pu être fabriqué (contact inconnu). « time » = l'heure signée dans le message. */
    private fun sendMessageNow(chat: String, kind: String, body: String, blob: ByteArray?, flags: Int, ttl: Int, time: Long = System.currentTimeMillis(), fileCid: String? = null): Boolean {
        val fid = Frame.newId()
        val mid = Hex.enc(fid)
        // Un contact passe toujours avant un groupe : une discussion privée ne peut jamais partir vers un groupe du même identifiant.
        val contact = if (chat == Db.ALL) null else db.contact(chat) ?: cards[chat]?.let { Contact(it.id, it.name, it.dhPub, it.sigPub, 0, 0, 0) }
        val group = if (chat == Db.ALL || contact != null) null else db.group(chat)
        // Le destinataire fait partie de ce qui est signé : « all », l'identifiant du groupe, ou celui du contact.
        // Le type est signé aussi (« dm: », « grp: », « all ») : un identifiant de groupe ne peut pas passer pour celui d'un téléphone.
        val ctx = when { chat == Db.ALL -> CTX_ALL; group != null -> CTX_GROUP + group.id; else -> CTX_DM + (contact?.id ?: chat) }
        // Vers un contact accepté, ma clé n'est pas jointe (il l'a déjà) : le message reste assez court pour un petit message Wi-Fi direct.
        val inner = inner(mid, kind, body, time, blob, ctx, attachKey = !(chat != Db.ALL && group == null && contact?.accepted == true))
        val frame: Frame? = when {
            chat == Db.ALL -> {
                val sig = Crypto.sign(me.sigPriv, fid + inner)
                Frame(if (kind == Message.SOS || kind == Message.SOSOK) Frame.SOS else Frame.PUBLIC, ttl, 0, flags, fid, core.myIdBytes(), Frame.BROADCAST, inner + sig)
            }
            group != null -> {
                val g = group
                Frame(Frame.GROUP, ttl, 0, flags, fid, core.myIdBytes(), Frame.BROADCAST, Hex.dec(g.id) + Crypto.aesEncrypt(g.key, inner, fid))
            }
            else -> {
                val c = contact
                if (c == null) { event("Impossible d'écrire : contact inconnu"); return false }
                val to = Hex.dec(c.id)
                Frame(Frame.DM, ttl, 0, flags, fid, core.myIdBytes(), to, Crypto.sealFor(c.dhPub, inner, fid + core.myIdBytes() + to))
            }
        }
        val file = if (kind == Message.GAME || kind == Message.FILE) null else blob?.let { saveBlob(mid, kind, it) }
        if (fileCid != null) MeshService.instance?.library?.attach(fileCid, mid)
        // L'invitation de groupe est une trame technique : elle ne s'affiche pas comme un message (elle montrait la clé du groupe en clair).
        if (kind != GINV && kind != GBYE && kind != Message.REACT && kind != Message.GAME) db.saveMessage(Message(mid, chat, me.id, true, kind, body, file, time, Message.PENDING, true, ""))
        frame?.let { core.send(it) }
        return true
    }

    /** Payload en clair : [longueur json (2)][json][fichier]. Le json est signé par l'émetteur. */
    private fun inner(mid: String, kind: String, body: String, time: Long, blob: ByteArray?, ctxId: String, attachKey: Boolean = true): ByteArray {
        val blobHash = Hex.enc(Crypto.sha256(blob ?: ByteArray(0)))
        val name = me.name
        val sig = Crypto.sign(me.sigPriv, signedV2(mid, kind, body, time, blobHash, ctxId, name))
        // « sg » = ma clé publique : n'importe qui peut vérifier la signature (l'identifiant d'un téléphone est l'empreinte de cette clé).
        val json = JSONObject().put("v", 2).put("k", kind).put("b", body).put("t", time).put("n", name).put("s", B64.enc(sig)).apply { if (attachKey) put("sg", B64.enc(me.sigPub)) }.toString().toByteArray()
        require(json.size <= 0xFFFF) { "message trop long" }
        val b = ByteBuffer.allocate(2 + json.size + (blob?.size ?: 0))
        b.putShort(json.size.toShort()).put(json)
        if (blob != null) b.put(blob)
        return b.array()
    }

    private class Inner(val json: JSONObject, val blob: ByteArray?)
    private fun parseInner(data: ByteArray): Inner? = try {
        val b = ByteBuffer.wrap(data)
        val len = b.short.toInt() and 0xffff
        val js = ByteArray(len); b.get(js)
        val rest = if (b.remaining() > 0) ByteArray(b.remaining()).also { b.get(it) } else null
        Inner(JSONObject(String(js)), rest)
    } catch (e: Exception) { null }

    /**
     * Ce qui est signé (format 2) : chaque champ précédé de sa longueur, dont le DESTINATAIRE (identifiant du contact,
     * du groupe, ou « all ») et le pseudo. Un message signé pour quelqu'un ne peut donc plus être présenté à un autre.
     */
    private fun signedV2(mid: String, kind: String, body: String, time: Long, blobHash: String, ctxId: String, name: String): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        bos.write("proximo-msg-v2".toByteArray())
        for (s in listOf(mid, kind, body, time.toString(), blobHash, ctxId, name)) { val b = s.toByteArray(); bos.write(ByteBuffer.allocate(4).putInt(b.size).array()); bos.write(b) }
        return bos.toByteArray()
    }

    /** ctxId = à qui le message doit être destiné pour être accepté (moi, le groupe, ou « all »). Les messages à l'ancien format sont refusés. */
    private fun verifyInner(mid: String, inn: Inner, sigPub: ByteArray?, ctxId: String): Boolean {
        if (sigPub == null) return false
        val j = inn.json
        if (j.optInt("v") < 2) return false
        val blobHash = Hex.enc(Crypto.sha256(inn.blob ?: ByteArray(0)))
        val data = signedV2(mid, j.optString("k"), j.optString("b"), j.optLong("t"), blobHash, ctxId, j.optString("n"))
        return try { Crypto.verify(sigPub, data, B64.dec(j.optString("s"))) } catch (e: Exception) { false }
    }

    /**
     * La clé de signature de l'expéditeur : celle du contact, de sa carte, ou celle jointe au message — acceptée seulement
     * si son empreinte est bien l'identifiant de l'expéditeur. Plus aucun message n'est accepté sans vérification.
     */
    private fun senderKey(from: String, inn: Inner): ByteArray? {
        db.contact(from)?.sigPub?.takeIf { it.size == 32 }?.let { return it }
        cards[from]?.sigPub?.let { return it }
        val sg = inn.json.optString("sg")
        if (sg.isEmpty()) return null
        val pub = try { B64.dec(sg) } catch (e: Exception) { return null }
        return pub.takeIf { it.size == 32 && Identity.idOf(it) == from }
    }

    private fun isGif(b: ByteArray) = b.size > 6 && String(b, 0, 4, Charsets.ISO_8859_1) == "GIF8"
    private fun saveBlob(mid: String, kind: String, blob: ByteArray): String {
        val ext = when (kind) { Message.PHOTO -> if (isGif(blob)) "gif" else "jpg"; Message.VOICE -> "m4a"; Message.VIDEO -> "mp4"; else -> "bin" }
        val f = File(mediaDir, "$mid.$ext"); f.writeBytes(blob); return f.absolutePath
    }

    // ---- contacts ----

    /** Ajouter un voisin vu sur le radar. */
    fun requestContact(peerId: String) {
        val card = cards[peerId]
        if (card == null) { wantContact.add(peerId); askCard(peerId); event("Demande en cours…"); return }
        addFromCard(card)
    }

    /** Ajouter depuis une carte (QR code ou carte reçue). */
    fun addFromCard(card: Card) {
        if (card.id == me.id) { event("C'est ton propre code"); return }
        val existing = db.contact(card.id)
        if (existing?.blocked == true) { event("${existing.name} est bloqué : débloque-le dans Contacts pour l'ajouter"); return }
        if (existing?.accepted == true) { event("${card.name} est déjà dans tes contacts"); return }
        if (existing?.status == 2) { acceptContact(card.id); return }
        db.saveContact(card, 0)
        core.send(contactFrame(Frame.CONTACT_REQ, card.id))
        event("Demande envoyée à ${card.name}")
    }

    /** Ajouter avec un code PRX-XXXX-XXXX : se fera dès que le téléphone est à portée. */
    fun addByCode(code: String): Boolean {
        val n = Identity.normalizeCode(code)
        if (n.isEmpty()) return false
        if (n == me.shortCode) { event("C'est ton propre code"); return true }
        cards.values.firstOrNull { it.shortCode == n }?.let { addFromCard(it); return true }
        db.addPendingCode(n)
        core.peers.value.forEach { askCard(it.id) }
        event("Code enregistré : l'ajout se fera dès que ce téléphone sera à portée")
        return true
    }

    fun acceptContact(id: String) {
        val c = db.contact(id) ?: return
        db.setContactStatus(id, 1)
        core.replayHeld(id)
        core.send(contactFrame(Frame.CONTACT_ACCEPT, id))
        db.saveMessage(Message(Hex.enc(Frame.newId()), id, me.id, true, Message.SYS, "Vous êtes maintenant en contact", null, System.currentTimeMillis(), Message.DELIVERED, true, ""))
    }
    fun refuseContact(id: String) { db.deleteContact(id) }

    /** Bloquer : plus rien de ce téléphone n'arrive (messages, demandes de contact, appels, wizz), sa discussion est cachée. */
    fun blockContact(id: String) {
        val name = db.contact(id)?.name ?: return
        db.setBlocked(id, true)
        try { NotificationManagerCompat.from(ctx).cancel(id.hashCode()) } catch (_: Exception) {}
        event("$name est bloqué. Tu peux le débloquer dans Contacts.")
    }
    /** Bloquer l'expéditeur d'un message, même s'il n'est pas dans les contacts (« Tout le monde », groupe, inconnu). */
    fun blockSender(id: String, name: String) {
        if (id == me.id || id == Db.ALL || db.group(id) != null) return
        if (db.contact(id) != null) { blockContact(id); return }
        db.blockUnknown(id, name)
        try { NotificationManagerCompat.from(ctx).cancel(id.hashCode()) } catch (_: Exception) {}
        event("${name.ifBlank { "Ce téléphone" }} est bloqué. Tu peux le débloquer dans Contacts.")
    }
    fun unblockContact(id: String) {
        val c = db.contact(id) ?: return
        val name = c.name
        // Inconnu bloqué (jamais été un contact) : on retire simplement sa ligne.
        if (c.status == 3) { db.removeContactRow(id); event("$name est débloqué"); return }
        db.setBlocked(id, false)
        // Ma demande de contact était partie avant le blocage et sa réponse a été ignorée : je la renvoie.
        if (db.contact(id)?.status == 0) cards[id]?.let { core.send(contactFrame(Frame.CONTACT_REQ, id)) }
        event("$name est débloqué")
    }
    private fun isBlocked(id: String) = db.contact(id)?.blocked == true

    // ---------- réactions ----------
    /** Réagir à un message. Sur une version plus ancienne, la réaction s'affiche comme un petit message « 👍 « aperçu » ». */
    fun react(chat: String, target: Message, emoji: String) {
        scope.launch {
            try {
                // Ma réaction n'est notée qu'une fois le message vraiment parti, avec la même heure que celle signée dedans.
                val t = System.currentTimeMillis()
                if (sendMessageNow(chat, Message.REACT, "$emoji « ${cut(previewOf(target), 30)} »" + hide(target.mid.take(8)), null, 0, Frame.DEFAULT_TTL, t)) db.setReaction(chat, target.mid, me.id, emoji, t)
            } catch (e: Exception) { Log.e(tag, "réaction", e) }
        }
    }
    /** « t » = l'heure signée par l'expéditeur : entre deux réactions (ou votes) de la même personne, la plus récente gagne, quel que soit l'ordre d'arrivée. */
    private fun onReaction(chat: String, from: String, senderName: String, body: String, t: Long) {
        val prefix = unhide(body) ?: return
        val emoji = body.substringBefore(' ').take(8)
        if (emoji.isBlank()) return
        val target = db.messageByPrefix(chat, prefix)
        if (target == null) {
            // Le message visé n'est pas encore arrivé (les plus récents voyagent en premier) : la réaction ou le vote attend.
            val key = "rx:$chat:$prefix"; val o = Db.jsonObj(db.kv(key) ?: "")
            val old = o.optJSONObject(from)?.optLong("t") ?: if (o.has(from)) 1L else null
            if ((old != null && Db.newerReaction(t, old)) || (old == null && o.length() < 200)) db.kv(key, o.put(from, JSONObject().put("e", emoji).put("t", t)).toString())
            return
        }
        if (!db.setReaction(chat, target.mid, from, emoji, t)) return // une réaction plus récente de la même personne est déjà là
        // Un vote de sondage reste discret : pas de notification avec le nom et le choix.
        if (target.kind == Message.POLL && emoji in POLL_KEYS) return
        if (target.mine && !isShowing(chat)) notify(senderName, "$emoji à ton message : ${cut(previewOf(target), 40)}", chat, false, silent = true)
    }

    // ---------- accusé de lecture « Lu » ----------
    /** Marque une discussion comme lue et, en discussion privée, prévient l'expéditeur que ses messages ont été lus. */
    @Synchronized fun markChatRead(chat: String) {
        val mids = try { db.unreadIncoming(chat) } catch (e: Exception) { emptyList() }
        db.markRead(chat)
        if (mids.isNotEmpty()) sendRead(chat, mids)
    }
    private fun sendRead(chat: String, mids: List<String>) {
        if (!settings.readReceipts || settings.relayMode) return
        if (db.contact(chat)?.accepted != true) return // seulement en discussion privée, avec un contact
        // 6 messages par trame : elle reste assez courte pour un petit message Wi-Fi direct.
        for (batch in mids.chunked(6)) try {
            val ids = java.io.ByteArrayOutputStream().apply { for (m in batch) write(Hex.dec(m)) }.toByteArray()
            val payload = byteArrayOf(batch.size.toByte()) + ids + Crypto.sign(me.sigPriv, READ_PREFIX + ids) + me.sigPub
            core.send(Frame(Frame.READ, Frame.DEFAULT_TTL, 0, 0, Frame.newId(), core.myIdBytes(), Hex.dec(chat), payload))
        } catch (e: Exception) { Log.e(tag, "accusé de lecture", e) }
    }
    /** « Lu » reçu : [nombre (1)][identifiants (16 chacun)][signature (64)][clé publique (32)], signé par celui qui a lu. */
    private fun onRead(f: Frame) {
        val p = f.payload
        if (p.isEmpty()) return
        val n = p[0].toInt() and 0xff
        if (n < 1 || n > 12 || p.size != 1 + 16 * n + 96) return
        val ids = p.copyOfRange(1, 1 + 16 * n)
        val sig = p.copyOfRange(1 + 16 * n, 65 + 16 * n); val pub = p.copyOfRange(65 + 16 * n, p.size)
        val ok = try { Identity.idOf(pub) == f.fromHex && Crypto.verify(pub, READ_PREFIX + ids, sig) } catch (e: Exception) { false }
        if (!ok) return
        for (i in 0 until n) {
            val mid = Hex.enc(ids.copyOfRange(16 * i, 16 * i + 16))
            val m = db.message(mid) ?: continue
            if (!m.mine || m.chat != f.fromHex || m.status == Message.FAILED) continue
            db.setStatus(mid, Message.READ)
            db.removeOutbox(mid)
        }
    }

    // ---------- test de liaison ----------
    private val pings = ConcurrentHashMap<String, Pair<String, Long>>()
    /** Envoie un aller-retour à un contact et affiche par où il est passé et en combien de temps. */
    fun testLink(peerId: String) {
        val c = db.contact(peerId)
        if (c?.accepted != true) { event("Le test de liaison marche avec un contact accepté"); return }
        val nonce = Crypto.random(8); val key = Hex.enc(nonce)
        pings[key] = peerId to android.os.SystemClock.elapsedRealtime()
        core.send(Frame(Frame.ECHO, Frame.DEFAULT_TTL, 0, 0, Frame.newId(), core.myIdBytes(), Hex.dec(peerId), byteArrayOf(1) + nonce))
        event("Test de liaison avec ${c.name}…")
        mainHandler.postDelayed({ if (pings.remove(key) != null) event("Pas de réponse de ${c.name} en 15 s : hors de portée, ou son Proximo est plus ancien que la 1.6.0") }, 15_000)
    }
    private fun onEcho(f: Frame) {
        val p = f.payload
        if (p.size < 9) return
        val nonce = p.copyOfRange(1, 9)
        when (p[0].toInt()) {
            // Question : je ne réponds qu'à mes contacts (un inconnu ne peut pas s'en servir pour savoir si je suis là).
            1 -> if (db.contact(f.fromHex)?.accepted == true) core.send(Frame(Frame.ECHO, Frame.DEFAULT_TTL, 0, 0, Frame.newId(), core.myIdBytes(), f.from, byteArrayOf(2) + nonce + byteArrayOf(f.hops.toByte())))
            2 -> {
                val (peer, t0) = pings.remove(Hex.enc(nonce)) ?: return
                if (peer != f.fromHex) return
                val ms = android.os.SystemClock.elapsedRealtime() - t0
                val relays = maxOf(if (p.size > 9) p[9].toInt() and 0xff else 0, f.hops)
                val name = db.contact(peer)?.name ?: "ce contact"
                val path = if (relays == 0) "en direct (" + (if (!core.hasWifiLink(peer)) "Bluetooth seulement" else if (core.hasBleLink(peer)) "Wi-Fi et Bluetooth" else "Wi-Fi") + ")" else "via $relays relais"
                val time = if (ms < 1000) "$ms ms" else "%.1f s".format(java.util.Locale.FRANCE, ms / 1000.0)
                event("Liaison avec $name : $path · aller-retour en $time")
            }
        }
    }

    /** Trace d'un appel dans la discussion (« Appel manqué », « Appel sans réponse »), avec notification si demandé. */
    fun callNote(peerId: String, text: String, notifyUser: Boolean) {
        scope.launch {
            val c = db.contact(peerId)
            if (c?.blocked == true) return@launch
            val name = c?.name ?: cards[peerId]?.name ?: core.peer(peerId)?.name ?: "Inconnu"
            val now = System.currentTimeMillis()
            val showing = isShowing(peerId)
            db.saveMessage(Message(Hex.enc(Frame.newId()), peerId, peerId, false, Message.SYS, text, null, now, Message.DELIVERED, !notifyUser || showing, "", name, now))
            if (notifyUser && !showing) notify(name, text, peerId, false)
        }
    }

    /**
     * Une seule fois, au premier démarrage de la version « preuve d'identité » : mes messages privés encore en attente
     * étaient signés à l'ancien format, que les téléphones à jour refusent. Ils sont refaits au nouveau format,
     * et mes groupes sont réannoncés à leurs membres.
     */
    private fun migrateToFormat2() {
        if (db.kv("fmt2") != null) return
        val broadcast = Hex.enc(Frame.BROADCAST)
        // Du plus ancien au plus récent, pour qu'ils repartent et s'affichent dans l'ordre.
        for (o in db.outbox().sortedBy { it.created }) {
            if (!o.mine || o.dest == broadcast) continue
            val m = db.message(o.fid)
            if (m == null || !m.mine || m.status >= Message.DELIVERED) { db.removeOutbox(o.fid); continue }
            try {
                val blob = m.file?.let { java.io.File(it).takeIf { f -> f.exists() }?.readBytes() }
                val lost = m.kind in setOf(Message.PHOTO, Message.VOICE, Message.VIDEO) && blob == null
                if (m.kind == Message.WIZZ || lost || db.contact(m.chat) == null) { db.removeOutbox(o.fid); db.setStatus(m.mid, Message.FAILED); continue }
                if (m.kind == Message.VIDEO) sendMessageNow(m.chat, m.kind, m.body, blob, Frame.FLAG_WIFI_ONLY, Frame.DEFAULT_TTL) else sendMessageNow(m.chat, m.kind, m.body, blob, 0, Frame.DEFAULT_TTL)
                // L'ancien n'est retiré qu'une fois le nouveau enregistré.
                db.removeOutbox(o.fid); db.deleteMessage(m.mid)
            } catch (e: Exception) { Log.e(tag, "refonte ${m.mid}", e); db.removeOutbox(o.fid); db.setStatus(m.mid, Message.FAILED) }
        }
        for (g in db.groups()) if (g.owner == me.id) shareGroup(g, g.members.filter { it != me.id && db.contact(it) != null })
        db.kv("fmt2", "1")
    }

    /** Bouton « Renvoyer » d'un message en échec : il repart comme un message neuf, l'ancien est retiré. */
    private val resending: MutableSet<String> = ConcurrentHashMap.newKeySet()
    fun resend(mid: String) {
        if (!resending.add(mid)) return // deux appuis rapprochés : un seul renvoi
        scope.launch {
            try {
                val m = db.message(mid) ?: return@launch
                if (!m.mine || m.status != Message.FAILED) return@launch
                if (m.kind == Message.WIZZ || m.kind == Message.SOS) { event("Un ancien SOS ou wizz ne se renvoie pas : refais-le"); return@launch }
                if (m.kind == Message.FILE) {
                    val lib = MeshService.instance?.library ?: return@launch
                    val f = lib.chatFile(mid); val again = f?.let { lib.repack(it) }
                    if (f == null || again == null) { event("Renvoi impossible : le fichier n'est plus sur ce téléphone"); return@launch }
                    if (db.group(m.chat) == null && db.contact(m.chat) == null) { event("Renvoi impossible : ce contact n'existe plus"); return@launch }
                    if (sendMessageNow(m.chat, m.kind, m.body, again, 0, Frame.DEFAULT_TTL, fileCid = f.cid)) db.deleteMessage(mid)
                    return@launch
                }
                val blob = m.file?.let { java.io.File(it).takeIf { f -> f.exists() }?.readBytes() }
                if (m.chat != Db.ALL && db.group(m.chat) == null && db.contact(m.chat) == null) { event("Renvoi impossible : ce contact n'existe plus"); return@launch }
                if (m.kind in setOf(Message.PHOTO, Message.VOICE, Message.VIDEO) && blob == null) { event("Renvoi impossible : le fichier n'est plus sur ce téléphone"); return@launch }
                if (m.kind == Message.VIDEO) sendMessageNow(m.chat, m.kind, m.body, blob, Frame.FLAG_WIFI_ONLY, Frame.DEFAULT_TTL)
                else sendMessageNow(m.chat, m.kind, m.body, blob, 0, Frame.DEFAULT_TTL)
                db.deleteMessage(mid)
            } catch (e: Exception) { Log.e(tag, "renvoi", e); event("Renvoi impossible : ${e.message}") }
            finally { resending.remove(mid) }
        }
    }

    private fun askCard(peerId: String) {
        core.send(Frame(Frame.CARD_REQ, 0, 0, 0, Frame.newId(), core.myIdBytes(), Hex.dec(peerId), ByteArray(0)))
    }

    /** Quand une liaison s'ouvre : on demande sa carte (clés publiques) si besoin, et on lui envoie ma photo de profil. */
    fun onPeerAppeared(p: Peer) {
        if (!cards.containsKey(p.id)) askCard(p.id)
        sendAvatar(p.id, force = true)
    }

    /** Ma photo de profil vers un voisin (petit JPEG), ou vers tous les voisins connectés quand je la change. */
    private val avatarSentAt = ConcurrentHashMap<String, Long>()
    fun sendAvatar(peerId: String?, force: Boolean = true) {
        val mine = fr.proximo.app.core.Avatars.mine(ctx)
        val payload = mine ?: ByteArray(0) // vide = « plus de photo »
        val targets = if (peerId != null) listOf(peerId) else core.connectedPeerIds().toList()
        val now = System.currentTimeMillis()
        for (t in targets) {
            if (!force && now - (avatarSentAt[t] ?: 0L) < 10 * 60_000) continue
            if (core.sendTo(t, Frame(Frame.AVATAR, 0, 0, 0, Frame.newId(), core.myIdBytes(), Hex.dec(t), payload).encode())) avatarSentAt[t] = now
        }
    }
    /** La photo a changé : prévenir l'interface et les voisins. */
    val avatarsChanged = MutableStateFlow(0L)

    // ---- groupes ----

    fun createGroup(name: String, members: List<String>): Group {
        val g = Group(Hex.enc(Crypto.random(8)), name.trim(), Crypto.random(32), me.id, (members + me.id).distinct(), System.currentTimeMillis())
        db.saveGroup(g)
        shareGroup(g, g.members.filter { it != me.id })
        db.saveMessage(Message(Hex.enc(Frame.newId()), g.id, me.id, true, Message.SYS, "Groupe créé", null, System.currentTimeMillis(), Message.DELIVERED, true, ""))
        return g
    }

    /** Le créateur du groupe ajoute des contacts : tout le monde reçoit la liste à jour (et les nouveaux, la clé). */
    fun addToGroup(groupId: String, memberIds: List<String>) {
        val g = db.group(groupId) ?: return
        if (g.owner != me.id) { event("Seul le créateur du groupe peut ajouter des membres"); return }
        val add = memberIds.filter { it !in g.members && db.contact(it)?.accepted == true }
        if (add.isEmpty()) return
        val ng = g.copy(members = g.members + add)
        db.saveGroup(ng)
        shareGroup(ng, ng.members.filter { it != me.id })
        val names = add.joinToString(", ") { db.contact(it)?.name ?: "?" }
        db.saveMessage(Message(Hex.enc(Frame.newId()), g.id, me.id, true, Message.SYS, "Ajouté au groupe : $names", null, System.currentTimeMillis(), Message.DELIVERED, true, ""))
    }

    /**
     * Le créateur retire un membre : le groupe change de clé (l'ancien membre ne peut plus lire la suite),
     * les autres reçoivent la nouvelle clé, et l'ancien membre est prévenu.
     */
    fun removeFromGroup(groupId: String, memberId: String) {
        val g = db.group(groupId) ?: return
        if (g.owner != me.id) { event("Seul le créateur du groupe peut retirer des membres"); return }
        if (memberId == me.id || memberId !in g.members) return
        val ng = g.copy(members = g.members - memberId, key = Crypto.random(32))
        db.saveGroup(ng)
        shareGroup(ng, ng.members.filter { it != me.id })
        // (L'empreinte de l'ancienne clé est jointe : si le membre est rajouté entre-temps, ce retrait périmé est ignoré.)
        if (db.contact(memberId) != null) sendMessage(memberId, GBYE, "Tu as été retiré du groupe « ${g.name} »" + hide(g.id + Hex.enc(Crypto.sha256(g.key)).take(8)), null)
        val name = db.contact(memberId)?.name ?: "Un membre"
        db.saveMessage(Message(Hex.enc(Frame.newId()), g.id, me.id, true, Message.SYS, "$name a été retiré du groupe", null, System.currentTimeMillis(), Message.DELIVERED, true, ""))
    }

    /** Le créateur du groupe m'en a retiré. */
    private fun onGroupBye(from: String, senderName: String, body: String) {
        val h = unhide(body) ?: return
        if (h.length < 16) return
        val gid = h.take(16); val fp = h.drop(16)
        val g = db.group(gid) ?: return
        if (g.owner != from) return
        if (fp.isNotEmpty() && Hex.enc(Crypto.sha256(g.key)).take(8) != fp) return // rajouté depuis avec une nouvelle clé : ce retrait est périmé
        db.deleteGroup(gid)
        event("$senderName t'a retiré du groupe « ${g.name} »")
        notify(senderName, "t'a retiré du groupe « ${g.name} »", from, false)
    }

    fun leaveGroup(groupId: String) { db.deleteGroup(groupId) }

    private fun shareGroup(g: Group, to: List<String>) {
        val body = JSONObject().put("id", g.id).put("name", g.name).put("key", B64.enc(g.key)).put("owner", g.owner).put("members", JSONArray(g.members)).toString()
        for (m in to) sendMessage(m, GINV, body, null)
    }

    // =============== côté réseau ===============

    /** Rend false si la trame n'a pas pu être traitée faute de clé (elle pourra être rejouée). */
    fun handle(f: Frame, fromPeer: String): Boolean {
        when (f.type) {
            Frame.CARD_REQ -> { core.send(Frame(Frame.CARD, 0, 0, 0, Frame.newId(), core.myIdBytes(), f.from, me.card().toJson().toString().toByteArray())); sendAvatar(f.fromHex, force = false) }
            Frame.CARD -> onCard(f)
            Frame.CONTACT_REQ -> return onContactReq(f, fromPeer)
            Frame.CONTACT_ACCEPT -> return onContactAccept(f, fromPeer)
            Frame.ECHO -> onEcho(f)
            Frame.READ -> onRead(f)
            Frame.DM -> return onDm(f)
            Frame.GROUP -> return onGroup(f)
            Frame.PUBLIC, Frame.SOS -> onPublic(f)
            Frame.ACK -> onAck(f)
            Frame.AVATAR -> {
                if (f.payload.isEmpty()) fr.proximo.app.core.Avatars.remove(ctx, f.fromHex)
                else if (f.payload.size <= fr.proximo.app.core.Avatars.MAX_BYTES + 2000) fr.proximo.app.core.Avatars.save(ctx, f.fromHex, f.payload)
                avatarsChanged.value = avatarsChanged.value + 1
                // Échange : je lui renvoie la mienne s'il ne l'a pas eue récemment (chacun voit la photo de l'autre).
                sendAvatar(f.fromHex, force = false)
            }
        }
        return true
    }

    private fun cardOf(f: Frame): Card? = Card.fromJson(JSONObject(String(f.payload))).takeIf { it?.id == f.fromHex }

    private fun onCard(f: Frame) {
        val card = cardOf(f) ?: return
        cards[card.id] = card
        if (db.contact(card.id)?.blocked != true) core.replayHeld(card.id) // bloqué : ses messages mis de côté avant le blocage ne sont pas détruits
        db.contact(card.id)?.let { if (it.name != card.name && it.accepted) db.renameContact(card.id, card.name) }
        // Quelqu'un attendait cette carte ?
        if (wantContact.remove(card.id)) addFromCard(card)
        db.pendingCodes().firstOrNull { it == card.shortCode }?.let { db.removePendingCode(it); addFromCard(card) }
    }

    /**
     * Demande ou acceptation de contact : ma carte + pour qui elle est + une signature qui lie le tout
     * (une demande ne peut plus être rejouée par quelqu'un d'autre, ni présentée à un autre téléphone).
     */
    private fun contactFrame(type: Int, toId: String): Frame {
        val card = me.card()
        val fid = Frame.newId()
        val bs = Crypto.sign(me.sigPriv, contactSigned(type, card.id, toId, card.time, Hex.enc(fid)))
        val json = card.toJson().put("to", toId).put("bs", B64.enc(bs))
        return Frame(type, Frame.DEFAULT_TTL, 0, 0, fid, core.myIdBytes(), Hex.dec(toId), json.toString().toByteArray())
    }
    /** L'identifiant de la trame est signé aussi : une demande rejouée garde le même identifiant et tombe sur le dédoublonnage. */
    private fun contactSigned(type: Int, fromId: String, toId: String, time: Long, fid: String) = "proximo-contact-v1|$type|$fromId|$toId|$time|$fid".toByteArray()
    /** Signée pour moi par l'expéditeur ; sans signature (version 1.5.0), acceptée seulement si elle arrive en direct du voisin prouvé qui l'envoie. */
    /** 1 = bonne ; 0 = fausse ; -1 = non signée et venue d'un relais (à réessayer quand elle arrivera en direct). */
    private fun contactFrameCheck(f: Frame, card: Card, fromPeer: String): Int = try {
        val o = JSONObject(String(f.payload))
        val bs = o.optString("bs")
        if (bs.isEmpty()) { if (f.hops == 0 && fromPeer == f.fromHex) 1 else -1 }
        else if (o.optString("to") == me.id && Crypto.verify(card.sigPub, contactSigned(f.type, card.id, me.id, card.time, f.fidHex), B64.dec(bs))) 1 else 0
    } catch (e: Exception) { 0 }

    /** Rend false si la trame doit être réessayée plus tard (non signée venue d'un relais : le cœur ne la note pas « vue »). */
    private fun onContactReq(f: Frame, fromPeer: String): Boolean {
        val card = cardOf(f) ?: return true
        when (contactFrameCheck(f, card, fromPeer)) { -1 -> return false; 0 -> { Log.w(tag, "demande de contact non vérifiable de ${card.id} : ignorée"); return true } }
        contactReq(f, card)
        return true
    }
    private fun contactReq(f: Frame, card: Card) {
        cards[card.id] = card
        val existing = db.contact(card.id)
        if (existing?.blocked == true) return // bloqué : sa demande est ignorée, sans rien afficher
        core.replayHeld(card.id)
        when {
            existing?.accepted == true -> { db.saveContact(card, 1); core.send(contactFrame(Frame.CONTACT_ACCEPT, f.fromHex)) }
            existing?.status == 0 -> { db.saveContact(card, 1); acceptContact(card.id) }   // on s'était ajoutés mutuellement
            else -> { db.saveContact(card, 2); event("${card.name} veut t'ajouter en contact"); notify("Demande de contact", "${card.name} veut t'ajouter", "contacts", false) }
        }
    }

    private fun onContactAccept(f: Frame, fromPeer: String): Boolean {
        val card = cardOf(f) ?: return true
        when (contactFrameCheck(f, card, fromPeer)) { -1 -> return false; 0 -> { Log.w(tag, "acceptation de contact non vérifiable de ${card.id} : ignorée"); return true } }
        contactAccept(card)
        return true
    }
    private fun contactAccept(card: Card) {
        cards[card.id] = card
        // Une « acceptation » ne vaut que si JE lui ai demandé (demande envoyée) ou si on est déjà en contact.
        // Sans ça, n'importe quel téléphone pouvait se déclarer « accepté » tout seul.
        val existing = db.contact(card.id)
        if (existing == null || existing.status == 2 || existing.blocked) return
        db.saveContact(card, 1)
        core.replayHeld(card.id)
        if (existing.accepted) return // déjà en contact : pas de deuxième « a accepté ta demande »
        db.saveMessage(Message(Hex.enc(Frame.newId()), card.id, card.id, false, Message.SYS, "${card.name} a accepté ta demande", null, System.currentTimeMillis(), Message.DELIVERED, isShowing(card.id), ""))
        notify("Contact accepté", "${card.name} a accepté ta demande", card.id, false)
    }

    private fun onDm(f: Frame): Boolean {
        val from = f.fromHex
        if (isBlocked(from)) {
            // Bloqué : le message n'est ni affiché ni gardé. Un accusé part quand même, sinon son téléphone le renverrait
            // toutes les deux minutes pendant 30 jours (liaison et batterie occupées pour rien, des deux côtés).
            core.send(core.ackFrame(f.from, f.fid, f.hops))
            db.markAcked(f.fidHex)
            return true
        }
        val plain = Crypto.openWith(me.dhPriv, me.dhPub, f.payload, f.fid + f.from + f.to) ?: return true
        val inn = parseInner(plain) ?: return true
        val contact = db.contact(from)
        val sigPub = senderKey(from, inn)
        if (sigPub == null) { Log.i(tag, "clé de $from pas encore connue : on demande sa carte, le message sera rejoué"); askCard(from); return false }
        // La signature doit dire que le message est pour MOI (un message écrit pour un autre ne passe plus).
        if (!verifyInner(f.fidHex, inn, sigPub, CTX_DM + me.id)) { Log.w(tag, "signature invalide de $from"); return true }
        if (contact?.accepted != true && !settings.allowUnknownDm) {
            // Pas encore accepté : si sa demande est en attente, le message attend qu'on l'accepte.
            if (contact?.status == 2 || contact?.status == 0) return false
            Log.i(tag, "message privé d'un inconnu ignoré"); return true
        }
        val kind = inn.json.optString("k")
        val senderName = contact?.name ?: inn.json.optString("n", "Inconnu")
        // Accusé de réception : repart vers l'émetteur par le réseau.
        core.send(core.ackFrame(f.from, f.fid, f.hops))
        db.markAcked(f.fidHex) // si l'expéditeur ne reçoit pas cet accusé et renvoie le message, on saura le lui redonner
        when (kind) {
            GINV -> onGroupInvite(from, inn.json.optString("b"))
            GBYE -> onGroupBye(from, senderName, inn.json.optString("b"))
            else -> store(f, from, from, senderName, inn, kind)
        }
        return true
    }

    private fun onGroupInvite(from: String, body: String) {
        try {
            val o = JSONObject(body)
            val arr = o.getJSONArray("members"); if (arr.length() > 500) return
            val m = ArrayList<String>(); for (i in 0 until arr.length()) m.add(arr.getString(i))
            val id = o.getString("id"); val key = B64.dec(o.getString("key")); val name = o.getString("name").trim().take(60)
            // Invitation vérifiée : un vrai identifiant de groupe, une vraie clé, envoyée par le créateur du groupe,
            // et jamais l'identifiant d'un téléphone (sinon une discussion privée pouvait être détournée vers ce « groupe »).
            if (!HEX16.matches(id) || key.size != 32 || name.isEmpty()) return
            if (id == me.id || db.contact(id) != null || cards.containsKey(id)) return
            if (o.getString("owner") != from || me.id !in m) return
            val existing = db.group(id)
            if (existing != null && existing.owner != from) return
            val g = Group(id, name, key, from, m, System.currentTimeMillis())
            db.saveGroup(g)
            core.replayHeld(null)
            if (existing == null) {
                val who = db.contact(from)?.name ?: "Un contact"
                db.saveMessage(Message(Hex.enc(Frame.newId()), g.id, from, false, Message.SYS, "$who t'a ajouté au groupe", null, System.currentTimeMillis(), Message.DELIVERED, false, ""))
                notify("Nouveau groupe : ${g.name}", "$who t'a ajouté", g.id, false)
            }
        } catch (e: Exception) { Log.w(tag, "invitation groupe", e) }
    }

    private fun onGroup(f: Frame): Boolean {
        if (f.payload.size < 8 + 28) return true
        val gid = Hex.enc(f.payload.copyOfRange(0, 8))
        // Groupe pas encore connu (l'invitation n'est pas arrivée) : on garde la possibilité de rejouer.
        val g = db.group(gid) ?: return false
        // Déchiffrement raté : la clé du groupe a sans doute changé (un membre retiré) et la nouvelle n'est pas encore arrivée.
        // Le message est mis de côté et rejoué à l'arrivée de la nouvelle clé, au lieu d'être perdu.
        val plain = Crypto.aesDecrypt(g.key, f.payload.copyOfRange(8, f.payload.size), f.fid) ?: return false
        val inn = parseInner(plain) ?: return true
        val from = f.fromHex
        val contact = db.contact(from)
        if (contact?.blocked == true) return true // bloqué : ses messages de groupe ne s'affichent pas non plus
        // Signature exigée, liée à CE groupe : un membre ne peut plus écrire au nom d'un autre, ni un relais changer l'expéditeur.
        val sigPub = senderKey(from, inn) ?: return true
        if (!verifyInner(f.fidHex, inn, sigPub, CTX_GROUP + gid)) return true
        store(f, gid, from, contact?.name ?: inn.json.optString("n", "Membre"), inn, inn.json.optString("k"))
        return true
    }

    private fun onPublic(f: Frame) {
        if (f.payload.size < 64 + 3) return
        val inner = f.payload.copyOfRange(0, f.payload.size - 64)
        val sig = f.payload.copyOfRange(f.payload.size - 64, f.payload.size)
        val inn = parseInner(inner) ?: return
        val from = f.fromHex
        if (isBlocked(from)) return // bloqué : ni ses messages publics ni ses SOS ne s'affichent (ils restent relayés aux autres)
        // Signature exigée pour tout le monde, même les inconnus (leur clé est jointe au message et vérifiée contre leur identifiant) :
        // plus de faux SOS ni de message public sous le nom d'un autre.
        val pub = senderKey(from, inn) ?: return
        if (!Crypto.verify(pub, f.fid + inner, sig)) return
        // La signature intérieure (format 2, destinataire « all ») est exigée elle aussi : la signature extérieure seule
        // n'a pas de préfixe et pouvait être fabriquée à partir d'une autre signature du même téléphone.
        if (!verifyInner(f.fidHex, inn, pub, CTX_ALL)) return
        val name = db.contact(from)?.name ?: inn.json.optString("n", "Inconnu")
        val kind = inn.json.optString("k")
        // « Tout le monde » : tout le monde voit tout, sans limite de temps (les retardataires reçoivent ce qui attend chez les voisins).
        if (kind == Message.SOS) {
            store(f, Db.ALL, from, name, inn, Message.SOS)
            // Son « Je vais bien » est arrivé avant le SOS : ni alerte ni sirène, le SOS s'affiche « terminé ».
            if (inn.json.optLong("t") <= db.sosEnded(from)) return
            val o = Db.jsonObj(inn.json.optString("b"))
            // Sa propre notification (une par personne) : un message de « Tout le monde » ne la remplace pas, et elle ouvre quand même « Tout le monde ».
            val nid = "sos:$from".hashCode(); sosNotifs.add(nid)
            // Moins de 24 h : alerte et sirène, avec l'âge du SOS. Plus vieux : simple notification.
            val age = System.currentTimeMillis() - inn.json.optLong("t", System.currentTimeMillis())
            val fresh = age < SOS_SIREN_MS
            notify("🆘 SOS de $name" + ageLabel(age), o.optString("t", "Besoin d'aide !"), Db.ALL, fresh, id = nid)
            if (fresh) siren(from)
        } else {
            // (Heure ramenée à maintenant : une horloge en avance ne doit pas faire taire un prochain SOS.)
            if (kind == Message.SOSOK && db.endSos(from, inn.json.optLong("t").coerceAtMost(System.currentTimeMillis()))) {
                if (sirenFrom == from) stopSiren()
                try { NotificationManagerCompat.from(ctx).cancel("sos:$from".hashCode()) } catch (_: Exception) {}
            }
            store(f, Db.ALL, from, name, inn, kind)
        }
    }

    private fun onAck(f: Frame) {
        if (f.payload.size < 16) return
        val mid = Hex.enc(f.payload.copyOfRange(0, 16))
        val hops = if (f.payload.size > 16) f.payload[16].toInt() and 0xff else 0
        // L'accusé ne compte que s'il vient du destinataire de CE message (un autre téléphone ne peut pas le marquer « Reçu »).
        val m = db.message(mid)
        val o = db.outboxRow(mid)
        val fromDest = (m != null && m.mine && m.chat == f.fromHex) || (o != null && o.mine && o.dest == f.fromHex)
        if (!fromDest) return
        // … et s'il est signé par lui (sa clé est jointe, et son empreinte doit être son identifiant).
        if (!core.ackValid(f)) return
        if (m != null) db.setStatus(mid, Message.DELIVERED, if (hops <= 1) "Reçu en direct" else "Reçu après $hops sauts")
        db.removeOutbox(mid)
    }

    private fun store(f: Frame, chat: String, from: String, senderName: String, inn: Inner, kind: String) {
        val mid = f.fidHex
        if (db.message(mid) != null) return
        val body = inn.json.optString("b")
        // Une réaction s'accroche au message visé : elle n'est pas enregistrée comme un message.
        if (kind == Message.REACT) { onReaction(chat, from, senderName, body, inn.json.optLong("t", System.currentTimeMillis())); return }
        // Un coup de jeu va à sa partie (jamais dans « Tout le monde »).
        if (kind == Message.GAME) { if (chat != Db.ALL) inn.blob?.let { fr.proximo.app.mesh.MeshService.instance?.games?.onMessage(chat, from, senderName, it) }; return }
        // Fichier joint : sa fiche va à la Bibliothèque (discussions privées et groupes seulement) ; une fausse fiche est ignorée.
        if (kind == Message.FILE) {
            val lib = MeshService.instance?.library ?: return
            val auto = !settings.relayMode && (db.contact(from)?.accepted == true || db.group(chat) != null)
            if (chat == Db.ALL || inn.blob?.let { lib.onChatFile(it, mid, chat, from, senderName, auto) } != true) return
        }
        val file = if (kind == Message.FILE) null else inn.blob?.let { saveBlob(mid, kind, it) }
        val isOpen = isShowing(chat)
        val route = if (f.hops == 0) "direct" else "${f.hops} saut(s)"
        val now = System.currentTimeMillis()
        // Une heure d'envoi « dans le futur » (horloge de l'expéditeur en avance) est ramenée à maintenant.
        val sentAt = inn.json.optLong("t", now).coerceAtMost(now)
        db.saveMessage(Message(mid, chat, from, false, kind, body, file, sentAt, Message.DELIVERED, isOpen, route, senderName, now))
        // (Un gros fichier n'est pas encore là : la Bibliothèque refera cet appel à la fin de sa réception.)
        if (kind == Message.PHOTO || kind == Message.VIDEO || kind == Message.FILE) fr.proximo.app.core.Saver.arrived(ctx, mid)
        // Réactions et votes arrivés avant ce message : ils s'y accrochent maintenant.
        try { val key = "rx:$chat:${mid.take(8)}"; db.kv(key)?.takeIf { it.length > 2 }?.let { w -> val o = Db.jsonObj(w); o.keys().forEach { s -> val r = o.optJSONObject(s); if (r != null) db.setReaction(chat, mid, s, r.optString("e"), r.optLong("t")) else db.setReaction(chat, mid, s, o.optString(s), 1L) }; db.kv(key, "") } } catch (_: Exception) {}
        val late = now - sentAt > 3600_000L
        db.touchContact(from)
        // Discussion privée sous mes yeux : le message est lu tout de suite, l'expéditeur le saura.
        if (isOpen && chat == from) sendRead(chat, listOf(mid))
        if (kind == Message.WIZZ) { onWizz(chat, from, senderName, now - sentAt, isOpen); return }
        val preview = when (kind) {
            Message.PHOTO -> "📷 Photo"; Message.VOICE -> "🎤 Vocal (${body}s)"; Message.VIDEO -> "🎬 Vidéo (${body}s)"; Message.LOC -> "📍 Position"; Message.SOS -> "🆘 SOS"; Message.FILE -> fileLine(body); Message.POLL -> "📊 Sondage : " + body.lineSequence().first().removePrefix("📊 "); else -> body
        }
        val title = if (chat == Db.ALL) "$senderName · Tout le monde" else if (db.group(chat) != null) "$senderName · ${db.group(chat)?.name}" else senderName
        if (kind != Message.SOS && !isOpen) notify(if (late) "$title · écrit le ${java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.FRANCE).format(java.util.Date(sentAt))}" else title, preview, chat, false)
        if (kind == Message.VOICE && file != null && settings.autoPlayVoice) queueVoice(file)
    }

    /**
     * Wizz reçu. En privé, d'un contact accepté et arrivé à temps : le téléphone sonne et vibre, même en silencieux.
     * Arrivé plus de 10 min après (ou hors discussion privée) : simple notification muette, sans sonnerie.
     */
    private fun onWizz(chat: String, from: String, senderName: String, ageMs: Long, isOpen: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        val direct = chat == from && db.contact(from)?.accepted == true
        val fresh = ageMs <= WIZZ_FRESH_MS
        val lastRing = wizzRungAt[from]
        val ring = direct && fresh && (lastRing == null || now - lastRing >= WIZZ_RING_GAP_MS)
        if (ring && !settings.relayMode) { wizzRungAt[from] = now; ringWizz(); shake(chat) }
        if (!isOpen) notify(senderName, if (fresh) "👋 Wizz !" else "👋 Wizz (arrivé en retard)", chat, false, silent = true)
    }

    /** Sonnerie + vibration du wizz sur le canal « alarme » : passe même si le téléphone est en silencieux. */
    @Volatile private var wizzRinging = false
    @Suppress("DEPRECATION")
    private fun ringWizz() {
        try {
            val pattern = longArrayOf(0, 110, 60, 110, 60, 110, 60, 380, 160, 110, 60, 110, 60, 110, 60, 380, 160, 110, 60, 110, 60, 500)
            val effect = android.os.VibrationEffect.createWaveform(pattern, -1)
            val vib = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            if (android.os.Build.VERSION.SDK_INT >= 33) vib?.vibrate(effect, android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_ALARM))
            else vib?.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        } catch (e: Exception) { Log.w(tag, "vibration wizz", e) }
        // Pendant un appel, on ne couvre pas la voix : vibration seulement.
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        // (Un appel Proximo, téléphonique ou d'une autre appli est en cours : on ne couvre pas la voix.)
        val inCall = try {
            fr.proximo.app.mesh.MeshService.instance?.calls?.state?.value?.phase == fr.proximo.app.call.CallState.ACTIVE ||
                am?.mode == AudioManager.MODE_IN_CALL || am?.mode == AudioManager.MODE_IN_COMMUNICATION
        } catch (_: Exception) { false }
        if (inCall) return
        if (wizzRinging) return
        wizzRinging = true
        // Volume d'alarme trop bas ou à zéro : on le remonte le temps du wizz, puis on le remet comme avant.
        raiseAlarm(am) { max -> (max * 7 + 9) / 10 }
        var tg: ToneGenerator? = null
        try { tg = ToneGenerator(AudioManager.STREAM_ALARM, 100) } catch (e: Exception) { Log.w(tag, "son wizz", e) }
        // Deux rafales de quatre notes rapides, calées sur la vibration.
        val notes = intArrayOf(ToneGenerator.TONE_DTMF_A, ToneGenerator.TONE_DTMF_D, ToneGenerator.TONE_DTMF_A, ToneGenerator.TONE_DTMF_D)
        val starts = longArrayOf(0, 170, 340, 510, 1050, 1220, 1390, 1560)
        val gen = tg
        if (gen != null) starts.forEachIndexed { i, t -> mainHandler.postDelayed({ try { gen.startTone(notes[i % notes.size], if (i % 4 == 3) 380 else 120) } catch (_: Exception) {} }, t) }
        mainHandler.postDelayed({
            try { gen?.release() } catch (_: Exception) {}
            releaseAlarm(am)
            wizzRinging = false
        }, 2400)
    }

    /** Appelé par le cœur quand une de mes trames est passée à un voisin : statut « Relayé par … ». */
    fun onRelayed(o: Outbox, peerId: String) {
        if (!o.mine) return
        val m = db.message(o.fid) ?: return
        if (m.status >= Message.DELIVERED) return
        val who = db.contact(peerId)?.name ?: core.peer(peerId)?.name ?: "un voisin"
        db.setStatus(o.fid, Message.RELAYED, if (o.dest == peerId) "Remis en direct" else "Relayé par $who")
        if (o.dest == peerId && m.chat != Db.ALL && db.group(m.chat) == null) { /* l'accusé de réception confirmera */ }
    }

    // ---- notifications et sons ----
    private fun notify(title: String, text: String, chat: String, sos: Boolean, silent: Boolean = false, id: Int = chat.hashCode()) {
        if (settings.relayMode) return // relais fixe : ce téléphone ne sonne pas et n'affiche rien
        try {
            val i = Intent(ctx, MainActivity::class.java).putExtra("chat", chat).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = PendingIntent.getActivity(ctx, chat.hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(ctx, if (sos) fr.proximo.app.mesh.MeshService.CH_SOS else fr.proximo.app.mesh.MeshService.CH_MESSAGES)
                .setSmallIcon(R.drawable.ic_notif).setContentTitle(title).setContentText(text).setAutoCancel(true).setContentIntent(pi)
                .setPriority(if (sos) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
                .setCategory(if (sos) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_MESSAGE)
                .setSilent(silent || (!settings.sounds && !sos))
                .build()
            NotificationManagerCompat.from(ctx).notify(id, n)
        } catch (e: SecurityException) { Log.w(tag, "notification refusée") }
        if (sos) beep(AudioManager.STREAM_ALARM, ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 2500)
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private fun beep(stream: Int, tone: Int, ms: Int) {
        try {
            val tg = ToneGenerator(stream, 90)
            tg.startTone(tone, ms)
            mainHandler.postDelayed({ try { tg.release() } catch (_: Exception) {} }, ms + 300L)
        } catch (_: Exception) {}
    }

    /** Vocaux à lire : l'un après l'autre (plusieurs vocaux arrivés ensemble ne se superposent plus). */
    private val voiceQueue = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val voicePlaying = java.util.concurrent.atomic.AtomicBoolean(false)
    private fun queueVoice(path: String) {
        if (voiceQueue.size >= 20 || settings.relayMode) return
        voiceQueue.add(path)
        mainHandler.post { playNextVoice() }
    }
    private fun playNextVoice() {
        if (!voicePlaying.compareAndSet(false, true)) return
        val path = voiceQueue.poll()
        if (path == null) { voicePlaying.set(false); return }
        var done = false
        val next = Runnable { if (!done) { done = true; voicePlaying.set(false); playNextVoice() } }
        try {
            beep(AudioManager.STREAM_MUSIC, ToneGenerator.TONE_PROP_BEEP, 150)
            val mp = MediaPlayer()
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(path)
            mp.setOnCompletionListener { it.release(); beep(AudioManager.STREAM_MUSIC, ToneGenerator.TONE_PROP_BEEP2, 200); mainHandler.postDelayed(next, 400) }
            mp.setOnErrorListener { p, _, _ -> try { p.release() } catch (_: Exception) {}; mainHandler.post(next); true }
            mp.setOnPreparedListener { it.start() }
            mp.prepareAsync()
            // Garde-fou : si le lecteur ne rend jamais la main, la file repart au bout de 70 s (un vocal dure 60 s au plus).
            mainHandler.postDelayed(next, 70_000)
        } catch (e: Exception) { Log.w(tag, "lecture vocal", e); mainHandler.post(next) }
    }
}
