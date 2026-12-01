package fr.proximo.app.game

import org.json.JSONArray
import org.json.JSONObject

/*
 * Jeux de tuiles et de cartes. La distribution vient de la graine commune (les secrets de tous les joueurs) :
 * personne ne peut choisir les cartes. Chaque téléphone connaît donc l'ordre du paquet et cache à l'écran le jeu des autres.
 */

/**
 * Okey : 106 tuiles (4 couleurs × 1 à 13, en double, + 2 faux okeys), 2 à 4 joueurs.
 * Une tuile = un entier : 0 à 51 (couleur = k / 13, numéro = k % 13 + 1), 52 = faux okey.
 * Coups : « dp » piocher au tas, « dd » prendre la tuile jetée par le joueur d'avant, « x<k> » jeter, « w<k> » finir en jetant cette tuile.
 */
object Okey : Engine("okey", "Okey", "🀄", 2, 4, "2 à 4 joueurs · 106 tuiles") {
    override val rules = "Chacun a 14 tuiles (15 pour celui qui commence). À ton tour : pioche au tas ou prends la tuile que vient de jeter le joueur d'avant, puis jette une tuile. But : ranger ses 14 tuiles en suites (au moins 3 numéros qui se suivent, même couleur ; le 1 peut suivre le 13) et en séries (3 ou 4 fois le même numéro, couleurs différentes), ou en 7 paires. La tuile retournée indique l'okey : même couleur, numéro juste au-dessus ; l'okey remplace n'importe quelle tuile et les faux okeys valent cette tuile-là. Quand ta main est bonne, touche « Finir » en jetant ta dernière tuile. Tas vide : partie nulle."
    const val FAUX = 52
    fun color(k: Int) = k / 13
    fun number(k: Int) = k % 13 + 1
    fun okeyOf(indicator: Int) = color(indicator) * 13 + (number(indicator) % 13)

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject {
        val deck = Rng(seed, "okey").shuffle((0..52).flatMap { listOf(it, it) })
        val ind = deck.first { it != FAUX }; deck.remove(ind)
        val hands = JSONArray()
        for (p in 0 until n) { val h = ArrayList<Int>(); repeat(if (p == 0) 15 else 14) { h.add(deck.removeAt(deck.size - 1)) }; hands.put(h.json()) }
        val disc = JSONArray(); repeat(n) { disc.put(JSONArray()) }
        return JSONObject().put("n", n).put("hands", hands).put("pile", deck.json()).put("disc", disc).put("ind", ind).put("okey", okeyOf(ind)).put("tu", 0).put("ph", "discard")
    }

    /** Les 14 tuiles forment-elles une main gagnante (suites et séries, ou 7 paires) ? */
    fun valid(hand: List<Int>, okey: Int): Boolean {
        if (hand.size != 14) return false
        val wild = hand.count { it == okey }
        val real = hand.filter { it != okey }.map { if (it == FAUX) okey else it }
        // 7 paires
        val counts = real.groupingBy { it }.eachCount()
        val singles = counts.values.sumOf { it % 2 }
        if (singles <= wild && (wild - singles) % 2 == 0) return true
        val c = Array(4) { IntArray(15) } // c[couleur][1..13]
        for (k in real) c[color(k)][number(k)]++
        return solve(c, wild, real.size)
    }

    private fun solve(c: Array<IntArray>, wild: Int, left: Int): Boolean {
        if (left == 0) return wild == 0
        var col = -1; var num = -1
        loop@ for (cc in 0..3) for (v in 1..13) if (c[cc][v] > 0) { col = cc; num = v; break@loop }
        // Séries : le même numéro dans 3 ou 4 couleurs (jokers pour les couleurs manquantes).
        val others = (0..3).filter { it != col }
        for (mask in 0 until 8) {
            val use = others.filterIndexed { i, _ -> (mask shr i) and 1 == 1 }
            if (use.any { c[it][num] == 0 }) continue
            for (size in 3..4) {
                val w = size - 1 - use.size
                if (w < 0 || w > wild || use.size + w > 3) continue
                c[col][num]--; use.forEach { c[it][num]-- }
                val ok = solve(c, wild - w, left - 1 - use.size)
                c[col][num]++; use.forEach { c[it][num]++ }
                if (ok) return true
            }
        }
        // Suites : positions 1 à 14 (14 = le 1 placé après le 13), au moins 3, jamais le 1 aux deux bouts.
        for (pos in (if (num == 1) listOf(1, 14) else listOf(num))) for (a in 1..pos) for (b in maxOf(pos, a + 2)..14) {
            if (a == 1 && b == 14) continue
            if (runTry(c, col, a, b, pos, a, wild, left, 0)) return true
        }
        return false
    }

