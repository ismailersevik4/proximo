package fr.proximo.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.game.Battleship
import fr.proximo.app.game.Belote
import fr.proximo.app.game.Chess
import fr.proximo.app.game.Couleurs
import fr.proximo.app.game.Dessin
import fr.proximo.app.game.Draughts
import fr.proximo.app.game.Engines
import fr.proximo.app.game.Game
import fr.proximo.app.game.Games
import fr.proximo.app.game.LoupGarou
import fr.proximo.app.game.Ludo
import fr.proximo.app.game.Memory
import fr.proximo.app.game.Okey
import fr.proximo.app.game.Pendu
import fr.proximo.app.game.ints
import fr.proximo.app.game.strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * Écrans des jeux du salon : échecs, dames, bataille navale, petits chevaux, memory, pendu, okey, couleurs, belote, loup-garou, dessin.
 */

private fun pname(g: Game, i: Int): String = g.players.getOrNull(i)?.let { g.name(it) } ?: "?"

/** Texte d'état d'une partie du salon, vu par moi. */
fun salonStatus(g: Game, me: String): Pair<String, Color> {
    val e = Engines.of(g.type) ?: return "Jeu inconnu : mets Proximo à jour" to Px.Warn
    val idx = g.players.indexOf(me); val st = g.o.optJSONObject("s")
    return when (g.status) {
        "lobby" -> when {
            g.host == me -> "Salon ouvert · ${g.o.optJSONObject("hc")?.length() ?: 1} inscrit(s)" to Px.Accent
            g.o.optString("my").isNotBlank() -> "Inscrit · en attente du départ" to Px.Muted
            else -> "${g.name(g.host)} t'invite" to Px.Warn
        }
        "reveal" -> "Préparation de la partie…" to Px.Muted
        "over" -> {
            if (st == null) return "Partie annulée" to Px.Muted
            val w = e.winners(st)
            when { w.isEmpty() -> st.optString("why").ifBlank { "Pas de gagnant" } to Px.Muted; idx in w -> "Gagné 🏆" to Px.Ok; else -> "Perdu" to Px.Muted }
        }
        else -> when {
            st == null -> "…" to Px.Muted
            e.ordered -> if (e.turn(st) == idx) "À toi de jouer" to Px.Accent else "Au tour de ${pname(g, e.turn(st))}" to Px.Muted
            e === LoupGarou -> if (idx in LoupGarou.waiting(st)) "À toi d'agir" to Px.Accent else (if (st.optString("ph") == "night") "La nuit…" else "Le village vote") to Px.Muted
            else -> if (Dessin.drawer(st) == idx) "À toi de dessiner" to Px.Accent else "${pname(g, Dessin.drawer(st))} dessine" to Px.Muted
        }
    }
}

fun salonTitle(g: Game, me: String): String {
    val e = Engines.of(g.type) ?: return "Jeu"
    val pl = g.players
    return when { g.status == "lobby" -> "${e.label} · salon"; pl.size == 2 -> "${e.label} contre ${pl.firstOrNull { it != me }?.let { g.name(it) } ?: "?"}"; else -> "${e.label} · ${pl.size} joueurs" }
}

