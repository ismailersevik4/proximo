package fr.proximo.app.core

import android.content.Context
import fr.proximo.app.mesh.Modes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Réglages de l'appli (stockage privé). */
class Settings private constructor(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val changes = MutableStateFlow(0L)
    private fun bump() { changes.update { it + 1 } }

    /** Mode de connexion : NORMAL, PORTEE, BATTERIE. */
    var mode: Int
        get() = p.getInt("mode", Modes.NORMAL)
        set(v) { p.edit().putInt("mode", v).apply(); bump() }

    /** Lecture automatique des vocaux (talkie-walkie). */
    var autoPlayVoice: Boolean
        get() = p.getBoolean("autoPlay", true)
        set(v) { p.edit().putBoolean("autoPlay", v).apply(); bump() }

    /** Accepter les messages privés de téléphones qui ne sont pas dans mes contacts. */
    var allowUnknownDm: Boolean
        get() = p.getBoolean("unknownDm", false)
        set(v) { p.edit().putBoolean("unknownDm", v).apply(); bump() }

    /** Envoyer un accusé de lecture (« Lu ») quand j'ouvre une discussion privée. */
    var readReceipts: Boolean
        get() = p.getBoolean("readReceipts", true)
        set(v) { p.edit().putBoolean("readReceipts", v).apply(); bump() }

    /** Wi-Fi de secours : petit Wi-Fi ouvert tout seul avec un voisin pour un appel, une vidéo ou un gros fichier. */
    var fallbackWifi: Boolean
        get() = p.getBoolean("fallbackWifi", true)
        set(v) { p.edit().putBoolean("fallbackWifi", v).apply(); bump() }

    /** Mode relais fixe : ce téléphone ne fait que relayer (aucune sonnerie, aucune notification, portée maximale). */
    var relayMode: Boolean
        get() = p.getBoolean("relayMode", false)
        set(v) { p.edit().putBoolean("relayMode", v).apply(); bump() }

    /** Place maximale (en Go) que peuvent prendre les fichiers reçus de la Bibliothèque. Mes propres fichiers partagés ne comptent pas. */
    var libraryQuotaGb: Int
        get() = p.getInt("libQuotaGb", 10)
        set(v) { p.edit().putInt("libQuotaGb", v).apply(); bump() }

    /** Place (en Go) prêtée aux gros fichiers des autres, portés chiffrés jusqu'à leur destinataire. 5 au moins ; 0 = sans limite. */
    var carryGb: Int
        get() = p.getInt("carryGb", 5).let { if (it <= 0) 0 else maxOf(5, it) }
        set(v) { p.edit().putInt("carryGb", v).apply(); bump() }

    /** Fichiers des discussions récupérés tout seuls jusqu'à cette taille (en Mo). 0 = jamais, -1 = toujours. */
    var autoGetMb: Int
        get() = p.getInt("autoGetMb", fr.proximo.app.library.ChatFile.AUTO_MB)
        set(v) { p.edit().putInt("autoGetMb", v).apply(); bump() }

    /** Photos et vidéos reçues enregistrées toutes seules dans la galerie du téléphone (éteint au départ). */
    var autoSave: Boolean
        get() = p.getBoolean("autoSave", false)
        set(v) { p.edit().putBoolean("autoSave", v).apply(); bump() }
    var autoSavePhotos: Boolean
        get() = p.getBoolean("autoSavePhotos", true)
        set(v) { p.edit().putBoolean("autoSavePhotos", v).apply(); bump() }
    var autoSaveVideos: Boolean
        get() = p.getBoolean("autoSaveVideos", true)
        set(v) { p.edit().putBoolean("autoSaveVideos", v).apply(); bump() }
    /** Jusqu'à cette taille (en Mo) ; -1 = sans limite. */
    var autoSaveMb: Int
        get() = p.getInt("autoSaveMb", 100)
        set(v) { p.edit().putInt("autoSaveMb", v).apply(); bump() }

    /** Ma clé de rendez-vous : mes contacts s'en servent pour me retrouver par le Wi-Fi quand le Bluetooth est éteint. Faite une fois. */
    val rdvKey: String
        @Synchronized get() = p.getString("rdvKey", null) ?: B64.enc(Crypto.random(32)).also { p.edit().putString("rdvKey", it).commit() }

    /** Clé privée du super admin de la Bibliothèque (seulement sur le téléphone d'Ismail, importée à la main). */
    var adminKey: String?
        get() = p.getString("adminKey", null)
        set(v) { p.edit().apply { if (v == null) remove("adminKey") else putString("adminKey", v) }.apply(); bump() }

    /** Serveur de quartier : ce téléphone montre la Bibliothèque comme un site web sur son Wi-Fi. */
    var serverMode: Boolean
        get() = p.getBoolean("serverMode", false)
        set(v) { p.edit().putBoolean("serverMode", v).apply(); bump() }

    /** Serveur de quartier : récupérer tout seul les fichiers partagés par les voisins (dans la place réservée). */
    var serverAutoFetch: Boolean
        get() = p.getBoolean("serverAutoFetch", true)
        set(v) { p.edit().putBoolean("serverAutoFetch", v).apply(); bump() }

    /** Brouillon d'une discussion (texte tapé mais pas envoyé). */
    fun draft(chat: String): String = p.getString("draft_$chat", "") ?: ""
    fun setDraft(chat: String, text: String) { if (text.isBlank()) p.edit().remove("draft_$chat").apply() else p.edit().putString("draft_$chat", text.take(4000)).apply() }

    /** Sons de notification. */
    var sounds: Boolean
        get() = p.getBoolean("sounds", true)
        set(v) { p.edit().putBoolean("sounds", v).apply(); bump() }

    /** Sirène forte à l'arrivée d'un SOS (désactivée : la notification d'alerte arrive quand même). */
    var sosSiren: Boolean
        get() = p.getBoolean("sosSiren", true)
        set(v) { p.edit().putBoolean("sosSiren", v).apply(); bump() }

    /** Démarrer le réseau au démarrage du téléphone. */
    var autoStart: Boolean
        get() = p.getBoolean("autoStart", true)
        set(v) { p.edit().putBoolean("autoStart", v).apply(); bump() }

    /** Partager automatiquement la mise à jour de l'appli aux voisins qui ont une version plus ancienne. */
    var shareUpdates: Boolean
        get() = p.getBoolean("shareUpdates", true)
        set(v) { p.edit().putBoolean("shareUpdates", v).apply(); bump() }

    /** L'écran « économie d'énergie » a déjà été proposé. */
    var batteryAsked: Boolean
        get() = p.getBoolean("batteryAsked", false)
        set(v) { p.edit().putBoolean("batteryAsked", v).apply(); bump() }

    /** Réseau arrêté à la main depuis les réglages (ne pas relancer tout seul). */
    var stoppedManually: Boolean
        get() = p.getBoolean("stopped", false)
        set(v) { p.edit().putBoolean("stopped", v).apply(); bump() }

    /** Heure du dernier « Plus tard » sur une offre de mise à jour. */
    var lastOfferedAt: Long
        get() = p.getLong("lastOfferedAt", 0L)
        set(v) { p.edit().putLong("lastOfferedAt", v).apply() }

    /** Dernière version proposée (pour ne pas redemander). */
    var lastOfferedVersion: Int
        get() = p.getInt("lastOffered", 0)
        set(v) { p.edit().putInt("lastOffered", v).apply() }

    /** Volume d'alarme à remettre après un wizz ou une sirène de SOS (-1 = rien à remettre) ; gardé sur disque au cas où l'appli s'arrête pendant la sonnerie. */
    var wizzRestoreVolume: Int
        get() = p.getInt("wizzRestoreVolume", -1)
        set(v) { p.edit().putInt("wizzRestoreVolume", v).apply() }

    /** Derniers emojis utilisés, les plus récents d'abord. */
    var recentEmojis: List<String>
        get() = (p.getString("recentEmojis", "") ?: "").split(' ').filter { it.isNotEmpty() }
        set(v) { p.edit().putString("recentEmojis", v.joinToString(" ")).apply() }

    // ---- sauvegarde du compte ----
    /** Dernière sauvegarde réussie (0 = jamais), et nombre de contacts qu'elle contenait. */
    var lastBackupAt: Long
        get() = p.getLong("lastBackupAt", 0L)
        set(v) { p.edit().putLong("lastBackupAt", v).commit(); bump() }
    var backupContacts: Int
        get() = p.getInt("backupContacts", 0)
        set(v) { p.edit().putInt("backupContacts", v).commit(); bump() }
    /** « Plus tard » sur le rappel de sauvegarde : pas de rappel avant cette heure. */
    var backupLater: Long
        get() = p.getLong("backupLater", 0L)
        set(v) { p.edit().putLong("backupLater", v).apply(); bump() }
    /** Ce compte est passé sur un autre téléphone à cette heure (0 = non) : ici, le réseau reste arrêté. */
    var movedAt: Long
        get() = p.getLong("movedAt", 0L)
        set(v) { p.edit().putLong("movedAt", v).commit(); bump() }

    fun export(keep: (String) -> Boolean): org.json.JSONObject = org.json.JSONObject().also { o ->
        for ((k, v) in p.all) if (keep(k)) when (v) {
            is Boolean -> o.put(k, org.json.JSONObject().put("b", v)); is Int -> o.put(k, org.json.JSONObject().put("i", v))
            is Long -> o.put(k, org.json.JSONObject().put("l", v)); is String -> o.put(k, org.json.JSONObject().put("s", v))
        }
    }
    fun import(o: org.json.JSONObject, keep: (String) -> Boolean) {
        val e = p.edit()
        for (k in o.keys()) { if (!keep(k)) continue; val v = o.optJSONObject(k) ?: continue
            when { v.has("b") -> e.putBoolean(k, v.getBoolean("b")); v.has("i") -> e.putInt(k, v.getInt("i")); v.has("l") -> e.putLong(k, v.getLong("l")); v.has("s") -> e.putString(k, v.getString("s")) } }
        e.commit(); bump()
    }

    companion object {
        @Volatile private var inst: Settings? = null
        fun get(ctx: Context): Settings = inst ?: synchronized(this) { inst ?: Settings(ctx.applicationContext).also { inst = it } }
    }
}
