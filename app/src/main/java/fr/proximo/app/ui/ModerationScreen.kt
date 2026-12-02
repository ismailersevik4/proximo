package fr.proximo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.library.LibItem
import fr.proximo.app.library.Moderator
import fr.proximo.app.library.PendingReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ce que voit l'écran Modération (lu en tâche de fond). */
private data class ModView(
    val admin: Boolean,
    val allowed: Boolean,
    val reports: List<Pair<PendingReport, LibItem?>>,
    val hidden: List<Triple<String, LibItem?, String>>,
    /** Pages, articles et commentaires : identifiant -> (description, page à ouvrir). */
    val described: Map<String, Pair<String, String>>,
    val banned: List<Pair<String, String>>,
    val moderators: List<Moderator>,
    val candidates: List<Pair<String, String>>,
)

/** Écran du super admin et des modérateurs : signalements, fichiers masqués, auteurs bloqués, modérateurs. */
@Composable
fun ModerationScreen(onBack: () -> Unit, onOpen: (String) -> Unit, onOpenPage: (String) -> Unit = {}) {
    val svc by serviceState()
    val lib = svc?.library
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(0) }
    var nominateOpen by remember { mutableStateOf(false) }
    var revokeWho by remember { mutableStateOf<Moderator?>(null) }
    var hideCid by remember { mutableStateOf<String?>(null) }
    val view by libState<ModView?>(null) { l ->
        val m = l.mod()
        val items = l.allItems()
        fun item(cid: String) = items.filter { it.cid == cid }.minByOrNull { it.time }
        val mods = m.moderators()
        val modIds = mods.map { it.id }.toSet()
        val contacts = l.contacts()
        ModView(
            admin = l.isAdmin, allowed = l.canModerate(),
            reports = m.pending.map { it to item(it.cid) },
            hidden = m.hidden.entries.sortedByDescending { it.value.first }.map { Triple(it.key, item(it.key), it.value.second) },
            banned = m.banned.entries.sortedByDescending { it.value.first }.map { it.key to it.value.second },
            described = (m.pending.map { it.cid } + m.hidden.keys).associateWith { l.pages.describe(it) ?: l.quartier.describe(it) }.filterValues { it != null }.mapValues { it.value!! },
            moderators = mods,
            candidates = contacts.filter { it.id !in modIds && it.sigPub.size == 32 }.map { it.id to it.name },
        )
    }
    fun toast(t: String) = svc?.messenger?.event(t)
    fun act(ok: suspend () -> Boolean, done: String) { scope.launch { val r = withContext(Dispatchers.IO) { try { ok() } catch (e: Exception) { false } }; toast(if (r) done else "Action refusée") } }

    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        ScreenHeader("Modération", onBack)
        val v = view
        if (lib == null || v == null) { Text("Chargement…", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        if (!v.allowed) { Text("Cet écran est réservé au super admin et aux modérateurs.", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        Text(if (v.admin) "Tu es le super admin." else "Tu es modérateur.", color = Px.Warn, fontSize = 13.sp, modifier = Modifier.padding(16.dp, 10.dp, 16.dp, 0.dp))
        val tabs = listOf("Signalements (${v.reports.size})", "Masqués (${v.hidden.size})", "Bloqués (${v.banned.size})") + if (v.admin) listOf("Modérateurs (${v.moderators.size})") else emptyList()
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tabs.forEachIndexed { i, t ->
                Text(t, color = if (tab == i) Px.Bg else Color.White, fontSize = 13.sp, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (tab == i) Px.Accent else Px.Card).clickable { tab = i }.padding(12.dp, 7.dp))
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp, 0.dp, 12.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (tab) {
                0 -> {
                    if (v.reports.isEmpty()) Empty("Aucun signalement en attente.")
                    v.reports.forEach { (r, it) ->
                        Card {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (it != null) { LibThumb(it, 52.dp); Spacer(Modifier.width(10.dp)) }
                                Column(Modifier.weight(1f)) {
                                    Text(it?.title ?: v.described[r.cid]?.first ?: "Contenu pas encore connu ici", color = Color.White, fontWeight = FontWeight.Bold)
                                    if (it != null) Text("par ${it.authorName} · ${sizeText(it.size)}", color = Px.Muted, fontSize = 12.sp)
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            r.reasons.take(5).forEach { (who, why) -> Text("⚑ $who : $why", color = Px.Warn, fontSize = 12.sp) }
                            if (r.reasons.size > 5) Text("… et ${r.reasons.size - 5} autre(s)", color = Px.Muted, fontSize = 12.sp)
                            Row {
                                if (it != null) TextButton(onClick = { onOpen(r.cid) }) { Text("Voir") }
                                else v.described[r.cid]?.second?.takeIf { p -> p.isNotBlank() }?.let { p -> TextButton(onClick = { onOpenPage(p) }) { Text("Voir la page") } }
                                TextButton(onClick = { hideCid = r.cid }) { Text("Masquer", color = Px.Danger) }
                                TextButton(onClick = { act({ lib.dismiss(r.cid) }, "Signalement rejeté") }) { Text("Rejeter", color = Px.Muted) }
                            }
                            if (it != null && it.author != fr.proximo.app.library.LibRecords.ADMIN_ID) TextButton(onClick = { act({ lib.ban(it.author, it.authorName) }, "${it.authorName} est bloqué sur tout le réseau") }) { Text("Bloquer ${it.authorName}", color = Px.Danger) }
                        }
                    }
                }
                1 -> {
                    if (v.hidden.isEmpty()) Empty("Aucun fichier masqué.")
                    v.hidden.forEach { (cid, it, why) ->
                        Card {
                            Text(it?.title ?: v.described[cid]?.first ?: "Contenu ${cid.take(8)}", color = Color.White, fontWeight = FontWeight.Bold)
                            if (why.isNotBlank()) Text("Raison : $why", color = Px.Muted, fontSize = 12.sp)
                            TextButton(onClick = { act({ lib.unhide(cid) }, "Fichier réaffiché pour tout le monde") }) { Text("Réafficher") }
                        }
                    }
                }
                2 -> {
                    if (v.banned.isEmpty()) Empty("Aucun auteur bloqué.")
                    v.banned.forEach { (id, name) ->
                        Card {
                            Text(name.ifBlank { "Téléphone $id" }, color = Color.White, fontWeight = FontWeight.Bold)
                            Text("Identifiant : $id", color = Px.Muted, fontSize = 11.sp)
                            TextButton(onClick = { act({ lib.unban(id) }, "${name.ifBlank { "Cet auteur" }} est débloqué") }) { Text("Débloquer") }
                        }
                    }
                }
                3 -> {
                    Text("Les modérateurs masquent des fichiers, rejettent des signalements et bloquent des auteurs. Toi seul peux les nommer ou leur retirer ce rôle.", color = Px.Muted, fontSize = 13.sp)
                    TextButton(onClick = { nominateOpen = true }) { Text("+ Nommer un modérateur") }
                    if (v.moderators.isEmpty()) Empty("Aucun modérateur pour l'instant.")
                    v.moderators.forEach { m ->
                        Card {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(m.name, color = Color.White, fontWeight = FontWeight.Bold)
                                    Text("Depuis le ${dayLabel(m.since).lowercase()}", color = Px.Muted, fontSize = 12.sp)
                                }
                                TextButton(onClick = { revokeWho = m }) { Text("Retirer", color = Px.Danger) }
                            }
                        }
                    }
                }
            }
        }
    }
    if (nominateOpen) {
        val v = view
        AlertDialog(
            onDismissRequest = { nominateOpen = false }, containerColor = Px.Card,
            title = { Text("Nommer un modérateur", color = Color.White) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Choisis parmi tes contacts.", color = Px.Muted, fontSize = 13.sp)
                    if (v == null || v.candidates.isEmpty()) Text("Aucun contact disponible (il faut être en contact avec la personne).", color = Px.Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    v?.candidates?.forEach { (id, name) ->
                        Text(name, color = Color.White, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().clickable {
                            nominateOpen = false
                            act({ lib?.nominate(id) == true }, "$name est maintenant modérateur")
                        }.padding(vertical = 10.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { nominateOpen = false }) { Text("Fermer", color = Px.Muted) } },
        )
    }
    revokeWho?.let { m ->
        AlertDialog(
            onDismissRequest = { revokeWho = null }, containerColor = Px.Card,
            title = { Text("Retirer ${m.name} ?", color = Color.White) },
            text = { Text("${m.name} ne pourra plus modérer. Ses décisions passées restent valables (tu peux les annuler une par une).", color = Px.Muted) },
            confirmButton = { TextButton(onClick = { revokeWho = null; act({ lib?.revoke(m.id) == true }, "${m.name} n'est plus modérateur") }) { Text("Retirer", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { revokeWho = null }) { Text("Annuler", color = Px.Muted) } },
        )
    }
    hideCid?.let { cid ->
        ReasonDialog("Masquer pour tout le monde", "Le fichier disparaît de la Bibliothèque de tous les téléphones, et les copies reçues sont effacées.", "Masquer", onDismiss = { hideCid = null }) { r ->
            hideCid = null; act({ lib?.hide(cid, r) == true }, "Fichier masqué pour tout le monde")
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Px.Card, RoundedCornerShape(16.dp)).padding(12.dp)) { content() }
}

@Composable
private fun Empty(text: String) { Text(text, color = Px.Muted, fontSize = 14.sp, modifier = Modifier.padding(8.dp)) }

