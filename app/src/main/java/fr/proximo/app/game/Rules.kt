package fr.proximo.app.game

/**
 * Règles des jeux, sans rien d'Android (testées à part).
 * Morpion, puissance 4 et tavla (backgammon). Le joueur 0 est celui qui a invité.
 */
object Morpion {
    const val EMPTY = "........."
    private val LINES = listOf(intArrayOf(0, 1, 2), intArrayOf(3, 4, 5), intArrayOf(6, 7, 8), intArrayOf(0, 3, 6), intArrayOf(1, 4, 7), intArrayOf(2, 5, 8), intArrayOf(0, 4, 8), intArrayOf(2, 4, 6))
    fun mark(player: Int) = if (player == 0) 'X' else 'O'
    fun legal(board: String, cell: Int) = cell in 0..8 && board[cell] == '.'
    fun play(board: String, cell: Int, player: Int): String = board.substring(0, cell) + mark(player) + board.substring(cell + 1)
    /** 0 ou 1 = gagnant, -1 = égalité, null = en cours. */
    fun result(board: String): Int? {
        for (l in LINES) { val c = board[l[0]]; if (c != '.' && c == board[l[1]] && c == board[l[2]]) return if (c == 'X') 0 else 1 }
        return if ('.' !in board) -1 else null
    }
    fun winLine(board: String): IntArray? = LINES.firstOrNull { l -> board[l[0]] != '.' && board[l[0]] == board[l[1]] && board[l[1]] == board[l[2]] }
}

object Puissance4 {
    const val COLS = 7; const val ROWS = 6
    /** Grille en 42 caractères, ligne 0 en haut : '.', 'R' (joueur 0), 'J' (joueur 1). */
    val EMPTY = ".".repeat(COLS * ROWS)
    fun mark(player: Int) = if (player == 0) 'R' else 'J'
    fun at(b: String, r: Int, c: Int) = b[r * COLS + c]
    /** Ligne où tombe un jeton dans cette colonne, ou -1 si elle est pleine. */
    fun dropRow(b: String, col: Int): Int { if (col !in 0 until COLS) return -1; for (r in ROWS - 1 downTo 0) if (at(b, r, col) == '.') return r; return -1 }
    fun legal(b: String, col: Int) = dropRow(b, col) >= 0
    fun play(b: String, col: Int, player: Int): String { val r = dropRow(b, col); val i = r * COLS + col; return b.substring(0, i) + mark(player) + b.substring(i + 1) }
    /** Les 4 cases gagnantes, s'il y en a. */
    fun winCells(b: String): List<Int>? {
        val dirs = listOf(0 to 1, 1 to 0, 1 to 1, 1 to -1)
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val ch = at(b, r, c); if (ch == '.') continue
            for ((dr, dc) in dirs) {
                val cells = (0 until 4).map { k -> (r + dr * k) to (c + dc * k) }
                if (cells.all { (rr, cc) -> rr in 0 until ROWS && cc in 0 until COLS && at(b, rr, cc) == ch }) return cells.map { (rr, cc) -> rr * COLS + cc }
            }
        }
        return null
    }
    fun result(b: String): Int? { winCells(b)?.let { return if (b[it[0]] == 'R') 0 else 1 }; return if ('.' !in b) -1 else null }
}

/**
 * Tavla (backgammon), règles classiques :
 *  - 24 cases (indices 0 à 23). Le joueur 0 avance de 23 vers 0 et sort ses dames sous 0 ; le joueur 1 avance de 0 vers 23 et sort au-delà de 23.
 *  - points[i] > 0 : dames du joueur 0 ; < 0 : dames du joueur 1.
 *  - Une dame touchée va sur la barre et doit rentrer avant tout autre coup.
 *  - On joue le plus de dés possible ; si un seul dé peut être joué, le plus fort quand c'est possible. Un double se joue 4 fois.
 */
data class TavlaState(val points: IntArray, val bar: IntArray, val off: IntArray) {
    fun copy2() = TavlaState(points.copyOf(), bar.copyOf(), off.copyOf())
    companion object {
        fun start(): TavlaState {
            val p = IntArray(24)
            p[23] = 2; p[12] = 5; p[7] = 3; p[5] = 5      // joueur 0
            p[0] = -2; p[11] = -5; p[16] = -3; p[18] = -5 // joueur 1
            return TavlaState(p, IntArray(2), IntArray(2))
        }
    }
}

/** Un déplacement : de (−1 = barre) vers (−2 = sortie). */
data class TMove(val from: Int, val to: Int, val die: Int)

object Tavla {
    const val BAR = -1; const val OFF = -2
    private fun mine(s: TavlaState, i: Int, p: Int) = if (p == 0) s.points[i] > 0 else s.points[i] < 0
    private fun count(s: TavlaState, i: Int, p: Int) = if (p == 0) maxOf(0, s.points[i]) else maxOf(0, -s.points[i])
    private fun opp(s: TavlaState, i: Int, p: Int) = if (p == 0) maxOf(0, -s.points[i]) else maxOf(0, s.points[i])
    /** Toutes les dames du joueur sont dans son jan intérieur (cases 0-5 pour le joueur 0, 18-23 pour le joueur 1). */
    fun allHome(s: TavlaState, p: Int): Boolean {
        if (s.bar[p] > 0) return false
        val outside = if (p == 0) (6..23) else (0..17)
        return outside.none { mine(s, it, p) }
    }

