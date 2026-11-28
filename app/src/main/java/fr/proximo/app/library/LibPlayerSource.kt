package fr.proximo.app.library

import android.media.MediaDataSource
import java.io.IOException

/**
 * Source du lecteur vidéo/audio : lit le fichier de la Bibliothèque même pendant sa réception.
 * Quand le lecteur demande un passage pas encore arrivé, ses morceaux passent en tête des demandes
 * et la lecture attend (jusqu'à 90 s) qu'ils arrivent.
 */
class LibPlayerSource(private val lib: Library, private val cid: String, private val size: Long, private val pieceSize: Int) : MediaDataSource() {
    @Volatile var waiting = false
        private set
    @Volatile private var closed = false
    private var handle: Library.ReadHandle? = null

    override fun getSize(): Long = size

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed) throw IOException("fermé")
        if (position >= this.size) return -1
        val len = minOf(size.toLong(), this.size - position).toInt()
        if (len <= 0) return 0
        val first = (position / pieceSize).toInt()
        val last = ((position + len - 1) / pieceSize).toInt()
        // On attend le premier morceau seulement ; on rend ce qui est déjà là d'un seul tenant.
        if (!lib.want(cid, first)) {
            waiting = true
            val deadline = System.currentTimeMillis() + 90_000
            while (!lib.hasPiece(cid, first)) {
                if (closed) throw IOException("fermé")
                if (System.currentTimeMillis() > deadline) { waiting = false; throw IOException("morceau pas arrivé") }
                lib.want(cid, first)
                Thread.sleep(150)
            }
            waiting = false
        }
        var end = first
        while (end < last && lib.hasPiece(cid, end + 1)) end++
        val avail = minOf(len.toLong(), (end + 1).toLong() * pieceSize - position).toInt()
        val h = handle ?: lib.openRead(cid)?.also { handle = it } ?: throw IOException("fichier introuvable")
        val n = h.read(position, buffer, offset, avail)
        return if (n < 0) -1 else n
    }

    override fun close() { closed = true; try { handle?.close() } catch (_: Exception) {}; handle = null }
}
