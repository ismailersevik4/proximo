package fr.proximo.app.game

import org.json.JSONArray
import org.json.JSONObject

/**
 * Bataille navale : grille 10 × 10, flotte de 5 bateaux (5, 4, 3, 3 et 2 cases).
 * La flotte de chacun vient de son secret, engagé au départ (empreinte) : personne ne peut la déplacer en cours de partie.
 * À chaque tir, le téléphone visé répond tout seul (à l'eau, touché, coulé). À la fin, les secrets sont montrés
 * et chaque téléphone vérifie que toutes les réponses de l'autre étaient vraies.
 */
object Battleship : Engine("bataille", "Bataille navale", "🚢", 2, 2, "À deux · grilles cachées, vérifiées à la fin") {
    override val seedAtStart = false
    override val rules = "Chacun a 5 bateaux (5, 4, 3, 3 et 2 cases) placés au hasard sur une grille 10 × 10. À tour de rôle, on tire sur une case : à l'eau, touché ou coulé. Le premier qui coule toute la flotte adverse gagne. Les grilles sont scellées au départ et vérifiées à la fin : impossible de déplacer un bateau."
    val SHIPS = listOf(5, 4, 3, 3, 2)
    const val CELLS = 17

    /** La flotte d'un joueur, tirée de son secret : une liste de cases par bateau. */
    fun fleet(secret: ByteArray): List<List<Int>> {
        var seed = 0L; for (b in secret.take(8)) seed = (seed shl 8) or (b.toLong() and 0xff)
        val r = java.util.Random(seed)
        val used = HashSet<Int>(); val out = ArrayList<List<Int>>()
        for (len in SHIPS) while (true) {
            val horiz = r.nextBoolean(); val row = r.nextInt(if (horiz) 10 else 11 - len); val col = r.nextInt(if (horiz) 11 - len else 10)
            val cells = (0 until len).map { if (horiz) row * 10 + col + it else (row + it) * 10 + col }
            if (cells.none { it in used }) { used.addAll(cells); out.add(cells); break }
        }
        return out
    }

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject =
        JSONObject().put("tu", 0).put("ph", "shot").put("g", JSONArray().put(".".repeat(100)).put(".".repeat(100))).put("hits", JSONArray().put(0).put(0))

    /** g[p] = ce que le joueur p sait de la grille adverse : « . » inconnu, « o » à l'eau, « x » touché, « s » coulé. */
    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || turn(s) != p || m.isEmpty()) return null
        val o = copy(s)
        if (s.getString("ph") == "shot") {
            if (m[0] != 's') return null
            val i = m.drop(1).toIntOrNull() ?: return null
            if (i !in 0..99 || s.getJSONArray("g").getString(p)[i] != '.') return null
            return o.put("ph", "ans").put("pend", i).put("tu", 1 - p)
        }
        if (m[0] != 'a') return null
        val shooter = 1 - p; val i = s.getInt("pend")
        val g = s.getJSONArray("g").getString(shooter).toCharArray()
        var hits = s.getJSONArray("hits").getInt(shooter)
        when (m.getOrNull(1)) {
            'o' -> g[i] = 'o'
            'x' -> { g[i] = 'x'; hits++ }
            'k' -> {
                val cells = m.drop(2).split(".").mapNotNull { it.toIntOrNull() }
                if (i !in cells || cells.size !in 2..5 || cells.any { it !in 0..99 } || cells.any { it != i && g[it] != 'x' }) return null
                for (c in cells) g[c] = 's'; hits++
            }
            else -> return null
        }
        o.getJSONArray("g").put(shooter, String(g)); o.getJSONArray("hits").put(shooter, hits)
        o.put("ph", "shot").put("tu", p).put("lastShot", i).put("lastRes", m.take(2))
        return if (hits >= CELLS) win(o, shooter) else o
    }

    override fun auto(s: JSONObject, me: Int, secret: ByteArray, extra: String): String? {
        if (over(s) || s.optString("ph") != "ans" || turn(s) != me) return null
        val i = s.getInt("pend")
        val ship = fleet(secret).firstOrNull { i in it } ?: return "ao"
        val seen = s.getJSONArray("g").getString(1 - me)
        return if (ship.all { it == i || seen[it] == 'x' }) "ak" + ship.joinToString(".") else "ax"
    }

    /** Toutes les réponses données par p correspondent-elles à sa flotte ? */
    override fun verify(s: JSONObject, p: Int, secret: ByteArray, extra: String): Boolean {
        val cells = fleet(secret).flatten().toSet()
        val seen = s.getJSONArray("g").getString(1 - p)
        return seen.indices.all { i -> when (seen[i]) { 'o' -> i !in cells; 'x', 's' -> i in cells; else -> true } }
    }
}

