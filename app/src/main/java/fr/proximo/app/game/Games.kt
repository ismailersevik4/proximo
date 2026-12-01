package fr.proximo.app.game

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import fr.proximo.app.core.Crypto
import fr.proximo.app.core.Db
import fr.proximo.app.core.Hex
import fr.proximo.app.core.Identity
import fr.proximo.app.msg.Messenger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/** Une partie, telle que gardée sur ce téléphone. */
data class Game(val id: String, val type: String, val chat: String, val o: JSONObject, val updated: Long) {
    val status: String get() = o.optString("st")          // invite, play, over, declined
    val host: String get() = o.optString("host")
    val players: List<String> get() = o.optJSONArray("pl")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
    fun name(id: String): String = o.optJSONObject("nm")?.optString(id)?.takeIf { it.isNotBlank() } ?: "?"
    val turn: Int get() = o.optInt("tu")
    val n: Int get() = o.optInt("n")
    /** Index du gagnant (0/1), −1 égalité, −2 rien. */
    val winner: Int get() = o.optInt("wi", -2)
}

object GameTypes {
    const val MORPION = "morpion"; const val P4 = "p4"; const val TAVLA = "tavla"; const val QUIZ = "quiz"
    fun label(t: String) = when (t) { MORPION -> "Morpion"; P4 -> "Puissance 4"; TAVLA -> "Tavla"; QUIZ -> "Quiz"; else -> "Jeu" }
    fun emoji(t: String) = when (t) { MORPION -> "❌"; P4 -> "🔴"; TAVLA -> "🎲"; QUIZ -> "❓"; else -> "🎮" }
}

/**
 * Les jeux à plusieurs. Chaque action (invitation, coup, score) part comme un message privé ou de groupe
 * (chiffré, relayé de proche en proche, accusé) : on peut jouer à portée, ou à distance au rythme des passages.
 * Les coups sont numérotés et vérifiés avec les règles : un coup faux, en double ou d'un autre joueur est ignoré.
 */
class Games(private val ctx: Context, private val messenger: Messenger) {
    private val tag = "ProximoJeux"
    private val me = Identity.get(ctx)
    private val msgDb = Db.get(ctx)
    private val db = GameDb(ctx)
    val changes get() = db.changes
    val myId: String get() = me.id

    fun games(): List<Game> = db.all().filter { it.status != "declined" }
    fun game(id: String): Game? = db.get(id)
    fun delete(id: String) = db.delete(id)

    // =============== créer et répondre ===============
    /** Invitation à deux (morpion, puissance 4, tavla) avec un contact. */
    fun invite(type: String, contactId: String): String? {
        val c = msgDb.contact(contactId)?.takeIf { it.accepted } ?: return null
        val id = Hex.enc(Crypto.random(12))
        val o = JSONObject().put("st", "invite").put("host", me.id).put("pl", JSONArray().put(me.id).put(c.id))
            .put("nm", JSONObject().put(me.id, me.name).put(c.id, c.name)).put("n", 0).put("tu", 0).put("wi", -2)
        val msg = JSONObject().put("g", id).put("ty", type).put("a", "invite")
        when (type) {
            GameTypes.MORPION -> o.put("b", Morpion.EMPTY)
            GameTypes.P4 -> o.put("b", Puissance4.EMPTY)
            GameTypes.TAVLA -> {
                val secret = Crypto.random(16)
                o.put("sA", Hex.enc(secret)).put("hA", Hex.enc(Crypto.sha256(secret))).put("b", Tavla.encodeState(TavlaState.start()))
                msg.put("hA", Hex.enc(Crypto.sha256(secret)))
            }
            else -> return null
        }
        db.save(Game(id, type, c.id, o, System.currentTimeMillis()))
        send(c.id, msg, "${GameTypes.emoji(type)} ${me.name} t'invite à jouer au ${GameTypes.label(type).lowercase()}")
        return id
    }

