package fr.proximo.app.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Vérification des règles des jeux (morpion, puissance 4, tavla). */
class RulesTest {
    @Test fun morpion() {
        var b = Morpion.EMPTY
        for ((i, c) in listOf(0, 3, 1, 4, 2).withIndex()) b = Morpion.play(b, c, i % 2)
        assertEquals(0, Morpion.result(b))
        assertFalse(Morpion.legal(b, 0))
        val draw = "XOXXOOOXX"
        assertEquals(-1, Morpion.result(draw))
        assertNull(Morpion.result("XO......."))
    }

    @Test fun puissance4() {
        var b = Puissance4.EMPTY
        repeat(3) { b = Puissance4.play(b, 3, 0); b = Puissance4.play(b, 4, 1) }
        assertNull(Puissance4.result(b))
        b = Puissance4.play(b, 3, 0)
        assertEquals(0, Puissance4.result(b))
        var c = Puissance4.EMPTY
        repeat(6) { c = Puissance4.play(c, 0, it % 2) }
        assertFalse(Puissance4.legal(c, 0))
        // Diagonale
        var d = Puissance4.EMPTY
        val moves = listOf(0 to 0, 1 to 1, 1 to 0, 2 to 1, 2 to 1, 2 to 0, 3 to 1, 3 to 1, 3 to 1, 3 to 0)
        for ((col, p) in moves) d = Puissance4.play(d, col, p)
        assertEquals(0, Puissance4.result(d))
    }

    private fun total(s: TavlaState, p: Int) = s.points.sumOf { if (p == 0) maxOf(0, it) else maxOf(0, -it) } + s.bar[p] + s.off[p]

    @Test fun tavlaDepart() {
        val s = TavlaState.start()
        assertEquals(15, total(s, 0)); assertEquals(15, total(s, 1))
        // 3-1 au départ : le coup classique 8/5 6/5 (indices 7->4 et 5->4) est permis.
        val seqs = Tavla.legalSequences(s, 0, 3, 1)
        assertTrue(seqs.any { it.toSet() == setOf(TMove(7, 4, 3), TMove(5, 4, 1)) })
        assertTrue(seqs.all { it.size == 2 })
        // Double : 4 coups.
        assertTrue(Tavla.legalSequences(s, 0, 6, 6).all { it.size == 4 })
    }

    @Test fun tavlaBarre() {
        val p = IntArray(24); p[10] = 2; p[0] = -1
        // Joueur 1 sur la barre ; le joueur 0 bloque les cases d'entrée 0 à 5 sauf la case 2.
        for (i in listOf(0, 1, 3, 4, 5)) p[i] = 2
        val s = TavlaState(p, intArrayOf(0, 1), intArrayOf(0, 0))
        // Avec 1-2 : seul le 3 (case 2) rentre… le 1 et le 2 sont bloqués (cases 0 et 1) : aucun coup.
        assertEquals(listOf(emptyList<TMove>()), Tavla.legalSequences(s, 1, 1, 2))
        val withThree = Tavla.legalSequences(s, 1, 3, 1)
        assertTrue(withThree.isNotEmpty() && withThree.all { it.first().from == Tavla.BAR && it.first().to == 2 })
    }

    @Test fun tavlaToucher() {
        val p = IntArray(24); p[8] = 1; p[5] = -1
        val s = Tavla.apply(TavlaState(p, IntArray(2), IntArray(2)), 0, TMove(8, 5, 3))
        assertEquals(1, s.points[5]); assertEquals(1, s.bar[1])
    }

    @Test fun tavlaSortie() {
        val p = IntArray(24); p[0] = 2; p[2] = 1
        val s = TavlaState(p, IntArray(2), intArrayOf(12, 15))
        // Dé 6 : aucune dame plus loin que la case 2 -> la dame de la case 2 sort.
        val seqs = Tavla.legalSequences(s, 0, 6, 1)
        assertTrue(seqs.any { seq -> seq.any { it.from == 2 && it.to == Tavla.OFF } })
        // Pas de sortie tant qu'une dame est hors du jan intérieur.
        val q = IntArray(24); q[0] = 1; q[10] = 1
        assertTrue(Tavla.singleMoves(TavlaState(q, IntArray(2), intArrayOf(13, 0)), 0, 1).none { it.to == Tavla.OFF })
    }

    @Test fun tavlaPlusFortDe() {
        // Une seule dame du joueur 0 en case 7 ; la case 1 (7-6) est libre, la case 2 (7-5) est bloquée,
        // et après 7->1 le 5 ne se joue plus (1-5 < 0 mais une dame serait plus loin ? non : sortie impossible, hors jan).
        val p = IntArray(24); p[7] = 1; p[2] = -2; p[20] = 14
        val s = TavlaState(p, IntArray(2), intArrayOf(0, 13))
        val seqs = Tavla.legalSequences(s, 0, 6, 5)
        assertTrue(seqs.isNotEmpty())
        assertTrue(seqs.all { it.first().die == 6 || it.size == 2 })
    }

    @Test fun tavlaPartiesAuHasard() {
        val rnd = Random(42)
        repeat(30) { game ->
            var s = TavlaState.start(); var p = 0; var turns = 0
            val a = ByteArray(16) { rnd.nextInt().toByte() }; val b = ByteArray(16) { rnd.nextInt().toByte() }
            while (Tavla.winner(s) == null && turns < 3000) {
                val (d1, d2) = Tavla.dice(a, b, "partie$game", turns)
                assertTrue(d1 in 1..6 && d2 in 1..6)
                val seqs = Tavla.legalSequences(s, p, d1, d2)
                assertTrue(seqs.isNotEmpty())
                val seq = seqs[rnd.nextInt(seqs.size)]
                // Le texte envoyé redonne exactement la même suite.
                assertEquals(seq, Tavla.decode(Tavla.encode(seq)))
                for (m in seq) s = Tavla.apply(s, p, m)
                assertEquals(15, total(s, 0)); assertEquals(15, total(s, 1))
                assertTrue(s.points.indices.none { s.points[it] > 0 && s.points[it] < 0 })
                assertEquals(s.points.toList(), Tavla.decodeState(Tavla.encodeState(s)).points.toList())
                p = 1 - p; turns++
            }
            assertTrue("partie $game finie", Tavla.winner(s) != null)
        }
    }

    @Test fun desEquitables() {
        val counts = IntArray(7)
        val a = ByteArray(16) { 1 }; val b = ByteArray(16) { 2 }
        for (k in 0 until 6000) { val (x, y) = Tavla.dice(a, b, "g", k); counts[x]++; counts[y]++ }
        for (f in 1..6) assertTrue("face $f : ${counts[f]}", counts[f] in 1800..2200)
        assertEquals(Tavla.dice(a, b, "g", 7), Tavla.dice(a, b, "g", 7))
    }
}
