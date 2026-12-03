package fr.proximo.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.game.Engines
import fr.proximo.app.game.Game
import fr.proximo.app.game.Pendu
import fr.proximo.app.game.GameTypes
import fr.proximo.app.game.Games
import fr.proximo.app.game.Morpion
import fr.proximo.app.game.Puissance4
import fr.proximo.app.game.QuizBank
import fr.proximo.app.game.TMove
import fr.proximo.app.game.Tavla
import fr.proximo.app.game.TavlaState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Observe les parties : relance `load` à chaque changement. */
@Composable
private fun <T> gamesState(initial: T, load: (Games) -> T): State<T> {
    val svc by serviceState()
    val games = svc?.games
    val flow = games?.changes ?: remember { MutableStateFlow(0L) }
    val tick by flow.collectAsState()
    return produceState(initial, games, tick) { value = if (games == null) initial else withContext(Dispatchers.IO) { try { load(games) } catch (e: Exception) { initial } } }
}

/** Texte d'état d'une partie, vu par moi. */
private fun statusOf(g: Game, me: String): Pair<String, Color> {
    if (g.o.optInt("v") == 2) return salonStatus(g, me)
    val idx = g.players.indexOf(me)
    val other = g.players.firstOrNull { it != me }?.let { g.name(it) } ?: "?"
    return when (g.status) {
        "invite" -> if (g.host == me) "En attente de $other" to Px.Muted else "$other t'invite" to Px.Warn
        "declined" -> "Refusée" to Px.Muted
        "over" -> when {
            g.type == GameTypes.QUIZ -> "Terminé" to Px.Muted
            g.winner == -1 -> "Égalité" to Px.Muted
            g.winner == idx -> "Gagné 🏆" to Px.Ok
            else -> "Perdu" to Px.Muted
        }
        else -> when {
            g.type == GameTypes.QUIZ -> (if (g.o.optJSONObject("scores")?.has(me) == true) "Ton score est envoyé" else "À toi de jouer") to (if (g.o.optJSONObject("scores")?.has(me) == true) Px.Muted else Px.Accent)
            g.type == GameTypes.TAVLA && (g.o.optString("sA").isBlank() || g.o.optString("sB").isBlank()) -> "Préparation des dés…" to Px.Muted
            g.turn == idx -> "À toi de jouer" to Px.Accent
            else -> "Au tour de $other" to Px.Muted
        }
    }
}

/** Liste des parties et nouvelle partie. */
@Composable
fun GamesScreen(onBack: () -> Unit, onOpen: (String) -> Unit, presetChat: String? = null) {
    val svc by serviceState()
    val games by gamesState(emptyList<Game>()) { it.games() }
    val myId = svc?.games?.myId ?: ""
    var newOpen by remember { mutableStateOf(presetChat != null) }
    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        ScreenHeader("Jeux", onBack)
        Button(onClick = { newOpen = true }, enabled = svc != null, modifier = Modifier.fillMaxWidth().padding(16.dp, 8.dp)) { Text("🎮  Nouvelle partie", fontWeight = FontWeight.Bold) }
        if (games.isEmpty()) Text("Pas encore de partie. À deux avec un contact : échecs, dames, tavla, bataille navale, puissance 4… À plusieurs dans un groupe : okey, belote, petits chevaux, loup-garou, dessin, quiz… Les coups passent comme des messages : à portée ou de proche en proche.",
            color = Px.Muted, fontSize = 13.sp, modifier = Modifier.padding(20.dp))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 4.dp, 12.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(games, key = { it.id }) { g ->
                val (st, col) = statusOf(g, myId)
                val v2 = g.o.optInt("v") == 2
                val title = if (v2) salonTitle(g, myId) else if (g.type == GameTypes.QUIZ) "Quiz · ${QuizBank.categoryLabel(g.o.optString("cat"))}" else "${GameTypes.label(g.type)} contre ${g.players.firstOrNull { it != myId }?.let { g.name(it) } ?: "?"}"
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Px.Card).clickable { onOpen(g.id) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (v2) Engines.of(g.type)?.emoji ?: "🎮" else GameTypes.emoji(g.type), fontSize = 28.sp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, color = Color.White, fontWeight = FontWeight.Bold)
                        Text(st, color = col, fontSize = 13.sp)
                    }
                    Text(stamp(g.updated), color = Px.Muted, fontSize = 11.sp)
                }
            }
        }
    }
    if (newOpen) NewGameDialog(presetChat, onDismiss = { newOpen = false }, onCreated = { newOpen = false; onOpen(it) })
}