    /** Remplit la suite [a..b] case par case : vraie tuile si elle existe, ou joker. */
    private fun runTry(c: Array<IntArray>, col: Int, a: Int, b: Int, pos: Int, x: Int, wild: Int, left: Int, usedReal: Int): Boolean {
        if (x > b) return solve(c, wild, left - usedReal)
        val v = if (x == 14) 1 else x
        if (x == pos || c[col][v] > 0) {
            c[col][v]--
            val ok = runTry(c, col, a, b, pos, x + 1, wild, left, usedReal + 1)
            c[col][v]++
            if (ok) return true
            if (x == pos) return false
        }
        return wild > 0 && runTry(c, col, a, b, pos, x + 1, wild - 1, left, usedReal)
    }

    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || turn(s) != p || m.length < 2) return null
        val n = s.getInt("n"); val o = copy(s)
        val hand = s.getJSONArray("hands").getJSONArray(p).ints()
        val ph = s.getString("ph")
        when {
            m == "dp" && ph == "draw" -> {
                val pile = s.getJSONArray("pile").ints(); if (pile.isEmpty()) return null
                hand.add(pile.removeAt(pile.size - 1)); o.put("pile", pile.json())
            }
            m == "dd" && ph == "draw" -> {
                val prev = (p - 1 + n) % n
                val d = s.getJSONArray("disc").getJSONArray(prev).ints(); if (d.isEmpty()) return null
                hand.add(d.removeAt(d.size - 1)); o.getJSONArray("disc").put(prev, d.json())
            }
            (m[0] == 'x' || m[0] == 'w') && ph == "discard" -> {
                val k = m.drop(1).toIntOrNull() ?: return null
                if (!hand.remove(k)) return null
                if (m[0] == 'w') { if (!valid(hand, s.getInt("okey"))) return null; o.getJSONArray("hands").put(p, hand.json()); return win(o, p).put("out", k) }
                val d = s.getJSONArray("disc").getJSONArray(p).ints(); d.add(k); o.getJSONArray("disc").put(p, d.json())
                o.getJSONArray("hands").put(p, hand.json())
                val next = (p + 1) % n
                // Tas vide : le suivant ne peut plus piocher, la partie est nulle.
                return if (s.getJSONArray("pile").length() == 0) win(o).put("why", "Le tas est vide") else o.put("tu", next).put("ph", "draw")
            }
            else -> return null
        }
        o.getJSONArray("hands").put(p, hand.json())
        return o.put("ph", "discard")
    }
}

/**
 * Couleurs : jeu de 108 cartes à défausser (chiffres, +2, inversion, passe, joker, joker +4), 2 à 6 joueurs.
 * Carte : couleur (R, J, V, B ou W pour les jokers) + symbole (0-9, « + », « I », « P », « J », « 4 »).
 * Coups : « c<carte>[couleur choisie] » poser, « d » piocher, « p » passer (après avoir pioché).
 */
object Couleurs : Engine("couleurs", "Couleurs", "🃏", 2, 6, "2 à 6 joueurs · cartes à défausser") {
    override val rules = "Chacun a 7 cartes. À ton tour, pose une carte de la même couleur ou du même symbole que celle du dessus, ou un joker (tu choisis alors la couleur). Si tu ne peux pas ou ne veux pas, pioche une carte : tu peux la poser tout de suite si elle va, sinon tu passes. +2 : le suivant pioche 2 cartes et passe son tour. Joker +4 : il en pioche 4 et passe. Inversion : le sens change (à deux, tu rejoues). Passe : le suivant saute son tour. Le premier sans carte gagne."
    val COLORS = "RJVB"
    private fun deck(): List<String> = buildList {
        for (c in COLORS) { add("${c}0"); for (v in 1..9) { add("$c$v"); add("$c$v") }; for (x in "+IP") { add("$c$x"); add("$c$x") } }
        repeat(4) { add("WJ"); add("W4") }
    }

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject {
        val d = Rng(seed, "couleurs").shuffle(deck())
        val hands = JSONArray()
        for (p in 0 until n) { val h = ArrayList<String>(); repeat(7) { h.add(d.removeAt(d.size - 1)) }; hands.put(h.jsonS()) }
        val topIdx = d.indexOfLast { it[0] != 'W' && it[1].isDigit() }; val top = d.removeAt(topIdx)
        return JSONObject().put("n", n).put("seed", seed).put("hands", hands).put("pile", d.jsonS()).put("disc", listOf(top).jsonS()).put("top", top).put("col", top[0].toString())
            .put("dir", 1).put("tu", 0).put("drawn", "").put("rs", 0)
    }

