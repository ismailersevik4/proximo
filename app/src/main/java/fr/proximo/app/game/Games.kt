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
    @Synchronized fun delete(id: String) = db.delete(id)

    // =============== créer et répondre ===============
    /** Invitation à deux (morpion, puissance 4, tavla) avec un contact. */
    @Synchronized fun invite(type: String, contactId: String): String? {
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
    @Synchronized fun inviteQuiz(chat: String, category: String, count: Int = 10): String? {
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

    @Synchronized fun accept(id: String) {
        val g = game(id) ?: return
        if (g.status != "invite" || g.host == me.id) return
        val o = JSONObject(g.o.toString()).put("st", "play")
        val msg = JSONObject().put("g", id).put("ty", g.type).put("a", "accept")
        if (g.type == GameTypes.TAVLA) { val sB = Crypto.random(16); o.put("sB", Hex.enc(sB)); msg.put("sB", Hex.enc(sB)) }
        db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        send(g.chat, msg, "🎮 Invitation acceptée")
    }
    @Synchronized fun decline(id: String) {
        val g = game(id) ?: return
        if (g.status != "invite") return
        db.save(g.copy(o = JSONObject(g.o.toString()).put("st", "declined"), updated = System.currentTimeMillis()))
        send(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "decline"), "🎮 Invitation refusée")
    }
    @Synchronized fun resign(id: String) {
        val g = game(id) ?: return
        if (g.status == "over") return
        if (g.o.optInt("v") == 2) { resignV2(g); return }
        val idx = g.players.indexOf(me.id); if (idx < 0) return
        db.save(g.copy(o = JSONObject(g.o.toString()).put("st", "over").put("wi", 1 - idx).put("why", "abandon"), updated = System.currentTimeMillis()))
        send(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "resign"), "🎮 Partie abandonnée")
    }
    /** Revanche : nouvelle invitation au même jeu, avec le même adversaire. */
    @Synchronized fun rematch(id: String): String? {
        val g = game(id) ?: return null
        if (g.o.optInt("v") == 2) return if (g.type == Pendu.type) null else createLobby(g.type, g.chat)
        val other = g.players.firstOrNull { it != me.id } ?: return null; return invite(g.type, other)
    }

    // =============== jouer ===============
    /** Mon coup : vérifié avec les règles, enregistré, puis envoyé. Rend false s'il n'est pas permis. */
    @Synchronized fun play(id: String, move: String): Boolean {
        val g = game(id) ?: return false
        if (g.status != "play") return false
        if (g.o.optInt("v") == 2) return playV2(g, move)
        val idx = g.players.indexOf(me.id)
        if (idx != g.turn) return false
        val next = applyMove(g, idx, move) ?: return false
        db.save(next)
        val txt = if (next.status == "over") "🎮 Partie terminée" else "🎮 ${me.name} a joué"
        send(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "move").put("n", g.n + 1).put("m", move), txt)
        return true
    }

    /** Quiz : mon score à la fin (envoyé à tous). */
    @Synchronized fun quizDone(id: String, score: Int, total: Int, ms: Long) {
        val g = game(id) ?: return
        if (g.type != GameTypes.QUIZ) return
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
        if (m.optInt("v") == 2) { if (isGroup || (chat == from && msgDb.contact(from)?.accepted == true)) handleV2(chat, from, senderName, m, isGroup); return }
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


    // =====================================================================================
    // Jeux du salon (échecs, dames, bataille navale, petits chevaux, memory, pendu, okey, couleurs, belote, loup-garou, dessin)
    //  1. « invite » : celui qui lance la partie envoie l'empreinte de son secret.
    //  2. « join » : chaque joueur qui rejoint envoie l'empreinte du sien.
    //  3. « start » : l'hôte fixe la liste des joueurs. Pour les jeux à dés ou à cartes, chacun révèle alors son secret
    //     (« reveal ») : la graine commune vient de tous les secrets, personne ne l'a choisie.
    //     Pour la bataille navale et le pendu, le secret reste caché jusqu'à la fin (« fin ») puis il est vérifié.
    //  4. « mv » : coups numérotés (un joueur à la fois). « act » : actions simultanées (votes, dessin), rangées par phase.
    // =====================================================================================
    private fun hex(b: ByteArray) = Hex.enc(b)
    private fun gid() = Hex.enc(Crypto.random(12))
    fun engineOf(g: Game): Engine? = Engines.of(g.type)
    fun stateOf(g: Game): JSONObject? = g.o.optJSONObject("s")
    fun myIndex(g: Game): Int = g.players.indexOf(me.id)
    fun mySecret(g: Game): ByteArray? = g.o.optString("my").takeIf { it.isNotBlank() }?.let { Hex.dec(it) }
    fun myExtra(g: Game): String = g.o.optString("myx")
    /** Joueurs inscrits (vus par l'hôte avant le départ). */
    fun joined(g: Game): List<String> = g.o.optJSONObject("hc")?.let { h -> h.keys().asSequence().toList() } ?: emptyList()

    /** Lance une partie du salon dans une discussion (contact) ou un groupe. `extra` : le mot du pendu. */
    @Synchronized fun createLobby(type: String, chat: String, extra: String? = null): String? {
        val e = Engines.of(type) ?: return null
        val isGroup = msgDb.contact(chat)?.accepted != true && msgDb.group(chat) != null
        if (!isGroup && msgDb.contact(chat)?.accepted != true) return null
        if (!isGroup && e.min > 2) return null
        val id = gid(); val secret = Crypto.random(16)
        val par = JSONObject()
        val o = JSONObject().put("v", 2).put("st", "lobby").put("host", me.id).put("pl", JSONArray().put(me.id)).put("nm", JSONObject().put(me.id, me.name))
            .put("hc", JSONObject().put(me.id, hex(Crypto.sha256(secret)))).put("sec", JSONObject()).put("my", hex(secret)).put("grp", isGroup).put("n", 0)
        if (type == Pendu.type) { val w = extra?.let { Pendu.clean(it) } ?: return null; par.put("len", w.length).put("hw", Pendu.commit(w, secret)); o.put("myx", w) }
        o.put("par", par)
        db.save(Game(id, type, chat, o, System.currentTimeMillis()))
        sendV2(chat, JSONObject().put("g", id).put("ty", type).put("a", "invite").put("hc", hex(Crypto.sha256(secret))).put("par", par), "${e.emoji} ${me.name} lance une partie : ${e.label}")
        return id
    }

    /** Rejoindre une partie du salon. */
    @Synchronized fun join(id: String) {
        val g = game(id) ?: return
        if (g.status != "lobby" || g.host == me.id || g.o.optString("my").isNotBlank()) return
        val secret = Crypto.random(16)
        val o = JSONObject(g.o.toString()).put("my", hex(secret))
        o.getJSONObject("hc").put(me.id, hex(Crypto.sha256(secret))); o.getJSONObject("nm").put(me.id, me.name)
        db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        sendV2(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "join").put("hc", hex(Crypto.sha256(secret))), "🎮 ${me.name} rejoint la partie")
    }

    /** Ceux qui joueront si l'hôte lance maintenant : lui, puis les premiers inscrits, jusqu'au maximum du jeu. */
    fun willPlay(g: Game): List<String> = (listOf(g.host) + joined(g).filter { it != g.host }).take(engineOf(g)?.max ?: 0)

    /** L'hôte lance la partie avec les joueurs inscrits. */
    @Synchronized fun start(id: String): Boolean {
        val g = game(id) ?: return false
        val e = engineOf(g) ?: return false
        if (g.status != "lobby" || g.host != me.id) return false
        val hc = g.o.getJSONObject("hc")
        val pl = willPlay(g)
        if (pl.size < e.min) return false
        val hcs = JSONObject(); pl.forEach { hcs.put(it, hc.getString(it)) }
        val ready = g.copy(o = JSONObject(g.o.toString()).put("pl", pl.jsonS()).put("hc", hcs))
        sendV2(g.chat, startMsg(ready), "🎮 La partie commence")
        begin(ready)
        return true
    }
    /** Le message « start » de l'hôte, refait depuis la partie gardée (il sert aussi à le renvoyer à qui l'a perdu). */
    private fun startMsg(g: Game): JSONObject {
        val pl = g.players; val hc = g.o.getJSONObject("hc")
        val hcs = JSONObject(); pl.forEach { hcs.put(it, hc.optString(it)) }
        val nm = JSONObject(); pl.forEach { nm.put(it, g.name(it)) }
        return JSONObject().put("g", g.id).put("ty", g.type).put("a", "start").put("pl", pl.jsonS()).put("hcs", hcs).put("nm", nm)
    }

    /** Après « start » : révélation des secrets (jeux à graine commune) ou début direct. */
    private fun begin(g: Game) {
        val e = engineOf(g) ?: return
        val o = JSONObject(g.o.toString())
        if (e.seedAtStart) {
            o.put("st", "reveal"); o.getJSONObject("sec").put(me.id, o.getString("my"))
            // Secrets arrivés avant le « start » : gardés s'ils correspondent à l'empreinte de leur joueur.
            o.optJSONObject("early")?.let { early -> for (p in g.copy(o = o).players) { val sx = early.optString(p)
                if (sx.isNotBlank() && p != me.id && hex(Crypto.sha256(Hex.dec(sx))) == o.getJSONObject("hc").optString(p)) o.getJSONObject("sec").put(p, sx) } }
            o.remove("early")
            db.save(g.copy(o = o, updated = System.currentTimeMillis()))
            sendV2(g.chat, JSONObject().put("g", g.id).put("ty", g.type).put("a", "reveal").put("sec", o.getString("my")), "🎲 Préparation de la partie")
            tryInit(g.id)
        } else {
            // Secrets gardés jusqu'à la fin : la partie commence tout de suite (rien à tirer au sort ici).
            o.put("st", "play").put("s", e.init(g.copy(o = o).players.size, 0, o.optJSONObject("par") ?: JSONObject()))
            db.save(g.copy(o = o, updated = System.currentTimeMillis()))
            drainOrdered(g.id); drainInbox(g.id)
            afterChange(g.id, notify = g.host != me.id)
        }
    }

    /** Tous les secrets sont là : la graine commune est calculée et la partie commence. */
    private fun tryInit(id: String) {
        val g = game(id) ?: return
        val e = engineOf(g) ?: return
        if (g.status != "reveal") return
        val sec = g.o.getJSONObject("sec"); val pl = g.players
        if (pl.any { !sec.has(it) }) return
        val md = java.security.MessageDigest.getInstance("SHA-256")
        pl.forEach { md.update(Hex.dec(sec.getString(it))) }; md.update(id.toByteArray())
        val d = md.digest(); var seed = 0L; for (i in 0 until 8) seed = (seed shl 8) or (d[i].toLong() and 0xff)
        val o = JSONObject(g.o.toString()).put("st", "play").put("s", e.init(pl.size, seed, g.o.optJSONObject("par") ?: JSONObject()))
        db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        drainOrdered(id); drainInbox(id)
        afterChange(id, notify = true)
    }

    @Synchronized private fun playV2(g: Game, move: String): Boolean {
        val e = engineOf(g) ?: return false; val st = stateOf(g) ?: return false
        if (!e.ordered) return act(g.id, move)
        val idx = myIndex(g); if (idx < 0 || e.turn(st) != idx) return false
        val ns = e.apply(st, idx, move) ?: return false
        val o = JSONObject(g.o.toString()).put("s", ns).put("n", g.n + 1); if (e.over(ns)) o.put("st", "over")
        // Mes coups sont gardés : je les renvoie à qui les a perdus (« sync »).
        val mine = o.optJSONArray("mine") ?: JSONArray().also { o.put("mine", it) }
        mine.put(JSONObject().put("n", g.n + 1).put("m", move)); while (mine.length() > 300) mine.remove(0)
        db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        sendV2(g.chat, JSONObject().put("g", g.id).put("ty", g.type).put("a", "mv").put("n", g.n + 1).put("m", move), "🎮 ${me.name} a joué (${e.label})")
        afterChange(g.id, notify = false)
        return true
    }

    /** Action simultanée (vote, trait de dessin, proposition) : appliquée chez moi puis envoyée avec sa phase. */
    @Synchronized fun act(id: String, m: String): Boolean {
        val g = game(id) ?: return false
        val e = engineOf(g) ?: return false; val st = stateOf(g) ?: return false
        if (g.status != "play" || e.ordered) return false
        val idx = myIndex(g); if (idx < 0) return false
        val ph = e.phase(st); val key = "$ph|${e.actionKey(idx, m) ?: return false}"
        if (g.o.optJSONObject("acts")?.has(key) == true) return false
        val ns = e.apply(st, idx, m) ?: return false
        val o = JSONObject(g.o.toString()).put("s", ns); (o.optJSONObject("acts") ?: JSONObject().also { o.put("acts", it) }).put(key, 1)
        if (e.over(ns)) o.put("st", "over")
        keepAct(o, e, ph, m)
        db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        sendV2(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "act").put("ph", ph).put("m", m), "🎮 ${e.label}")
        drainInbox(id)
        afterChange(id, notify = false)
        return true
    }

    /**
     * Garde mes actions simultanées pour les renvoyer à qui les a perdues (« sync ») : tout pour la phase en cours ;
     * des phases passées, seulement ce qui compte encore (votes, fins de manche — pas les traits ni les propositions du dessin).
     */
    private fun keepAct(o: JSONObject, e: Engine, ph: Int, m: String) {
        val old = o.optJSONArray("macts") ?: JSONArray(); val l = JSONArray()
        for (i in 0 until old.length()) { val x = old.getJSONObject(i); val xm = x.optString("m")
            if (e === Dessin && !xm.startsWith("e") && (x.optInt("ph") < ph || (m.startsWith("c") && !xm.startsWith("g")))) continue // « Tout effacer » : mes anciens traits ne servent plus
            l.put(x) }
        l.put(JSONObject().put("ph", ph).put("m", m))
        while (l.length() > 500) l.remove(0)
        o.put("macts", l)
    }

    /** Au Loup-Garou, un joueur éliminé peut partir sans arrêter la partie des autres. */
    private fun deadWolfPlayer(g: Game, who: String): Boolean {
        val st = stateOf(g) ?: return false; val p = g.players.indexOf(who)
        return engineOf(g) === LoupGarou && g.status == "play" && p >= 0 && !LoupGarou.alive(st, p)
    }

    @Synchronized private fun resignV2(g: Game) {
        if (deadWolfPlayer(g, me.id)) return
        val o = JSONObject(g.o.toString()).put("st", "over").put("quit", me.id)
        stopState(o, g, me.id)
        db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        sendV2(g.chat, JSONObject().put("g", g.id).put("ty", g.type).put("a", "quit"), "🎮 ${me.name} quitte la partie")
        afterChange(g.id, notify = false)
    }
    /** Un joueur quitte : à deux, l'autre gagne ; à plusieurs, la partie s'arrête sans gagnant. */
    private fun stopState(o: JSONObject, g: Game, who: String, why: String = "${g.name(who)} a quitté la partie") {
        val st = o.optJSONObject("s") ?: return
        if (st.has("win")) return
        val pl = g.players; val w = JSONArray()
        if (pl.size == 2) pl.indices.filter { pl[it] != who }.forEach { w.put(it) }
        st.put("win", w).put("tu", -1).put("why", why)
    }

    /**
     * L'hôte écarte un joueur absent (parties à plus de 2 joueurs). Au Loup-Garou il compte comme éliminé et la partie continue ;
     * dans les autres jeux les règles ne permettent pas d'enlever un joueur : la partie s'arrête pour tout le monde.
     */
    @Synchronized fun kick(id: String, player: String): Boolean {
        val g = game(id) ?: return false
        if (g.o.optInt("v") != 2 || g.host != me.id || !applyKick(g, player)) return false
        sendV2(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "kick").put("p", player), "🎮 ${g.name(player)} est écarté de la partie")
        // Les téléphones restés en 1.15.0 ne connaissent pas « kick » : quand la partie s'arrête, ils le comprennent par « quit ».
        if (game(id)?.status == "over" && engineOf(g) !== LoupGarou) sendV2(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "quit"), "🎮 Partie arrêtée")
        afterChange(id, notify = false)
        return true
    }
    private fun applyKick(g: Game, player: String): Boolean {
        val e = engineOf(g) ?: return false; val pl = g.players; val p = pl.indexOf(player)
        if (g.status !in setOf("reveal", "play") || pl.size <= 2 || p < 0 || player == g.host) return false
        val o = JSONObject(g.o.toString()); val st = o.optJSONObject("s")
        if (e === LoupGarou && g.status == "play" && st != null) {
            val ns = LoupGarou.kick(st, p) ?: return false
            o.put("s", ns); if (e.over(ns)) o.put("st", "over")
        } else { o.put("st", "over"); stopState(o, g, player, "${g.name(player)} a été écarté : partie arrêtée") }
        (o.optJSONArray("kicked") ?: JSONArray().also { o.put("kicked", it) }).put(player)
        db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        drainInbox(g.id) // la phase a pu changer : les actions en attente passent
        return true
    }

    // =============== resynchronisation ===============
    private val lastSync = HashMap<String, Long>()
    /** Vrai si cette clé n'a pas servi depuis `ms` (frein contre les tempêtes de messages dans un groupe). */
    private fun notTooSoon(key: String, ms: Long): Boolean {
        val now = System.currentTimeMillis(); val last = lastSync[key] ?: 0L
        if (now >= last && now - last < ms) return false
        if (lastSync.size > 500) lastSync.clear()
        lastSync[key] = now; return true
    }

    /** Un message s'est perdu ? Je dis aux autres où j'en suis (« sync ») : chacun me renvoie ce qui me manque. */
    @Synchronized fun resync(id: String) {
        val g = game(id) ?: return; val e = engineOf(g) ?: return
        if (g.o.optInt("v") != 2 || g.status !in setOf("lobby", "reveal", "play")) return
        val my = g.o.optString("my")
        if (g.status == "lobby" && (g.host == me.id || my.isBlank())) return
        if (!notTooSoon("moi|$id", 5_000)) return
        val m = JSONObject().put("g", id).put("ty", g.type).put("a", "sync").put("st", g.status).put("n", g.n)
        stateOf(g)?.let { m.put("ph", e.phase(it)) }
        if (g.status == "lobby") m.put("hc", hex(Crypto.sha256(Hex.dec(my))))
        sendV2(g.chat, m, "🔄 Partie resynchronisée")
    }

    /** Réponse à un « sync » : je renvoie ce que j'ai envoyé et que l'autre n'a pas (au plus une salve par joueur toutes les 20 s). */
    private fun answerSync(g: Game, e: Engine, from: String, m: JSONObject) {
        val theirs = m.optString("st"); val id = g.id
        val joinedMe = g.o.optString("my").isNotBlank()
        if (g.status == "lobby") { if (theirs != "lobby" && joinedMe) resync(id); return } // il est plus avancé : le « start » m'a échappé
        if (from !in g.players || myIndex(g) < 0) return
        if (notTooSoon("$id|$from", 20_000)) {
            fun again(x: JSONObject) = sendV2(g.chat, x.put("g", id).put("ty", g.type), "🔄 Partie resynchronisée")
            if (theirs == "lobby" && g.host == me.id) again(startMsg(g))
            if ((theirs == "lobby" || theirs == "reveal") && e.seedAtStart && joinedMe) again(JSONObject().put("a", "reveal").put("sec", g.o.optString("my")))
            if (e.ordered) g.o.optJSONArray("mine")?.let { l -> for (i in 0 until l.length()) { val x = l.getJSONObject(i)
                // Seulement la suite proche (60 coups) : le reste viendra à la prochaine resynchronisation, sans noyer le groupe.
                if (x.optInt("n") in (m.optInt("n") + 1)..(m.optInt("n") + 60)) again(JSONObject().put("a", "mv").put("n", x.optInt("n")).put("m", x.optString("m"))) } }
            else g.o.optJSONArray("macts")?.let { l ->
                // Dessin : tous mes traits feraient trop de messages, seuls les 40 derniers repartent.
                val strokes = (0 until l.length()).filter { l.getJSONObject(it).optString("m").startsWith("d") && e === Dessin }.dropLast(40).toSet()
                for (i in 0 until l.length()) { val x = l.getJSONObject(i)
                    if (i !in strokes && x.optInt("ph") >= m.optInt("ph")) again(JSONObject().put("a", "act").put("ph", x.optInt("ph")).put("m", x.optString("m"))) } }
            if (g.host == me.id) g.o.optJSONArray("kicked")?.strings()?.forEach { again(JSONObject().put("a", "kick").put("p", it)) }
            if (g.o.optString("quit") == me.id) again(JSONObject().put("a", "quit"))
            if (g.o.optBoolean("finSent") && joinedMe) again(JSONObject().put("a", "fin").put("sec", g.o.optString("my")).put("x", myExtra(g)))
        }
        // Il est plus avancé que moi : il me manque aussi quelque chose, je demande à mon tour.
        val st = stateOf(g)
        val behind = when { g.status == "reveal" -> theirs == "play"; g.status != "play" || theirs != "play" || st == null -> false; e.ordered -> m.optInt("n") > g.n; else -> m.optInt("ph") > e.phase(st) }
        if (behind) resync(id)
    }

    // =============== dessin : le chrono de la manche ===============
    private val dessinTimers = HashSet<String>()
    /**
     * Dessin : l'heure de début de la manche est gardée dans la partie (« rr » la manche, « rt » l'heure de ce téléphone) —
     * pas dans l'état du jeu, qui doit rester le même partout. Le téléphone du dessinateur termine la manche au bout du temps,
     * même si l'écran du jeu est fermé.
     */
    private fun dessinClock(id: String) {
        val g = game(id) ?: return; val st = stateOf(g) ?: return
        if (engineOf(g) !== Dessin || g.status != "play") return
        val round = st.optInt("round"); val now = System.currentTimeMillis(); var t0 = g.o.optLong("rt")
        if (!g.o.has("rt") || g.o.optInt("rr", -1) != round || t0 > now) { t0 = now; db.save(g.copy(o = JSONObject(g.o.toString()).put("rr", round).put("rt", now))) }
        if (Dessin.drawer(st) != myIndex(g)) return
        val left = t0 + Dessin.SECONDS * 1000L - now
        if (left <= 0) { act(id, "e-1"); return }
        val key = "$id|$round"
        if (dessinTimers.add(key)) Thread { try { Thread.sleep(left + 300); dessinTimeUp(id, key) } catch (e: Exception) { Log.w(tag, "chrono du dessin", e) } }.apply { isDaemon = true }.start()
    }
    @Synchronized private fun dessinTimeUp(id: String, key: String) { dessinTimers.remove(key); dessinClock(id) }

    private fun handleV2(chat: String, from: String, senderName: String, m: JSONObject, isGroup: Boolean) {
        val id = m.optString("g"); val type = m.optString("ty"); val a = m.optString("a")
        val e = Engines.of(type) ?: return
        val g = game(id)
        if (g != null && (g.type != type || g.chat != chat)) return
        val hex32 = Regex("^[0-9a-f]{32}$"); val hex64 = Regex("^[0-9a-f]{64}$")
        when (a) {
            "invite" -> {
                if (g != null || !hex64.matches(m.optString("hc")) || (!isGroup && e.min > 2)) return
                val o = JSONObject().put("v", 2).put("st", "lobby").put("host", from).put("pl", JSONArray().put(from)).put("nm", JSONObject().put(from, senderName).put(me.id, me.name))
                    .put("hc", JSONObject().put(from, m.optString("hc"))).put("sec", JSONObject()).put("par", m.optJSONObject("par") ?: JSONObject()).put("grp", isGroup).put("n", 0)
                db.save(Game(id, type, chat, o, System.currentTimeMillis()))
                messenger.notifyGame("${e.emoji} $senderName lance une partie", "${e.label} : touche pour rejoindre", id)
            }
            "join" -> {
                if (g == null || g.status != "lobby" || !hex64.matches(m.optString("hc"))) return
                val o = JSONObject(g.o.toString()); val hc = o.getJSONObject("hc")
                if (hc.has(from)) return
                hc.put(from, m.optString("hc")); o.getJSONObject("nm").put(from, senderName)
                db.save(g.copy(o = o, updated = System.currentTimeMillis()))
                if (g.host == me.id) {
                    // À deux avec un contact : la partie démarre dès qu'il rejoint.
                    if (!isGroup) start(id)
                    else messenger.notifyGame("${e.emoji} $senderName a rejoint", "${e.label} : ${hc.length()} joueur(s) inscrits", id)
                }
            }
            "start" -> {
                // Partie inconnue ici (invitation jamais reçue) : rien n'est gardé.
                if (g == null || g.host != from || g.status != "lobby") return
                val pl = m.optJSONArray("pl")?.strings() ?: return; val hcs = m.optJSONObject("hcs") ?: return
                if (pl.size !in e.min..e.max || pl.firstOrNull() != from || pl.toSet().size != pl.size || pl.any { !hex64.matches(hcs.optString(it)) }) return
                if (me.id !in pl) { // partie lancée sans moi : si j'étais inscrit, je suis prévenu
                    if (g.o.optString("my").isNotBlank()) messenger.notifyGame("Partie lancée sans toi", "${e.label} : la partie de ${g.name(from)} a commencé avec les premiers inscrits", id)
                    db.delete(id); return }
                val my = g.o.optString("my"); if (my.isBlank() || hex(Crypto.sha256(Hex.dec(my))) != hcs.optString(me.id)) { db.delete(id); return }
                val o = JSONObject(g.o.toString()).put("pl", pl.jsonS()).put("hc", hcs)
                m.optJSONObject("nm")?.let { nm -> pl.forEach { p -> if (nm.optString(p).isNotBlank()) o.getJSONObject("nm").put(p, nm.optString(p).take(40)) } }
                begin(g.copy(o = o))
            }
            "reveal" -> {
                if (g == null || !e.seedAtStart) return
                val sec = m.optString("sec"); if (!hex32.matches(sec)) return
                // Arrivé avant « start » : gardé, il sera vérifié quand la liste des joueurs sera connue.
                if (g.status == "lobby") { val o = JSONObject(g.o.toString()); val early = o.optJSONObject("early") ?: JSONObject().also { o.put("early", it) }
                    if (early.length() < 12) early.put(from, sec); db.save(g.copy(o = o)); return }
                if (from !in g.players) return
                val expected = g.o.optJSONObject("hc")?.optString(from) ?: ""
                if (hex(Crypto.sha256(Hex.dec(sec))) != expected) { Log.w(tag, "secret de $from différent de son empreinte"); return }
                val o = JSONObject(g.o.toString()); if (o.getJSONObject("sec").has(from)) return
                o.getJSONObject("sec").put(from, sec)
                db.save(g.copy(o = o))
                tryInit(id)
            }
            "mv" -> {
                // Dans le salon, on ne garde des coups en avance que si je suis inscrit.
                if (g == null || !e.ordered || (if (g.status == "lobby") g.o.optString("my").isBlank() else from !in g.players)) return
                val n = m.optInt("n"); if (n <= g.n) return
                val o = JSONObject(g.o.toString()); val pend = o.optJSONObject("pend") ?: JSONObject().also { o.put("pend", it) }
                if (pend.length() < 200) pend.put(n.toString(), JSONObject().put("from", from).put("m", m.optString("m").take(8000)))
                db.save(g.copy(o = o))
                val before = g.n
                drainOrdered(id)
                if ((game(id)?.n ?: 0) > before) afterChange(id, notify = true)
            }
            "act" -> {
                if (g == null || e.ordered || g.status == "over" || (if (g.status == "lobby") g.o.optString("my").isBlank() else from !in g.players)) return
                val o = JSONObject(g.o.toString()); val inbox = o.optJSONArray("inbox") ?: JSONArray().also { o.put("inbox", it) }
                // La limite ne vaut que pour les traits du dessin : une fin de manche ou un vote n'est jamais jeté.
                if (inbox.length() < (if (m.optString("m").startsWith("d")) 400 else 2000)) inbox.put(JSONObject().put("from", from).put("ph", m.optInt("ph")).put("m", m.optString("m").take(8000)))
                db.save(g.copy(o = o))
                val before = stateOf(g)?.let { e.phase(it) } ?: -1; val wasOver = g.status == "over"
                drainInbox(id)
                val now = game(id) ?: return
                val changed = (stateOf(now)?.let { e.phase(it) } ?: -1) != before || (now.status == "over" && !wasOver)
                afterChange(id, notify = changed)
            }
            "quit" -> {
                if (g == null || g.status == "over") return
                // Dans le salon, la liste des joueurs n'est pas encore fixée : on regarde les inscrits.
                if (g.status != "lobby" && from !in g.players) return
                if (deadWolfPlayer(g, from)) return // un éliminé du Loup-Garou s'en va : la partie continue
                if (g.status == "lobby") {
                    if (g.host == from) db.delete(id)
                    else { val o = JSONObject(g.o.toString()); o.optJSONObject("hc")?.remove(from); db.save(g.copy(o = o, updated = System.currentTimeMillis())) }
                    return
                }
                val o = JSONObject(g.o.toString()).put("st", "over").put("quit", from)
                stopState(o, g, from)
                db.save(g.copy(o = o, updated = System.currentTimeMillis()))
                messenger.notifyGame("${e.emoji} $senderName a quitté la partie", e.label, id)
                afterChange(id, notify = false)
            }
            "fin" -> {
                // Fin de partie des jeux à secret caché : le secret est montré et vérifié contre l'empreinte du départ et contre les réponses données.
                if (g == null || e.seedAtStart || from !in g.players) return
                val sec = m.optString("sec"); if (!hex32.matches(sec)) return
                val x = m.optString("x").take(40)
                // Arrivé avant la fin de la partie chez moi : gardé, il sera vérifié quand elle sera finie.
                if (g.status != "over") { val o = JSONObject(g.o.toString()); (o.optJSONObject("finq") ?: JSONObject().also { o.put("finq", it) }).put(from, JSONObject().put("sec", sec).put("x", x)); db.save(g.copy(o = o)); return }
                applyFin(g, e, from, sec, x)
            }
            "kick" -> {
                // Joueur absent écarté : seulement par celui qui a lancé la partie.
                if (g == null || g.host != from) return
                val p = m.optString("p"); if (!applyKick(g, p)) return
                messenger.notifyGame(if (p == me.id) "${e.emoji} Tu as été écarté de la partie" else "${e.emoji} ${g.name(p)} a été écarté de la partie", e.label, id)
                afterChange(id, notify = false)
            }
            "sync" -> {
                if (g == null) return
                // Inscription perdue en route : l'hôte la reprend ici.
                if (g.status == "lobby" && g.host == me.id && m.optString("st") == "lobby") { handleV2(chat, from, senderName, JSONObject(m.toString()).put("a", "join"), isGroup); return }
                answerSync(g, e, from, m)
            }
        }
    }

    /** Le secret montré à la fin par un joueur est vérifié (une seule fois par joueur). */
    private fun applyFin(g: Game, e: Engine, from: String, sec: String, x: String) {
        val o = JSONObject(g.o.toString()); if (o.getJSONObject("sec").has(from)) return
        val st = o.optJSONObject("s") ?: return
        val okCommit = hex(Crypto.sha256(Hex.dec(sec))) == o.getJSONObject("hc").optString(from)
        val ok = okCommit && try { e.verify(st, g.players.indexOf(from), Hex.dec(sec), x) } catch (ex: Exception) { false }
        o.getJSONObject("sec").put(from, sec); if (x.isNotBlank()) o.put("shown", x)
        if (!ok) { val c = o.optJSONArray("cheat") ?: JSONArray().also { o.put("cheat", it) }; c.put(g.players.indexOf(from))
            messenger.notifyGame("⚠️ Triche détectée", "${g.name(from)} n'a pas répondu selon sa grille ou son mot (${e.label})", g.id) }
        db.save(g.copy(o = o, updated = System.currentTimeMillis()))
    }

    /** Applique les coups numérotés en attente, dans l'ordre. */
    private fun drainOrdered(id: String) {
        while (true) {
            val g = game(id) ?: return
            val e = engineOf(g) ?: return; val st = stateOf(g) ?: return
            if (g.status != "play") return
            val pend = g.o.optJSONObject("pend") ?: return
            val p = pend.optJSONObject((g.n + 1).toString()) ?: return
            val o = JSONObject(g.o.toString()); o.getJSONObject("pend").remove((g.n + 1).toString())
            val idx = g.players.indexOf(p.optString("from"))
            val ns = if (idx >= 0 && e.turn(st) == idx) e.apply(st, idx, p.optString("m")) else null
            if (ns == null) { Log.w(tag, "coup refusé (${g.type})"); db.save(g.copy(o = o)); return }
            o.put("s", ns).put("n", g.n + 1); if (e.over(ns)) o.put("st", "over")
            db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        }
    }

    /** Applique les actions simultanées reçues : celles de la phase en cours ; celles d'une phase passée sont jetées, les futures attendent. */
    private fun drainInbox(id: String) {
        var progress = true
        while (progress) {
            progress = false
            val g = game(id) ?: return
            val e = engineOf(g) ?: return; var st = stateOf(g) ?: return
            if (g.status != "play") return
            val inbox = g.o.optJSONArray("inbox") ?: return
            if (inbox.length() == 0) return
            val o = JSONObject(g.o.toString()); val acts = o.optJSONObject("acts") ?: JSONObject().also { o.put("acts", it) }
            val keep = JSONArray()
            for (i in 0 until inbox.length()) {
                val x = inbox.getJSONObject(i); val ph = e.phase(st)
                if (e.over(st) || x.optInt("ph") < ph) continue
                if (x.optInt("ph") > ph) { keep.put(x); continue }
                val idx = g.players.indexOf(x.optString("from")); val m = x.optString("m")
                val k = e.actionKey(idx, m) ?: continue
                val key = "$ph|$k"
                if (idx < 0 || acts.has(key)) continue
                val ns = e.apply(st, idx, m) ?: continue
                acts.put(key, 1); st = ns; progress = true
            }
            // Les clés des phases passées ne servent plus.
            val cur = e.phase(st); acts.keys().asSequence().toList().forEach { k -> if ((k.substringBefore('|').toIntOrNull() ?: 0) < cur) acts.remove(k) }
            o.put("s", st).put("inbox", keep); if (e.over(st)) o.put("st", "over")
            db.save(g.copy(o = o, updated = System.currentTimeMillis()))
        }
    }

    /** Après un changement : réponses automatiques de mon téléphone, révélation de fin, notification. */
    private fun afterChange(id: String, notify: Boolean) {
        dessinClock(id)
        var guard = 0
        while (guard++ < 20) {
            val g = game(id) ?: return
            val e = engineOf(g) ?: return; val st = stateOf(g) ?: return
            val idx = myIndex(g); if (idx < 0) return
            if (g.status == "play") {
                val auto = try { e.auto(st, idx, mySecret(g) ?: ByteArray(0), myExtra(g)) } catch (ex: Exception) { null }
                if (auto != null) { val ok = if (e.ordered) playV2(g, auto) else act(id, auto); break }
            }
            break
        }
        // Partie finie : les secrets arrivés trop tôt (« fin ») sont vérifiés maintenant.
        game(id)?.takeIf { it.status == "over" }?.let { g0 -> g0.o.optJSONObject("finq")?.let { q ->
            val o = JSONObject(g0.o.toString()); o.remove("finq"); db.save(g0.copy(o = o))
            for (p in q.keys().asSequence().toList()) { val f = q.optJSONObject(p) ?: continue; val gx = game(id) ?: break; val ex = engineOf(gx) ?: break
                if (!ex.seedAtStart && p in gx.players) applyFin(gx, ex, p, f.optString("sec"), f.optString("x")) }
        } }
        val g = game(id) ?: return
        val e = engineOf(g) ?: return; val st = stateOf(g) ?: return
        val idx = myIndex(g)
        // Partie finie, secret encore caché : je le montre pour que les autres vérifient.
        if (g.status == "over" && !e.seedAtStart && !g.o.optBoolean("finSent") && g.o.optString("my").isNotBlank()) {
            val o = JSONObject(g.o.toString()).put("finSent", true); o.getJSONObject("sec").put(me.id, o.getString("my"))
            db.save(g.copy(o = o))
            sendV2(g.chat, JSONObject().put("g", id).put("ty", g.type).put("a", "fin").put("sec", o.getString("my")).put("x", myExtra(g)), "🎮 Fin de partie")
        }
        if (!notify) return
        when {
            g.status == "over" -> { val w = e.winners(st); messenger.notifyGame("${e.emoji} ${e.label} : partie finie", when { w.isEmpty() -> "Pas de gagnant"; idx in w -> "Tu as gagné 🏆"; else -> "Gagné par ${w.joinToString(", ") { g.name(g.players[it]) }}" }, id) }
            e.ordered && e.turn(st) == idx -> messenger.notifyGame("${e.emoji} À toi de jouer", e.label, id)
            !e.ordered -> messenger.notifyGame("${e.emoji} ${e.label}", if (e === LoupGarou) (if (st.optString("ph") == "night") "La nuit tombe sur le village…" else "Le jour se lève : il est temps de voter") else if (Dessin.drawer(st) == idx) "À toi de dessiner !" else "Nouveau dessin à deviner", id)
        }
    }

    /**
     * Au démarrage : ménage (salons jamais lancés depuis 24 h, parties finies depuis 30 jours), puis les réponses automatiques
     * restées en plan (tir de bataille navale, lettre du pendu, chrono du dessin…) repartent, et je demande aux autres ce qui m'a échappé.
     */
    @Synchronized fun resumeAll() { try {
        val now = System.currentTimeMillis(); val day = 24 * 3600_000L
        db.all().forEach { if ((it.status == "lobby" && now - it.updated > day) || (it.status in setOf("over", "declined") && now - it.updated > 30 * day)) db.delete(it.id) }
        games().filter { it.o.optInt("v") == 2 }.forEach { if (it.status == "play") afterChange(it.id, notify = false); resync(it.id) }
    } catch (e: Exception) { Log.w(tag, "reprise des parties", e) } }

    private fun sendV2(chat: String, m: JSONObject, text: String) = send(chat, m.put("v", 2), text)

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
