package fr.proximo.app.library

import fr.proximo.app.core.Crypto
import fr.proximo.app.mesh.Frame
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarryTest {
    /** Tous les droits distribués jusqu'au dernier : jamais plus de 50 porteurs, et une file déjà longue avant de passer la place. */
    @Test fun cinquantePorteursAuPlus() {
        fun total(b: Int): Int { var left = b; var n = 0; while (left > 0) { val s = Carry.share(left); n += 1 + total(s); left -= 1 + s }; return n }
        assertEquals(50, total(Carry.MAX_CARRIERS))
        var b = Carry.MAX_CARRIERS; var deep = 0; while (b > 0) { b = Carry.share(b); deep++ }
        assertTrue("profondeur $deep", deep >= 8)
    }
    @Test fun placeLesPlusVieuxDAbord() {
        val held = listOf(Triple("récent", 30L, 100L), Triple("vieux", 10L, 100L), Triple("moyen", 20L, 100L)); val big = 10_000L
        assertEquals(emptyList<String>(), Carry.evict(held, 100, 400, big, 0))
        assertEquals(listOf("vieux"), Carry.evict(held, 100, 350, big, 0))
        assertEquals(listOf("vieux", "moyen", "récent"), Carry.evict(held, 400, 400, big, 0))
        assertNull("trop gros pour la place prêtée", Carry.evict(held, 401, 400, big, 0))
        assertEquals("2 Go toujours libres", listOf("vieux"), Carry.evict(held, 100, big, 250, 200))
        assertNull(Carry.evict(held, 100, big, 0, 250))
        assertNull(Carry.evict(emptyList(), 100, big, 299, 200))
    }
    @Test fun chiffrementStableEtLisible() {
        val k = Crypto.random(32); val d = Crypto.random(1000)
        val x = Carry.seal(k, "ab", "3", d)
        assertEquals(d.size + Carry.OVERHEAD, x.size); assertArrayEquals(x, Carry.seal(k, "ab", "3", d)); assertArrayEquals(d, Crypto.aesDecrypt(k, x, "ab|3".toByteArray()))
        val nonces = (0 until 5000).map { String(Carry.seal(k, "ab", it.toString(), ByteArray(1)).copyOf(12), Charsets.ISO_8859_1) }.toSet(); assertEquals(5000, nonces.size)
        assertNotEquals(Carry.receiptHash(Carry.receipt(k, "ab", "ali")), Carry.receiptHash(Carry.receipt(k, "ab", "ayse")))
    }
    @Test fun ficheVerifiee() {
        val c = Carry("0".repeat(32), 5_000_000, 262_144, "a".repeat(64), "b".repeat(64), listOf("c".repeat(32)), 0, 50, 0, 0, Carry.SOURCE)
        val r = Carry.read(JSONObject(c.card().toString()), 1, 36, 1000, 5)!!
        assertEquals(c.cipherSize, r.item.size); assertEquals(20, r.pieces); assertEquals(1005, r.until)
        assertEquals("8 jours au plus", 5 + Carry.LIFE, Carry.read(c.card(), 1, 36, Long.MAX_VALUE / 2, 5)!!.until)
        for ((h, b, left) in listOf(Triple(51, 1, 9L), Triple(0, 1, 9L), Triple(1, 50, 9L), Triple(1, -1, 9L), Triple(1, 1, 0L))) assertNull(Carry.read(c.card(), h, b, left, 5))
        assertNull(Carry.read(c.card().put("id", "../x"), 1, 1, 9, 5)); assertNull(Carry.read(c.card().put("s", 1), 1, 1, 9, 5)); assertNull(Carry.read(c.card().put("p", 1000), 1, 1, 9, 5))
        assertNotNull(Carry.read(c.card(), 50, 0, 9, 5))
    }
    /** Fichiers énormes : chaque morceau et chaque liste tiennent dans un envoi. */
    @Test fun tresGrosFichiers() {
        for (s in listOf(900_001L, 1_073_741_824L, 8_000_000_000L, 8_000_000_001L, 50_000_000_000L, Library.MAX_SANE)) {
            val p = ChatFile.pieceSizeFor(s); assertTrue(p + 28 + 300 < Frame.MAX_PAYLOAD); assertTrue("$s", ChatFile.piecesFor(s) * 32L + 400 < Frame.MAX_PAYLOAD)
            assertTrue(ChatFile.piecesFor(s).toLong() * p >= s && (ChatFile.piecesFor(s) - 1).toLong() * p < s)
        }
    }
}