    fun playable(card: String, top: String, col: String) = card[0] == 'W' || card[0].toString() == col || (top[0] != 'W' && card[1] == top[1])

    /** Pioche k cartes pour le joueur q (le talon est refait avec la défausse s'il est vide). Rend la dernière carte piochée. */
    private fun draw(o: JSONObject, q: Int, k: Int): String {
        var last = ""
        repeat(k) {
            var pile = o.getJSONArray("pile").strings()
            if (pile.isEmpty()) {
                val disc = o.getJSONArray("disc").strings(); if (disc.size <= 1) return last
                val top = disc.removeAt(disc.size - 1)
                pile = Rng(o.getLong("seed"), "refaire${o.getInt("rs")}").shuffle(disc); o.put("rs", o.getInt("rs") + 1).put("disc", listOf(top).jsonS())
            }
            last = pile.removeAt(pile.size - 1)
            val h = o.getJSONArray("hands").getJSONArray(q).strings(); h.add(last)
            o.getJSONArray("hands").put(q, h.jsonS()); o.put("pile", pile.jsonS())
        }
        return last
    }

    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || turn(s) != p || m.isEmpty()) return null
        val n = s.getInt("n"); val o = copy(s); val drawn = s.optString("drawn")
        fun next(from: Int, steps: Int = 1): Int = ((from + o.getInt("dir") * steps) % n + n) % n
        when (m[0]) {
            'd' -> { if (m != "d" || drawn.isNotEmpty()) return null
                val c = draw(o, p, 1); if (c.isEmpty()) return o.put("tu", next(p)).put("drawn", "") // plus aucune carte à piocher : on passe
                return o.put("drawn", c) }
            'p' -> { if (m != "p" || drawn.isEmpty()) return null; return o.put("tu", next(p)).put("drawn", "") }
            'c' -> {
                val card = m.substring(1, minOf(3, m.length)); if (card.length != 2) return null
                val hand = s.getJSONArray("hands").getJSONArray(p).strings()
                if (card !in hand || !playable(card, s.getString("top"), s.getString("col"))) return null
                if (drawn.isNotEmpty() && card != drawn) return null
                val chosen = if (card[0] == 'W') (m.getOrNull(3)?.takeIf { it in COLORS } ?: return null).toString() else card[0].toString()
                hand.remove(card); o.getJSONArray("hands").put(p, hand.jsonS())
                val disc = s.getJSONArray("disc").strings(); disc.add(card)
                o.put("disc", disc.jsonS()).put("top", card).put("col", chosen).put("drawn", "").put("lastBy", p)
                if (hand.isEmpty()) return win(o, p)
                when (card[1]) {
                    '+' -> { val v = next(p); draw(o, v, 2); o.put("tu", next(p, 2)) }
                    '4' -> { val v = next(p); draw(o, v, 4); o.put("tu", next(p, 2)) }
                    'P' -> o.put("tu", next(p, 2))
                    'I' -> { o.put("dir", -s.getInt("dir")); o.put("tu", if (n == 2) p else next(p)) }
                    else -> o.put("tu", next(p))
                }
                return o
            }
            else -> return null
        }
    }
}

/**
 * Belote classique à 4, en deux équipes (joueurs 0 et 2 contre 1 et 3), en 501 points.
 * Carte : valeur (7 8 9 T V D R A) + couleur (P pique, C cœur, K carreau, T trèfle), ex. « VP » = valet de pique.
 * Coups : enchères « t » (prendre la retourne), « t<couleur> » (2e tour), « p » (passer) ; jeu « c<carte> ».
 */
