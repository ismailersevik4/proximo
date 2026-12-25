package fr.proximo.app.library

import fr.proximo.app.core.B64
import fr.proximo.app.core.Crypto
import org.json.JSONObject

/**
 * Un fichier joint à une discussion (📎). Le message chiffré porte la fiche ci-dessous, dont la clé du fichier.
 *  - Petit fichier : il voyage dans le message lui-même (donc aussi par les relais).
 *  - Gros fichier : ses morceaux sont demandés à un membre de la discussion, comme dans la Bibliothèque, mais chiffrés
 *    avec la clé du fichier et donnés seulement aux membres. Il n'apparaît jamais dans la Bibliothèque.
 */
class ChatFile(
    val cid: String, val mid: String, val chat: String, val mine: Boolean,
    val name: String, val mime: String, val size: Long, val pieceSize: Int, val pieces: Int, val key: ByteArray,
    /** Durée d'une vidéo ou d'un son, en secondes (0 = inconnue). */
    val secs: Int, val thumb: ByteArray?,
    /** Le contenu est arrivé avec le message. */
    val inline: Boolean,
    val author: String, val authorName: String, val added: Long,
    /** Personnes de la discussion qui l'ont en entier (vu par l'expéditeur). */
    val got: Set<String> = emptySet(),
) {
    val item: LibItem by lazy { LibItem("chat:$cid", cid, name, "", size, pieceSize, pieces, mime, name, "", author, authorName, added, LibScope.PRIVATE, thumb) }
    val isGif get() = mime == "image/gif"
    fun copy(mid: String = this.mid, chat: String = this.chat, author: String = this.author, got: Set<String> = this.got, added: Long = this.added) =
        ChatFile(cid, mid, chat, mine, name, mime, size, pieceSize, pieces, key, secs, thumb, inline, author, authorName, added, got)

    /** Texte du message, lisible aussi par une version trop ancienne pour recevoir le fichier. */
    fun body(): String = "📎 $name (${sizeLabel(size)})\nPour recevoir ce fichier, il faut Proximo 1.18.0 ou plus récent."

    /** Partie jointe au message : [longueur (2)][fiche JSON][vignette][contenu si petit fichier]. */
    fun pack(data: ByteArray?): ByteArray {
        val j = JSONObject().put("id", cid).put("n", name).put("m", mime).put("s", size).put("p", pieceSize).put("k", B64.enc(key)).put("d", secs).put("th", thumb?.size ?: 0).put("in", if (inline) 1 else 0).toString().toByteArray()
        return byteArrayOf((j.size shr 8).toByte(), j.size.toByte()) + j + (thumb ?: ByteArray(0)) + (if (inline) data!! else ByteArray(0))
    }

    companion object {
        /** Jusqu'à cette taille, le fichier part dans le message (et peut passer par des relais). */
        const val INLINE_MAX = 900_000
        /** Jusqu'à cette taille, un fichier d'un contact ou d'un groupe est récupéré tout seul ; au-delà, on appuie sur « Récupérer ». */
        const val AUTO_MB = 200
        private val MIME = Regex("^[a-z0-9.+-]{1,40}/[a-zA-Z0-9.+-]{1,90}$")

        fun pieceSizeFor(size: Long) = when { size <= 1_073_741_824L -> 262_144; size <= 8_000_000_000L -> 1_048_576; else -> 4_194_304 }
        fun piecesFor(size: Long): Int = ((size + pieceSizeFor(size) - 1) / pieceSizeFor(size)).toInt()
        /** L'identifiant mélange la clé et les empreintes : il ne dit rien du contenu à un voisin qui n'est pas dans la discussion. */
        fun idOf(key: ByteArray, hashes: ByteArray): String = fr.proximo.app.core.Hex.enc(Crypto.sha256("proximo-chat-v1|".toByteArray(), key, hashes).copyOfRange(0, 16))
        fun cleanMime(m: String?): String = m?.takeIf { MIME.matches(it) } ?: "application/octet-stream"
        /** Un nom de fichier affichable : sans retour à la ligne, sans barre, sans caractère qui inverse le sens de lecture (« gpj.exe »). */
        fun cleanName(n: String): String = n.filter { !it.isISOControl() && it !in "/\\\u200B\u200C\u200D\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069" }.trim().let { if (it.length <= 100) it else it.take(80) + "…" + it.takeLast(18) }.ifBlank { "fichier" }
        fun sizeLabel(b: Long): String = when {
            b >= 1_000_000_000 -> String.format(java.util.Locale.FRANCE, "%.1f Go", b / 1e9)
            b >= 1_000_000 -> String.format(java.util.Locale.FRANCE, "%.1f Mo", b / 1e6)
            else -> "${maxOf(1, b / 1000)} Ko"
        }

        /** Lit la fiche reçue avec un message ; null si elle est fausse. Rend la fiche et le contenu d'un petit fichier. */
        fun unpack(blob: ByteArray, mid: String, chat: String, author: String, authorName: String, now: Long): Pair<ChatFile, ByteArray?>? = try {
            val len = ((blob[0].toInt() and 0xff) shl 8) or (blob[1].toInt() and 0xff)
            val j = JSONObject(String(blob, 2, len))
            val cid = j.getString("id"); val size = j.getLong("s"); val key = B64.dec(j.getString("k")); val inl = j.optInt("in") == 1; val tl = j.optInt("th")
            val at = 2 + len
            require(LibRecords.HEX32.matches(cid) && key.size == 32 && size in 1..Library.MAX_SANE && j.getInt("p") == pieceSizeFor(size) && tl in 0..12_000 && at + tl <= blob.size)
            val thumb = if (tl > 0) blob.copyOfRange(at, at + tl) else null
            val data = if (inl) blob.copyOfRange(at + tl, blob.size).also { require(it.size.toLong() == size) } else null
            ChatFile(cid, mid, chat, false, cleanName(j.getString("n")), cleanMime(j.optString("m")), size, pieceSizeFor(size), piecesFor(size), key, j.optInt("d").coerceIn(0, 86_400), thumb, inl, author, authorName, now) to data
        } catch (e: Exception) { null }
    }
}
