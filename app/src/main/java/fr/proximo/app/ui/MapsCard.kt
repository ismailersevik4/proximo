package fr.proximo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.library.MapRegion
import fr.proximo.app.library.MapSeries
import fr.proximo.app.library.MapSet
import fr.proximo.app.library.MapStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun mapSize(b: Long): String = when { b >= 1_000_000_000L -> "%.1f Go".format(java.util.Locale.FRANCE, b / 1e9); b <= 0L -> "0 Mo"; else -> "${maxOf(1, b / 1_000_000)} Mo" }

/** Mode d'emploi en quelques étapes : installer CoMaps et ses cartes depuis Proximo, sans Internet. */
@Composable
fun MapsHelpDialog(url: String?, onClose: () -> Unit) {
    @Composable fun step(n: Int, t: String) { Row(Modifier.padding(vertical = 4.dp)) { Text("$n.", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(end = 8.dp)); Text(t, color = Color.White, fontSize = 14.sp) } }
    AlertDialog(onDismissRequest = onClose, containerColor = Px.Card, title = { Text("La carte avec les rues, sans Internet", color = Color.White) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Tu veux la carte", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            step(1, "Connecte-toi au Wi-Fi du serveur de quartier.")
            step(2, "Dans Proximo : Bibliothèque → catégorie Applis → CoMaps → « Récupérer », puis « Installer l'appli ».")
            step(3, "Ouvre CoMaps : Paramètres → Avancé → « Serveur de cartes personnalisées ».")
            step(4, "Tape l'adresse du serveur : ${url ?: "celle affichée chez la personne qui tient le serveur, du genre http://192.168.x.x:8080"}")
            step(5, "Dans CoMaps, zoome sur ta région et touche « Télécharger ».")
            step(6, "Dans Proximo : Quartier → Carte → bouton « CoMaps » : les points d'eau, de soins… sont sur la carte.")
            Spacer(Modifier.height(12.dp))
            Text("Tu tiens le serveur (à faire avant, avec Internet)", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            step(1, "Dans Proximo : Profil → Serveur de quartier → allume-le.")
            step(2, "Partie 4 : touche « Télécharger l'appli CoMaps ».")
            step(3, "Touche « Télécharger des cartes », cherche ta région, coche, puis « Télécharger ».")
            step(4, "Donne aux gens le nom du Wi-Fi et l'adresse (parties 1 et 2 de l'écran).")
            Spacer(Modifier.height(8.dp))
            Text("Tu as encore Internet ? Pas besoin de serveur : installe CoMaps et télécharge ta région directement dedans.", color = Px.Muted, fontSize = 12.sp)
        } },
        confirmButton = { TextButton(onClick = onClose) { Text("Compris", fontWeight = FontWeight.Bold) } })
}

/** Réglage du serveur de quartier : les cartes hors ligne de l'appli CoMaps, à télécharger ici puis à distribuer. */
@Composable
fun MapsSection(maps: MapStore, url: String?, onFetchApp: () -> Unit) {
    val tick by maps.changes.collectAsState()
    val prog by maps.progress.collectAsState()
    val local by produceState(emptyList<MapSet>(), tick, prog.running) { value = withContext(Dispatchers.IO) { maps.local() } }
    val app by produceState<Pair<String, String>?>(null, tick, prog.running) { value = withContext(Dispatchers.IO) { maps.app() } }
    var pick by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    if (help) MapsHelpDialog(url) { help = false }
    Column(Modifier.fillMaxWidth().background(Px.Card, RoundedCornerShape(16.dp)).padding(16.dp, 12.dp)) {
        TextButton(onClick = { help = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text("📖 Mode d'emploi", color = Px.Accent, fontWeight = FontWeight.Bold) }
        Text("Les gens autour peuvent télécharger ici les cartes avec les rues, pour l'appli CoMaps (jumelle libre et gratuite d'Organic Maps, sans Internet). Ce téléphone les télécharge une fois, tant qu'il y a Internet.", color = Px.Muted, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        if (local.isEmpty()) Text("Aucune carte sur ce téléphone.", color = Px.Warn, fontSize = 13.sp)
        local.forEach { s ->
            val regions = s.maps.filter { it !in MapStore.ALWAYS }
            Text("${regions.size} carte(s) · ${mapSize(s.bytes)} · série ${s.series}" + if (s.complete) "" else " · incomplet", color = if (s.complete) Color.White else Px.Warn, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            if (!s.complete) Text("Téléchargement pas fini : relance-le, CoMaps ne voit pas encore ces cartes.", color = Px.Warn, fontSize = 12.sp)
            Text(regions.joinToString(", ") { it.substringAfterLast('_') }.ifBlank { "Carte du monde seulement" }, color = Px.Muted, fontSize = 12.sp, maxLines = 4)
        }
        Spacer(Modifier.height(6.dp))
        val a = app
        if (a == null) Text("L'appli CoMaps n'est pas encore dans la Bibliothèque.", color = Px.Muted, fontSize = 13.sp)
        else {
            Text("Appli CoMaps ${a.first} dans la Bibliothèque (Applis)" + if (a.second.isNotBlank()) " · série ${a.second}" else "", color = Color.White, fontSize = 13.sp)
            // L'appli partagée et les cartes doivent être de la même série, sinon CoMaps refusera les cartes.
            if (a.second.isNotBlank() && local.isNotEmpty() && local.none { it.series == a.second })
                Text("⚠️ Les cartes de ce serveur sont d'une autre série que cette appli : retélécharge les cartes dans la série ${a.second}.", color = Px.Warn, fontSize = 12.sp)
        }
        if (prog.running) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { if (prog.total > 0) prog.done / prog.total.toFloat() else 0f }, modifier = Modifier.fillMaxWidth(), color = Px.Accent, trackColor = Px.Card2)
            Text(if (prog.total > 0) "${prog.current.substringAfterLast('_')} · ${mapSize(prog.done)} sur ${mapSize(prog.total)}" else prog.message, color = Px.Muted, fontSize = 12.sp)
            TextButton(onClick = { maps.cancel() }) { Text("Arrêter", color = Px.Danger) }
        } else {
            if (prog.message.isNotBlank()) Text(prog.message, color = if (prog.message == "Cartes prêtes" || prog.message.contains("Bibliothèque")) Px.Ok else Px.Warn, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { pick = true }) { Text(if (local.isEmpty()) "Télécharger des cartes" else "Ajouter ou mettre à jour") }
                if (local.isNotEmpty()) OutlinedButton(onClick = { confirmClear = true }) { Text("Effacer") }
            }
            OutlinedButton(onClick = onFetchApp, modifier = Modifier.padding(top = 4.dp)) { Text(if (app == null) "Télécharger l'appli CoMaps (65 Mo)" else "Chercher une appli CoMaps plus récente") }
        }
        if (local.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Pour les récupérer : dans CoMaps, Paramètres → Avancé → « Serveur de cartes personnalisées », taper ${url ?: "l'adresse du serveur (plus haut)"} puis télécharger la région comme d'habitude.", color = Px.AccentSoft, fontSize = 12.sp)
            Text("CoMaps doit être de la même série que les cartes : la série la plus récente dont la date est avant celle de la version de CoMaps (version écrite en bas de CoMaps → Paramètres). Le plus simple : le bouton « Télécharger l'appli CoMaps » la met dans la Bibliothèque, tout le monde aura la même.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }
    if (pick) MapPicker(maps, local) { pick = false }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, containerColor = Px.Card, title = { Text("Effacer toutes les cartes ?", color = Color.White) },
        text = { Text("Il faudra Internet pour les télécharger de nouveau.", color = Px.Muted) },
        confirmButton = { TextButton(onClick = { confirmClear = false; Thread { maps.clear() }.start() }) { Text("Effacer", color = Px.Danger) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Annuler", color = Px.Muted) } })
}

@Composable
private fun MapPicker(maps: MapStore, local: List<MapSet>, onClose: () -> Unit) {
    var series by remember { mutableStateOf<List<MapSeries>?>(null) }
    var chosen by remember { mutableStateOf<MapSeries?>(null) }
    var regions by remember { mutableStateOf<List<MapRegion>?>(null) }
    var error by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("France") }
    val picked = remember { mutableStateListOf<String>() }
    // « Réessayer » : relance ce qui a raté (la liste des séries, ou celle des cartes de la série choisie).
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        if (series != null) return@LaunchedEffect
        error = ""
        try {
            val l = withContext(Dispatchers.IO) { maps.series() }; series = l
            // Par défaut : la série de l'appli CoMaps partagée par ce serveur, sinon la plus récente.
            val appSeries = withContext(Dispatchers.IO) { maps.app()?.second }
            chosen = l.firstOrNull { it.id == appSeries } ?: l.firstOrNull { it.active } ?: l.firstOrNull()
        }
        catch (e: Exception) { error = "Impossible de joindre CoMaps : il faut Internet pour télécharger les cartes la première fois." }
    }
    LaunchedEffect(chosen, attempt) {
        val s = chosen ?: return@LaunchedEffect
        // Une erreur d'avant ne cache plus la suite : elle s'efface dès qu'on change de série ou qu'on réessaie.
        error = ""; regions = null; picked.clear()
        // Les cartes déjà prises dans cette série sont cochées : un nouveau téléchargement les met à jour.
        picked.addAll(local.filter { it.series == s.id }.flatMap { it.maps }.filter { it !in MapStore.ALWAYS })
        try { regions = withContext(Dispatchers.IO) { maps.regions(s) } } catch (e: Exception) { error = "Liste des cartes introuvable (pas d'Internet ?)." }
    }
    val all = regions
    val shown = all?.filter { query.isBlank() || it.id.replace('_', ' ').contains(query.trim(), ignoreCase = true) } ?: emptyList()
    val total = (all?.filter { it.id in picked }?.sumOf { it.size } ?: 0L)
    AlertDialog(onDismissRequest = onClose, containerColor = Px.Card, title = { Text("Cartes à télécharger", color = Color.White) },
        text = { Column {
            if (error.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(error, color = Px.Warn, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { error = ""; attempt++ }) { Text("Réessayer") }
            }
            if (series == null) { if (error.isBlank()) Text("Recherche des cartes…", color = Px.Muted) }
            else {
                Text("Série de cartes : la plus récente dont la date est avant celle de ta version de CoMaps (écrite en bas de CoMaps → Paramètres)", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    series!!.filter { it.active }.forEach { s -> Text(s.id, color = if (s == chosen) Px.Bg else Color.White, fontSize = 13.sp, fontWeight = if (s == chosen) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (s == chosen) Px.Accent else Px.Card2).clickable { chosen = s }.padding(12.dp, 7.dp)) }
                }
                OutlinedTextField(query, { query = it.take(40) }, singleLine = true, label = { Text("Chercher (pays, région, département)") }, modifier = Modifier.fillMaxWidth())
                if (all == null) { if (error.isBlank()) Text("Chargement de la liste…", color = Px.Muted, modifier = Modifier.padding(top = 8.dp)) }
                else LazyColumn(Modifier.fillMaxWidth().height(260.dp).padding(top = 6.dp)) {
                    items(shown, key = { it.id }) { r ->
                        Row(Modifier.fillMaxWidth().clickable { if (r.id in picked) picked.remove(r.id) else picked.add(r.id) }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(r.id in picked, { on -> if (on) { if (r.id !in picked) picked.add(r.id) } else picked.remove(r.id) })
                            Text(r.id.replace('_', ' '), color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text(mapSize(r.size), color = Px.Muted, fontSize = 12.sp)
                        }
                    }
                }
                Text("${picked.size} carte(s) · ${mapSize(total)} + la carte du monde (62 Mo) · place libre : ${mapSize(maps.freeBytes())}", color = Px.AccentSoft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Text("En Wi-Fi de préférence : en données mobiles, ça compte dans ton forfait.", color = Px.Muted, fontSize = 11.sp)
            }
        } },
        confirmButton = { TextButton(enabled = chosen != null && picked.isNotEmpty() && all != null, onClick = { maps.download(chosen!!, picked.toList()); onClose() }) { Text("Télécharger", fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onClose) { Text("Fermer", color = Px.Muted) } })
}
