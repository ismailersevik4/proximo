package fr.proximo.app.game

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Vérification des règles des jeux du salon (échecs, dames, bataille navale, petits chevaux, memory, pendu, okey, couleurs, belote, loup-garou, dessin). */
class EnginesTest {
    private val P = JSONObject()

    // ---------------- Échecs ----------------
    private fun perft(s: JSONObject, depth: Int): Long {
        if (depth == 0) return 1
        val p = Chess.turn(s); var n = 0L
        for ((f, t) in Chess.legalMoves(s, p)) { val ns = Chess.apply(s, p, Chess.name(f) + Chess.name(t)) ?: error("coup refusé ${Chess.name(f)}${Chess.name(t)}"); n += if (Chess.over(ns)) 1 else perft(ns, depth - 1) }
        return n
    }
    @Test fun echecsComptage() {
        val s = Chess.init(2, 0, P)
        assertEquals(20, perft(s, 1)); assertEquals(400, perft(s, 2)); assertEquals(8902, perft(s, 3))
        // Position « Kiwipete » : roques, prises en passant, clouages.
        val k = JSONObject().put("b", "r...k..rp.ppqpb.bn..pnp....PN....p..P.....N..Q.pPPPBBPPPR...K..R").put("tu", 0).put("ca", "KQkq").put("ep", -1).put("hm", 0).put("hist", org.json.JSONArray())
        assertEquals(48, perft(k, 1)); assertEquals(2039, perft(k, 2))
    }
    @Test fun echecsMatDuBerger() {
        var s = Chess.init(2, 0, P)
        for ((i, m) in listOf("e2e4", "e7e5", "f1c4", "b8c6", "d1h5", "g8f6", "h5f7").withIndex()) s = Chess.apply(s, i % 2, m)!!
        assertTrue(Chess.over(s)); assertEquals(listOf(0), Chess.winners(s))
        assertNull(Chess.apply(Chess.init(2, 0, P), 0, "e2e5")); assertNull(Chess.apply(Chess.init(2, 0, P), 1, "e7e5"))
    }
    @Test fun echecsPartiesAuHasard() {
        val rnd = Random(7)
        repeat(40) {
            var s = Chess.init(2, 0, P); var n = 0
            while (!Chess.over(s) && n < 600) { val p = Chess.turn(s); val mv = Chess.legalMoves(s, p).random(rnd); s = Chess.apply(s, p, Chess.name(mv.first) + Chess.name(mv.second))!!; n++
                assertEquals(1, s.getString("b").count { it == 'K' }); assertEquals(1, s.getString("b").count { it == 'k' }) }
        }
    }

    // ---------------- Dames ----------------
    @Test fun damesDepartEtPrises() {
        assertEquals(20, Draughts.START.count { it == 'w' }); assertEquals(20, Draughts.START.count { it == 'b' })
        assertEquals(9, Draughts.legalMoves(Draughts.START, 0).size)
        // Prise obligatoire et rafle la plus longue : le pion blanc en 54 prend 43 puis 23 ou 21.
        val b = CharArray(100) { '.' }; b[54] = 'w'; b[43] = 'b'; b[23] = 'b'; b[78] = 'w'; b[5] = 'b'
        val moves = Draughts.legalMoves(String(b), 0)
        assertTrue(moves.isNotEmpty() && moves.all { it.taken.size == 2 && it.path.first() == 54 })
        // Dame volante : prend à distance.
        val d = CharArray(100) { '.' }; d[90] = 'W'; d[45] = 'b'; d[1] = 'b'
        val dm = Draughts.legalMoves(String(d), 0)
        assertTrue(dm.all { it.taken == listOf(45) }); assertTrue(dm.any { it.path.last() == 36 } && dm.any { it.path.last() == 18 })
    }
    @Test fun damesPartiesAuHasard() {
        val rnd = Random(3)
        repeat(40) {
            var s = Draughts.init(2, 0, P); var n = 0
            while (!Draughts.over(s) && n < 1500) { val p = Draughts.turn(s); val b = s.getString("b"); val before = b.count { it != '.' }
                val mv = Draughts.legalMoves(b, p).random(rnd); s = Draughts.apply(s, p, Draughts.encode(mv))!!; n++
                assertEquals(before - mv.taken.size, s.getString("b").count { it != '.' })
                assertTrue((0 until 100).none { (it / 10 + it % 10) % 2 == 0 && s.getString("b")[it] != '.' }) }
            assertTrue(Draughts.over(s))
        }
    }