    /** Coups simples possibles avec un dé. */
    fun singleMoves(s: TavlaState, p: Int, d: Int): List<TMove> {
        val out = ArrayList<TMove>()
        if (s.bar[p] > 0) {
            val to = if (p == 0) 24 - d else d - 1
            if (opp(s, to, p) < 2) out.add(TMove(BAR, to, d))
            return out
        }
        val home = allHome(s, p)
        for (i in 0 until 24) {
            if (!mine(s, i, p)) continue
            val to = if (p == 0) i - d else i + d
            if (to in 0..23) { if (opp(s, to, p) < 2) out.add(TMove(i, to, d)) }
            else if (home) {
                val exact = if (p == 0) to == -1 else to == 24
                // Dé trop fort : on peut sortir la dame la plus éloignée seulement s'il n'y en a pas de plus loin encore.
                val farther = if (p == 0) (i + 1..5).any { mine(s, it, p) } else (18 until i).any { mine(s, it, p) }
                if (exact || !farther) out.add(TMove(i, OFF, d))
            }
        }
        return out
    }

    fun apply(s0: TavlaState, p: Int, m: TMove): TavlaState {
        val s = s0.copy2()
        val sign = if (p == 0) 1 else -1
        if (m.from == BAR) s.bar[p]-- else s.points[m.from] -= sign
        if (m.to == OFF) s.off[p]++
        else {
            if (opp(s, m.to, p) == 1) { s.points[m.to] = 0; s.bar[1 - p]++ }
            s.points[m.to] += sign
        }
        return s
    }

    /** Dés à jouer pour un lancer (un double se joue 4 fois). */
    fun diceList(d1: Int, d2: Int): List<Int> = if (d1 == d2) List(4) { d1 } else listOf(d1, d2)

    /** Toutes les suites de coups permises par les règles pour ce lancer. */
    fun legalSequences(s: TavlaState, p: Int, d1: Int, d2: Int): List<List<TMove>> {
        val all = ArrayList<List<TMove>>()
        fun dfs(st: TavlaState, left: List<Int>, seq: List<TMove>) {
            var moved = false
            for (d in left.distinct()) {
                for (m in singleMoves(st, p, d)) {
                    moved = true
                    val rest = left.toMutableList().also { it.remove(d) }
                    dfs(apply(st, p, m), rest, seq + m)
                }
            }
            if (!moved) all.add(seq)
        }
        dfs(s, diceList(d1, d2), emptyList())
        val max = all.maxOfOrNull { it.size } ?: 0
        var best = all.filter { it.size == max }
        // Un seul dé jouable (lancer non double) : le plus fort s'il peut être joué.
        if (max == 1 && d1 != d2) {
            val hi = maxOf(d1, d2)
            if (best.any { it[0].die == hi }) best = best.filter { it[0].die == hi }
        }
        return best.distinct()
    }

    fun winner(s: TavlaState): Int? = when { s.off[0] >= 15 -> 0; s.off[1] >= 15 -> 1; else -> null }

    /** Texte compact d'une suite de coups : « 23-20,12-OFF,B-21 ». */
    fun encode(seq: List<TMove>) = seq.joinToString(",") { "${if (it.from == BAR) "B" else it.from}-${if (it.to == OFF) "O" else it.to}-${it.die}" }
    fun decode(t: String): List<TMove>? = try {
        if (t.isBlank()) emptyList() else t.split(",").map { x -> val (a, b, d) = x.split("-"); TMove(if (a == "B") BAR else a.toInt(), if (b == "O") OFF else b.toInt(), d.toInt()) }
    } catch (e: Exception) { null }

    fun encodeState(s: TavlaState) = s.points.joinToString(",") + "|" + s.bar.joinToString(",") + "|" + s.off.joinToString(",")
    fun decodeState(t: String): TavlaState { val (a, b, c) = t.split("|"); return TavlaState(a.split(",").map { it.toInt() }.toIntArray(), b.split(",").map { it.toInt() }.toIntArray(), c.split(",").map { it.toInt() }.toIntArray()) }

    /**
     * Dés équitables sans arbitre : chaque joueur choisit un secret ; celui qui invite s'y engage d'abord (empreinte),
     * l'autre donne le sien, puis le premier révèle le sien. Le lancer n° k vient des deux secrets : personne ne l'a choisi.
     */
    fun dice(secretA: ByteArray, secretB: ByteArray, gameId: String, k: Int): Pair<Int, Int> {
        val out = IntArray(2); var n = 0; var round = 0
        while (n < 2) {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            md.update(secretA); md.update(secretB); md.update("$gameId|$k|$round".toByteArray())
            for (b in md.digest()) { val v = b.toInt() and 0xff; if (v < 252 && n < 2) out[n++] = v % 6 + 1 }
            round++
        }
        return out[0] to out[1]
    }
}