    /** Quiz : avec un contact ou dans un groupe ; chacun répond à son rythme, les scores s'affichent pour tous. */
    fun inviteQuiz(chat: String, category: String, count: Int = 10): String? {
        val isGroup = msgDb.contact(chat)?.accepted != true && msgDb.group(chat) != null
        if (!isGroup && msgDb.contact(chat)?.accepted != true) return null
        val id = Hex.enc(Crypto.random(12))
        val seed = java.security.SecureRandom().nextLong()
        val o = JSONObject().put("st", "play").put("host", me.id).put("pl", JSONArray().put(me.id)).put("nm", JSONObject().put(me.id, me.name))
            .put("seed", seed).put("cat", category).put("cnt", count).put("scores", JSONObject()).put("grp", isGroup)
        db.save(Game(id, GameTypes.QUIZ, chat, o, System.currentTimeMillis()))
        send(chat, JSONObject().put("g", id).put("ty", GameTypes.QUIZ).put("a", "invite").put("seed", seed).put("cat", category).put("cnt", count),
            "❓ ${me.name} lance un quiz (${QuizBank.categoryLabel(category)})")
        return id
    }

    fun accept(id: String) {
        val g = game(id) ?: return
        if (g.status != "invite" || g.host == me.id) return
        val o = JSONObject(g.o.toString()).put("st", "play")
        val msg = JSONObject().put("g", id).put("ty", g.type).put("a", "accept")
        if (g.type == GameTypes.TAVLA) { val sB = Crypto.random(16); o.put("sB", Hex.enc(sB)); msg.put("sB", Hex.enc(sB)) }
        db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        send(g.chat, msg, "🎮 Invitation acceptée")
    }
    fun decline(id: String) {
        val g = game(id) ?: return
        db.save(g.copy(o = JSONObject(g.o.toString()).put("st", "declined"), updated = System.currentTimeMillis()))
        send(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "decline"), "🎮 Invitation refusée")
    }
    fun resign(id: String) {
        val g = game(id) ?: return
        if (g.status == "over") return
        val idx = g.players.indexOf(me.id); if (idx < 0) return
        db.save(g.copy(o = JSONObject(g.o.toString()).put("st", "over").put("wi", 1 - idx).put("why", "abandon"), updated = System.currentTimeMillis()))
        send(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "resign"), "🎮 Partie abandonnée")
    }
    /** Revanche : nouvelle invitation au même jeu, avec le même adversaire. */
    fun rematch(id: String): String? { val g = game(id) ?: return null; val other = g.players.firstOrNull { it != me.id } ?: return null; return invite(g.type, other) }

    // =============== jouer ===============
    /** Mon coup : vérifié avec les règles, enregistré, puis envoyé. Rend false s'il n'est pas permis. */
    fun play(id: String, move: String): Boolean {
        val g = game(id) ?: return false
        if (g.status != "play") return false
        val idx = g.players.indexOf(me.id)
        if (idx != g.turn) return false
        val next = applyMove(g, idx, move) ?: return false
        db.save(next)
        val txt = if (next.status == "over") "🎮 Partie terminée" else "🎮 ${me.name} a joué"
        send(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "move").put("n", g.n + 1).put("m", move), txt)
        return true
    }

    /** Quiz : mon score à la fin (envoyé à tous). */
    fun quizDone(id: String, score: Int, total: Int, ms: Long) {
        val g = game(id) ?: return
        val o = JSONObject(g.o.toString())
        o.getJSONObject("scores").put(me.id, JSONObject().put("s", score).put("t", total).put("ms", ms).put("n", me.name))
        db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        send(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "score").put("s", score).put("t", total).put("ms", ms), "❓ ${me.name} a fini le quiz : $score/$total")
    }

    /** Applique un coup au joueur `idx` ; rend la partie suivante ou null si le coup n'est pas permis. */
    private fun applyMove(g: Game, idx: Int, move: String): Game? {
        val o = JSONObject(g.o.toString())
        when (g.type) {
            GameTypes.MORPION -> {
                val b = o.getString("b"); val cell = move.toIntOrNull() ?: return null
                if (!Morpion.legal(b, cell)) return null
                val nb = Morpion.play(b, cell, idx); o.put("b", nb)
                Morpion.result(nb)?.let { o.put("st", "over").put("wi", it) } ?: o.put("tu", 1 - idx)
            }
            GameTypes.P4 -> {
                val b = o.getString("b"); val col = move.toIntOrNull() ?: return null
                if (!Puissance4.legal(b, col)) return null
                val nb = Puissance4.play(b, col, idx); o.put("b", nb)
                Puissance4.result(nb)?.let { o.put("st", "over").put("wi", it) } ?: o.put("tu", 1 - idx)
            }
            GameTypes.TAVLA -> {
                val dice = tavlaDice(g) ?: return null
                val s = Tavla.decodeState(o.getString("b"))
                val seq = Tavla.decode(move) ?: return null
                if (seq !in Tavla.legalSequences(s, idx, dice.first, dice.second)) return null
                var ns = s; for (m in seq) ns = Tavla.apply(ns, idx, m)
                o.put("b", Tavla.encodeState(ns)).put("k", o.optInt("k") + 1).put("last", move)
                Tavla.winner(ns)?.let { o.put("st", "over").put("wi", it) } ?: o.put("tu", 1 - idx)
            }
            else -> return null
        }
        o.put("n", g.n + 1)
        return g.copy(o = o, updated = System.currentTimeMillis())
    }

    /** Dés du tour en cours (null tant que les deux secrets ne sont pas connus). */
    fun tavlaDice(g: Game): Pair<Int, Int>? {
        val a = g.o.optString("sA").takeIf { it.isNotBlank() } ?: return null
        val b = g.o.optString("sB").takeIf { it.isNotBlank() } ?: return null
        return Tavla.dice(Hex.dec(a), Hex.dec(b), g.id, g.o.optInt("k"))
    }

    /** Tavla : qui commence (chacun lance un dé, le plus fort commence ; égalité : on relance). Rend le joueur et le n° de lancer. */
    private fun tavlaOpening(id: String, sA: ByteArray, sB: ByteArray): Pair<Int, Int> {
        var k = 0
        while (true) { val (a, b) = Tavla.dice(sA, sB, id, k); if (a != b) return (if (a > b) 0 else 1) to k; k++ }
    }

    // =============== messages reçus ===============
    fun onMessage(chat: String, from: String, senderName: String, data: ByteArray) {
        try { handle(chat, from, senderName, JSONObject(String(data))) } catch (e: Exception) { Log.w(tag, "message de jeu illisible", e) }
    }

    @Synchronized private fun handle(chat: String, from: String, senderName: String, m: JSONObject) {
        val id = m.optString("g"); val type = m.optString("ty"); val a = m.optString("a")
        if (!Regex("^[0-9a-f]{24}$").matches(id) || from == me.id) return
        val isGroup = msgDb.group(chat) != null && msgDb.contact(chat)?.accepted != true
        // Partie à deux : seulement avec un contact, et dans la discussion avec lui.
        if (!isGroup && (chat != from || msgDb.contact(from)?.accepted != true)) return
        val g = game(id)
        when (a) {
            "invite" -> {
                if (g != null) return
                if (type == GameTypes.QUIZ) {
                    val o = JSONObject().put("st", "play").put("host", from).put("pl", JSONArray().put(from)).put("nm", JSONObject().put(from, senderName).put(me.id, me.name))
                        .put("seed", m.optLong("seed")).put("cat", m.optString("cat")).put("cnt", m.optInt("cnt", 10).coerceIn(3, 20)).put("scores", JSONObject()).put("grp", isGroup)
                    db.save(Game(id, type, chat, o, System.currentTimeMillis()))
                    messenger.notifyGame("❓ $senderName lance un quiz", "${QuizBank.categoryLabel(m.optString("cat"))} · touche pour jouer", id)
                    return
                }
                if (isGroup || type !in setOf(GameTypes.MORPION, GameTypes.P4, GameTypes.TAVLA)) return
                val o = JSONObject().put("st", "invite").put("host", from).put("pl", JSONArray().put(from).put(me.id))
                    .put("nm", JSONObject().put(from, senderName).put(me.id, me.name)).put("n", 0).put("tu", 0).put("wi", -2)
                when (type) {
                    GameTypes.MORPION -> o.put("b", Morpion.EMPTY)
                    GameTypes.P4 -> o.put("b", Puissance4.EMPTY)
                    GameTypes.TAVLA -> { val h = m.optString("hA"); if (!Regex("^[0-9a-f]{64}$").matches(h)) return; o.put("hA", h).put("b", Tavla.encodeState(TavlaState.start())) }
                }
                db.save(Game(id, type, chat, o, System.currentTimeMillis()))
                messenger.notifyGame("${GameTypes.emoji(type)} $senderName t'invite", "Partie de ${GameTypes.label(type).lowercase()} : touche pour accepter", id)
            }
            "accept" -> {
                if (g == null || g.host != me.id || g.status != "invite" || g.players.getOrNull(1) != from) return
                val o = JSONObject(g.o.toString()).put("st", "play")
                if (g.type == GameTypes.TAVLA) {
                    val sB = m.optString("sB"); if (!Regex("^[0-9a-f]{32}$").matches(sB)) return
                    o.put("sB", sB)
                    val (first, k) = tavlaOpening(id, Hex.dec(o.getString("sA")), Hex.dec(sB))
                    o.put("tu", first).put("k", k)
                    // Je révèle mon secret : l'autre vérifie qu'il correspond à l'empreinte de l'invitation.
                    send(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "reveal").put("sA", o.getString("sA")), "🎲 Les dés sont prêts")
                }
                db.save(g.copy(o = o, updated = System.currentTimeMillis()))
                if (o.optInt("tu") == 0) messenger.notifyGame("${GameTypes.emoji(g.type)} $senderName a accepté", "À toi de jouer", id)
                else messenger.notifyGame("${GameTypes.emoji(g.type)} $senderName a accepté", "${GameTypes.label(g.type)} : c'est à $senderName de commencer", id)
            }
            "reveal" -> {
                if (g == null || g.type != GameTypes.TAVLA || g.host != from || g.o.optString("sA").isNotBlank()) return
                val sA = m.optString("sA")
                if (!Regex("^[0-9a-f]{32}$").matches(sA) || Hex.enc(Crypto.sha256(Hex.dec(sA))) != g.o.optString("hA")) { Log.w(tag, "secret de dés faux"); return }
                val (first, k) = tavlaOpening(id, Hex.dec(sA), Hex.dec(g.o.getString("sB")))
                val o = JSONObject(g.o.toString()).put("sA", sA).put("tu", first).put("k", k)
                db.save(g.copy(o = o, updated = System.currentTimeMillis()))
                applyPending(id)
                if (first == 1) messenger.notifyGame("🎲 Tavla contre ${g.name(from)}", "Tu commences : à toi de jouer", id)
            }
            "decline" -> if (g != null && g.status == "invite") db.save(g.copy(o = JSONObject(g.o.toString()).put("st", "declined"), updated = System.currentTimeMillis()))
                .also { messenger.notifyGame("🎮 $senderName a refusé", GameTypes.label(g.type), id) }
            "resign" -> {
                if (g == null || g.status == "over") return
                val idx = g.players.indexOf(from); if (idx < 0) return
                db.save(g.copy(o = JSONObject(g.o.toString()).put("st", "over").put("wi", 1 - idx).put("why", "abandon"), updated = System.currentTimeMillis()))
                messenger.notifyGame("🏆 $senderName abandonne", "${GameTypes.label(g.type)} : tu as gagné", id)
            }
            "move" -> {
                if (g == null) return
                val n = m.optInt("n")
                if (n <= g.n) return // déjà joué
                if (n > g.n + 1 || (g.type == GameTypes.TAVLA && tavlaDice(g) == null)) { // arrivé avant le coup précédent : gardé pour plus tard
                    val o = JSONObject(g.o.toString()); val pend = o.optJSONObject("pend") ?: JSONObject()
                    pend.put(n.toString(), JSONObject().put("from", from).put("m", m.optString("m"))); o.put("pend", pend)
                    db.save(g.copy(o = o)); return
                }
                receiveMove(g, from, m.optString("m"))
                applyPending(id)
            }
            "score" -> {
                if (g == null || g.type != GameTypes.QUIZ) return
                val o = JSONObject(g.o.toString())
                o.getJSONObject("scores").put(from, JSONObject().put("s", m.optInt("s")).put("t", m.optInt("t")).put("ms", m.optLong("ms")).put("n", senderName))
                db.save(g.copy(o = o, updated = System.currentTimeMillis()))
                messenger.notifyGame("❓ $senderName a fini le quiz", "${m.optInt("s")}/${m.optInt("t")}", id)
            }
        }
    }

    private fun receiveMove(g: Game, from: String, move: String) {
        val idx = g.players.indexOf(from)
        if (g.status != "play" || idx < 0 || idx != g.turn) return
        val next = applyMove(g, idx, move) ?: run { Log.w(tag, "coup refusé de $from"); return }
        db.save(next)
        val other = g.name(from)
        when {
            next.status == "over" && next.winner == -1 -> messenger.notifyGame("${GameTypes.emoji(g.type)} Égalité", "${GameTypes.label(g.type)} contre $other", g.id)
            next.status == "over" -> messenger.notifyGame("${GameTypes.emoji(g.type)} $other a gagné", GameTypes.label(g.type), g.id)
            else -> messenger.notifyGame("${GameTypes.emoji(g.type)} À toi de jouer", "${GameTypes.label(g.type)} contre $other", g.id)
        }
    }
    private fun applyPending(id: String) {
        while (true) {
            val g = game(id) ?: return
            val pend = g.o.optJSONObject("pend") ?: return
            val p = pend.optJSONObject((g.n + 1).toString()) ?: return
            if (g.type == GameTypes.TAVLA && tavlaDice(g) == null) return
            val o = JSONObject(g.o.toString()); o.getJSONObject("pend").remove((g.n + 1).toString())
            db.save(g.copy(o = o))
            receiveMove(game(id) ?: return, p.optString("from"), p.optString("m"))
            if ((game(id)?.n ?: 0) == g.n) return // coup refusé : on s'arrête
        }
    }

    private fun send(chat: String, m: JSONObject, text: String) {
        messenger.sendGame(chat, "$text (mets Proximo à jour pour jouer)", m.toString().toByteArray())
    }
}