object Belote : Engine("belote", "Belote", "♠️", 4, 4, "4 joueurs · deux équipes, en 501 points") {
    override val rules = "Deux équipes : toi et le joueur en face. 5 cartes chacun, une carte retournée : à tour de rôle on peut la prendre (sa couleur devient l'atout) ou passer ; au 2e tour on peut choisir une autre couleur. Puis chacun a 8 cartes. Il faut fournir la couleur demandée ; sinon couper à l'atout (sauf si ton partenaire est maître), et monter à l'atout quand c'est possible. À l'atout : valet 20, neuf 14, as 11, dix 10, roi 4, dame 3. Ailleurs : as 11, dix 10, roi 4, dame 3, valet 2. Dernier pli +10, belote (roi et dame d'atout) +20. Si l'équipe qui a pris fait moins de points que l'autre, elle est dedans : tout va aux adversaires. Sans annonces. Première équipe à 501."
    const val TARGET = 501
    val SUITS = "PCKT"; val RANKS = "789TVDRA"
    private val ORDER_TRUMP = "78DRTA9V"; private val ORDER_PLAIN = "789VDRTA"
    fun value(card: String, trump: Char): Int = if (card[1] == trump) when (card[0]) { 'V' -> 20; '9' -> 14; 'A' -> 11; 'T' -> 10; 'R' -> 4; 'D' -> 3; else -> 0 }
        else when (card[0]) { 'A' -> 11; 'T' -> 10; 'R' -> 4; 'D' -> 3; 'V' -> 2; else -> 0 }
    private fun strength(card: String, trump: Char): Int = if (card[1] == trump) 100 + ORDER_TRUMP.indexOf(card[0]) else ORDER_PLAIN.indexOf(card[0])
    fun team(p: Int) = p % 2

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject =
        deal(JSONObject().put("n", 4).put("seed", seed).put("score", listOf(0, 0).json()).put("dealer", 3).put("h", 0))

    /** Nouvelle donne : 5 cartes chacun, une retourne. */
    private fun deal(o: JSONObject): JSONObject {
        val d = Rng(o.getLong("seed"), "belote${o.getInt("h")}").shuffle(SUITS.flatMap { s -> RANKS.map { r -> "$r$s" } })
        val dealer = o.getInt("dealer"); val hands = Array(4) { ArrayList<String>() }
        for (k in 1..4) { val p = (dealer + k) % 4; repeat(5) { hands[p].add(d.removeAt(d.size - 1)) } }
        val turned = d.removeAt(d.size - 1)
        val hs = JSONArray(); hands.forEach { hs.put(it.jsonS()) }
        o.put("hands", hs).put("turned", turned).put("rest", d.jsonS()).put("ph", "bid1").put("pass", 0).put("tu", (dealer + 1) % 4)
            .put("trick", JSONArray()).put("pts", listOf(0, 0).json()).put("tricks", listOf(0, 0).json()).put("bel", -1).put("played", 0)
        o.remove("taker"); o.remove("trump")
        return o
    }

