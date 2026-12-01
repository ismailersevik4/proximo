package fr.proximo.app.game

import org.json.JSONArray
import org.json.JSONObject

/**
 * Échecs, règles complètes : roque, prise en passant, promotion, échec et mat, pat,
 * nulle par répétition (3 fois), par les 50 coups et par manque de pièces.
 * Plateau : 64 caractères, la case 0 est a8, la 63 est h1. Majuscules = blancs (joueur 0), minuscules = noirs.
 * Coup : « e2e4 », avec la pièce de promotion à la fin si besoin (« e7e8q »).
 */
object Chess : Engine("echecs", "Échecs", "♟️", 2, 2, "À deux · le grand classique") {
    override val rules = "Règles officielles : roque, prise en passant, promotion. Mat = victoire ; pat, 3 répétitions, 50 coups sans prise ni pion, ou plus assez de pièces = nulle. Les blancs (celui qui invite) commencent."
    const val START = "rnbqkbnrpppppppp................................PPPPPPPPRNBQKBNR"

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject =
        JSONObject().put("b", START).put("tu", 0).put("ca", "KQkq").put("ep", -1).put("hm", 0).put("hist", JSONArray().put(key(START, 0, "KQkq", -1)))

    private fun key(b: String, t: Int, ca: String, ep: Int) = "$b$t$ca$ep"
    private fun white(c: Char) = c.isUpperCase()
    private fun own(c: Char, p: Int) = c != '.' && white(c) == (p == 0)
    private fun enemy(c: Char, p: Int) = c != '.' && white(c) != (p == 0)
    fun sq(name: String): Int = (8 - (name[1] - '0')) * 8 + (name[0] - 'a')
    fun name(i: Int): String = "${'a' + i % 8}${8 - i / 8}"

