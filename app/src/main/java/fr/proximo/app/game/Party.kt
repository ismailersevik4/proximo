package fr.proximo.app.game

import org.json.JSONArray
import org.json.JSONObject

/**
 * Loup-Garou : le téléphone fait le meneur. Les rôles viennent de la graine commune ; chaque téléphone ne montre
 * à son joueur que son propre rôle (et aux loups, qui sont les autres loups).
 * Les actions d'une phase arrivent dans n'importe quel ordre ; la phase se termine quand tout le monde a agi,
 * et le résultat ne dépend pas de l'ordre d'arrivée.
 * Actions : nuit — « k<cible> » (loup), « s<cible> » (voyante) ; jour — « v<cible> » (vote, −1 = personne).
 */
object LoupGarou : Engine("loup", "Loup-Garou", "🐺", 4, 10, "4 à 10 joueurs · le téléphone fait le meneur") {
    override val ordered = false
    override val rules = "Chacun reçoit un rôle secret : loup-garou, voyante ou villageois. La nuit, les loups choisissent une victime et la voyante découvre le rôle d'un joueur. Le jour, tout le monde discute (de vive voix ou dans le groupe) puis vote pour éliminer un suspect ; en cas d'égalité, personne n'est éliminé. Les villageois gagnent quand il n'y a plus de loup ; les loups gagnent quand ils sont aussi nombreux que les autres."

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject {
        val wolves = if (n >= 7) 2 else 1
        val roles = Rng(seed, "loup").shuffle(List(wolves) { "loup" } + listOf("voyante") + List(n - wolves - 1) { "villageois" })
        val alive = JSONArray(); repeat(n) { alive.put(true) }
        return JSONObject().put("n", n).put("roles", roles.jsonS()).put("alive", alive).put("ph", "night").put("round", 1)
            .put("votes", JSONObject()).put("seen", JSONObject()).put("log", JSONArray()).put("tu", -1)
    }

    override fun phase(s: JSONObject): Int = s.optInt("round") * 2 + if (s.optString("ph") == "day") 1 else 0
    override fun actionKey(p: Int, m: String): String? = if (m.length >= 2 && m[0] in "ksv") "${m[0]}:$p" else null

    fun role(s: JSONObject, p: Int): String = s.getJSONArray("roles").getString(p)
    fun alive(s: JSONObject, p: Int): Boolean = s.getJSONArray("alive").getBoolean(p)
    /** Joueurs dont on attend encore une action dans cette phase. */
    fun waiting(s: JSONObject): List<Int> {
        val n = s.getInt("n"); val votes = s.getJSONObject("votes")
        return (0 until n).filter { p ->
            alive(s, p) && when {
                s.getString("ph") == "day" -> !votes.has("v$p")
                role(s, p) == "loup" -> !votes.has("k$p")
                role(s, p) == "voyante" -> !votes.has("s$p")
                else -> false
            }
        }
    }

    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || m.length < 2) return null
        val n = s.getInt("n"); if (p !in 0 until n || !alive(s, p)) return null
        val t = m.drop(1).toIntOrNull() ?: return null
        val night = s.getString("ph") == "night"
        val key = "${m[0]}$p"
        if (s.getJSONObject("votes").has(key)) return null
        when (m[0]) {
            'k' -> if (!night || role(s, p) != "loup" || t !in 0 until n || !alive(s, t) || role(s, t) == "loup") return null
            's' -> if (!night || role(s, p) != "voyante" || t !in 0 until n || !alive(s, t) || t == p) return null
            'v' -> if (night || (t != -1 && (t !in 0 until n || !alive(s, t)))) return null
            else -> return null
        }
        val o = copy(s); o.getJSONObject("votes").put(key, t)
        if (m[0] == 's') o.getJSONObject("seen").put("${s.getInt("round")}", t)
        return if (waiting(o).isNotEmpty()) o else tally(o)
    }

    /** Tout le monde a agi : on dépouille. Le résultat ne dépend que des votes, pas de leur ordre d'arrivée. */
    private fun tally(o: JSONObject): JSONObject {
        val n = o.getInt("n"); val night = o.getString("ph") == "night"
        val votes = o.getJSONObject("votes"); val tally = IntArray(n)
        // Un vote contre un joueur écarté entre-temps ne compte plus.
        for (k in votes.keys()) if (k[0] == (if (night) 'k' else 'v')) { val x = votes.getInt(k); if (x in 0 until n && alive(o, x)) tally[x]++ }
        val max = tally.max(); val top = (0 until n).filter { tally[it] == max && max > 0 }
        val log = o.getJSONArray("log"); val round = o.getInt("round")
        // Nuit : en cas de désaccord entre loups, la victime est le premier des plus visés. Jour : égalité = personne.
        val out = if (night) top.firstOrNull() else top.singleOrNull()
        if (out != null) o.getJSONArray("alive").put(out, false)
        // Journal : « N:manche:victime » ou « D:manche:éliminé:rôle » (−1 = personne).
        log.put(if (night) "N:$round:${out ?: -1}" else "D:$round:${out ?: -1}:${out?.let { role(o, it) } ?: ""}")
        o.put("votes", JSONObject()).put("lastOut", out ?: -1)
        return victory(o) ?: if (night) o.put("ph", "day") else o.put("ph", "night").put("round", round + 1)
    }

    /** Fin de partie si un camp a gagné, sinon null. */
    private fun victory(o: JSONObject): JSONObject? {
        val n = o.getInt("n")
        val wolves = (0 until n).count { alive(o, it) && role(o, it) == "loup" }; val others = (0 until n).count { alive(o, it) && role(o, it) != "loup" }
        return when {
            wolves == 0 -> winList(o, (0 until n).filter { role(o, it) != "loup" }).put("why", "Les villageois ont gagné")
            wolves >= others -> winList(o, (0 until n).filter { role(o, it) == "loup" }).put("why", "Les loups-garous ont gagné")
            else -> null
        }
    }

    /**
     * Un joueur absent est écarté par celui qui a lancé la partie : il compte comme éliminé (journal « K:manche:joueur:rôle »).
     * On regarde ensuite si un camp a gagné, puis si la phase peut se terminer sans lui. Null si rien ne change.
     */
    fun kick(s: JSONObject, p: Int): JSONObject? {
        if (over(s) || p !in 0 until s.getInt("n") || !alive(s, p)) return null
        val o = copy(s); o.getJSONArray("alive").put(p, false)
        o.getJSONArray("log").put("K:${s.getInt("round")}:$p:${role(s, p)}")
        victory(o)?.let { return it }
        return if (waiting(o).isNotEmpty()) o else tally(o)
    }
}