/**
 * Petits chevaux : 2 à 4 joueurs, 4 chevaux chacun, un dé. Les dés viennent de la graine commune (personne ne les choisit).
 * Position d'un cheval : −1 à l'écurie, 0 à 55 sur le tour (0 = sa case de départ), 56 à 61 dans son escalier, 61 = arrivé.
 * Coup : « h0 » à « h3 » (le cheval à avancer) ou « p » (passer, seulement si aucun cheval ne peut bouger).
 */
object Ludo : Engine("chevaux", "Petits chevaux", "🐴", 2, 4, "2 à 4 joueurs · dés équitables") {
    override val rules = "Il faut un 6 pour sortir un cheval de l'écurie. On avance du nombre de cases du dé ; tomber sur un cheval adverse le renvoie à l'écurie. Deux chevaux de la même couleur ne peuvent pas être sur la même case. Après un tour complet, le cheval monte son escalier de 6 marches (sans dépasser la dernière). Un 6 fait rejouer. Le premier qui amène ses 4 chevaux en haut gagne."
    const val RING = 56; const val END = 61
    fun startOf(p: Int, n: Int): Int = if (n == 2) p * 28 else p * 14
    fun square(p: Int, n: Int, pos: Int) = (startOf(p, n) + pos) % RING
    fun die(seed: Long, k: Int): Int = Rng(seed, "de$k").int(6) + 1

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject {
        val pos = JSONArray(); repeat(n) { pos.put(listOf(-1, -1, -1, -1).json()) }
        return JSONObject().put("n", n).put("seed", seed).put("pos", pos).put("tu", 0).put("k", 0).put("die", die(seed, 0))
    }

    private fun positions(s: JSONObject) = (0 until s.getInt("n")).map { s.getJSONArray("pos").getJSONArray(it).ints() }

    /** Chevaux du joueur p qui peuvent bouger avec ce dé. */
    fun movable(s: JSONObject, p: Int): List<Int> {
        val d = s.getInt("die"); val mine = positions(s)[p]
        return (0..3).filter { h ->
            val cur = mine[h]
            val np = if (cur == -1) (if (d == 6) 0 else return@filter false) else cur + d
            np <= END && cur != END && (np == END || mine.indices.none { it != h && mine[it] == np })
        }
    }

    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || turn(s) != p) return null
        val n = s.getInt("n"); val d = s.getInt("die"); val can = movable(s, p)
        val o = copy(s)
        if (m == "p") { if (can.isNotEmpty()) return null }
        else {
            val h = m.removePrefix("h").toIntOrNull() ?: return null
            if (!m.startsWith("h") || h !in can) return null
            val all = positions(s)
            val np = if (all[p][h] == -1) 0 else all[p][h] + d
            all[p][h] = np
            if (np < RING) for (q in 0 until n) if (q != p) for (x in 0..3) if (all[q][x] in 0 until RING && square(q, n, all[q][x]) == square(p, n, np)) { all[q][x] = -1; o.put("hit", q) }
            val pos = JSONArray(); all.forEach { pos.put(it.json()) }; o.put("pos", pos)
            if (all[p].all { it == END }) return win(o, p)
        }
        val k = s.getInt("k") + 1
        o.put("k", k).put("die", die(s.getLong("seed"), k)).put("lastDie", d).put("lastBy", p).put("tu", if (d == 6) p else (p + 1) % n)
        return o
    }
}

/** Memory : paires à retrouver, 2 à 4 joueurs. Les cartes sont mélangées avec la graine commune. Coup : « a,b » (deux cartes). */
object Memory : Engine("memory", "Memory", "🧠", 2, 4, "2 à 4 joueurs · pour les enfants aussi") {
    override val rules = "20 cartes retournées, 10 paires. À ton tour, retourne deux cartes : si elles sont pareilles, tu gagnes la paire et tu rejoues ; sinon c'est au suivant. Celui qui a le plus de paires gagne."
    val SYMBOLS = listOf("🐶", "🐱", "🦊", "🐻", "🐼", "🦁", "🐸", "🐵", "🐔", "🐙", "🦋", "🐢")
    const val PAIRS = 10

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject {
        val cards = Rng(seed, "memory").shuffle((0 until PAIRS).flatMap { listOf(it, it) })
        val sc = JSONArray(); repeat(n) { sc.put(0) }
        return JSONObject().put("n", n).put("c", cards.json()).put("f", "0".repeat(PAIRS * 2)).put("sc", sc).put("tu", 0)
    }

    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || turn(s) != p) return null
        val parts = m.split(","); if (parts.size != 2) return null
        val a = parts[0].toIntOrNull() ?: return null; val b = parts[1].toIntOrNull() ?: return null
        val found = s.getString("f"); val cards = s.getJSONArray("c").ints()
        if (a == b || a !in cards.indices || b !in cards.indices || found[a] == '1' || found[b] == '1') return null
        val o = copy(s).put("la", a).put("lb", b).put("lp", p)
        if (cards[a] == cards[b]) {
            val f = found.toCharArray(); f[a] = '1'; f[b] = '1'; o.put("f", String(f))
            val sc = o.getJSONArray("sc"); sc.put(p, sc.getInt(p) + 1)
            if ('0' !in String(f)) { val l = sc.ints(); val best = l.max(); return winList(o, l.indices.filter { l[it] == best }) }
        } else o.put("tu", (p + 1) % s.getInt("n"))
        return o
    }
}

