package fr.proximo.app.game

import org.json.JSONArray
import org.json.JSONObject

/**
 * Un jeu à plusieurs de la « deuxième génération » (salon commun) : ses règles, sans rien d'Android.
 * L'état est un objet JSON ; chaque téléphone applique les mêmes coups dans le même ordre et arrive au même état.
 *  - « tu » : index du joueur attendu (−1 : plusieurs joueurs peuvent agir, voir [ordered]).
 *  - « win » : présent quand la partie est finie — liste des gagnants (vide = égalité).
 */
abstract class Engine(val type: String, val label: String, val emoji: String, val min: Int, val max: Int, val about: String) {
    /** Coups numérotés, un joueur à la fois. Faux : actions simultanées (votes…), identifiées par leur clé. */
    open val ordered: Boolean = true
    /** Les secrets des joueurs sont révélés au départ et donnent la graine commune (dés, cartes). Faux : gardés jusqu'à la fin (grille cachée, mot caché). */
    open val seedAtStart: Boolean = true
    /** Règles en quelques lignes, affichées dans la partie. */
    abstract val rules: String

    abstract fun init(n: Int, seed: Long, params: JSONObject): JSONObject
    /** Applique le coup du joueur p à une copie de l'état ; null si le coup n'est pas permis. */
    abstract fun apply(s: JSONObject, p: Int, m: String): JSONObject?
    fun turn(s: JSONObject): Int = s.optInt("tu", -1)
    fun over(s: JSONObject): Boolean = s.has("win")
    fun winners(s: JSONObject): List<Int> = s.optJSONArray("win")?.let { a -> (0 until a.length()).map { a.getInt(it) } } ?: emptyList()

    /** Coup que mon téléphone doit jouer tout seul (réponse à un tir, à une lettre…), ou null. */
    open fun auto(s: JSONObject, me: Int, secret: ByteArray, extra: String): String? = null
    /** À la fin : le secret révélé par le joueur p est-il cohérent avec tout ce qu'il a répondu ? */
    open fun verify(s: JSONObject, p: Int, secret: ByteArray, extra: String): Boolean = true
    /** Jeux à actions simultanées : numéro de la phase en cours (il ne fait que monter). Une action porte la phase de son auteur. */
    open fun phase(s: JSONObject): Int = 0
    /** Clé d'une action simultanée dans sa phase (pour ne pas l'appliquer deux fois) ; null si elle est mal formée. */
    open fun actionKey(p: Int, m: String): String? = null

    protected fun copy(s: JSONObject) = JSONObject(s.toString())
    protected fun win(s: JSONObject, vararg w: Int): JSONObject { val a = JSONArray(); w.forEach { a.put(it) }; return s.put("win", a).put("tu", -1) }
    protected fun winList(s: JSONObject, w: List<Int>): JSONObject { val a = JSONArray(); w.forEach { a.put(it) }; return s.put("win", a).put("tu", -1) }
}

fun JSONArray.ints(): MutableList<Int> = MutableList(length()) { getInt(it) }
fun JSONArray.strings(): MutableList<String> = MutableList(length()) { getString(it) }
fun List<Int>.json(): JSONArray = JSONArray().also { a -> forEach { a.put(it) } }
fun List<String>.jsonS(): JSONArray = JSONArray().also { a -> forEach { a.put(it) } }

/** Tirage reproductible : la même graine donne la même suite sur tous les téléphones. */
class Rng(seed: Long, salt: String = "") {
    private val r = java.util.Random(seed xor salt.hashCode().toLong() * 0x9E3779B97F4A7C15uL.toLong())
    fun int(n: Int) = r.nextInt(n)
    fun <T> shuffle(l: List<T>): MutableList<T> { val o = l.toMutableList(); for (i in o.size - 1 downTo 1) { val j = r.nextInt(i + 1); val t = o[i]; o[i] = o[j]; o[j] = t }; return o }
}

object Engines {
    val ALL: List<Engine> by lazy { listOf(Chess, Draughts, Battleship, Ludo, Memory, Pendu, Okey, Couleurs, Belote, LoupGarou, Dessin) }
    fun of(type: String): Engine? = ALL.firstOrNull { it.type == type }
}
