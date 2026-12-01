package fr.proximo.app.game

import org.json.JSONObject

/**
 * Jeu de dames, règles françaises / internationales : damier 10 × 10, 20 pions chacun,
 * prise obligatoire (aussi en arrière), on doit prendre le plus de pièces possible, la dame vole sur toute la diagonale.
 * Plateau : 100 caractères, ligne 0 en haut. « w » / « W » = pion / dame blancs (joueur 0, en bas), « b » / « B » = noirs.
 * Coup : cases traversées séparées par des tirets (« 63-52 », ou « 63-41-23 » pour une rafle).
 */
object Draughts : Engine("dames", "Dames", "⚫", 2, 2, "À deux · damier 10 × 10") {
    override val rules = "Damier 10 × 10. Les pions avancent en diagonale d'une case ; la prise est obligatoire, aussi en arrière, et on doit prendre le plus de pièces possible. Un pion qui finit son coup sur la dernière ligne devient dame : elle se déplace et prend sur toute la diagonale. Celui qui ne peut plus jouer a perdu. Nulle après 25 coups de dames de chaque côté sans prise."
    val START: String = buildString { for (r in 0 until 10) for (c in 0 until 10) append(if ((r + c) % 2 == 0) '.' else if (r < 4) 'b' else if (r > 5) 'w' else '.') }
    private val DIRS = listOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject = JSONObject().put("b", START).put("tu", 0).put("nk", 0)

    private fun own(c: Char, p: Int) = if (p == 0) c == 'w' || c == 'W' else c == 'b' || c == 'B'
    private fun enemy(c: Char, p: Int) = c != '.' && !own(c, p)

    /** Un coup : cases parcourues et pièces prises. */
    data class Move(val path: List<Int>, val taken: List<Int>)

    private fun captures(b: String, p: Int, start: Int, king: Boolean): List<Move> {
        val out = ArrayList<Move>()
        fun dfs(pos: Int, path: List<Int>, taken: List<Int>) {
            var found = false
            val r = pos / 10; val c = pos % 10
            for ((dr, dc) in DIRS) {
                var rr = r + dr; var cc = c + dc
                if (king) while (rr in 0..9 && cc in 0..9 && (b[rr * 10 + cc] == '.' || rr * 10 + cc == start)) { rr += dr; cc += dc } // la dame glisse jusqu'à une pièce
                if (rr !in 0..9 || cc !in 0..9) continue
                val mid = rr * 10 + cc
                if (!enemy(b[mid], p) || mid in taken) continue
                var lr = rr + dr; var lc = cc + dc
                while (lr in 0..9 && lc in 0..9) {
                    val land = lr * 10 + lc
                    if (b[land] != '.' && land != start) break // case occupée (une pièce déjà prise reste sur le damier et bloque)
                    found = true
                    dfs(land, path + land, taken + mid)
                    if (!king) break
                    lr += dr; lc += dc
                }
            }
            if (!found && taken.isNotEmpty()) out.add(Move(path, taken))
        }
        dfs(start, listOf(start), emptyList())
        return out
    }

    /** Tous les coups permis (prise maximale obligatoire). */
    fun legalMoves(b: String, p: Int): List<Move> {
        val caps = ArrayList<Move>()
        for (i in 0 until 100) if (own(b[i], p)) caps.addAll(captures(b, p, i, b[i].isUpperCase()))
        if (caps.isNotEmpty()) { val max = caps.maxOf { it.taken.size }; return caps.filter { it.taken.size == max } }
        val out = ArrayList<Move>()
        for (i in 0 until 100) {
            val pc = b[i]; if (!own(pc, p)) continue
            val r = i / 10; val c = i % 10
            for ((dr, dc) in DIRS) {
                if (!pc.isUpperCase()) { if (dr != (if (p == 0) -1 else 1)) continue; val rr = r + dr; val cc = c + dc; if (rr in 0..9 && cc in 0..9 && b[rr * 10 + cc] == '.') out.add(Move(listOf(i, rr * 10 + cc), emptyList())) }
                else { var rr = r + dr; var cc = c + dc; while (rr in 0..9 && cc in 0..9 && b[rr * 10 + cc] == '.') { out.add(Move(listOf(i, rr * 10 + cc), emptyList())); rr += dr; cc += dc } }
            }
        }
        return out
    }

    fun encode(m: Move) = m.path.joinToString("-")

    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || turn(s) != p) return null
        val b = s.getString("b")
        val mv = legalMoves(b, p).firstOrNull { encode(it) == m } ?: return null
        val from = mv.path.first(); val to = mv.path.last()
        val chars = b.toCharArray()
        var pc = chars[from]; chars[from] = '.'
        for (t in mv.taken) chars[t] = '.'
        val wasKing = pc.isUpperCase()
        if (!wasKing && to / 10 == (if (p == 0) 0 else 9)) pc = pc.uppercaseChar()
        chars[to] = pc
        val nb = String(chars)
        val nk = if (wasKing && mv.taken.isEmpty()) s.optInt("nk") + 1 else 0
        val o = copy(s).put("b", nb).put("tu", 1 - p).put("last", m).put("nk", nk)
        return when {
            legalMoves(nb, 1 - p).isEmpty() -> win(o, p).put("why", if (nb.none { own(it, 1 - p) }) "Plus de pièces" else "Plus aucun coup possible")
            nk >= 50 -> win(o).put("why", "25 coups de dames chacun sans prise")
            else -> o
        }
    }
}