/** Base des parties (games.db). */
class GameDb(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "games.db", null, 1) {
    val changes = MutableStateFlow(0L)
    override fun onCreate(db: SQLiteDatabase) { db.execSQL("CREATE TABLE games(id TEXT PRIMARY KEY, type TEXT, chat TEXT, json TEXT, updated INTEGER)") }
    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {}
    fun save(g: Game) {
        writableDatabase.insertWithOnConflict("games", null, ContentValues().apply { put("id", g.id); put("type", g.type); put("chat", g.chat); put("json", g.o.toString()); put("updated", g.updated) }, SQLiteDatabase.CONFLICT_REPLACE)
        changes.update { it + 1 }
    }
    fun get(id: String): Game? = readableDatabase.rawQuery("SELECT id, type, chat, json, updated FROM games WHERE id=?", arrayOf(id)).use { c -> if (c.moveToFirst()) Game(c.getString(0), c.getString(1), c.getString(2), JSONObject(c.getString(3)), c.getLong(4)) else null }
    fun all(): List<Game> = readableDatabase.rawQuery("SELECT id, type, chat, json, updated FROM games ORDER BY updated DESC", null).use { c ->
        val l = ArrayList<Game>(); while (c.moveToNext()) l.add(Game(c.getString(0), c.getString(1), c.getString(2), JSONObject(c.getString(3)), c.getLong(4))); l
    }
    fun delete(id: String) { writableDatabase.delete("games", "id=?", arrayOf(id)); changes.update { it + 1 } }
}