    // ---------------- Bataille navale ----------------
    @Test fun batailleNavale() {
        val sa = ByteArray(16) { (it * 7 + 1).toByte() }; val sb = ByteArray(16) { (it * 13 + 5).toByte() }
        for (sec in listOf(sa, sb)) { val f = Battleship.fleet(sec); assertEquals(listOf(5, 4, 3, 3, 2), f.map { it.size }); assertEquals(17, f.flatten().toSet().size); assertTrue(f.flatten().all { it in 0..99 }) }
        var s = Battleship.init(2, 0, P); val secrets = listOf(sa, sb); val rnd = Random(1); var n = 0
        while (!Battleship.over(s) && n < 500) {
            val p = Battleship.turn(s)
            val auto = Battleship.auto(s, p, secrets[p], "")
            s = if (auto != null) Battleship.apply(s, p, auto)!! else { val g = s.getJSONArray("g").getString(p); Battleship.apply(s, p, "s" + g.indices.filter { g[it] == '.' }.random(rnd))!! }
            n++
        }
        assertTrue(Battleship.over(s))
        assertTrue(Battleship.verify(s, 0, sa, "")); assertTrue(Battleship.verify(s, 1, sb, ""))
        assertFalse(Battleship.verify(s, 0, sb, "") && Battleship.verify(s, 1, sa, "")) // une autre grille ne colle pas aux réponses
        assertNull(Battleship.apply(Battleship.init(2, 0, P), 1, "s5")); assertNull(Battleship.apply(Battleship.init(2, 0, P), 0, "ao"))
    }

    // ---------------- Petits chevaux ----------------
    @Test fun petitsChevaux() {
        for (n in 2..4) repeat(10) { g ->
            var s = Ludo.init(n, 1000L * n + g, P); var turns = 0; val rnd = Random(g)
            while (!Ludo.over(s) && turns < 20000) {
                val p = Ludo.turn(s); val can = Ludo.movable(s, p)
                assertNull(if (can.isEmpty()) Ludo.apply(s, p, "h0") else Ludo.apply(s, p, "p"))
                s = Ludo.apply(s, p, if (can.isEmpty()) "p" else "h${can.random(rnd)}")!!; turns++
                assertTrue(s.getInt("die") in 1..6)
                // Jamais deux chevaux d'une même couleur sur la même case (hors écurie et arrivée).
                for (q in 0 until n) { val l = s.getJSONArray("pos").getJSONArray(q).ints().filter { it in 0 until Ludo.END }; assertEquals(l.size, l.toSet().size) }
            }
            assertTrue("partie à $n finie", Ludo.over(s))
        }
    }

    // ---------------- Memory ----------------
    @Test fun memory() {
        var s = Memory.init(3, 5, P); val cards = s.getJSONArray("c").ints()
        assertEquals(20, cards.size); assertTrue((0 until 10).all { v -> cards.count { it == v } == 2 })
        assertNull(Memory.apply(s, 0, "3,3"))
        val a = 0; val b = cards.indices.first { it != 0 && cards[it] == cards[0] }; val other = cards.indices.first { cards[it] != cards[0] }
        s = Memory.apply(s, 0, "$a,$b")!!; assertEquals(0, Memory.turn(s)); assertEquals(1, s.getJSONArray("sc").getInt(0))
        assertNull(Memory.apply(s, 0, "$a,$other"))
        val c = cards.indices.first { it != other && it != a && it != b && cards[it] != cards[other] }
        s = Memory.apply(s, 0, "$other,$c")!!; assertEquals(1, Memory.turn(s))
        var guard = 0
        while (!Memory.over(s) && guard++ < 100) { val f = s.getString("f"); val x = f.indexOf('0'); val y = cards.indices.first { it != x && cards[it] == cards[x] }; s = Memory.apply(s, Memory.turn(s), "$x,$y")!! }
        assertTrue(Memory.over(s))
    }

    // ---------------- Pendu ----------------
    @Test fun pendu() {
        assertEquals("ELEPHANT", Pendu.clean("Éléphant")); assertNull(Pendu.clean("ab")); assertNull(Pendu.clean("mot2passe")); assertEquals("ARCENCIEL", Pendu.clean("arc-en-ciel"))
        val word = "BATEAU"; val secret = ByteArray(16) { 9 }
        fun play(letters: String): JSONObject {
            var s = Pendu.init(3, 0, JSONObject().put("len", word.length).put("hw", Pendu.commit(word, secret)))
            for (l in letters) { if (Pendu.over(s)) break; val g = Pendu.turn(s); assertTrue(g in 1..2); s = Pendu.apply(s, g, "l$l")!!; assertEquals(0, Pendu.turn(s)); s = Pendu.apply(s, 0, Pendu.auto(s, 0, secret, word)!!)!! }
            return s
        }
        val won = play("ABTEU"); assertTrue(Pendu.over(won)); assertEquals(listOf(1, 2), Pendu.winners(won)); assertEquals("BATEAU", won.getString("mask"))
        val lost = play("ZXQWKJY"); assertEquals(listOf(0), Pendu.winners(lost))
        assertTrue(Pendu.verify(won, 0, secret, word)); assertFalse(Pendu.verify(won, 0, secret, "RADEAU")); assertFalse(Pendu.verify(lost, 0, secret, "ZOZOZO"))
    }