@Composable
private fun NewGameDialog(presetChat: String?, onDismiss: () -> Unit, onCreated: (String) -> Unit) {
    val svc by serviceState()
    val scope = rememberCoroutineScope()
    var type by remember { mutableStateOf<String?>(null) }
    var quizCat by remember { mutableStateOf("melange") }
    var word by remember { mutableStateOf("") }
    val contacts by dbState(emptyList<fr.proximo.app.core.Contact>()) { it.acceptedContacts() }
    val groups by dbState(emptyList<fr.proximo.app.core.Group>()) { it.groups() }
    val presetIsGroup = presetChat != null && groups.any { it.id == presetChat } && contacts.none { it.id == presetChat }
    val engine = type?.let { Engines.of(it) }
    // Qui peut jouer à quoi : à deux avec un contact, à plusieurs dans un groupe.
    val withContact = engine == null || engine.min <= 2
    val withGroup = type == GameTypes.QUIZ || engine != null
    val wordOk = type != Pendu.type || Pendu.clean(word) != null
    fun start(chat: String) {
        val t = type ?: return
        scope.launch {
            val id = withContext(Dispatchers.IO) { when { t == GameTypes.QUIZ -> svc?.games?.inviteQuiz(chat, quizCat); engine != null -> svc?.games?.createLobby(t, chat, word.takeIf { t == Pendu.type }); else -> svc?.games?.invite(t, chat) } }
            if (id != null) onCreated(id) else svc?.messenger?.event("Impossible de lancer cette partie ici")
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Px.Card,
        title = { Text(if (type == null) "Choisis un jeu" else engine?.label ?: GameTypes.label(type!!), color = Color.White) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (type == null) {
                    @Composable fun line(t: String, emoji: String, label: String, about: String) {
                        Row(Modifier.fillMaxWidth().clickable { type = t }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(emoji, fontSize = 24.sp); Spacer(Modifier.width(10.dp))
                            Column { Text(label, color = Color.White, fontWeight = FontWeight.Bold); Text(about, color = Px.Muted, fontSize = 12.sp) }
                        }
                    }
                    if (presetChat == null || !presetIsGroup) {
                        Text("À deux", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Engines.ALL.filter { it.max == 2 }.forEach { line(it.type, it.emoji, it.label, it.about) }
                        listOf(GameTypes.TAVLA, GameTypes.P4, GameTypes.MORPION).forEach { t -> line(t, GameTypes.emoji(t), GameTypes.label(t), when (t) { GameTypes.MORPION -> "À deux · aligner 3 symboles"; GameTypes.P4 -> "À deux · aligner 4 jetons"; else -> "À deux · backgammon, dés équitables" }) }
                    }
                    Text(if (presetChat != null && !presetIsGroup) "À deux aussi" else "À plusieurs (dans un groupe)", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    Engines.ALL.filter { it.max > 2 && (presetChat == null || presetIsGroup || it.min <= 2) }.forEach { line(it.type, it.emoji, it.label, it.about) }
                    line(GameTypes.QUIZ, GameTypes.emoji(GameTypes.QUIZ), "Quiz", "À deux ou en groupe · 10 questions")
                    if (presetIsGroup) Text("Les jeux à deux se lancent depuis la discussion avec un contact.", color = Px.Muted, fontSize = 12.sp)
                    else if (presetChat != null) Text("La belote et le loup-garou se lancent depuis un groupe.", color = Px.Muted, fontSize = 12.sp)
                } else {
                    engine?.let { Text(it.about, color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                    if (type == GameTypes.QUIZ) {
                        Text("Thème", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        QuizBank.CATEGORIES.forEach { (c, l) -> Text((if (quizCat == c) "● " else "○ ") + l, color = Color.White, modifier = Modifier.fillMaxWidth().clickable { quizCat = c }.padding(vertical = 6.dp)) }
                        Spacer(Modifier.height(8.dp))
                    }
                    if (type == Pendu.type) {
                        androidx.compose.material3.OutlinedTextField(word, { word = it.take(20) }, singleLine = true, label = { Text("Ton mot secret (3 à 16 lettres)") }, modifier = Modifier.fillMaxWidth())
                        if (word.isNotBlank() && !wordOk) Text("Des lettres seulement, de 3 à 16.", color = Px.Warn, fontSize = 12.sp)
                        Spacer(Modifier.height(8.dp))
                    }
                    if (presetChat != null) {
                        val name = contacts.firstOrNull { it.id == presetChat }?.name ?: groups.firstOrNull { it.id == presetChat }?.name ?: "cette discussion"
                        if (!presetIsGroup && !withContact) Text("Ce jeu se joue à ${engine?.min} : lance-le depuis un groupe.", color = Px.Warn, fontSize = 13.sp)
                        else if (presetIsGroup && !withGroup) Text("Ce jeu se joue à deux : lance-le depuis la discussion avec un contact.", color = Px.Warn, fontSize = 13.sp)
                        else Button(onClick = { start(presetChat) }, enabled = wordOk, modifier = Modifier.fillMaxWidth()) { Text(if (presetIsGroup) "Proposer dans $name" else "Inviter $name") }
                    } else {
                        if (withContact) {
                            Text("Avec qui ?", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            if (contacts.isEmpty()) Text("Ajoute d'abord des contacts (radar ou QR code).", color = Px.Warn, fontSize = 13.sp)
                            contacts.forEach { c -> Text(c.name, color = if (wordOk) Color.White else Px.Muted, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().clickable(enabled = wordOk) { start(c.id) }.padding(vertical = 9.dp)) }
                        }
                        if (withGroup) {
                            Text("Dans quel groupe ?", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                            if (groups.isEmpty()) Text("Crée d'abord un groupe (Discussions → bouton Nouveau groupe, en haut).", color = Px.Warn, fontSize = 13.sp)
                            groups.forEach { gr -> Text("👥 ${gr.name}", color = if (wordOk) Color.White else Px.Muted, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().clickable(enabled = wordOk) { start(gr.id) }.padding(vertical = 9.dp)) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { if (type != null) type = null else onDismiss() }) { Text(if (type != null) "Retour" else "Fermer", color = Px.Muted) } },
    )
}

/** Une partie. */
@Composable
fun GameScreen(id: String, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val svc by serviceState()
    val games = svc?.games
    val scope = rememberCoroutineScope()
    val loaded by gamesState<Pair<Boolean, Game?>>(false to null) { true to it.game(id) }
    var confirmResign by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        ScreenHeader("Jeux", onBack)
        val g = loaded.second
        if (!loaded.first || games == null) { Text("Chargement…", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        if (g == null) { Text("Partie introuvable.", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        val me = games.myId
        val idx = g.players.indexOf(me)
        val (st, col) = statusOf(g, me)
        if (g.o.optInt("v") == 2) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) { SalonGame(g, games, onBack, onOpen) }
            return@Column
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (g.type != GameTypes.QUIZ) {
                val other = g.players.firstOrNull { it != me }?.let { g.name(it) } ?: "?"
                Text("${GameTypes.emoji(g.type)} ${GameTypes.label(g.type)} contre $other", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(st, color = col, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            }
            val myTurn = g.status == "play" && g.turn == idx
            fun play(m: String) { scope.launch { val ok = withContext(Dispatchers.IO) { games.play(id, m) }; if (!ok) svc?.messenger?.event("Coup impossible") } }
            when (g.type) {
                GameTypes.MORPION -> MorpionBoard(g.o.optString("b", Morpion.EMPTY), myTurn) { play(it.toString()) }
                GameTypes.P4 -> P4Board(g.o.optString("b", Puissance4.EMPTY), myTurn) { play(it.toString()) }
                GameTypes.TAVLA -> TavlaBoard(g, idx, myTurn && games.tavlaDice(g) != null, games) { play(it) }
                GameTypes.QUIZ -> QuizView(g, me, games)
            }
            Spacer(Modifier.height(16.dp))
            if (g.type != GameTypes.QUIZ) {
                if (g.status == "invite" && g.host != me) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { scope.launch(Dispatchers.IO) { games.accept(id) } }) { Text("Accepter", fontWeight = FontWeight.Bold) }
                    OutlinedButton(onClick = { scope.launch(Dispatchers.IO) { games.decline(id) } }) { Text("Refuser") }
                }
                if (g.status == "invite" && g.host == me) Text("Invitation envoyée. Elle arrivera dès que vos téléphones seront reliés, en direct ou par d'autres téléphones.", color = Px.Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
                if (g.status == "play") TextButton(onClick = { confirmResign = true }) { Text("Abandonner", color = Px.Danger) }
                if (g.status == "over" || g.status == "declined") Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { scope.launch { val nid = withContext(Dispatchers.IO) { games.rematch(id) }; if (nid != null) onOpen(nid) } }) { Text("Revanche", fontWeight = FontWeight.Bold) }
                    OutlinedButton(onClick = { scope.launch { withContext(Dispatchers.IO) { games.delete(id) }; onBack() } }) { Text("Effacer") }
                }
            } else if (g.status == "over" || g.o.optJSONObject("scores")?.has(me) == true) {
                TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { games.delete(id) }; onBack() } }) { Text("Effacer ce quiz", color = Px.Muted) }
            }
        }
        if (confirmResign) AlertDialog(
            onDismissRequest = { confirmResign = false }, containerColor = Px.Card,
            title = { Text("Abandonner la partie ?", color = Color.White) },
            confirmButton = { TextButton(onClick = { confirmResign = false; scope.launch(Dispatchers.IO) { games.resign(id) } }) { Text("Abandonner", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { confirmResign = false }) { Text("Continuer", color = Px.Muted) } },
        )
    }
}

// ===================== Morpion =====================
@Composable
private fun MorpionBoard(b: String, enabled: Boolean, onCell: (Int) -> Unit) {
    val win = Morpion.winLine(b)?.toSet() ?: emptySet()
    Column(Modifier.fillMaxWidth(0.85f).aspectRatio(1f)) {
        for (r in 0 until 3) Row(Modifier.weight(1f).fillMaxWidth()) {
            for (c in 0 until 3) {
                val i = r * 3 + c
                val ch = b[i]
                Box(Modifier.weight(1f).fillMaxSize().padding(4.dp).clip(RoundedCornerShape(14.dp)).background(if (i in win) Px.Accent.copy(alpha = 0.35f) else Px.Card)
                    .clickable(enabled = enabled && ch == '.') { onCell(i) }, contentAlignment = Alignment.Center) {
                    Text(when (ch) { 'X' -> "✕"; 'O' -> "◯"; else -> "" }, color = if (ch == 'X') Px.Accent else Px.Warn, fontSize = 52.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

// ===================== Puissance 4 =====================
@Composable
private fun P4Board(b: String, enabled: Boolean, onCol: (Int) -> Unit) {
    val win = Puissance4.winCells(b)?.toSet() ?: emptySet()
    Column(Modifier.fillMaxWidth().aspectRatio(7f / 6f).clip(RoundedCornerShape(16.dp)).background(Color(0xFF1D4ED8)).padding(6.dp)) {
        for (r in 0 until Puissance4.ROWS) Row(Modifier.weight(1f).fillMaxWidth()) {
            for (c in 0 until Puissance4.COLS) {
                val i = r * Puissance4.COLS + c
                val ch = b[i]
                Box(Modifier.weight(1f).fillMaxSize().padding(3.dp).clickable(enabled = enabled && Puissance4.legal(b, c)) { onCol(c) }, contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxSize().clip(CircleShape).background(when (ch) { 'R' -> Color(0xFFEF4444); 'J' -> Color(0xFFFACC15); else -> Px.Bg })
                        .then(if (i in win) Modifier.border(3.dp, Color.White, CircleShape) else Modifier))
                }
            }
        }
    }
    Text(if (enabled) "Touche une colonne pour y lâcher ton jeton" else "", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
}

// ===================== Tavla =====================
@Composable
private fun TavlaBoard(g: Game, me: Int, myTurn: Boolean, games: Games, onPlay: (String) -> Unit) {
    val state0 = remember(g.o.optString("b")) { Tavla.decodeState(g.o.optString("b")) }
    val dice = games.tavlaDice(g)
    val legal = remember(g.o.optString("b"), dice, myTurn) { if (myTurn && dice != null) Tavla.legalSequences(state0, me, dice.first, dice.second) else emptyList() }
    val chosen = remember(g.n) { mutableStateListOf<TMove>() }
    var selected by remember(g.n) { mutableIntStateOf(Int.MIN_VALUE) }
    val state = remember(g.n, chosen.size) { var s = state0; for (m in chosen) s = Tavla.apply(s, me, m); s }
    val options = legal.filter { seq -> seq.size > chosen.size && seq.subList(0, chosen.size) == chosen.toList() }.map { it[chosen.size] }
    val complete = myTurn && legal.any { it == chosen.toList() }
    val fromChoices = options.map { it.from }.toSet()
    val targets = options.filter { it.from == selected }

    // Le joueur 1 voit le plateau retourné : ses dames avancent toujours vers le bas à droite.
    fun view(i: Int) = if (me == 0) i else 23 - i
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Toi : ${if (me == 0) "⚪ blanc" else "⚫ noir"} · sorties ${state.off[me]}/15", color = Color.White, fontSize = 13.sp)
            Spacer(Modifier.width(10.dp))
            Text("Adversaire : sorties ${state.off[1 - me]}/15", color = Px.Muted, fontSize = 13.sp)
        }
        Spacer(Modifier.height(8.dp))
        Canvas(Modifier.fillMaxWidth().aspectRatio(1.25f).clip(RoundedCornerShape(12.dp)).background(Color(0xFF3F2A1D)).pointerInput(g.n, chosen.size, selected, myTurn) {
            detectTapGestures { pos ->
                if (!myTurn) return@detectTapGestures
                val w = size.width.toFloat(); val h = size.height.toFloat(); val barW = w * 0.08f; val colW = (w - barW) / 12f
                // Case touchée (vue) -> index réel ; la barre centrale = ma barre ; à droite au-delà : sortie.
                val inBar = pos.x > 6 * colW && pos.x < 6 * colW + barW
                val top = pos.y < h / 2
                val tapped: Int = if (inBar) Tavla.BAR else {
                    val c = if (pos.x < 6 * colW) (pos.x / colW).toInt() else 6 + ((pos.x - 6 * colW - barW) / colW).toInt()
                    val v = if (top) 12 + c else 11 - c.coerceIn(0, 11)
                    view(v.coerceIn(0, 23))
                }
                val target = targets.firstOrNull { it.to == tapped }
                if (target != null) { chosen.add(target); selected = Int.MIN_VALUE }
                else if (tapped in fromChoices) selected = tapped
                else if (inBar && Tavla.BAR in fromChoices) selected = Tavla.BAR
                else selected = Int.MIN_VALUE
            }
        }) {
            val w = size.width; val h = size.height; val barW = w * 0.08f; val colW = (w - barW) / 12f
            val r = minOf(colW * 0.42f, h / 22f)
            drawRect(Color(0xFF5B3A26), Offset(6 * colW, 0f), Size(barW, h))
            for (v in 0 until 24) {
                val top = v >= 12
                val c = if (top) v - 12 else 11 - v
                val x0 = if (c < 6) c * colW else 6 * colW + barW + (c - 6) * colW
                val real = view(v)
                val tri = Path().apply {
                    if (top) { moveTo(x0, 0f); lineTo(x0 + colW, 0f); lineTo(x0 + colW / 2, h * 0.42f) } else { moveTo(x0, h); lineTo(x0 + colW, h); lineTo(x0 + colW / 2, h * 0.58f) }
                    close()
                }
                val isTarget = targets.any { it.to == real }
                drawPath(tri, if (isTarget) Px.Accent.copy(alpha = 0.8f) else if (v % 2 == 0) Color(0xFFD6B48A) else Color(0xFF8C3B2E))
                val n = state.points[real]
                val cnt = kotlin.math.abs(n)
                val white = n > 0
                for (k in 0 until minOf(cnt, 5)) {
                    val cy = if (top) r + k * 2 * r else h - r - k * 2 * r
                    drawCircle(if (white) Color(0xFFF8FAFC) else Color(0xFF111827), r * 0.92f, Offset(x0 + colW / 2, cy))
                    val topChecker = k == minOf(cnt, 5) - 1
                    val ring = when { real == selected && topChecker -> Px.Accent; real in fromChoices && topChecker -> Px.Warn; else -> Color(0xFF6B7280) }
                    drawCircle(ring, r * 0.92f, Offset(x0 + colW / 2, cy), style = Stroke(if (ring == Color(0xFF6B7280)) 2f else 5f))
                }
                if (cnt > 5) drawContext.canvas.nativeCanvas.drawText("$cnt", x0 + colW / 2 - r / 2, if (top) 9 * r + r / 2 else h - 9 * r + r / 2, android.graphics.Paint().apply { color = android.graphics.Color.RED; textSize = r * 1.1f; isFakeBoldText = true })
            }
            // Barre : mes dames en bas, celles de l'adversaire en haut.
            for (p in 0..1) for (k in 0 until state.bar[p]) {
                val mineBar = p == me
                val cy = if (mineBar) h / 2 + r + k * 2 * r else h / 2 - r - k * 2 * r
                drawCircle(if (p == 0) Color(0xFFF8FAFC) else Color(0xFF111827), r * 0.92f, Offset(6 * colW + barW / 2, cy))
                if (mineBar && selected == Tavla.BAR) drawCircle(Px.Accent, r * 0.92f, Offset(6 * colW + barW / 2, cy), style = Stroke(3f))
            }
        }
        Spacer(Modifier.height(8.dp))
        if (dice != null && g.status == "play") Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (myTurn) "Tes dés : " else "Dés de l'adversaire : ", color = Px.Muted, fontSize = 14.sp)
            Text("🎲 ${dice.first}  🎲 ${dice.second}", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        if (myTurn) {
            val bearOff = targets.firstOrNull { it.to == Tavla.OFF }
            if (bearOff != null) Button(onClick = { chosen.add(bearOff); selected = Int.MIN_VALUE }, modifier = Modifier.padding(top = 6.dp)) { Text("Sortir cette dame") }
            Text(when {
                legal.all { it.isEmpty() } -> "Aucun coup possible avec ces dés : passe ton tour."
                complete -> "Tour complet : valide pour l'envoyer."
                selected == Int.MIN_VALUE -> "Touche une de tes dames (en surbrillance quand elle peut bouger)."
                else -> "Touche une case en bleu pour la déplacer."
            }, color = Px.Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                if (chosen.isNotEmpty()) OutlinedButton(onClick = { chosen.clear(); selected = Int.MIN_VALUE }) { Text("Recommencer") }
                Button(onClick = { onPlay(Tavla.encode(chosen.toList())) }, enabled = complete) { Text(if (chosen.isEmpty() && complete) "Passer" else "Valider", fontWeight = FontWeight.Bold) }
            }
        } else g.o.optString("last").takeIf { it.isNotBlank() && g.status == "play" }?.let { Text("Dernier coup : ${it.replace("O", "sortie").replace("B", "barre")}", color = Px.Muted, fontSize = 11.sp) }
    }
}

// ===================== Quiz =====================
@Composable
private fun QuizView(g: Game, me: String, games: Games) {
    val scores = g.o.optJSONObject("scores")
    val done = scores?.has(me) == true
    val seed = g.o.optLong("seed")
    val questions = remember(g.id) { QuizBank.pick(g.o.optString("cat"), seed, g.o.optInt("cnt", 10)) }
    var playing by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    var score by remember { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf<Int?>(null) }
    var timeLeft by remember { mutableIntStateOf(20) }
    var startedAt by remember { mutableStateOf(0L) }
    Text("❓ Quiz · ${QuizBank.categoryLabel(g.o.optString("cat"))}", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    Text("Lancé par ${g.name(g.host)} · ${questions.size} questions, 20 secondes chacune", color = Px.Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp))
    if (!done && !playing) {
        Button(onClick = { playing = true; startedAt = System.currentTimeMillis() }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Jouer", fontWeight = FontWeight.Bold, fontSize = 17.sp) }
        Text("Tout le monde a les mêmes questions. Une fois commencé, ne quitte pas l'écran.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
    if (playing && index < questions.size) {
        val q = questions[index]
        val (answers, good) = remember(index) { QuizBank.shuffled(q, seed, index) }
        LaunchedEffect(index) { timeLeft = 20; while (timeLeft > 0 && picked == null) { delay(1000); timeLeft-- }; if (picked == null) picked = -1 }
        LaunchedEffect(picked) {
            if (picked != null) {
                if (picked == good) score++
                delay(1500)
                picked = null
                if (index + 1 >= questions.size) {
                    val ms = System.currentTimeMillis() - startedAt
                    val final = score
                    withContext(Dispatchers.IO) { games.quizDone(g.id, final, questions.size, ms) }
                    playing = false
                }
                index++
            }
        }
        Text("Question ${index + 1}/${questions.size} · score $score", color = Px.Muted, fontSize = 13.sp)
        LinearProgressIndicator(progress = { timeLeft / 20f }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), color = if (timeLeft <= 5) Px.Danger else Px.Accent, trackColor = Px.Card2)
        Text(q.q, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 10.dp))
        answers.forEachIndexed { i, a ->
            val bg = when { picked == null -> Px.Card; i == good -> Px.Ok.copy(alpha = 0.6f); i == picked -> Px.Danger.copy(alpha = 0.6f); else -> Px.Card }
            Text(a, color = Color.White, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(bg)
                .clickable(enabled = picked == null) { picked = i }.padding(16.dp, 14.dp))
        }
        if (picked == -1) Text("Temps écoulé !", color = Px.Warn, modifier = Modifier.padding(top = 6.dp))
    }
    // Résultats : les scores arrivent au fil des passages.
    val rows = remember(scores?.toString()) {
        val l = ArrayList<Triple<String, Int, Long>>()
        scores?.keys()?.forEach { k -> val o = scores.getJSONObject(k); l.add(Triple(if (k == me) "Toi" else o.optString("n", g.name(k)), o.optInt("s"), o.optLong("ms"))) }
        l.sortedWith(compareByDescending<Triple<String, Int, Long>> { it.second }.thenBy { it.third })
    }
    if (rows.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        Text("Classement", color = Px.Accent, fontWeight = FontWeight.Bold)
        rows.forEachIndexed { i, (n, s, ms) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).background(Px.Card, RoundedCornerShape(12.dp)).padding(12.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(when (i) { 0 -> "🥇"; 1 -> "🥈"; 2 -> "🥉"; else -> "${i + 1}." }, fontSize = 18.sp)
                Spacer(Modifier.width(10.dp))
                Text(n, color = Color.White, modifier = Modifier.weight(1f))
                Text("$s/${questions.size} · ${ms / 1000} s", color = Px.Muted)
            }
        }
        Text("Les scores des autres arrivent dès que leurs téléphones croisent le tien.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
