package fr.proximo.app.mesh

import android.content.Context
import android.os.Build
import android.util.Log
import fr.proximo.app.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Journal du Wi-Fi de secours : les étapes des dernières ouvertures, pour comprendre un échec sans câble ni ordinateur.
 * Jamais de nom de Wi-Fi, de mot de passe, de pseudo ni de message dedans ; il ne quitte le téléphone que si l'utilisateur l'envoie.
 */
object P2pLog {
    private const val MAX = 300
    private val lines = ArrayDeque<String>()
    private var file: File? = null

    @Synchronized fun init(ctx: Context) {
        if (file != null) return
        file = File(ctx.filesDir, "wifi-secours.txt").also { f -> try { if (f.exists()) f.readLines().takeLast(MAX).forEach { lines.addLast(it) } } catch (_: Exception) {} }
    }
    @Synchronized fun add(text: String) {
        Log.i("ProximoP2p", text)
        lines.addLast(SimpleDateFormat("dd/MM HH:mm:ss.SSS", Locale.FRANCE).format(Date()) + "  " + text)
        while (lines.size > MAX) lines.removeFirst()
        try { file?.writeText(lines.joinToString("\n")) } catch (_: Exception) {}
    }
    @Synchronized fun text(): String = "Proximo ${BuildConfig.VERSION_NAME} (APK ${BuildConfig.VERSION_CODE}) · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n\n" +
        (if (lines.isEmpty()) "Aucune ouverture du Wi-Fi de secours pour l'instant." else lines.joinToString("\n"))
}