    // ---------------- Okey ----------------
    private fun t(color: Int, num: Int) = color * 13 + num - 1
    @Test fun okeyMains() {
        val okey = t(3, 13)
        val good = listOf(t(0, 1), t(0, 2), t(0, 3), t(1, 5), t(2, 5), t(3, 5), t(1, 9), t(1, 10), t(1, 11), t(1, 12), t(2, 12), t(2, 13), t(2, 1), t(0, 7))
        assertFalse(Okey.valid(good, okey)) // le 7 jaune reste seul
        val good2 = good.dropLast(1) + t(0, 4)
        assertTrue(Okey.valid(good2, okey)) // 1-2-3-4, 5-5-5, 9-10-11-12, 12-13-1
        assertFalse(Okey.valid(listOf(t(0, 13), t(0, 1), t(0, 2)) + good2.drop(3), okey)) // 13-1-2 interdit
        // Avec un okey (joker) et un faux okey (qui vaut la tuile okey).
        val withWild = listOf(t(0, 1), t(0, 2), okey, t(1, 5), t(2, 5), t(3, 5), t(1, 9), t(1, 10), t(1, 11), t(3, 11), t(3, 12), Okey.FAUX, t(0, 8), t(2, 8))
        assertFalse(Okey.valid(withWild, okey))
        val withWild2 = listOf(t(0, 1), t(0, 2), okey, t(1, 5), t(2, 5), t(3, 5), t(1, 9), t(1, 10), t(1, 11), t(3, 11), t(3, 12), Okey.FAUX, t(0, 8), t(0, 4))
        assertFalse(Okey.valid(withWild2, okey))
        val withWild3 = listOf(t(0, 1), t(0, 2), okey, t(1, 5), t(2, 5), t(3, 5), t(1, 9), t(1, 10), t(1, 11), t(3, 11), t(3, 12), Okey.FAUX, t(0, 3), t(0, 4))
        assertTrue(Okey.valid(withWild3, okey)) // 1-2-3-4 jaune + joker dans une série : 5-5-5-joker
        // 7 paires
        assertTrue(Okey.valid(listOf(1, 1, 5, 5, 9, 9, 20, 20, 30, 30, 40, 40, 44, okey), okey))
        assertEquals(t(2, 1), Okey.okeyOf(t(2, 13)))
    }
    @Test fun okeyPartie() {
        for (n in 2..4) {
            var s = Okey.init(n, 77L + n, P)
            assertEquals(15, s.getJSONArray("hands").getJSONArray(0).length()); assertEquals(14, s.getJSONArray("hands").getJSONArray(1).length())
            assertEquals(106 - 1 - 15 - 14 * (n - 1), s.getJSONArray("pile").length())
            val rnd = Random(n); var guard = 0
            while (!Okey.over(s) && guard++ < 2000) {
                val p = Okey.turn(s)
                s = if (s.getString("ph") == "draw") Okey.apply(s, p, if (rnd.nextBoolean() && s.getJSONArray("disc").getJSONArray((p - 1 + n) % n).length() > 0) "dd" else "dp")!!
                    else Okey.apply(s, p, "x" + s.getJSONArray("hands").getJSONArray(p).ints().random(rnd))!!
                val total = (0 until n).sumOf { s.getJSONArray("hands").getJSONArray(it).length() + s.getJSONArray("disc").getJSONArray(it).length() } + s.getJSONArray("pile").length()
                assertEquals(105, total)
            }
            assertTrue(Okey.over(s))
            assertNull(Okey.apply(Okey.init(n, 1, P), 0, "w" + Okey.init(n, 1, P).getJSONArray("hands").getJSONArray(0).getInt(0)))
        }
    }