/**
 * Dessin à faire deviner : à tour de rôle, un joueur dessine un mot et les autres écrivent leurs propositions.
 * Le téléphone du dessinateur fait l'arbitre de sa manche : il la termine au premier bon mot, ou au bout du temps.
 * Actions (dans n'importe quel ordre) : « d<id>|<trait> », « c<id> » (effacer), « g<id>|<proposition> », « e<gagnant> » (fin de manche, −1 = temps écoulé).
 * Un trait : couleur puis points en millièmes de la zone de dessin — « 0;120,300;130,310 ».
 */
object Dessin : Engine("dessin", "Dessin", "🎨", 2, 8, "2 à 8 joueurs · à portée, en direct") {
    override val ordered = false
    override val rules = "À tour de rôle, un joueur reçoit un mot et le dessine ; les autres écrivent ce qu'ils pensent reconnaître. Le premier qui trouve gagne 2 points, le dessinateur 1 point. 90 secondes par dessin, deux dessins par joueur. Interdit d'écrire le mot ou des lettres ! À jouer à portée (les traits partent en direct)."
    const val SECONDS = 90
    val WORDS = listOf("maison", "soleil", "chat", "chien", "arbre", "voiture", "vélo", "bateau", "avion", "fleur", "poisson", "oiseau", "lune", "étoile", "montagne", "pomme", "banane", "gâteau", "chapeau", "lunettes",
        "parapluie", "téléphone", "livre", "clé", "porte", "fenêtre", "chaise", "table", "lit", "lampe", "horloge", "ballon", "guitare", "tambour", "escargot", "papillon", "éléphant", "girafe", "serpent", "tortue",
        "lapin", "cheval", "vache", "mouton", "poule", "canard", "araignée", "abeille", "pont", "château", "tente", "feu", "bougie", "pluie", "nuage", "arc-en-ciel", "bonhomme de neige", "sapin", "cadeau", "couronne",
        "fusée", "robot", "train", "camion", "tracteur", "ambulance", "échelle", "marteau", "ciseaux", "crayon", "pinceau", "sac à dos", "chaussure", "chaussette", "gant", "écharpe", "pantalon", "robe", "montre", "bague",
        "pizza", "fromage", "pain", "œuf", "carotte", "tomate", "citron", "fraise", "raisin", "glace", "tasse", "bouteille", "fourchette", "cuillère", "casserole", "robinet", "baignoire", "brosse à dents", "savon", "miroir",
        "cœur", "main", "pied", "œil", "nez", "bouche", "oreille", "dent", "moustache", "squelette", "fantôme", "pirate", "roi", "pompier", "docteur", "jardinier", "pêcheur", "cerf-volant", "toboggan", "balançoire")

