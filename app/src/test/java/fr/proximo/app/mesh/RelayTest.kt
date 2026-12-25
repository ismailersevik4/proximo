package fr.proximo.app.mesh

import fr.proximo.app.core.Db
import fr.proximo.app.msg.Messenger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class RelayTest {
    /** Combien de téléphones redonnent la trame, en passant à chaque fois par sa forme transmise. */
    private fun relays(ttl: Int): Int {
        var f = Frame(Frame.DM, ttl, 0, 0, ByteArray(16) { 1 }, ByteArray(8) { 2 }, ByteArray(8) { 3 }, ByteArray(40) { 4 }); var n = 0
        while (true) {
            f = Frame.decode(f.encode())!!
            assertEquals(n, f.hops); assertArrayEquals(ByteArray(40) { 4 }, f.payload)
            if (f.ttl <= 0) return n
            f = f.forwarded(); n++
        }
    }
    @Test fun cinquanteRelais() = assertEquals(50, relays(Frame.DEFAULT_TTL))
    @Test fun videoUnSeulRelais() = assertEquals(1, relays(1))
    @Test fun compteurGonfleRamene() = assertEquals(50, relays(255))
    @Test fun messageDUneAncienneVersion() = assertEquals(7, relays(7))
    @Test fun ageDuSos() {
        assertEquals("", Messenger.ageLabel(30_000)); assertEquals("", Messenger.ageLabel(-5_000_000)); assertEquals(" · il y a 40 min", Messenger.ageLabel(40 * 60_000L))
        assertEquals(" · il y a 23 h", Messenger.ageLabel(24 * 3600_000L - 1)); assertEquals(" · il y a 3 jours", Messenger.ageLabel(3 * 86_400_000L))
    }
    @Test fun ceQuiPartQuandLaPlaceManque() {
        val d = Files.createTempDirectory("file").toFile()
        fun f(n: String, size: Int, t: Long) = java.io.File(d, n).apply { writeBytes(ByteArray(size)); setLastModified(t * 1000) }
        val l = listOf(f("vieux texte", 300, 1), f("photo récente", 900_000, 9), f("texte", 300, 5), f("vieille photo", 60_000, 2))
        assertEquals(listOf("vieille photo", "photo récente", "vieux texte", "texte"), l.sortedWith(Db.CAP_ORDER).map { it.name })
    }
}