    // ---------------- Couleurs ----------------
    @Test fun couleurs() {
        for (n in 2..6) repeat(8) { g ->
            var s = Couleurs.init(n, 31L * n + g, P); val rnd = Random(g); var guard = 0
            assertEquals(7, s.getJSONArray("hands").getJSONArray(0).length())
            while (!Couleurs.over(s) && guard++ < 5000) {
                val p = Couleurs.turn(s); val hand = s.getJSONArray("hands").getJSONArray(p).strings(); val drawn = s.getString("drawn")
                val ok = hand.filter { Couleurs.playable(it, s.getString("top"), s.getString("col")) && (drawn.isEmpty() || it == drawn) }
                val m = when { ok.isNotEmpty() -> ok.random(rnd).let { "c$it" + if (it[0] == 'W') "RJVB".random(rnd) else "" }; drawn.isEmpty() -> "d"; else -> "p" }
                s = Couleurs.apply(s, p, m) ?: error("coup refusé $m")
                val total = (0 until n).sumOf { s.getJSONArray("hands").getJSONArray(it).length() } + s.getJSONArray("pile").length() + s.getJSONArray("disc").length()
                assertEquals(108, total)
            }
            assertTrue("partie à $n finie", Couleurs.over(s))
        }
        val s = Couleurs.init(3, 4, P); val bad = "RJVB".first { it.toString() != s.getString("col") }
        assertFalse(Couleurs.playable("${bad}x", s.getString("top"), s.getString("col")))
    }

    // ---------------- Belote ----------------
    @Test fun belote() {
        assertEquals(152, "PCKT".sumOf { su -> "789TVDRA".sumOf { r -> Belote.value("$r$su", 'P') } })
        repeat(6) { g ->
            var s = Belote.init(4, 500L + g, P); val rnd = Random(g); var guard = 0; var hands = 0
            while (!Belote.over(s) && guard++ < 40000) {
                val p = Belote.turn(s)
                when (s.getString("ph")) {
                    "bid1" -> s = Belote.apply(s, p, if (rnd.nextInt(4) == 0) "t" else "p")!!
                    "bid2" -> s = Belote.apply(s, p, if (rnd.nextInt(3) == 0) "t" + "PCKT".first { it != s.getString("turned")[1] } else "p")!!
                    else -> {
                        val legal = Belote.legalCards(s, p); assertTrue(legal.isNotEmpty())
                        val hand = s.getJSONArray("hands").getJSONArray(p).strings()
                        hand.filter { it !in legal }.firstOrNull()?.let { assertNull(Belote.apply(s, p, "c$it")) }
                        val before = s.getInt("h")
                        s = Belote.apply(s, p, "c" + legal.random(rnd))!!
                        if (s.has("lastHand") && (Belote.over(s) || s.getInt("h") != before)) { hands++
                            val gain = s.getJSONObject("lastHand").getJSONArray("gain").ints(); val sum = gain.sum()
                            assertTrue("total de la donne : $sum", sum in listOf(162, 182, 252, 272)) }
                    }
                }
                if (!Belote.over(s) && s.getString("ph") == "play") assertEquals(32 - s.getInt("played") * 4 - s.getJSONArray("trick").length(), (0..3).sumOf { s.getJSONArray("hands").getJSONArray(it).length() })
            }
            assertTrue(Belote.over(s)); assertTrue(hands >= 3)
            val sc = s.getJSONArray("score").ints(); assertTrue(sc.max() >= Belote.TARGET)
            assertEquals(if (sc[0] > sc[1]) listOf(0, 2) else listOf(1, 3), Belote.winners(s))
        }
    }
    @Test fun beloteObligations() {
        // Atout pique. Entame cœur ; je n'ai pas de cœur, mon partenaire n'est pas maître : je dois couper.
        val s = JSONObject().put("n", 4).put("ph", "play").put("trump", "P").put("tu", 2).put("played", 0)
            .put("trick", org.json.JSONArray().put(org.json.JSONArray().put(0).put("7C")).put(org.json.JSONArray().put(1).put("AC")))
            .put("hands", org.json.JSONArray().put(listOf<String>().jsonS()).put(listOf<String>().jsonS()).put(listOf("7P", "AK", "RT").jsonS()).put(listOf<String>().jsonS()))
        assertEquals(listOf("7P"), Belote.legalCards(s, 2))
        // Mon partenaire (joueur 0) est maître avec l'as : je peux jouer ce que je veux.
        val s2 = JSONObject(s.toString()).put("trick", org.json.JSONArray().put(org.json.JSONArray().put(0).put("AC")).put(org.json.JSONArray().put(1).put("7C")))
        assertEquals(3, Belote.legalCards(s2, 2).size)
        // Il faut monter à l'atout : un 9 d'atout est déjà posé, j'ai le valet et le 7 -> valet obligatoire.
        val s3 = JSONObject(s.toString()).put("trick", org.json.JSONArray().put(org.json.JSONArray().put(0).put("8P")).put(org.json.JSONArray().put(1).put("9P")))
            .put("hands", org.json.JSONArray().put(listOf<String>().jsonS()).put(listOf<String>().jsonS()).put(listOf("7P", "VP", "RT").jsonS()).put(listOf<String>().jsonS()))
        assertEquals(listOf("VP"), Belote.legalCards(s3, 2))
    }

