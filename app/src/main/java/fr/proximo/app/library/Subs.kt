package fr.proximo.app.library

import android.content.Context
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

/**
 * Fichiers de sous-titres d'une vidéo : rangés dans files/subs/<vidéo>/, toujours remis en UTF-8
 * (beaucoup de fichiers .srt français ou turcs sont en Windows-1252 ou 1254 : les accents et les lettres
 * turques s'affichaient mal).
 */
object Subs {
    val EXTS = setOf("srt", "ass", "ssa", "vtt", "sub", "smi", "txt")

    fun dir(ctx: Context, videoCid: String): File = File(ctx.filesDir, "subs/$videoCid").also { it.mkdirs() }
    fun list(ctx: Context, videoCid: String): List<File> = (dir(ctx, videoCid).listFiles() ?: emptyArray()).filter { it.isFile && it.extension.lowercase() in EXTS }.sortedBy { it.name.lowercase() }

    /**
     * Range un fichier choisi sur le téléphone (ou un .zip de site de sous-titres : le premier fichier de
     * sous-titres qu'il contient est pris). Rend le fichier rangé, ou null s'il n'y a pas de sous-titres dedans.
     */
    fun import(ctx: Context, videoCid: String, uri: Uri, displayName: String): File? {
        val raw = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (raw.size > 20_000_000) return null
        var name = displayName
        var bytes = raw
        if (raw.size > 4 && raw[0] == 'P'.code.toByte() && raw[1] == 'K'.code.toByte()) {
            var found: Pair<String, ByteArray>? = null
            ZipInputStream(raw.inputStream()).use { z ->
                while (found == null) {
                    val e = z.nextEntry ?: break
                    val ext = e.name.substringAfterLast('.', "").lowercase()
                    if (!e.isDirectory && ext in EXTS && ext != "txt") found = e.name.substringAfterLast('/') to z.readBytes().take(3_000_000).toByteArray()
                }
            }
            val f = found ?: return null
            name = f.first; bytes = f.second
        }
        if (bytes.size > 3_000_000) return null
        var ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in EXTS) ext = "srt"
        val base = name.substringBeforeLast('.').filter { it.isLetterOrDigit() || it in " ._-()" }.take(60).ifBlank { "sous-titres" }
        var out = File(dir(ctx, videoCid), "$base.$ext")
        var n = 2
        while (out.exists()) out = File(dir(ctx, videoCid), "$base ($n).$ext").also { n++ }
        out.writeBytes(toUtf8(bytes))
        return out
    }

    /** Copie remise en UTF-8 d'un fichier de sous-titres reçu par la Bibliothèque (faite une seule fois). */
    fun fromLibrary(ctx: Context, videoCid: String, subCid: String, src: File, label: String): File? {
        val ext = src.extension.lowercase().takeIf { it in EXTS } ?: "srt"
        val out = File(dir(ctx, videoCid), "${label.filter { it.isLetterOrDigit() || it in " ._-()" }.take(40).ifBlank { "Bibliothèque" }} [${subCid.take(6)}].$ext")
        if (!out.exists()) try { out.writeBytes(toUtf8(src.readBytes())) } catch (e: Exception) { return null }
        return out
    }

    /** UTF-8 tel quel ; sinon Windows-1254 si le texte a l'air turc (ı ğ ş), sinon Windows-1252. */
    fun toUtf8(b: ByteArray): ByteArray {
        val body = if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) b.copyOfRange(3, b.size) else b
        val utf8 = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString()
        } catch (e: Exception) { null }
        val text = utf8 ?: run {
            // Octets des lettres turques ı (FD), ğ (F0), ş (FE), İ (DD), Ğ (D0), Ş (DE) : rares en français (ý, ð, þ…).
            val turkish = body.count { val v = it.toInt() and 0xff; v == 0xFD || v == 0xF0 || v == 0xFE || v == 0xDD || v == 0xD0 || v == 0xDE }
            String(body, charset(if (turkish * 400 > body.size) "windows-1254" else "windows-1252"))
        }
        return text.toByteArray(Charsets.UTF_8)
    }
}