    private val KNIGHT = listOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)
    private val KING = listOf(-1 to -1, -1 to 0, -1 to 1, 0 to -1, 0 to 1, 1 to -1, 1 to 0, 1 to 1)
    private val ROOK = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
    private val BISHOP = listOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)

    /** La case est-elle attaquée par le joueur `by` ? */
    fun attacked(b: String, i: Int, by: Int): Boolean {
        val r = i / 8; val c = i % 8
        fun at(rr: Int, cc: Int) = if (rr in 0..7 && cc in 0..7) b[rr * 8 + cc] else ' '
        val pawn = if (by == 0) 'P' else 'p'; val dr = if (by == 0) 1 else -1 // un pion blanc attaque vers le haut : il est donc une ligne plus bas
        if (at(r + dr, c - 1) == pawn || at(r + dr, c + 1) == pawn) return true
        val kn = if (by == 0) 'N' else 'n'; if (KNIGHT.any { (a, d) -> at(r + a, c + d) == kn }) return true
        val kg = if (by == 0) 'K' else 'k'; if (KING.any { (a, d) -> at(r + a, c + d) == kg }) return true
        fun ray(dirs: List<Pair<Int, Int>>, p1: Char, p2: Char): Boolean {
            for ((a, d) in dirs) { var rr = r + a; var cc = c + d
                while (rr in 0..7 && cc in 0..7) { val x = b[rr * 8 + cc]; if (x != '.') { if (x == p1 || x == p2) return true; break }; rr += a; cc += d } }
            return false
        }
        return ray(ROOK, if (by == 0) 'R' else 'r', if (by == 0) 'Q' else 'q') || ray(BISHOP, if (by == 0) 'B' else 'b', if (by == 0) 'Q' else 'q')
    }
    fun inCheck(b: String, p: Int): Boolean { val k = b.indexOf(if (p == 0) 'K' else 'k'); return k >= 0 && attacked(b, k, 1 - p) }

    private fun set(b: String, i: Int, c: Char) = b.substring(0, i) + c + b.substring(i + 1)

    /** Plateau après un coup (sans vérifier qu'il est permis). */
    private fun make(b0: String, from: Int, to: Int, promo: Char?, ep: Int): String {
        var b = b0; val pc = b[from]
        // Prise en passant : le pion pris n'est pas sur la case d'arrivée.
        if (pc.lowercaseChar() == 'p' && to == ep && b[to] == '.') b = set(b, to + (if (white(pc)) 8 else -8), '.')
        // Roque : la tour saute par-dessus le roi.
        if (pc.lowercaseChar() == 'k' && kotlin.math.abs(to - from) == 2) {
            if (to > from) { b = set(b, to - 1, b[to + 1]); b = set(b, to + 1, '.') } else { b = set(b, to + 1, b[to - 2]); b = set(b, to - 2, '.') }
        }
        b = set(b, from, '.')
        val placed = if (promo != null) (if (white(pc)) promo.uppercaseChar() else promo.lowercaseChar()) else pc
        return set(b, to, placed)
    }

    /** Tous les coups permis du joueur p : (départ, arrivée). Les promotions comptent pour un seul coup ici. */
    fun legalMoves(s: JSONObject, p: Int): List<Pair<Int, Int>> {
        val b = s.getString("b"); val ca = s.optString("ca"); val ep = s.optInt("ep", -1)
        val out = ArrayList<Pair<Int, Int>>()
        fun add(f: Int, t: Int) { if (!inCheck(make(b, f, t, if (b[f].lowercaseChar() == 'p' && (t / 8 == 0 || t / 8 == 7)) 'q' else null, ep), p)) out.add(f to t) }
        for (i in 0 until 64) {
            val pc = b[i]; if (!own(pc, p)) continue
            val r = i / 8; val c = i % 8
            fun step(dirs: List<Pair<Int, Int>>, slide: Boolean) {
                for ((a, d) in dirs) { var rr = r + a; var cc = c + d
                    while (rr in 0..7 && cc in 0..7) { val x = b[rr * 8 + cc]
                        if (x == '.') add(i, rr * 8 + cc) else { if (enemy(x, p)) add(i, rr * 8 + cc); break }
                        if (!slide) break; rr += a; cc += d } }
            }
            when (pc.lowercaseChar()) {
                'p' -> {
                    val dr = if (p == 0) -1 else 1; val startRow = if (p == 0) 6 else 1
                    if (r + dr in 0..7 && b[(r + dr) * 8 + c] == '.') { add(i, (r + dr) * 8 + c); if (r == startRow && b[(r + 2 * dr) * 8 + c] == '.') add(i, (r + 2 * dr) * 8 + c) }
                    for (dc in listOf(-1, 1)) { val cc = c + dc; val rr = r + dr
                        if (rr in 0..7 && cc in 0..7) { val t = rr * 8 + cc; if (enemy(b[t], p) || (t == ep && b[t] == '.')) add(i, t) } }
                }
                'n' -> step(KNIGHT, false)
                'b' -> step(BISHOP, true)
                'r' -> step(ROOK, true)
                'q' -> { step(ROOK, true); step(BISHOP, true) }
                'k' -> {
                    step(KING, false)
                    val home = if (p == 0) 60 else 4
                    if (i == home && !inCheck(b, p)) {
                        val ks = if (p == 0) 'K' else 'k'; val qs = if (p == 0) 'Q' else 'q'; val rook = if (p == 0) 'R' else 'r'
                        if (ks in ca && b[home + 1] == '.' && b[home + 2] == '.' && b[home + 3] == rook && !attacked(b, home + 1, 1 - p)) add(i, home + 2)
                        if (qs in ca && b[home - 1] == '.' && b[home - 2] == '.' && b[home - 3] == '.' && b[home - 4] == rook && !attacked(b, home - 1, 1 - p)) add(i, home - 2)
                    }
                }
            }
        }
        return out
    }

    fun needsPromotion(s: JSONObject, from: Int, to: Int): Boolean = s.getString("b")[from].lowercaseChar() == 'p' && (to / 8 == 0 || to / 8 == 7)

    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || turn(s) != p || m.length !in 4..5) return null
        val from = try { sq(m.substring(0, 2)) } catch (e: Exception) { return null }
        val to = try { sq(m.substring(2, 4)) } catch (e: Exception) { return null }
        if (from !in 0..63 || to !in 0..63 || (from to to) !in legalMoves(s, p)) return null
        val b = s.getString("b"); val pc = b[from]; val ep = s.optInt("ep", -1)
        val promo = if (needsPromotion(s, from, to)) (m.getOrNull(4)?.lowercaseChar()?.takeIf { it in "qrbn" } ?: 'q') else null
        val capture = b[to] != '.' || (pc.lowercaseChar() == 'p' && to == ep)
        val nb = make(b, from, to, promo, ep)
        var ca = s.optString("ca")
        if (pc == 'K') ca = ca.replace("K", "").replace("Q", ""); if (pc == 'k') ca = ca.replace("k", "").replace("q", "")
        for (corner in listOf(63 to "K", 56 to "Q", 7 to "k", 0 to "q")) if (from == corner.first || to == corner.first) ca = ca.replace(corner.second, "")
        val nep = if (pc.lowercaseChar() == 'p' && kotlin.math.abs(to - from) == 16) (from + to) / 2 else -1
        val o = copy(s).put("b", nb).put("ca", ca).put("ep", nep).put("tu", 1 - p).put("last", m.take(4))
            .put("hm", if (capture || pc.lowercaseChar() == 'p') 0 else s.optInt("hm") + 1).put("chk", inCheck(nb, 1 - p))
        val k = key(nb, 1 - p, ca, nep); val hist = o.getJSONArray("hist").put(k)
        val reps = (0 until hist.length()).count { hist.getString(it) == k }
        val replies = legalMoves(o, 1 - p)
        return when {
            replies.isEmpty() && inCheck(nb, 1 - p) -> win(o, p).put("why", "Échec et mat")
            replies.isEmpty() -> win(o).put("why", "Pat")
            reps >= 3 -> win(o).put("why", "Position répétée 3 fois")
            o.optInt("hm") >= 100 -> win(o).put("why", "50 coups sans prise ni pion")
            insufficient(nb) -> win(o).put("why", "Plus assez de pièces pour mater")
            else -> o
        }
    }

    private fun insufficient(b: String): Boolean {
        val rest = b.filter { it != '.' && it.lowercaseChar() != 'k' }
        return rest.isEmpty() || (rest.length == 1 && rest[0].lowercaseChar() in "bn")
    }
}