    // ---------------- Loup-Garou ----------------
    @Test fun loupGarou() {
        for (n in 4..10) repeat(10) { g ->
            var s = LoupGarou.init(n, 900L * n + g, P); val rnd = Random(g * 31 + n)
            val roles = s.getJSONArray("roles").strings()
            assertEquals(if (n >= 7) 2 else 1, roles.count { it == "loup" }); assertEquals(1, roles.count { it == "voyante" })
            var guard = 0
            while (!LoupGarou.over(s) && guard++ < 400) {
                val waiting = LoupGarou.waiting(s); assertTrue(waiting.isNotEmpty())
                val p = waiting.random(rnd) // ordre d'arrivée au hasard
                val alive = (0 until n).filter { LoupGarou.alive(s, it) }
                val m = when { s.getString("ph") == "day" -> "v" + (alive + -1).random(rnd); roles[p] == "loup" -> "k" + alive.filter { roles[it] != "loup" }.random(rnd); else -> "s" + alive.filter { it != p }.random(rnd) }
                val ph = LoupGarou.phase(s)
                s = LoupGarou.apply(s, p, m)!!
                assertNull(if (LoupGarou.phase(s) == ph && !LoupGarou.over(s)) LoupGarou.apply(s, p, m) else null) // pas deux fois
            }
            assertTrue(LoupGarou.over(s))
        }
        // Le résultat ne dépend pas de l'ordre d'arrivée des votes.
        val base = LoupGarou.init(6, 4242, P); val roles = base.getJSONArray("roles").strings()
        val wolf = roles.indexOf("loup"); val seer = roles.indexOf("voyante"); val victim = (0 until 6).first { it != wolf && it != seer }
        val a = LoupGarou.apply(LoupGarou.apply(base, wolf, "k$victim")!!, seer, "s$wolf")!!
        val b = LoupGarou.apply(LoupGarou.apply(base, seer, "s$wolf")!!, wolf, "k$victim")!!
        assertEquals(a.getJSONArray("alive").toString(), b.getJSONArray("alive").toString()); assertEquals("day", a.getString("ph")); assertFalse(LoupGarou.alive(a, victim))
    }

    // ---------------- Dessin ----------------
    @Test fun dessin() {
        assertEquals(Dessin.norm("Éléphant"), Dessin.norm("elephant ")); assertEquals(Dessin.norm("arc en ciel"), Dessin.norm("Arc-en-ciel"))
        var s = Dessin.init(3, 99, P)
        assertNull(Dessin.apply(s, 1, "d1|0;10,10;20,20")) // seul le dessinateur dessine
        s = Dessin.apply(s, 0, "d1|0;10,10;20,20")!!; assertNull(Dessin.apply(s, 0, "d2|0;10"))
        assertNull(Dessin.apply(s, 0, "g1|maison")) // le dessinateur ne propose pas
        s = Dessin.apply(s, 1, "g1|n'importe quoi")!!; assertNull(Dessin.auto(s, 0, ByteArray(0), ""))
        s = Dessin.apply(s, 2, "g1|" + Dessin.word(s).uppercase())!!
        assertEquals("e2", Dessin.auto(s, 0, ByteArray(0), "")); assertNull(Dessin.auto(s, 1, ByteArray(0), ""))
        s = Dessin.apply(s, 0, "e2")!!
        assertEquals(1, s.getInt("round")); assertEquals(listOf(1, 0, 2), s.getJSONArray("sc").ints()); assertEquals(1, Dessin.drawer(s))
        var guard = 0
        while (!Dessin.over(s) && guard++ < 50) s = Dessin.apply(s, Dessin.drawer(s), "e-1")!!
        assertTrue(Dessin.over(s)); assertEquals(listOf(2), Dessin.winners(s))
        assertEquals(Dessin.WORDS.size, Dessin.WORDS.toSet().size); assertNotNull(Engines.of("dessin")); assertEquals(11, Engines.ALL.size)
    }
}
