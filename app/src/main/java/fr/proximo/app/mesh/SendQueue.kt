package fr.proximo.app.mesh

/**
 * File d'envoi d'une liaison lente (Bluetooth), rangée par urgence. Avant, tout attendait son tour dans une seule file :
 * à une première rencontre, la liste de la Bibliothèque et les demandes de contact passaient après toutes les vieilles photos.
 *   0 : SOS, preuve d'identité, battement de cœur
 *   1 : petits messages, cartes et demandes de contact
 *   2 : listes de la Bibliothèque (sommaires, fiches, disponibilités)
 *   3 : le reste (photos, vocaux, morceaux de fichiers, mises à jour)
 * Les files 2 et 3 se partagent la liaison (3 morceaux pour les listes, 1 pour le reste) : aucune ne bloque l'autre.
 */
class SendQueue {
    class Item(val lane: Int, val chunk: ByteArray)
    private val lanes = Array(4) { ArrayDeque<ByteArray>() }
    private val sizes = IntArray(4)
    private var turn = 0

    @Synchronized fun add(lane: Int, chunks: List<ByteArray>) { for (c in chunks) { lanes[lane].addLast(c); sizes[lane] += c.size } }
    @Synchronized fun poll(): Item? {
        val lane = when {
            lanes[0].isNotEmpty() -> 0
            lanes[1].isNotEmpty() -> 1
            lanes[2].isEmpty() && lanes[3].isEmpty() -> return null
            lanes[2].isEmpty() -> 3
            lanes[3].isEmpty() -> 2
            else -> if (turn++ % 4 == 3) 3 else 2
        }
        val c = lanes[lane].removeFirst(); sizes[lane] -= c.size
        return Item(lane, c)
    }
    /** Un morceau refusé par Android retourne en tête de sa file. */
    @Synchronized fun putBack(i: Item) { lanes[i.lane].addFirst(i.chunk); sizes[i.lane] += i.chunk.size }
    @Synchronized fun clear() { lanes.forEach { it.clear() }; sizes.fill(0) }
    @Synchronized fun isNotEmpty() = lanes.any { it.isNotEmpty() }
    /** Octets en attente, toutes files comprises. */
    @Synchronized fun bytes(): Int = sizes.sum()
    /** Octets qui passeront avant une nouvelle liste de la Bibliothèque. */
    @Synchronized fun listBytes(): Int = sizes[0] + sizes[1] + sizes[2]

    companion object {
        private const val SMALL = 1500
        private val FIRST = setOf(Frame.SOS, Frame.AUTH, Frame.HELLO, Frame.PING)
        private val URGENT = setOf(Frame.CONTACT_REQ, Frame.CONTACT_ACCEPT, Frame.CARD, Frame.CARD_REQ, Frame.INV, Frame.WLINK)
        fun laneOf(frame: ByteArray): Int {
            val type = if (frame.size > 3) frame[3].toInt() and 0xff else 0
            return when {
                type in FIRST -> 0
                type in URGENT -> 1
                type == Frame.APK -> 3 // une mise à jour garde l'ordre exact de ses messages
                type == Frame.LIB -> if (isList(frame) || frame.size <= SMALL) 2 else 3
                else -> if (frame.size <= SMALL) 1 else 3
            }
        }
        /** Trame de liste de la Bibliothèque (pas un morceau de fichier). */
        fun isList(frame: ByteArray): Boolean = frame.size > 6 && (frame[3].toInt() and 0xff) == Frame.LIB && (frame[6].toInt() and Frame.FLAG_LIST) != 0
    }
}
