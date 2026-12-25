package fr.proximo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.msg.Messenger
import kotlinx.coroutines.launch

/** Confirmation d'un SOS : il part à tous les téléphones à portée, avec la position si elle est autorisée. */
@Composable
fun SosDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val svc by serviceState()
    val scope = rememberCoroutineScope()
    var sosText by remember { mutableStateOf("Besoin d'aide !") }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Px.Card,
        title = { Text("Envoyer un SOS", color = Px.Danger, fontWeight = FontWeight.Bold) },
        text = { Column {
            Text(if (Locations.allowed(ctx)) "Tous les téléphones à portée, puis ceux d'après, recevront une alerte avec ta position. Une sirène sonne chez eux pendant 15 secondes, même en silencieux."
                else "Tous les téléphones à portée, puis ceux d'après, recevront une alerte avec une sirène de 15 secondes. Ta position ne sera pas jointe : elle n'est pas autorisée dans les réglages Android de Proximo.", color = Px.Muted)
            Spacer(Modifier.height(10.dp)); OutlinedTextField(sosText, { sosText = it.take(200) }, singleLine = true, modifier = Modifier.fillMaxWidth()) } },
        confirmButton = { TextButton(onClick = { val text = sosText; val m = svc?.messenger; onDismiss()
            // Sur un fil qui survit à la fermeture de la fenêtre : sinon la recherche de position est coupée net.
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch { val l = Locations.current(ctx.applicationContext, maxWaitMs = 3000); m?.sendSos(text, l?.latitude, l?.longitude) } }) { Text("ENVOYER LE SOS", color = Px.Danger, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler", color = Px.Muted) } },
    )
}

/** Création d'un sondage : une question, 2 à 6 réponses. */
@Composable
fun PollDialog(onDismiss: () -> Unit, onSend: (String, List<String>) -> Unit) {
    var question by remember { mutableStateOf("") }
    val options = remember { mutableStateListOf("", "") }
    val filled = options.count { it.isNotBlank() }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Px.Card,
        title = { Text("📊 Nouveau sondage", color = Color.White) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(question, { question = it.take(200) }, label = { Text("Ta question") }, modifier = Modifier.fillMaxWidth())
            options.forEachIndexed { i, o -> OutlinedTextField(o, { options[i] = it.take(80) }, label = { Text("Réponse ${i + 1}") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) }
            if (options.size < Messenger.POLL_KEYS.size) TextButton(onClick = { options.add("") }) { Text("+ Ajouter une réponse", color = Px.Accent) }
            Text("Chacun vote en touchant une réponse et peut changer d'avis. Tout le monde voit le nombre de voix, pas qui a voté quoi.", color = Px.Muted, fontSize = 12.sp)
        } },
        confirmButton = { TextButton(enabled = question.isNotBlank() && filled >= 2, onClick = { onSend(question, options.toList()); onDismiss() }) { Text("Envoyer", fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler", color = Px.Muted) } },
    )
}

/** Un sondage dans une discussion : chaque réponse avec sa barre et son nombre de voix. Un vote est une réaction chiffre. */
@Composable
fun PollView(question: String, options: List<String>, reactions: List<String>, mine: String?, onVote: (String) -> Unit) {
    val counts = options.indices.map { i -> reactions.count { it == Messenger.POLL_KEYS[i] } }
    val total = counts.sum()
    Text("📊 $question", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    Spacer(Modifier.height(6.dp))
    options.forEachIndexed { i, o ->
        val key = Messenger.POLL_KEYS[i]; val chosen = mine == key
        Box(Modifier.padding(vertical = 3.dp).fillMaxWidth().height(40.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.25f)).clickable { if (!chosen) onVote(key) }) {
            if (total > 0 && counts[i] > 0) Box(Modifier.fillMaxHeight().fillMaxWidth(counts[i].toFloat() / total).background((if (chosen) Px.Accent else Color.White).copy(alpha = 0.28f)))
            Row(Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text((if (chosen) "✓ " else "") + o, color = Color.White, fontSize = 14.sp, maxLines = 2, modifier = Modifier.weight(1f))
                Text("${counts[i]}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
        }
    }
    Text(if (total == 0) "Touche une réponse pour voter" else "$total voix · " + if (mine in Messenger.POLL_KEYS) "tu peux changer ton vote" else "touche une réponse pour voter", color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
}

/** « Je vais bien » : termine mon SOS partout où il arrive, après confirmation. */
@Composable
fun SosOkButton() {
    val svc by serviceState()
    var ask by remember { mutableStateOf(false) }
    TextButton(onClick = { ask = true }) { Text("✅ Je vais bien", color = Px.Ok, fontWeight = FontWeight.Bold) }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false }, containerColor = Px.Card,
        title = { Text("Terminer ton SOS ?", color = Color.White) },
        text = { Text("Tous ceux qui ont reçu ton SOS verront « SOS terminé », et la sirène ne sonnera plus. Appuie seulement si tu n'as plus besoin d'aide.", color = Px.Muted) },
        confirmButton = { TextButton(onClick = { ask = false; svc?.messenger?.let { it.endSos(); it.event("SOS terminé : la nouvelle part vers tout le monde") } }) { Text("Oui, je vais bien") } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("Non", color = Px.Muted) } },
    )
}