    /** Cartes que le joueur p a le droit de jouer. */
    fun legalCards(s: JSONObject, p: Int): List<String> {
        val hand = s.getJSONArray("hands").getJSONArray(p).strings()
        val trick = s.getJSONArray("trick"); if (trick.length() == 0) return hand
        val trump = s.getString("trump")[0]
        val cards = (0 until trick.length()).map { trick.getJSONArray(it).getInt(0) to trick.getJSONArray(it).getString(1) }
        val lead = cards[0].second[1]
        val best = cards.maxBy { (_, c) -> if (c[1] == trump || c[1] == lead) strength(c, trump) else -1 }
        val partnerWins = team(best.first) == team(p)
        val trumps = hand.filter { it[1] == trump }
        val topTrump = cards.filter { it.second[1] == trump }.maxOfOrNull { strength(it.second, trump) } ?: -1
        val higher = trumps.filter { strength(it, trump) > topTrump }
        if (lead == trump) return when { higher.isNotEmpty() -> higher; trumps.isNotEmpty() -> trumps; else -> hand }
        val follow = hand.filter { it[1] == lead }
        if (follow.isNotEmpty()) return follow
        if (partnerWins) return hand
        return when { higher.isNotEmpty() -> higher; trumps.isNotEmpty() -> trumps; else -> hand }
    }

    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || turn(s) != p || m.isEmpty()) return null
        val o = copy(s); val ph = s.getString("ph"); val dealer = s.getInt("dealer")
        if (ph == "bid1" || ph == "bid2") {
            if (m == "p") {
                val pass = s.getInt("pass") + 1
                if (pass < 4) return o.put("pass", pass).put("tu", (p + 1) % 4)
                if (ph == "bid1") return o.put("ph", "bid2").put("pass", 0).put("tu", (dealer + 1) % 4)
                return deal(o.put("dealer", (dealer + 1) % 4).put("h", s.getInt("h") + 1)).put("note", "Personne n'a pris : nouvelle donne")
            }
            val turned = s.getString("turned")
            val trump = when { ph == "bid1" && m == "t" -> turned[1]; ph == "bid2" && m.length == 2 && m[0] == 't' && m[1] in SUITS && m[1] != turned[1] -> m[1]; else -> return null }
            // Fin de la donne : le preneur reçoit la retourne et 2 cartes, les autres 3.
            val rest = s.getJSONArray("rest").strings(); val hands = (0..3).map { s.getJSONArray("hands").getJSONArray(it).strings() }
            hands[p].add(turned)
            for (k in 1..4) { val q = (dealer + k) % 4; repeat(if (q == p) 2 else 3) { hands[q].add(rest.removeAt(rest.size - 1)) } }
            val hs = JSONArray(); hands.forEach { hs.put(it.jsonS()) }
            val bel = (0..3).firstOrNull { q -> "R$trump" in hands[q] && "D$trump" in hands[q] }?.let { team(it) } ?: -1
            o.remove("note")
            return o.put("hands", hs).put("rest", JSONArray()).put("taker", p).put("trump", trump.toString()).put("ph", "play").put("tu", (dealer + 1) % 4).put("bel", bel)
        }
        if (ph != "play" || m[0] != 'c') return null
        val card = m.drop(1)
        if (card !in legalCards(s, p)) return null
        val hand = s.getJSONArray("hands").getJSONArray(p).strings(); hand.remove(card); o.getJSONArray("hands").put(p, hand.jsonS())
        val trick = o.getJSONArray("trick").put(JSONArray().put(p).put(card))
        if (trick.length() < 4) return o.put("tu", (p + 1) % 4)
        // Pli complet : le plus fort atout l'emporte, sinon la plus forte carte de la couleur demandée.
        val trump = s.getString("trump")[0]
        val cards = (0 until 4).map { trick.getJSONArray(it).getInt(0) to trick.getJSONArray(it).getString(1) }
        val lead = cards[0].second[1]
        val winner = cards.maxBy { (_, c) -> if (c[1] == trump || c[1] == lead) strength(c, trump) else -1 }.first
        val played = s.getInt("played") + 1
        val pts = o.getJSONArray("pts"); val t = team(winner)
        pts.put(t, pts.getInt(t) + cards.sumOf { value(it.second, trump) } + if (played == 8) 10 else 0)
        val tricks = o.getJSONArray("tricks"); tricks.put(t, tricks.getInt(t) + 1)
        o.put("lastTrick", trick).put("lastWin", winner).put("trick", JSONArray()).put("played", played).put("tu", winner)
        if (played < 8) return o
        // Fin de la donne : comptes.
        val taker = s.getInt("taker"); val tt = team(taker); val bel = s.getInt("bel")
        val raw = intArrayOf(pts.getInt(0), pts.getInt(1)); val belPts = IntArray(2); if (bel >= 0) belPts[bel] = 20
        val gain = IntArray(2)
        when {
            tricks.getInt(tt) == 8 -> gain[tt] = 252                       // capot
            tricks.getInt(1 - tt) == 8 -> gain[1 - tt] = 252
            raw[tt] + belPts[tt] > raw[1 - tt] + belPts[1 - tt] -> { gain[0] = raw[0]; gain[1] = raw[1] }
            else -> gain[1 - tt] = 162                                      // dedans
        }
        gain[0] += belPts[0]; gain[1] += belPts[1]
        val score = o.getJSONArray("score"); score.put(0, score.getInt(0) + gain[0]); score.put(1, score.getInt(1) + gain[1])
        o.put("lastHand", JSONObject().put("gain", listOf(gain[0], gain[1]).json()).put("taker", taker).put("trump", trump.toString()).put("in", tricks.getInt(tt) == 8 || (tricks.getInt(1 - tt) < 8 && raw[tt] + belPts[tt] > raw[1 - tt] + belPts[1 - tt])))
        val s0 = score.getInt(0); val s1 = score.getInt(1)
        if ((s0 >= TARGET || s1 >= TARGET) && s0 != s1) return if (s0 > s1) win(o, 0, 2) else win(o, 1, 3)
        return deal(o.put("dealer", (dealer + 1) % 4).put("h", s.getInt("h") + 1))
    }
}