/**
 * Pendu : celui qui invite (joueur 0) choisit un mot, les autres proposent des lettres à tour de rôle.
 * Le mot est scellé au départ (empreinte) ; son téléphone répond tout seul à chaque lettre ; à la fin le mot est montré et vérifié.
 * Coups : « lA » (lettre proposée) ; réponse automatique « r2.5 » (positions) ou « r » (absente).
 */
object Pendu : Engine("pendu", "Pendu", "🔤", 2, 6, "2 à 6 joueurs · un mot à deviner") {
    override val seedAtStart = false
    override val rules = "Celui qui lance la partie choisit un mot. Les autres proposent une lettre chacun leur tour. 7 erreurs et c'est perdu ; si le mot est trouvé avant, ceux qui devinent ont gagné. Le mot est scellé au départ et montré à la fin."
    const val MAX_WRONG = 7

    /** Mot en majuscules sans accents (lettres seulement, 3 à 16) ; null s'il ne convient pas. */
    fun clean(w: String): String? {
        val t = w.trim()
        if (t.any { !(it.isLetter() || it == '-' || it == ' ' || it == '\'') }) return null
        // « œ » et « æ » n'ont pas de forme décomposée : sans cela « cœur » deviendrait « CUR ».
        val n = java.text.Normalizer.normalize(t.replace("œ", "oe").replace("Œ", "OE").replace("æ", "ae").replace("Æ", "AE"), java.text.Normalizer.Form.NFD).uppercase().filter { it in 'A'..'Z' }
        if (n.length != t.count { it.isLetter() } + t.count { it in "œŒæÆ" }) return null // une lettre inconnue (ø, ł…) : mot refusé
        return n.takeIf { it.length in 3..16 }
    }
    fun commit(word: String, secret: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(word.toByteArray() + secret).joinToString("") { "%02x".format(it) }

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject =
        JSONObject().put("n", n).put("len", params.optInt("len").coerceIn(3, 16)).put("hw", params.optString("hw")).put("mask", "_".repeat(params.optInt("len").coerceIn(3, 16)))
            .put("tried", "").put("wrong", 0).put("ph", "guess").put("g", 1).put("tu", 1)

    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || turn(s) != p || m.isEmpty()) return null
        val n = s.getInt("n"); val o = copy(s)
        if (s.getString("ph") == "guess") {
            if (m.length != 2 || m[0] != 'l' || m[1] !in 'A'..'Z' || m[1] in s.getString("tried")) return null
            return o.put("ph", "ans").put("pl", m[1].toString()).put("tried", s.getString("tried") + m[1]).put("tu", 0)
        }
        if (p != 0 || m[0] != 'r') return null
        val letter = s.getString("pl")[0]; val mask = s.getString("mask").toCharArray()
        val pos = if (m.length == 1) emptyList() else m.drop(1).split(".").map { it.toIntOrNull() ?: return null }
        if (pos.any { it !in mask.indices || mask[it] != '_' } || pos.distinct().size != pos.size) return null
        for (i in pos) mask[i] = letter
        val wrong = s.getInt("wrong") + if (pos.isEmpty()) 1 else 0
        val g = s.getInt("g"); val next = if (g + 1 >= n) 1 else g + 1
        o.put("mask", String(mask)).put("wrong", wrong).put("ph", "guess").put("g", next).put("tu", next).put("lastOk", pos.isNotEmpty())
        return when {
            '_' !in String(mask) -> winList(o, (1 until n).toList())
            wrong >= MAX_WRONG -> win(o, 0)
            else -> o
        }
    }

    override fun auto(s: JSONObject, me: Int, secret: ByteArray, extra: String): String? {
        if (me != 0 || over(s) || s.optString("ph") != "ans") return null
        val letter = s.getString("pl")[0]
        return "r" + extra.indices.filter { extra[it] == letter }.joinToString(".")
    }

    /** Le mot montré à la fin est-il bien celui scellé au départ, et les réponses étaient-elles vraies ? */
    override fun verify(s: JSONObject, p: Int, secret: ByteArray, extra: String): Boolean {
        if (p != 0) return true
        if (extra.length != s.getInt("len") || commit(extra, secret) != s.getString("hw")) return false
        val mask = s.getString("mask"); val tried = s.getString("tried")
        return extra.indices.all { i -> if (mask[i] != '_') mask[i] == extra[i] else extra[i] !in tried.dropLast(if (s.optString("ph") == "ans") 1 else 0) }
    }
}