/** Une partie du salon : salon d'attente, plateau, règles, boutons. */
@Composable
fun SalonGame(g: Game, games: Games, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val e = games.engineOf(g)
    if (e == null) { Text("Ce jeu n'existe pas dans cette version de Proximo. Mets l'appli à jour.", color = Px.Warn, modifier = Modifier.padding(20.dp)); return }
    val svc by serviceState()
    val scope = rememberCoroutineScope()
    val me = games.myId; val idx = games.myIndex(g); val st = games.stateOf(g)
    var confirmQuit by remember { mutableStateOf(false) }
    var showRules by remember { mutableStateOf(false) }
    var pickKick by remember { mutableStateOf(false) }
    // Au Loup-Garou, un joueur éliminé n'a pas à « quitter » : il sort de l'écran et la partie continue.
    val deadWolf = e === LoupGarou && g.status == "play" && st != null && idx >= 0 && !LoupGarou.alive(st, idx)
    fun play(m: String, quiet: Boolean = false) { scope.launch { val ok = withContext(Dispatchers.IO) { games.play(g.id, m) }; if (!ok && !quiet) svc?.messenger?.event("Coup impossible") } }
    val (status, col) = salonStatus(g, me)
    Text("${e.emoji} ${salonTitle(g, me)}", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    Text(status, color = col, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
    when {
        g.status == "lobby" -> Lobby(g, games, e.min, e.max)
        g.status == "reveal" -> Text("Tirage au sort : chaque téléphone envoie sa part du hasard. La partie commence dès que tous les joueurs sont joints.", color = Px.Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        st == null -> Text("La partie a été annulée avant de commencer.", color = Px.Muted, fontSize = 13.sp)
        else -> {
            val live = g.status == "play"
            val myTurn = live && e.ordered && e.turn(st) == idx
            when (e) {
                Chess -> ChessBoard(st, idx, myTurn) { play(it) }
                Draughts -> DraughtsBoard(st, idx, myTurn) { play(it) }
                Battleship -> BattleshipView(g, games, st, idx, myTurn) { play(it) }
                Ludo -> LudoView(g, st, idx, myTurn) { play(it) }
                Memory -> MemoryView(g, st, idx, myTurn) { play(it) }
                Pendu -> PenduView(g, games, st, idx, myTurn) { play(it) }
                Okey -> OkeyView(g, st, idx, myTurn) { play(it) }
                Couleurs -> CouleursView(g, st, idx, myTurn) { play(it) }
                Belote -> BeloteView(g, st, idx, myTurn) { play(it) }
                LoupGarou -> LoupView(g, st, idx, live) { play(it) }
                Dessin -> DessinView(g, st, idx, live) { m -> play(m, quiet = true) }
                else -> {}
            }
            if (g.status == "over") {
                Spacer(Modifier.height(10.dp))
                val w = e.winners(st)
                Text(when { w.isEmpty() -> "Pas de gagnant"; else -> "🏆 " + w.joinToString(", ") { pname(g, it) } }, color = Px.Ok, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                st.optString("why").takeIf { it.isNotBlank() }?.let { Text(it, color = Px.Muted, fontSize = 13.sp) }
                g.o.optJSONArray("cheat")?.ints()?.forEach { Text("⚠️ ${pname(g, it)} n'a pas répondu selon ce qu'il avait scellé au départ : il a triché.", color = Px.Danger, fontSize = 13.sp, textAlign = TextAlign.Center) }
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    TextButton(onClick = { showRules = !showRules }) { Text(if (showRules) "Cacher les règles" else "📖 Règles du jeu", color = Px.Accent) }
    if (showRules) Text(e.rules, color = Px.Muted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Px.Card).padding(12.dp))
    Spacer(Modifier.height(6.dp))
    if (g.status == "reveal" || g.status == "play") {
        TextButton(onClick = { scope.launch(Dispatchers.IO) { games.resync(g.id) }; svc?.messenger?.event("Demande envoyée aux autres joueurs") }) { Text("🔄 Resynchroniser", color = Px.Accent) }
        Text("Partie bloquée ? Ton téléphone redemande aux autres les coups qui se sont perdus.", color = Px.Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
        if (g.host == me && g.players.size > 2) TextButton(onClick = { pickKick = true }) { Text("Écarter un joueur absent", color = Px.Warn) }
    }
    when (g.status) {
        "lobby", "reveal", "play" -> if (deadWolf) Text("Tu es éliminé : tu peux fermer cet écran, la partie continue sans toi.", color = Px.Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
            else TextButton(onClick = { confirmQuit = true }) { Text(if (g.status == "lobby" && g.host == me) "Annuler la partie" else "Quitter la partie", color = Px.Danger) }
        else -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (e !== Pendu) Button(onClick = { scope.launch { val nid = withContext(Dispatchers.IO) { games.rematch(g.id) }; if (nid != null) onOpen(nid) } }) { Text("Rejouer", fontWeight = FontWeight.Bold) }
            OutlinedButton(onClick = { scope.launch { withContext(Dispatchers.IO) { games.delete(g.id) }; onBack() } }) { Text("Effacer") }
        }
    }
    if (confirmQuit) AlertDialog(
        onDismissRequest = { confirmQuit = false }, containerColor = Px.Card,
        title = { Text("Quitter la partie ?", color = Color.White) },
        text = { Text(if (g.players.size > 2 && g.status != "lobby") "La partie s'arrêtera pour tout le monde." else "", color = Px.Muted) },
        confirmButton = { TextButton(onClick = { confirmQuit = false; val wasLobby = g.status == "lobby"; scope.launch { withContext(Dispatchers.IO) { games.resign(g.id); if (wasLobby) games.delete(g.id) }; if (wasLobby) onBack() } }) { Text("Quitter", color = Px.Danger) } },
        dismissButton = { TextButton(onClick = { confirmQuit = false }) { Text("Rester", color = Px.Muted) } },
    )
    if (pickKick) {
        // Au Loup-Garou la partie continue sans le joueur écarté ; ailleurs les règles ne le permettent pas : on le dit avant.
        val goesOn = e === LoupGarou && g.status == "play" && st != null
        val who = g.players.indices.filter { g.players[it] != me && (!goesOn || LoupGarou.alive(st!!, it)) }
        AlertDialog(
            onDismissRequest = { pickKick = false }, containerColor = Px.Card,
            title = { Text("Écarter un joueur absent", color = Color.White) },
            text = { Column {
                Text(if (goesOn) "Le joueur choisi sera éliminé et la partie continuera sans lui. Touche son nom pour confirmer." else "Attention : ce jeu ne peut pas continuer avec un joueur en moins. Si tu écartes quelqu'un, la partie s'arrête pour tout le monde, sans gagnant. Touche son nom pour confirmer.", color = Px.Muted, fontSize = 13.sp)
                who.forEach { i -> Text("• ${pname(g, i)}", color = Color.White, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable {
                    pickKick = false; scope.launch { val ok = withContext(Dispatchers.IO) { games.kick(g.id, g.players[i]) }; if (!ok) svc?.messenger?.event("Impossible d'écarter ce joueur") } }.padding(vertical = 10.dp)) }
            } },
            confirmButton = { TextButton(onClick = { pickKick = false }) { Text("Annuler", color = Px.Muted) } },
        )
    }
}

@Composable
private fun Lobby(g: Game, games: Games, min: Int, max: Int) {
    val scope = rememberCoroutineScope()
    val me = games.myId; val joined = games.joined(g)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Px.Card).padding(14.dp)) {
        Text("Joueurs inscrits (${joined.size})", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        joined.forEach { Text((if (it == g.host) "👑 " else "• ") + g.name(it) + if (it == me) " (toi)" else "", color = Color.White, modifier = Modifier.padding(vertical = 3.dp)) }
        Text(if (min == max) "Il faut $min joueurs." else "De $min à $max joueurs.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        // Trop d'inscrits : l'hôte voit qui jouera vraiment (les autres seront prévenus au lancement).
        if (g.host == me && joined.size > max) Text("Seuls les $max premiers inscrits joueront : ${games.willPlay(g).joinToString(", ") { g.name(it) }}", color = Px.Warn, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
    Spacer(Modifier.height(12.dp))
    when {
        g.host == me && g.o.optBoolean("grp") -> {
            Button(onClick = { scope.launch(Dispatchers.IO) { games.start(g.id) } }, enabled = joined.size >= min, modifier = Modifier.fillMaxWidth()) { Text(if (joined.size >= min) "Lancer la partie" else "En attente de joueurs…", fontWeight = FontWeight.Bold) }
            Text("L'invitation est partie dans le groupe. Lance la partie quand tout le monde est inscrit.", color = Px.Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
        }
        g.host == me -> Text("Invitation envoyée. La partie commence dès que ton contact la rejoint.", color = Px.Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        me in joined || g.o.optString("my").isNotBlank() -> Text("Tu es inscrit. ${g.name(g.host)} va lancer la partie.", color = Px.Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        joined.size >= max -> Text("La partie est complète.", color = Px.Warn, fontSize = 13.sp)
        else -> Button(onClick = { scope.launch(Dispatchers.IO) { games.join(g.id) } }, modifier = Modifier.fillMaxWidth()) { Text("Rejoindre la partie", fontWeight = FontWeight.Bold) }
    }
}

/** Les joueurs, avec un texte par joueur (score, cartes…) ; le joueur attendu est entouré. */
@Composable
private fun Players(g: Game, me: Int, current: Int, colors: List<Color>? = null, info: (Int) -> String) {
    g.players.indices.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { i ->
                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Px.Card).border(2.dp, if (i == current) Px.Accent else Color.Transparent, RoundedCornerShape(10.dp)).padding(8.dp, 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (colors != null) { Box(Modifier.size(10.dp).clip(CircleShape).background(colors[i % colors.size])); Spacer(Modifier.width(5.dp)) }
                        Text(if (i == me) "Toi" else pname(g, i), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    Text(info(i), color = Px.Muted, fontSize = 12.sp, maxLines = 1)
                }
            }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

// ===================== Échecs =====================
private val CHESS_GLYPH = mapOf('k' to "♚︎", 'q' to "♛︎", 'r' to "♜︎", 'b' to "♝︎", 'n' to "♞︎", 'p' to "♟︎")

@Composable
private fun ChessBoard(st: JSONObject, idx: Int, myTurn: Boolean, play: (String) -> Unit) {
    val b = st.getString("b"); val flip = idx == 1
    var sel by remember(b) { mutableIntStateOf(-1) }
    var promo by remember(b) { mutableStateOf<Pair<Int, Int>?>(null) }
    val moves = remember(b, myTurn) { if (myTurn) Chess.legalMoves(st, idx) else emptyList() }
    val targets = moves.filter { it.first == sel }.map { it.second }
    val last = st.optString("last"); val lastSq = if (last.length == 4) listOf(Chess.sq(last.take(2)), Chess.sq(last.drop(2))) else emptyList()
    if (st.optBoolean("chk") && !Chess.over(st)) Text("Échec !", color = Px.Warn, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
    Column(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp))) {
        for (vr in 0..7) Row(Modifier.weight(1f)) {
            for (vc in 0..7) {
                val i = if (flip) (7 - vr) * 8 + (7 - vc) else vr * 8 + vc
                val dark = (i / 8 + i % 8) % 2 == 1; val pc = b[i]
                val bg = when { i == sel -> Color(0xFF22B8CF); i in lastSq -> if (dark) Color(0xFFA9A23A) else Color(0xFFD2D56C); dark -> Color(0xFF8B5E3C); else -> Color(0xFFE8D2A6) }
                Box(Modifier.weight(1f).fillMaxHeight().background(bg).clickable(enabled = myTurn) {
                    when {
                        i in targets -> { if (Chess.needsPromotion(st, sel, i)) promo = sel to i else play(Chess.name(sel) + Chess.name(i)); sel = -1 }
                        pc != '.' && pc.isUpperCase() == (idx == 0) -> sel = i
                        else -> sel = -1
                    }
                }, contentAlignment = Alignment.Center) {
                    if (pc != '.') Text(CHESS_GLYPH[pc.lowercaseChar()] ?: "", fontSize = 30.sp,
                        style = TextStyle(color = if (pc.isUpperCase()) Color.White else Color(0xFF111111), shadow = Shadow(if (pc.isUpperCase()) Color.Black else Color(0x66FFFFFF), blurRadius = 5f)))
                    if (i in targets) Box(Modifier.size(13.dp).clip(CircleShape).background(Color(0xCC22D3EE)))
                }
            }
        }
    }
    Text(if (idx == 0) "Tu as les blancs" else "Tu as les noirs", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    promo?.let { (f, t) ->
        AlertDialog(onDismissRequest = { promo = null }, containerColor = Px.Card, title = { Text("Promotion du pion", color = Color.White) },
            text = { Column { listOf('q' to "Dame", 'r' to "Tour", 'b' to "Fou", 'n' to "Cavalier").forEach { (c, l) ->
                Text("${CHESS_GLYPH[c]}  $l", color = Color.White, fontSize = 18.sp, modifier = Modifier.fillMaxWidth().clickable { promo = null; play(Chess.name(f) + Chess.name(t) + c) }.padding(vertical = 10.dp)) } } },
            confirmButton = { TextButton(onClick = { promo = null }) { Text("Annuler", color = Px.Muted) } })
    }
}

// ===================== Dames =====================
@Composable
private fun DraughtsBoard(st: JSONObject, idx: Int, myTurn: Boolean, play: (String) -> Unit) {
    val b = st.getString("b"); val flip = idx == 1
    var path by remember(b) { mutableStateOf(listOf<Int>()) }
    val moves = remember(b, myTurn) { if (myTurn) Draughts.legalMoves(b, idx) else emptyList() }
    val starts = moves.map { it.path[0] }.toSet()
    val nexts = if (path.isEmpty()) emptySet() else moves.filter { it.path.size > path.size && it.path.take(path.size) == path }.map { it.path[path.size] }.toSet()
    val last = st.optString("last").split("-").mapNotNull { it.toIntOrNull() }
    if (myTurn && moves.any { it.taken.isNotEmpty() }) Text("Prise obligatoire", color = Px.Warn, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
    Column(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp))) {
        for (vr in 0..9) Row(Modifier.weight(1f)) {
            for (vc in 0..9) {
                val i = if (flip) (9 - vr) * 10 + (9 - vc) else vr * 10 + vc
                val dark = (i / 10 + i % 10) % 2 == 1; val pc = b[i]
                val bg = when { i in path -> Color(0xFF22B8CF); i in last && dark -> Color(0xFF7A7A2E); dark -> Color(0xFF6B4423); else -> Color(0xFFE8D2A6) }
                Box(Modifier.weight(1f).fillMaxHeight().background(bg).clickable(enabled = myTurn && dark) {
                    when {
                        path.isNotEmpty() && i in nexts -> { val np = path + i; val full = moves.firstOrNull { it.path == np }; if (full != null) { play(Draughts.encode(full)); path = emptyList() } else path = np }
                        i in starts -> path = listOf(i)
                        else -> path = emptyList()
                    }
                }, contentAlignment = Alignment.Center) {
                    if (pc != '.') Box(Modifier.fillMaxWidth(0.78f).aspectRatio(1f).clip(CircleShape).background(if (pc.lowercaseChar() == 'w') Color(0xFFF5F5F5) else Color(0xFF1A1A1A))
                        .border(2.dp, if (path.isEmpty() && i in starts) Px.Accent else Color(0xFF888888), CircleShape), contentAlignment = Alignment.Center) {
                        if (pc.isUpperCase()) Text("♛︎", color = if (pc == 'W') Color(0xFF111111) else Color.White, fontSize = 15.sp)
                    }
                    if (i in nexts) Box(Modifier.size(12.dp).clip(CircleShape).background(Color(0xCC22D3EE)))
                }
            }
        }
    }
    Text(if (idx == 0) "Tu as les blancs" else "Tu as les noirs", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
}

// ===================== Bataille navale =====================
@Composable
private fun SeaGrid(known: String, ships: Set<Int>, last: Int, enabled: Boolean, width: Float, onCell: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth(width).aspectRatio(1f).clip(RoundedCornerShape(6.dp))) {
        for (r in 0..9) Row(Modifier.weight(1f)) {
            for (c in 0..9) {
                val i = r * 10 + c; val k = known[i]
                val bg = when (k) { 's' -> Color(0xFFB91C1C); 'x' -> Color(0xFFEA580C); 'o' -> Color(0xFF16324F); else -> if (i in ships) Color(0xFF64748B) else Color(0xFF1E4976) }
                Box(Modifier.weight(1f).fillMaxHeight().padding(0.5.dp).background(bg).border(if (i == last) 2.dp else 0.dp, if (i == last) Color.White else Color.Transparent)
                    .clickable(enabled = enabled && k == '.') { onCell(i) }, contentAlignment = Alignment.Center) {
                    when (k) { 'o' -> Text("•", color = Color(0xFF7DD3FC), fontSize = 12.sp); 'x', 's' -> Text("✕", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}

@Composable
private fun BattleshipView(g: Game, games: Games, st: JSONObject, idx: Int, myTurn: Boolean, play: (String) -> Unit) {
    val mine = st.getJSONArray("g").getString(idx); val theirs = st.getJSONArray("g").getString(1 - idx)
    val fleet = remember(g.id) { games.mySecret(g)?.let { s -> Battleship.fleet(s).flatten().toSet() } ?: emptySet() }
    val enemySecret = g.o.optJSONObject("sec")?.optString(g.players.getOrNull(1 - idx) ?: "") ?: ""
    val enemyFleet = remember(enemySecret) { if (enemySecret.length == 32) try { Battleship.fleet(fr.proximo.app.core.Hex.dec(enemySecret)).flatten().toSet() } catch (e: Exception) { emptySet() } else emptySet() }
    val hits = st.getJSONArray("hits").ints()
    val canShoot = myTurn && st.optString("ph") == "shot"
    Text("Mer adverse · ${hits[idx]} / ${Battleship.CELLS} cases touchées", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    Text(if (canShoot) "Touche une case pour tirer" else if (Battleship.over(st)) (if (enemySecret.length == 32) "Les bateaux adverses sont montrés en gris" else "Grille adverse pas encore vérifiée") else "En attente…", color = if (canShoot) Px.Accent else Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
    // Le dernier tir est entouré : le mien sur la mer adverse quand c'est à l'autre de tirer, le sien sur ma flotte quand c'est à moi.
    val lastShot = st.optInt("lastShot", -1); val myShotWasLast = st.optString("ph") == "shot" && Battleship.turn(st) != idx || Battleship.over(st) && idx in Battleship.winners(st)
    SeaGrid(mine, enemyFleet, if (myShotWasLast) lastShot else -1, canShoot, 1f) { play("s$it") }
    Spacer(Modifier.height(14.dp))
    Text("Ta flotte · ${hits[1 - idx]} / ${Battleship.CELLS} cases touchées", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(bottom = 6.dp))
    SeaGrid(theirs, fleet, if (!myShotWasLast) lastShot else -1, false, 0.62f) {}
}

// ===================== Petits chevaux =====================
private val LUDO_COLORS = listOf(Color(0xFFEF4444), Color(0xFF3B82F6), Color(0xFF22C55E), Color(0xFFEAB308))

@Composable
private fun LudoView(g: Game, st: JSONObject, idx: Int, myTurn: Boolean, play: (String) -> Unit) {
    val n = st.getInt("n"); val pos = (0 until n).map { st.getJSONArray("pos").getJSONArray(it).ints() }
    val die = st.getInt("die"); val turn = Ludo.turn(st)
    Players(g, idx, turn, LUDO_COLORS) { p -> "${pos[p].count { it == Ludo.END }} / 4 arrivés" }
    Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
        val c = center; val ring = size.minDimension * 0.37f; val cr = (2 * PI * ring / Ludo.RING).toFloat() * 0.44f
        fun at(square: Int, radius: Float): Offset { val a = 2 * PI * square / Ludo.RING - PI / 2; return Offset(c.x + radius * cos(a).toFloat(), c.y + radius * sin(a).toFloat()) }
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.WHITE; textSize = cr * 1.5f; textAlign = android.graphics.Paint.Align.CENTER; isFakeBoldText = true; isAntiAlias = true }
        for (k in 0 until Ludo.RING) {
            val owner = (0 until n).firstOrNull { Ludo.startOf(it, n) == k }
            drawCircle(owner?.let { LUDO_COLORS[it].copy(alpha = 0.55f) } ?: Color(0xFF24344F), cr, at(k, ring))
        }
        val step = ring / 7.6f
        for (p in 0 until n) { val sq = (Ludo.startOf(p, n) + Ludo.RING - 1) % Ludo.RING
            for (j in 1..6) drawCircle(LUDO_COLORS[p].copy(alpha = if (j == 6) 0.75f else 0.3f), cr * 0.9f, at(sq, ring - j * step)) }
        for (p in 0 until n) for (h in 0..3) {
            val v = pos[p][h]
            val o = when {
                v == -1 -> { val a = 2 * PI * Ludo.startOf(p, n) / Ludo.RING - PI / 2 + (h - 1.5) * 0.11; val r = ring + cr * 2.6f; Offset(c.x + r * cos(a).toFloat(), c.y + r * sin(a).toFloat()) }
                v < Ludo.RING -> at(Ludo.square(p, n, v), ring)
                else -> { val base = at((Ludo.startOf(p, n) + Ludo.RING - 1) % Ludo.RING, ring - (v - Ludo.RING + 1) * step); if (v == Ludo.END) Offset(base.x + (h - 1.5f) * cr * 0.5f, base.y) else base }
            }
            drawCircle(Color.White, cr * 0.98f, o); drawCircle(LUDO_COLORS[p], cr * 0.82f, o)
            drawContext.canvas.nativeCanvas.drawText("${h + 1}", o.x, o.y + cr * 0.5f, paint)
        }
    }
    if (st.has("lastDie")) Text("${if (st.optInt("lastBy") == idx) "Tu as" else pname(g, st.optInt("lastBy")) + " a"} fait ${st.optInt("lastDie")}", color = Px.Muted, fontSize = 12.sp)
    if (!Ludo.over(st)) {
        Text("${"⚀⚁⚂⚃⚄⚅"[die - 1]}  ${if (myTurn) "Ton dé : $die" else "Dé de ${pname(g, turn)} : $die"}", color = if (myTurn) Px.Accent else Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
        if (myTurn) {
            val can = Ludo.movable(st, idx)
            if (can.isEmpty()) Button(onClick = { play("p") }, modifier = Modifier.fillMaxWidth()) { Text("Passer (aucun cheval ne peut bouger)") }
            can.chunked(2).forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { row.forEach { h ->
                val v = pos[idx][h]
                Button(onClick = { play("h$h") }, modifier = Modifier.weight(1f)) { Text("Cheval ${h + 1} · " + when { v == -1 -> "sortir"; v + die == Ludo.END -> "arriver"; v + die >= Ludo.RING -> "monter"; else -> "avancer" }) }
            } } }
        }
    }
}

// ===================== Memory =====================
@Composable
private fun MemoryView(g: Game, st: JSONObject, idx: Int, myTurn: Boolean, play: (String) -> Unit) {
    val cards = st.getJSONArray("c").ints(); val found = st.getString("f"); val sc = st.getJSONArray("sc").ints()
    var first by remember(g.n) { mutableIntStateOf(-1) }
    val la = st.optInt("la", -1); val lb = st.optInt("lb", -1)
    Players(g, idx, Memory.turn(st)) { "${sc[it]} paire(s)" }
    Column(Modifier.fillMaxWidth()) {
        for (r in 0 until 5) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (c in 0 until 4) {
                val i = r * 4 + c
                val up = found[i] == '1' || i == first || (first == -1 && (i == la || i == lb))
                Box(Modifier.weight(1f).padding(vertical = 3.dp).aspectRatio(1.25f).clip(RoundedCornerShape(10.dp)).background(when { found[i] == '1' -> Color(0xFF14532D); up -> Px.Card2; else -> Px.AccentDark })
                    .clickable(enabled = myTurn && found[i] != '1' && i != first) { if (first == -1) first = i else { play("$first,$i"); first = -1 } }, contentAlignment = Alignment.Center) {
                    Text(if (up) Memory.SYMBOLS[cards[i] % Memory.SYMBOLS.size] else "?", fontSize = if (up) 28.sp else 22.sp, color = Color.White)
                }
            }
        }
    }
    if (st.has("lp") && first == -1 && la >= 0 && found[la] != '1') Text("Dernier essai de ${pname(g, st.optInt("lp"))} : pas une paire", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
}

// ===================== Pendu =====================
@Composable
private fun PenduView(g: Game, games: Games, st: JSONObject, idx: Int, myTurn: Boolean, play: (String) -> Unit) {
    val wrong = st.getInt("wrong"); val mask = st.getString("mask"); val tried = st.getString("tried")
    Canvas(Modifier.size(150.dp)) {
        val w = size.width; val h = size.height; val col = Color(0xFFCBD5E1); val s = Stroke(6f, cap = StrokeCap.Round)
        fun line(a: Offset, b: Offset) = drawLine(col, a, b, strokeWidth = 6f, cap = StrokeCap.Round)
        if (wrong >= 1) { line(Offset(w * .1f, h * .95f), Offset(w * .6f, h * .95f)); line(Offset(w * .25f, h * .95f), Offset(w * .25f, h * .05f)) }
        if (wrong >= 2) { line(Offset(w * .25f, h * .05f), Offset(w * .65f, h * .05f)); line(Offset(w * .65f, h * .05f), Offset(w * .65f, h * .18f)) }
        if (wrong >= 3) drawCircle(col, w * .09f, Offset(w * .65f, h * .27f), style = s)
        if (wrong >= 4) line(Offset(w * .65f, h * .36f), Offset(w * .65f, h * .62f))
        if (wrong >= 5) { line(Offset(w * .65f, h * .42f), Offset(w * .52f, h * .54f)); line(Offset(w * .65f, h * .42f), Offset(w * .78f, h * .54f)) }
        if (wrong >= 6) line(Offset(w * .65f, h * .62f), Offset(w * .54f, h * .8f))
        if (wrong >= 7) line(Offset(w * .65f, h * .62f), Offset(w * .76f, h * .8f))
    }
    Text("Erreurs : $wrong / ${Pendu.MAX_WRONG}", color = if (wrong >= 5) Px.Danger else Px.Muted, fontSize = 13.sp)
    Text(mask.toCharArray().joinToString(" "), color = Color.White, fontSize = if (mask.length > 11) 22.sp else 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 12.dp))
    val word = if (idx == 0) games.myExtra(g) else g.o.optString("shown")
    if (idx == 0) Text("Ton mot : $word", color = Px.Accent, fontSize = 14.sp)
    else if (Pendu.over(st)) Text(if (word.isNotBlank()) "Le mot était : $word" else "Le mot sera montré dès que le téléphone de ${pname(g, 0)} sera joint.", color = Px.Accent, fontSize = 14.sp)
    Spacer(Modifier.height(10.dp))
    val canGuess = myTurn && st.optString("ph") == "guess"
    ('A'..'Z').chunked(7).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
            row.forEach { ch ->
                val used = ch in tried; val good = ch in mask
                Box(Modifier.padding(vertical = 3.dp).size(40.dp).clip(RoundedCornerShape(8.dp)).background(when { good -> Color(0xFF14532D); used -> Color(0xFF3F1D1D); else -> Px.Card2 })
                    .clickable(enabled = canGuess && !used) { play("l$ch") }, contentAlignment = Alignment.Center) { Text("$ch", color = if (used) Px.Muted else Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp) }
            }
        }
    }
    if (idx == 0 && !Pendu.over(st)) Text("Ton téléphone répond tout seul à chaque lettre. Garde Proximo ouvert.", color = Px.Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
}

// ===================== Okey =====================
private val OKEY_COLORS = listOf(Color(0xFFD97706), Color(0xFF2563EB), Color(0xFF111111), Color(0xFFDC2626))

@Composable
private fun OkeyTile(k: Int, okey: Int, selected: Boolean = false, w: Dp = 38.dp, onClick: (() -> Unit)? = null) {
    Box(Modifier.padding(2.dp).size(w, w * 1.35f).clip(RoundedCornerShape(6.dp)).background(Color(0xFFFDF6E3)).border(if (selected) 3.dp else 1.dp, if (selected) Px.Accent else if (k == okey) Color(0xFFB45309) else Color(0xFFBBBBBB), RoundedCornerShape(6.dp))
        .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier), contentAlignment = Alignment.Center) {
        if (k == Okey.FAUX) Text("★", color = Color(0xFF15803D), fontSize = 20.sp)
        else Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${Okey.number(k)}", color = OKEY_COLORS[Okey.color(k)], fontSize = 19.sp, fontWeight = FontWeight.Bold)
            if (k == okey) Text("okey", color = Color(0xFFB45309), fontSize = 8.sp)
        }
    }
}

@Composable
private fun OkeyView(g: Game, st: JSONObject, idx: Int, myTurn: Boolean, play: (String) -> Unit) {
    val n = st.getInt("n"); val okey = st.getInt("okey"); val ph = st.getString("ph")
    val hand = st.getJSONArray("hands").getJSONArray(idx).ints()
    var byNumber by remember { mutableStateOf(false) }
    var sel by remember(g.n) { mutableIntStateOf(-1) }
    val sorted = if (byNumber) hand.sortedWith(compareBy({ if (it == Okey.FAUX) 99 else Okey.number(it) }, { it })) else hand.sorted()
    fun disc(p: Int) = st.getJSONArray("disc").getJSONArray(p).ints()
    Players(g, idx, Okey.turn(st)) { p -> disc(p).lastOrNull()?.let { "a jeté " + if (it == Okey.FAUX) "★" else "${Okey.number(it)} ${listOf("jaune", "bleu", "noir", "rouge")[Okey.color(it)]}" } ?: "—" }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Px.Card).padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) { OkeyTile(st.getInt("ind"), -1); Text("Indicateur", color = Px.Muted, fontSize = 11.sp) }
        Column(horizontalAlignment = Alignment.CenterHorizontally) { OkeyTile(okey, okey); Text("Joker", color = Px.Muted, fontSize = 11.sp) }
        Column(horizontalAlignment = Alignment.CenterHorizontally) { Text("${st.getJSONArray("pile").length()}", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold); Text("tuiles au tas", color = Px.Muted, fontSize = 11.sp) }
    }
    Spacer(Modifier.height(10.dp))
    if (Okey.over(st)) {
        val w = Okey.winners(st).firstOrNull()
        if (w != null) { Text("Main gagnante de ${pname(g, w)}", color = Px.Ok, fontSize = 13.sp)
            st.getJSONArray("hands").getJSONArray(w).ints().sorted().chunked(7).forEach { row -> Row { row.forEach { OkeyTile(it, okey, w = 34.dp) } } } }
    }
    Text("Tes tuiles", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    sorted.withIndex().chunked(8).forEach { row -> Row { row.forEach { (i, k) -> OkeyTile(k, okey, selected = i == sel, onClick = if (myTurn && ph == "discard") ({ sel = if (sel == i) -1 else i }) else null) } } }
    TextButton(onClick = { byNumber = !byNumber; sel = -1 }) { Text(if (byNumber) "Ranger par couleur" else "Ranger par numéro", color = Px.Muted, fontSize = 12.sp) }
    if (myTurn && ph == "draw") {
        val prev = (idx - 1 + n) % n; val top = disc(prev).lastOrNull()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { play("dp") }, modifier = Modifier.weight(1f)) { Text("Piocher au tas") }
            if (top != null) { OutlinedButton(onClick = { play("dd") }, modifier = Modifier.weight(1f)) { Text("Prendre la tuile de ${pname(g, prev)}") }; OkeyTile(top, okey, w = 32.dp) }
        }
    }
    if (myTurn && ph == "discard") {
        val k = sorted.getOrNull(sel)
        if (k == null) Text("Touche la tuile à jeter", color = Px.Accent, fontSize = 13.sp)
        else {
            val canWin = remember(hand, k) { val rest = hand.toMutableList(); rest.remove(k); Okey.valid(rest, okey) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { play("x$k") }, modifier = Modifier.weight(1f)) { Text("Jeter cette tuile") }
                if (canWin) Button(onClick = { play("w$k") }, modifier = Modifier.weight(1f)) { Text("🏆 Finir !") }
            }
        }
    }
}

// ===================== Couleurs =====================
private fun couleur(c: Char) = when (c) { 'R' -> Color(0xFFDC2626); 'J' -> Color(0xFFEAB308); 'V' -> Color(0xFF16A34A); 'B' -> Color(0xFF2563EB); else -> Color(0xFF18181B) }
private fun symbole(card: String) = when (card[1]) { '+' -> "+2"; 'I' -> "⇄"; 'P' -> "⊘"; 'J' -> "★"; '4' -> "+4"; else -> card[1].toString() }

@Composable
private fun CouleurCard(card: String, dim: Boolean = false, w: Dp = 46.dp, onClick: (() -> Unit)? = null) {
    Box(Modifier.padding(2.dp).size(w, w * 1.4f).clip(RoundedCornerShape(8.dp)).background(couleur(card[0]).copy(alpha = if (dim) 0.35f else 1f)).border(2.dp, Color.White.copy(alpha = if (dim) 0.25f else 0.9f), RoundedCornerShape(8.dp))
        .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier), contentAlignment = Alignment.Center) {
        Text(symbole(card), color = Color.White.copy(alpha = if (dim) 0.5f else 1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CouleursView(g: Game, st: JSONObject, idx: Int, myTurn: Boolean, play: (String) -> Unit) {
    val top = st.getString("top"); val col = st.getString("col"); val drawn = st.optString("drawn")
    val hand = st.getJSONArray("hands").getJSONArray(idx).strings().sorted()
    var wild by remember(g.n) { mutableStateOf<String?>(null) }
    Players(g, idx, Couleurs.turn(st)) { p -> "${st.getJSONArray("hands").getJSONArray(p).length()} carte(s)" }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
        CouleurCard(top, w = 64.dp)
        Spacer(Modifier.width(14.dp))
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Couleur : ", color = Px.Muted, fontSize = 13.sp); Box(Modifier.size(22.dp).clip(CircleShape).background(couleur(col[0])).border(1.dp, Color.White, CircleShape)) }
            Text("Sens : ${if (st.getInt("dir") == 1) "→" else "←"} · ${st.getJSONArray("pile").length()} au talon", color = Px.Muted, fontSize = 12.sp)
        }
    }
    Text("Tes cartes", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    hand.chunked(6).forEach { row -> Row { row.forEach { card ->
        val ok = myTurn && Couleurs.playable(card, top, col) && (drawn.isEmpty() || card == drawn)
        CouleurCard(card, dim = myTurn && !ok, onClick = if (ok) ({ if (card[0] == 'W') wild = card else play("c$card") }) else null)
    } } }
    if (myTurn) {
        Spacer(Modifier.height(8.dp))
        if (drawn.isEmpty()) OutlinedButton(onClick = { play("d") }, modifier = Modifier.fillMaxWidth()) { Text("Piocher une carte") }
        else Button(onClick = { play("p") }, modifier = Modifier.fillMaxWidth()) { Text("Passer (garder la carte piochée)") }
    }
    wild?.let { card ->
        AlertDialog(onDismissRequest = { wild = null }, containerColor = Px.Card, title = { Text("Choisis la couleur", color = Color.White) },
            text = { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) { Couleurs.COLORS.forEach { c -> Box(Modifier.size(52.dp).clip(CircleShape).background(couleur(c)).clickable { wild = null; play("c$card$c") }) } } },
            confirmButton = { TextButton(onClick = { wild = null }) { Text("Annuler", color = Px.Muted) } })
    }
}

// ===================== Belote =====================
private fun suitSym(s: Char) = when (s) { 'P' -> "♠"; 'C' -> "♥"; 'K' -> "♦"; else -> "♣" }
private fun suitName(s: Char) = when (s) { 'P' -> "pique"; 'C' -> "cœur"; 'K' -> "carreau"; else -> "trèfle" }

@Composable
private fun PlayingCard(card: String, dim: Boolean = false, w: Dp = 42.dp, onClick: (() -> Unit)? = null) {
    val red = card[1] == 'C' || card[1] == 'K'
    Box(Modifier.padding(2.dp).size(w, w * 1.4f).clip(RoundedCornerShape(7.dp)).background(Color.White.copy(alpha = if (dim) 0.4f else 1f)).border(1.dp, Color(0xFF999999), RoundedCornerShape(7.dp))
        .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (card[0] == 'T') "10" else card[0].toString(), color = if (red) Color(0xFFDC2626) else Color(0xFF111111), fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(suitSym(card[1]) + "︎", color = if (red) Color(0xFFDC2626) else Color(0xFF111111), fontSize = 17.sp)
        }
    }
}

@Composable
private fun BeloteView(g: Game, st: JSONObject, idx: Int, myTurn: Boolean, play: (String) -> Unit) {
    val ph = st.getString("ph"); val score = st.getJSONArray("score").ints(); val my = Belote.team(idx)
    val hand = st.getJSONArray("hands").getJSONArray(idx).strings().sortedWith(compareBy({ Belote.SUITS.indexOf(it[1]) }, { Belote.RANKS.indexOf(it[0]) }))
    Players(g, idx, Belote.turn(st)) { p -> if (Belote.team(p) == my) "ton équipe" else "adversaire" }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Px.Card).padding(10.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        Text("Nous : ${score[my]}", color = Px.Ok, fontWeight = FontWeight.Bold); Text("Eux : ${score[1 - my]}", color = Px.Warn, fontWeight = FontWeight.Bold); Text("en ${Belote.TARGET}", color = Px.Muted)
    }
    st.optString("note").takeIf { it.isNotBlank() }?.let { Text(it, color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
    st.optJSONObject("lastHand")?.let { lh -> val gain = lh.getJSONArray("gain").ints()
        Text("Donne précédente (${pname(g, lh.optInt("taker"))} a pris à ${suitName(lh.optString("trump", "P")[0])}${if (lh.optBoolean("in")) "" else ", chuté"}) : nous +${gain[my]}, eux +${gain[1 - my]}", color = Px.Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp)) }
    Spacer(Modifier.height(8.dp))
    if (!Belote.over(st)) {
        if (ph == "play") {
            val trump = st.getString("trump")[0]
            Text("Atout : ${suitSym(trump)} ${suitName(trump)} · pris par ${pname(g, st.optInt("taker"))}" + if (st.optInt("bel", -1) >= 0) " · belote" else "", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            val trick = st.getJSONArray("trick")
            Row(Modifier.fillMaxWidth().height(96.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                if (trick.length() == 0) Text(if (myTurn) "À toi d'entamer" else "${pname(g, Belote.turn(st))} entame", color = Px.Muted, fontSize = 13.sp)
                for (i in 0 until trick.length()) { val t = trick.getJSONArray(i)
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 4.dp)) { PlayingCard(t.getString(1)); Text(if (t.getInt(0) == idx) "Toi" else pname(g, t.getInt(0)).take(8), color = Px.Muted, fontSize = 10.sp) } }
            }
            st.optJSONArray("lastTrick")?.let { lt -> if (st.optInt("played") > 0) Text("Dernier pli (${if (st.optInt("lastWin") == idx) "pour toi" else "pour " + pname(g, st.optInt("lastWin"))}) : " + (0 until lt.length()).joinToString(" ") { val c = lt.getJSONArray(it).getString(1); (if (c[0] == 'T') "10" else c[0].toString()) + suitSym(c[1]) },
                color = Px.Muted, fontSize = 12.sp) }
        } else {
            val turned = st.getString("turned")
            Row(verticalAlignment = Alignment.CenterVertically) { PlayingCard(turned, w = 54.dp); Spacer(Modifier.width(12.dp)); Text(if (ph == "bid1") "Carte retournée.\nQui la prend ?" else "2e tour : on peut choisir\nune autre couleur.", color = Color.White, fontSize = 14.sp) }
        }
        Spacer(Modifier.height(8.dp))
        Text("Tes cartes", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        val legal = if (myTurn && ph == "play") Belote.legalCards(st, idx) else emptyList()
        hand.chunked(8).forEach { row -> Row { row.forEach { card -> PlayingCard(card, dim = myTurn && ph == "play" && card !in legal, w = 38.dp, onClick = if (card in legal) ({ play("c$card") }) else null) } } }
        if (myTurn && ph == "bid1") Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { play("t") }, modifier = Modifier.weight(1f)) { Text("Je prends") }; OutlinedButton(onClick = { play("p") }, modifier = Modifier.weight(1f)) { Text("Je passe") } }
        if (myTurn && ph == "bid2") {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Belote.SUITS.filter { it != st.getString("turned")[1] }.forEach { su -> Button(onClick = { play("t$su") }, modifier = Modifier.weight(1f)) { Text("${suitSym(su)} ${suitName(su)}", fontSize = 13.sp, maxLines = 1) } } }
            OutlinedButton(onClick = { play("p") }, modifier = Modifier.fillMaxWidth()) { Text("Je passe") }
        }
    }
}

// ===================== Loup-Garou =====================
private fun roleLabel(r: String) = when (r) { "loup" -> "🐺 Loup-garou"; "voyante" -> "🔮 Voyante"; else -> "🧑‍🌾 Villageois" }

@Composable
private fun LoupView(g: Game, st: JSONObject, idx: Int, live: Boolean, play: (String) -> Unit) {
    val n = st.getInt("n"); val role = LoupGarou.role(st, idx); val night = st.getString("ph") == "night"
    val alive = (0 until n).filter { LoupGarou.alive(st, it) }; val meAlive = idx in alive
    var show by remember { mutableStateOf(false) }
    val votes = st.getJSONObject("votes")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Px.Card).clickable { show = !show }.padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!show) Text("👁 Touche pour voir ton rôle (cache ton écran)", color = Px.Accent)
        else {
            Text(roleLabel(role), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (role == "loup") { val others = (0 until n).filter { it != idx && LoupGarou.role(st, it) == "loup" }; if (others.isNotEmpty()) Text("Autre loup : ${others.joinToString { pname(g, it) }}", color = Px.Warn, fontSize = 13.sp) }
            if (role == "voyante") { val seen = st.getJSONObject("seen"); seen.keys().asSequence().toList().sortedBy { it.toIntOrNull() ?: 0 }.forEach { r -> val t = seen.getInt(r); Text("Nuit $r : ${pname(g, t)} est ${roleLabel(LoupGarou.role(st, t))}", color = Px.Warn, fontSize = 13.sp) } }
            Text("Touche pour cacher", color = Px.Muted, fontSize = 11.sp)
        }
    }
    Spacer(Modifier.height(10.dp))
    Players(g, idx, -1) { p -> if (!LoupGarou.alive(st, p)) "☠️ éliminé" else if (LoupGarou.over(st)) roleLabel(LoupGarou.role(st, p)) else "en vie" }
    if (LoupGarou.over(st)) (0 until n).filter { !LoupGarou.alive(st, it) }.takeIf { it.isNotEmpty() }?.let { dead -> Text("Rôles des éliminés : " + dead.joinToString { "${pname(g, it)} (${roleLabel(LoupGarou.role(st, it))})" }, color = Px.Muted, fontSize = 12.sp, textAlign = TextAlign.Center) }
    val log = st.getJSONArray("log").strings()
    if (log.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) { log.takeLast(4).forEach { l ->
        val p = l.split(":"); val t = p.getOrNull(2)?.toIntOrNull() ?: -1
        Text(if (p[0] == "K") "🚪 ${pname(g, t)} est absent : écarté de la partie — c'était ${roleLabel(p.getOrNull(3) ?: "")}" else if (p[0] == "N") (if (t >= 0) "🌙 Nuit ${p[1]} : ${pname(g, t)} a été dévoré" else "🌙 Nuit ${p[1]} : personne n'est mort") else (if (t >= 0) "☀️ Jour ${p[1]} : ${pname(g, t)} est éliminé — c'était ${roleLabel(p.getOrNull(3) ?: "")}" else "☀️ Jour ${p[1]} : égalité, personne n'est éliminé"), color = Color.White, fontSize = 13.sp)
    } }
    if (!live) return
    Text(if (night) "🌙 Nuit ${st.getInt("round")} : le village dort" else "☀️ Jour ${st.getInt("round")} : discutez, puis votez", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(vertical = 6.dp))
    val waiting = LoupGarou.waiting(st)
    if (!meAlive) { Text("Tu es éliminé. Tu peux regarder… sans rien dire !", color = Px.Muted, fontSize = 13.sp); return }
    @Composable fun choose(title: String, prefix: Char, targets: List<Int>, nobody: Boolean) {
        Text(title, color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(bottom = 4.dp))
        targets.chunked(2).forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { row.forEach { t -> OutlinedButton(onClick = { play("$prefix$t") }, modifier = Modifier.weight(1f)) { Text(pname(g, t), maxLines = 1) } }; if (row.size == 1) Spacer(Modifier.weight(1f)) } }
        if (nobody) TextButton(onClick = { play("$prefix-1") }) { Text("Ne voter contre personne", color = Px.Muted) }
    }
    when {
        !night && !votes.has("v$idx") -> choose("Qui veux-tu éliminer ?", 'v', alive.filter { it != idx }, true)
        night && !show && idx in waiting -> Text("Affiche ton rôle (en haut) pour agir cette nuit.", color = Px.Warn, fontSize = 13.sp)
        night && role == "loup" && !votes.has("k$idx") -> choose("Qui dévorez-vous cette nuit ?", 'k', alive.filter { LoupGarou.role(st, it) != "loup" }, false)
        night && role == "voyante" && !votes.has("s$idx") -> choose("De qui veux-tu connaître le rôle ?", 's', alive.filter { it != idx }, false)
        else -> Text(if (waiting.isEmpty()) "…" else if (night) "La nuit continue… (${waiting.size} joueur(s) n'ont pas fini)" else "Vote enregistré. En attente de : ${waiting.joinToString { pname(g, it) }}", color = Px.Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

// ===================== Dessin =====================
private val PEN = listOf(Color(0xFF111111), Color(0xFFDC2626), Color(0xFF2563EB), Color(0xFF16A34A), Color(0xFFEAB308), Color(0xFF92400E), Color(0xFF9333EA), Color(0xFF6B7280))
private fun actionId() = "%08d".format(System.currentTimeMillis() / 40 % 100000000)

@Composable
private fun DessinView(g: Game, st: JSONObject, idx: Int, live: Boolean, play: (String) -> Unit) {
    val round = st.getInt("round"); val n = st.getInt("n"); val sc = st.getJSONArray("sc").ints()
    val drawer = if (Dessin.over(st)) -1 else Dessin.drawer(st); val amDrawer = live && drawer == idx
    var color by remember { mutableIntStateOf(0) }
    val sent = remember(round) { mutableStateMapOf<String, String>() }
    val cur = remember(round) { mutableStateListOf<Offset>() }
    // Le temps restant vient de l'heure de début gardée dans la partie : revenir sur l'écran ne remet pas le chrono à zéro.
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val t0 = if (g.o.has("rt") && g.o.optInt("rr", -1) == round) g.o.optLong("rt") else now
    val left = (Dessin.SECONDS - (now - t0) / 1000).toInt().coerceIn(0, Dessin.SECONDS)
    var guess by remember(round) { mutableStateOf("") }
    Players(g, idx, drawer) { "${sc[it]} point(s)" }
    if (st.has("lastWord")) Text("Mot précédent : « ${st.optString("lastWord")} » — " + (st.optInt("lastWinner", -1).let { if (it >= 0) "trouvé par ${pname(g, it)}" else "personne n'a trouvé" }), color = Px.Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
    if (!live) return
    LaunchedEffect(Unit) { while (true) { delay(500); now = System.currentTimeMillis() } }
    LaunchedEffect(round, amDrawer, left == 0) { if (amDrawer && left == 0) play("e-1") }
    Text("Dessin ${round + 1} / ${Dessin.rounds(n)}", color = Px.Muted, fontSize = 12.sp)
    if (amDrawer) Text("Dessine : ${Dessin.word(st).uppercase()}  ·  ⏱ $left s", color = Px.Accent, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 6.dp))
    else Text("${pname(g, drawer)} dessine. Qu'est-ce que c'est ?  ·  ⏱ environ $left s", color = Color.White, fontSize = 15.sp, modifier = Modifier.padding(vertical = 6.dp))
    val strokes = st.getJSONObject("strokes"); val all = HashMap<String, String>(sent); strokes.keys().forEach { all[it] = strokes.getString(it) }
    fun flush() {
        if (cur.isEmpty()) return
        val data = "$color;" + cur.joinToString(";") { "${it.x.toInt().coerceIn(0, 999)},${it.y.toInt().coerceIn(0, 999)}" }
        val id = generateSequence(actionId()) { "%08d".format((it.toLong() + 1) % 100000000) }.first { it !in all && it !in sent && it > st.optString("clr") } // toujours après le dernier « Tout effacer »
        sent[id] = data; cur.clear(); play("d$id|$data")
    }
    Canvas(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(Color.White).pointerInput(amDrawer, round) {
        if (!amDrawer) return@pointerInput
        fun norm(o: Offset) = Offset(o.x / size.width * 1000f, o.y / size.height * 1000f)
        detectDragGestures(
            onDragStart = { cur.clear(); cur.add(norm(it)) },
            onDrag = { change, _ -> change.consume(); val p = norm(change.position); val l = cur.lastOrNull()
                if (l == null || (p - l).getDistance() > 7f) { cur.add(p); if (cur.size >= 400) { flush(); cur.add(p) } } },
            onDragEnd = { flush() }, onDragCancel = { flush() })
    }.pointerInput(amDrawer, round) { if (amDrawer) detectTapGestures { o -> cur.clear(); cur.add(Offset(o.x / size.width * 1000f, o.y / size.height * 1000f)); flush() } }) {
        fun line(col: Color, pts: List<Offset>) {
            if (pts.isEmpty()) return
            val w = size.width / 1000f; val h = size.height / 1000f
            if (pts.size == 1) { drawCircle(col, size.width * 0.008f, Offset(pts[0].x * w, pts[0].y * h)); return }
            val path = Path(); path.moveTo(pts[0].x * w, pts[0].y * h); for (p in pts.drop(1)) path.lineTo(p.x * w, p.y * h)
            drawPath(path, col, style = Stroke(size.width * 0.012f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        for (k in all.keys.sorted()) { val parts = all[k]!!.split(";"); val col = PEN[(parts[0].toIntOrNull() ?: 0) % PEN.size]
            line(col, parts.drop(1).mapNotNull { p -> val xy = p.split(","); val x = xy.getOrNull(0)?.toFloatOrNull(); val y = xy.getOrNull(1)?.toFloatOrNull(); if (x != null && y != null) Offset(x, y) else null }) }
        line(PEN[color], cur.toList())
    }
    if (amDrawer) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            PEN.forEachIndexed { i, c -> Box(Modifier.size(30.dp).clip(CircleShape).background(c).border(3.dp, if (i == color) Px.Accent else Color(0xFF475569), CircleShape).clickable { color = i }) } }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { sent.clear(); cur.clear(); play("c${actionId()}") }, modifier = Modifier.weight(1f)) { Text("Tout effacer") }
            OutlinedButton(onClick = { play("e-1") }, modifier = Modifier.weight(1f)) { Text("Passer ce mot") }
        }
    } else if (idx >= 0) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(guess, { guess = it.take(40) }, singleLine = true, modifier = Modifier.weight(1f), placeholder = { Text("Ta proposition", color = Px.Muted) },
                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = Px.Card, unfocusedContainerColor = Px.Card, focusedBorderColor = Px.Accent, unfocusedBorderColor = Px.Card2, cursorColor = Px.Accent, focusedTextColor = Color.White, unfocusedTextColor = Color.White))
            Spacer(Modifier.width(8.dp))
            Button(onClick = { val t = guess.trim(); if (t.isNotEmpty()) { play("g${actionId()}|$t"); guess = "" } }) { Text("Envoyer") }
        }
    }
    val guesses = st.getJSONArray("guesses")
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) { for (i in maxOf(0, guesses.length() - 6) until guesses.length()) { val x = guesses.getJSONObject(i); Text("${pname(g, x.getInt("p"))} : ${x.getString("t")}", color = Color.White, fontSize = 13.sp) } }
}