    fun rounds(n: Int) = minOf(n * 2, 16)
    fun wordOf(seed: Long, round: Int): String = Rng(seed, "mots").shuffle(WORDS)[round % WORDS.size]
    /** Comparaison sans accents, sans majuscules, sans espaces ni tirets. */
    fun norm(t: String): String = java.text.Normalizer.normalize(t.lowercase().replace("œ", "oe"), java.text.Normalizer.Form.NFD).filter { it in 'a'..'z' }

    override fun init(n: Int, seed: Long, params: JSONObject): JSONObject {
        val sc = JSONArray(); repeat(n) { sc.put(0) }
        return JSONObject().put("n", n).put("seed", seed).put("round", 0).put("sc", sc).put("strokes", JSONObject()).put("guesses", JSONArray()).put("tu", -1)
    }
    fun drawer(s: JSONObject) = s.getInt("round") % s.getInt("n")
    fun word(s: JSONObject) = wordOf(s.getLong("seed"), s.getInt("round"))

    override fun phase(s: JSONObject): Int = s.optInt("round")
    override fun actionKey(p: Int, m: String): String? = when (m.firstOrNull()) {
        'd', 'c', 'g' -> m.substringBefore('|').takeIf { it.length in 2..14 }?.let { "$it:$p" }
        'e' -> "e"
        else -> null
    }

    override fun apply(s: JSONObject, p: Int, m: String): JSONObject? {
        if (over(s) || m.isEmpty()) return null
        val n = s.getInt("n"); if (p !in 0 until n) return null
        val dr = drawer(s); val o = copy(s)
        when (m[0]) {
            'd' -> { if (p != dr) return null
                val id = m.substring(1).substringBefore('|'); val data = m.substringAfter('|', "")
                if (id.isEmpty() || data.length !in 3..6000 || !Regex("^[0-7](;\\d{1,3},\\d{1,3})+$").matches(data)) return null
                val st = o.getJSONObject("strokes"); if (st.length() >= 400) return null
                // Trait plus ancien que le dernier « Tout effacer » (arrivé en retard) : ignoré.
                if (id.padStart(8, '0') <= s.optString("clr")) return null
                st.put(id.padStart(8, '0'), data); return o }
            'c' -> { if (p != dr) return null
                // L'effacement garde son numéro comme seuil : seuls les traits plus anciens partent, même s'il arrive en retard.
                val clr = maxOf(m.substring(1).substringBefore('|').padStart(8, '0'), s.optString("clr"))
                val st = o.getJSONObject("strokes"); st.keys().asSequence().toList().forEach { k -> if (k <= clr) st.remove(k) }
                return o.put("clr", clr) }
            'g' -> { if (p == dr) return null
                val text = m.substringAfter('|', "").trim().take(40); if (text.isEmpty()) return null
                val g = o.getJSONArray("guesses"); if (g.length() >= 80) return null
                g.put(JSONObject().put("p", p).put("t", text)); return o }
            'e' -> { if (p != dr) return null
                val w = m.drop(1).toIntOrNull() ?: return null
                if (w != -1 && (w !in 0 until n || w == dr)) return null
                val sc = o.getJSONArray("sc"); if (w >= 0) { sc.put(w, sc.getInt(w) + 2); sc.put(dr, sc.getInt(dr) + 1) }
                val round = s.getInt("round") + 1
                o.put("lastWord", word(s)).put("lastWinner", w).put("round", round).put("strokes", JSONObject()).put("guesses", JSONArray()); o.remove("clr")
                if (round >= rounds(n)) { val l = sc.ints(); val best = l.max(); return winList(o, l.indices.filter { l[it] == best }) }
                return o }
            else -> return null
        }
    }

    /** Le dessinateur termine sa manche dès qu'une proposition est la bonne. */
    override fun auto(s: JSONObject, me: Int, secret: ByteArray, extra: String): String? {
        if (over(s) || me != drawer(s)) return null
        val w = norm(word(s)); val g = s.getJSONArray("guesses")
        for (i in 0 until g.length()) if (norm(g.getJSONObject(i).getString("t")) == w) return "e${g.getJSONObject(i).getInt("p")}"
        return null
    }
}
