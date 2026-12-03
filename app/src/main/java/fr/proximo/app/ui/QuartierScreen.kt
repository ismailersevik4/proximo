package fr.proximo.app.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.library.LAd
import fr.proximo.app.library.LPoi
import fr.proximo.app.library.LSkill
import fr.proximo.app.library.LibRecords
import fr.proximo.app.library.Library
import fr.proximo.app.library.Pages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/*
 * Le quartier : petites annonces, carte partagée, annuaire des compétences.
 */

private fun adLabel(c: String) = LibRecords.AD_CATS.firstOrNull { it.first == c }?.second ?: "Annonce"
private fun adEmoji(c: String) = when (c) { "donne" -> "🎁"; "cherche" -> "🔎"; "echange" -> "🤝"; "vends" -> "💶"; else -> "💪" }
private fun poiLabel(c: String) = LibRecords.POI_CATS.firstOrNull { it.first == c }?.second ?: "Autre"
private fun poiEmoji(c: String) = when (c) { "eau" -> "💧"; "nourriture" -> "🍞"; "soins" -> "⛑️"; "abri" -> "🏠"; "courant" -> "🔌"; "rdv" -> "📍"; "danger" -> "⚠️"; else -> "📌" }
private fun poiColor(c: String) = when (c) { "eau" -> Color(0xFF38BDF8); "nourriture" -> Color(0xFFF59E0B); "soins" -> Color(0xFF34D399); "abri" -> Color(0xFFA78BFA); "courant" -> Color(0xFFFDE047); "rdv" -> Color(0xFFF472B6); "danger" -> Color(0xFFF87171); else -> Color(0xFFB45309) }
private fun skillLabel(c: String) = LibRecords.SKILL_CATS.firstOrNull { it.first == c }?.second ?: "Autre"
private fun skillEmoji(c: String) = when (c) { "sante" -> "⛑️"; "elec" -> "⚡"; "plomberie" -> "🚰"; "meca" -> "🔧"; "batiment" -> "🧱"; "cuisine" -> "🍲"; "jardin" -> "🌱"; "radio" -> "📻"; "enfants" -> "🧒"; "langues" -> "🗣️"; "transport" -> "🚗"; "couture" -> "🧵"; else -> "🛠️" }
private fun dayText(t: Long): String = SimpleDateFormat("d MMM", Locale.FRANCE).format(Date(t))

@Composable
private fun QChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(text, color = if (selected) Px.Bg else Color.White, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (selected) Px.Accent else Px.Card).clickable(onClick = onClick).padding(12.dp, 7.dp))
}

/** Choix d'une durée d'affichage. */
@Composable
private fun DaysRow(choices: List<Int>, days: Int, onPick: (Int) -> Unit) {
    Text("Visible pendant", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { choices.forEach { d -> QChip(if (d == 1) "1 jour" else "$d jours", days == d) { onPick(d) } } }
}

/** Signaler / masquer / supprimer : les mêmes boutons pour une annonce, un point ou une fiche de compétences. */
@Composable
private fun ItemActions(lib: Library, id: String, author: String, authorName: String, mine: Boolean, what: String, onDelete: (() -> Unit)?, onDone: () -> Unit) {
    val svc by serviceState()
    val scope = rememberCoroutineScope()
    val canMod by libState(false) { it.canModerate() }
    var report by remember { mutableStateOf(false) }
    var hide by remember { mutableStateOf(false) }
    var ban by remember { mutableStateOf(false) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (mine && onDelete != null) TextButton(onClick = onDelete) { Text("Supprimer", color = Px.Danger) }
        if (!mine) TextButton(onClick = { report = true }) { Text("Signaler", color = Px.Warn) }
        if (canMod && !mine) TextButton(onClick = { hide = true }) { Text("Masquer", color = Px.Danger) }
        if (canMod && !mine && author != LibRecords.ADMIN_ID) TextButton(onClick = { ban = true }) { Text("Bloquer l'auteur", color = Px.Danger, maxLines = 1) }
    }
    if (report) ReasonDialog("Signaler $what", "Le signalement part vers le super admin et les modérateurs.", "Signaler", onDismiss = { report = false }) { r ->
        report = false; scope.launch(Dispatchers.IO) { lib.report(id, r) }; svc?.messenger?.event("Signalement envoyé"); onDone() }
    if (hide) ReasonDialog("Masquer $what", "Elle disparaît chez tout le monde.", "Masquer", onDismiss = { hide = false }) { r ->
        hide = false; scope.launch { val ok = withContext(Dispatchers.IO) { lib.hide(id, r) }; svc?.messenger?.event(if (ok) "Masqué pour tout le monde" else "Action refusée"); onDone() } }
    if (ban) AlertDialog(onDismissRequest = { ban = false }, containerColor = Px.Card,
        title = { Text("Bloquer $authorName ?", color = Color.White) },
        text = { Text("Ses annonces, ses points, ses compétences, ses pages et ses fichiers disparaissent chez tout le monde, et ses nouveaux ajouts ne circulent plus. Tu pourras le débloquer depuis l'écran Modération.", color = Px.Muted) },
        confirmButton = { TextButton(onClick = { ban = false; scope.launch { val ok = withContext(Dispatchers.IO) { lib.ban(author, authorName) }; svc?.messenger?.event(if (ok) "$authorName est bloqué sur tout le réseau" else "Action refusée"); onDone() } }) { Text("Bloquer", color = Px.Danger) } },
        dismissButton = { TextButton(onClick = { ban = false }) { Text("Annuler", color = Px.Muted) } })
}

/** L'onglet « Quartier » de la Bibliothèque. */
@Composable
fun QuartierScreen(onOpenChat: (String) -> Unit, onOpenPage: (String) -> Unit, onOpenPost: (String) -> Unit, onEditMyPage: () -> Unit, onModeration: () -> Unit) {
    val svc by serviceState()
    val canMod by libState(false) { it.canModerate() }
    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 14.dp, 8.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Quartier", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("Annonces, carte, entraide et pages des voisins", color = Px.Muted, fontSize = 12.sp)
            }
            if (canMod) TextButton(onClick = onModeration) { Text("🛡️ Modération", color = Px.Warn) }
        }
        if (svc?.library == null) { Text("Le réseau Proximo ne tourne pas : le Quartier a besoin de lui pour recevoir les annonces et les points des voisins.", color = Px.Warn, fontSize = 14.sp, modifier = Modifier.padding(16.dp)); return@Column }
        QuartierTab(onOpenChat, onOpenPage, onOpenPost, onEditMyPage)
    }
}

/** Les quatre parties du Quartier. */
@Composable
fun QuartierTab(onOpenChat: (String) -> Unit, onOpenPage: (String) -> Unit = {}, onOpenPost: (String) -> Unit = {}, onEditMyPage: () -> Unit = {}) {
    var sub by rememberSaveable { mutableIntStateOf(0) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 0.dp, 12.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        QChip("📢 Annonces", sub == 0) { sub = 0 }
        QChip("🗺️ Carte", sub == 1) { sub = 1 }
        QChip("🛠️ Compétences", sub == 2) { sub = 2 }
        QChip("📄 Pages", sub == 3) { sub = 3 }
    }
    // Une ligne pour dire à quoi sert chaque partie (annonce du moment ou vitrine permanente ?).
    Text(when (sub) { 0 -> "Un besoin ou une offre du moment, qui s'efface toute seule."; 1 -> "Les endroits utiles signalés par les voisins."; 2 -> "Qui sait faire quoi dans le quartier."; else -> "Ta vitrine permanente : services, boutique, association, blog." },
        color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(16.dp, 0.dp, 16.dp, 6.dp))
    when (sub) { 0 -> AdsTab(onOpenChat); 1 -> MapTab(); 2 -> SkillsTab(onOpenChat); else -> PagesTab(onOpenPage, onOpenPost, onEditMyPage) }
}

/** « Lui écrire » si l'auteur est dans mes contacts. */
@Composable
private fun WriteButton(author: String, name: String, onOpenChat: (String) -> Unit) {
    val isContact by dbState(false) { it.contact(author)?.accepted == true }
    if (isContact) Button(onClick = { onOpenChat(author) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("💬 Écrire à $name") }
    else Text("$name n'est pas dans tes contacts : ajoute-le par le radar s'il est à portée, ou utilise le contact indiqué.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
}

// ===================== Annonces =====================
@Composable
private fun AdsTab(onOpenChat: (String) -> Unit) {
    val svc by serviceState()
    val lib = svc?.library ?: return
    val ads by libState(emptyList<LAd>()) { it.quartier.ads() }
    var cat by rememberSaveable { mutableStateOf("") }
    var open by remember { mutableStateOf<LAd?>(null) }
    var create by remember { mutableStateOf(false) }
    val me = lib.quartier.myId
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 0.dp, 12.dp, 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        QChip("Tout", cat == "") { cat = "" }
        LibRecords.AD_CATS.forEach { (c, l) -> QChip("${adEmoji(c)} $l", cat == c) { cat = if (cat == c) "" else c } }
    }
    val shown = ads.filter { cat == "" || it.cat == cat }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Button(onClick = { create = true }, modifier = Modifier.fillMaxWidth()) { Text("📢  Publier une annonce", fontWeight = FontWeight.Bold) } }
        if (shown.isEmpty()) item { Text("Aucune annonce pour l'instant. Tu donnes, tu cherches ou tu échanges quelque chose (eau, piles, outils, coup de main) ? Publie une annonce : elle passe de téléphone en téléphone dans le quartier, puis s'efface toute seule à sa date de fin.", color = Px.Muted, fontSize = 13.sp, modifier = Modifier.padding(8.dp)) }
        items(shown, key = { it.id + it.author }) { a ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Px.Card).clickable { open = a }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(adEmoji(a.cat), fontSize = 26.sp); Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("${adLabel(a.cat)} · ${a.title}", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (a.text.isNotBlank()) Text(a.text, color = Px.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${if (a.author == me) "Toi" else a.authorName} · ${stamp(a.time)} · jusqu'au ${dayText(a.until)}", color = Px.AccentSoft, fontSize = 11.sp)
                }
                if (a.photo != null) { Spacer(Modifier.width(8.dp)); Bytes(a.photo, Modifier.size(54.dp).clip(RoundedCornerShape(10.dp))) }
            }
        }
    }
    open?.let { a ->
        val scope = rememberCoroutineScope()
        AlertDialog(onDismissRequest = { open = null }, containerColor = Px.Card,
            title = { Text("${adEmoji(a.cat)} ${adLabel(a.cat)} · ${a.title}", color = Color.White) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                if (a.photo != null) Bytes(a.photo, Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(12.dp)))
                if (a.text.isNotBlank()) Text(a.text, color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                if (a.contact.isNotBlank()) Text("Où le trouver : ${a.contact}", color = Px.Accent, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                Text("Par ${a.authorName} · publiée ${stamp(a.time)} · s'efface le ${dayText(a.until)}", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                if (a.author != me) WriteButton(a.author, a.authorName) { open = null; onOpenChat(it) }
                ItemActions(lib, a.id, a.author, a.authorName, a.author == me, "cette annonce", onDelete = { open = null; scope.launch(Dispatchers.IO) { if (!lib.quartier.deleteAd(a)) svc?.messenger?.event("Impossible : vérifie la date et l'heure du téléphone") } }) { open = null }
            } },
            confirmButton = { TextButton(onClick = { open = null }) { Text("Fermer", color = Px.Muted) } })
    }
    if (create) AdDialog(lib) { create = false }
}

@Composable
private fun Bytes(bytes: ByteArray, modifier: Modifier) {
    val bmp = remember(bytes.size) { runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() }
    Box(modifier.background(Px.Card2)) { if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
}

@Composable
private fun AdDialog(lib: Library, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val svc by serviceState()
    val scope = rememberCoroutineScope()
    var cat by remember { mutableStateOf("donne") }
    var title by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var days by remember { mutableIntStateOf(7) }
    var photo by remember { mutableStateOf<ByteArray?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) scope.launch { photo = withContext(Dispatchers.IO) { Pages.smallPhoto(ctx, uri) } ?: photo.also { svc?.messenger?.event("Photo illisible") } } }
    AlertDialog(onDismissRequest = onClose, containerColor = Px.Card, title = { Text("Publier une annonce", color = Color.White) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { LibRecords.AD_CATS.forEach { (c, l) -> QChip("${adEmoji(c)} $l", cat == c) { cat = c } } }
            OutlinedTextField(title, { title = it.take(100) }, label = { Text("Quoi ? (ex. : bidons d'eau, piles AA)") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            OutlinedTextField(text, { text = it.take(1500) }, label = { Text("Détails (facultatif)") }, minLines = 2, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            OutlinedTextField(contact, { contact = it.take(200) }, label = { Text("Où te trouver ? (rue, étage… facultatif)") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(onClick = { pick.launch("image/*") }) { Text(if (photo == null) "Ajouter une photo" else "Changer la photo") }
                photo?.let { Spacer(Modifier.width(8.dp)); Bytes(it, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))); TextButton(onClick = { photo = null }) { Text("Retirer", color = Px.Muted) } }
            }
            DaysRow(listOf(1, 3, 7, 30), days) { days = it }
            Text("Tout le monde autour pourra lire cette annonce, même hors de tes contacts. N'y mets rien de trop personnel.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        } },
        confirmButton = { TextButton(enabled = title.isNotBlank(), onClick = {
            scope.launch { val id = withContext(Dispatchers.IO) { lib.quartier.saveAd(cat, title, text, contact, photo, days) }; svc?.messenger?.event(if (id != null) "Annonce publiée" else "Annonce impossible à publier : vérifie la date et l'heure du téléphone (ou enlève la photo)"); if (id != null) onClose() }
        }) { Text("Publier", fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onClose) { Text("Annuler", color = Px.Muted) } })
}

// ===================== Carte =====================
private val ZOOMS = listOf(500f to "500 m", 2000f to "2 km", 10_000f to "10 km", 0f to "Tout")

@Composable
private fun MapTab() {
    val ctx = LocalContext.current
    val svc by serviceState()
    val lib = svc?.library ?: return
    val scope = rememberCoroutineScope()
    val pois by libState(emptyList<LPoi>()) { it.quartier.pois() }
    var here by remember { mutableStateOf<android.location.Location?>(null) }
    var zoom by rememberSaveable { mutableIntStateOf(3) }
    var cat by rememberSaveable { mutableStateOf("") }
    var open by remember { mutableStateOf<LPoi?>(null) }
    var create by remember { mutableStateOf(false) }
    var mapsHelp by remember { mutableStateOf(false) }
    if (mapsHelp) MapsHelpDialog(null) { mapsHelp = false }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) scope.launch { here = Locations.current(ctx) } else svc?.messenger?.event("Position refusée : autorise-la dans les réglages Android de Proximo") }
    LaunchedEffect(Unit) { here = withContext(Dispatchers.IO) { Locations.lastKnown(ctx) }; Locations.current(ctx, maxWaitMs = 6000)?.let { here = it } }
    val me = lib.quartier.myId
    // Chaque point avec sa distance et sa direction depuis ma position (inconnues sans position).
    val located = pois.filter { cat == "" || it.cat == cat }.map { p ->
        val r = FloatArray(2); here?.let { android.location.Location.distanceBetween(it.latitude, it.longitude, p.lat, p.lon, r) }
        Triple(p, if (here == null) null else r[0], r[1])
    }.sortedBy { it.second ?: Float.MAX_VALUE }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QChip("Tout", cat == "") { cat = "" }
                LibRecords.POI_CATS.forEach { (c, l) -> QChip("${poiEmoji(c)} $l", cat == c) { cat = if (cat == c) "" else c } }
            }
        }
        item {
            if (here == null) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Px.Card).padding(14.dp)) {
                Text("Ta position n'est pas connue : les points s'affichent en liste, sans distance.", color = Px.Warn, fontSize = 13.sp)
                if (!Locations.allowed(ctx)) TextButton(onClick = { askLocation.launch(android.Manifest.permission.ACCESS_FINE_LOCATION) }) { Text("Autoriser la position", color = Px.Accent) }
                else TextButton(onClick = { scope.launch { here = Locations.current(ctx) ?: here; if (here == null) svc?.messenger?.event("Position introuvable : sors à ciel ouvert et réessaie") } }) { Text("Chercher ma position", color = Px.Accent) }
            } else {
                val far = located.mapNotNull { it.second }.maxOrNull() ?: 0f
                val range = ZOOMS[zoom].first.takeIf { it > 0f } ?: maxOf(200f, far * 1.1f)
                Plan(located.filter { (it.second ?: Float.MAX_VALUE) <= range }, range)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    ZOOMS.forEachIndexed { i, z -> QChip(z.second, zoom == i) { zoom = i } }
                }
                Text("Plan sans fond de carte : toi au centre, le nord en haut. Les cercles donnent la distance.", color = Px.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        item { Button(onClick = { if (!Locations.allowed(ctx)) askLocation.launch(android.Manifest.permission.ACCESS_FINE_LOCATION) else create = true }, modifier = Modifier.fillMaxWidth()) { Text("📍  Ajouter un point ici", fontWeight = FontWeight.Bold) } }
        if (located.isNotEmpty()) item {
            val none = "Ni Organic Maps ni CoMaps n'est installé sur ce téléphone. Installe l'une des deux et télécharge la carte de ta région."
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { if (!openInOrganicMaps(ctx, located.map { it.first })) svc?.messenger?.event(none) }, modifier = Modifier.weight(1f)) { Text("🗺️ Organic Maps", maxLines = 1) }
                OutlinedButton(onClick = { if (!openInOrganicMaps(ctx, located.map { it.first }, preferCoMaps = true)) svc?.messenger?.event(none) }, modifier = Modifier.weight(1f)) { Text("🗺️ CoMaps", maxLines = 1) }
            }
            Text("Voir ces points sur une vraie carte, sans Internet : rues, chemins et guidage. Les cartes de CoMaps peuvent se récupérer sur un serveur de quartier.", color = Px.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            TextButton(onClick = { mapsHelp = true }) { Text("📖 Comment avoir la carte avec les rues ?", color = Px.Accent) }
        }
        if (located.isEmpty()) item { Text("Aucun point pour l'instant. Tu es devant un point d'eau, un endroit où se soigner, un abri, un danger ? Ajoute-le : il apparaît chez tous les téléphones du quartier, avec la distance et la direction pour y aller.", color = Px.Muted, fontSize = 13.sp, modifier = Modifier.padding(8.dp)) }
        items(located, key = { it.first.id + it.first.author }) { (p, dist, bearing) ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Px.Card).clickable { open = p }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(poiEmoji(p.cat), fontSize = 26.sp); Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("${poiLabel(p.cat)} · ${p.name}", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (dist != null) Text("À ${Locations.distanceText(dist)} · direction ${Locations.compassText(bearing)}", color = Px.AccentSoft, fontSize = 13.sp)
                    if (p.text.isNotBlank()) Text(p.text, color = Px.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${if (p.author == me) "Toi" else p.authorName} · ${stamp(p.time)}", color = Px.Muted, fontSize = 11.sp)
                }
            }
        }
    }
    open?.let { p ->
        AlertDialog(onDismissRequest = { open = null }, containerColor = Px.Card,
            title = { Text("${poiEmoji(p.cat)} ${poiLabel(p.cat)} · ${p.name}", color = Color.White) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                if (p.text.isNotBlank()) Text(p.text, color = Color.White, fontSize = 14.sp)
                Text("%.5f, %.5f".format(Locale.US, p.lat, p.lon), color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                located.firstOrNull { it.first === p }?.let { (_, d, b) -> if (d != null) Text("À ${Locations.distanceText(d)} · direction ${Locations.compassText(b)}", color = Px.AccentSoft, fontSize = 14.sp) }
                Text("Signalé par ${p.authorName} ${stamp(p.time)} · s'efface le ${dayText(p.until)}", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                OutlinedButton(onClick = { openSafely(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(p.name)})")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Ouvrir dans une appli de cartes") }
                ItemActions(lib, p.id, p.author, p.authorName, p.author == me, "ce point", onDelete = { open = null; scope.launch(Dispatchers.IO) { if (!lib.quartier.deletePoi(p)) svc?.messenger?.event("Impossible : vérifie la date et l'heure du téléphone") } }) { open = null }
            } },
            confirmButton = { TextButton(onClick = { open = null }) { Text("Fermer", color = Px.Muted) } })
    }
    if (create) PoiDialog(lib) { create = false }
}

/**
 * Ouvre les points sur la vraie carte d'Organic Maps ou de CoMaps (rues et guidage hors ligne), par leur lien « map » :
 * un groupe « ll » (position) + « n » (nom) par point. Rend faux si l'appli n'est pas installée.
 * Les 150 premiers points seulement (les plus proches) : le lien doit rester d'une taille raisonnable.
 */
/** Couleur du rond dans Organic Maps (il n'en propose que huit), une par type de point. */
private fun omStyle(c: String) = "placemark-" + when (c) { "eau" -> "blue"; "nourriture" -> "orange"; "soins" -> "green"; "abri" -> "purple"; "courant" -> "yellow"; "rdv" -> "pink"; "danger" -> "red"; else -> "brown" }

private fun openInOrganicMaps(ctx: android.content.Context, points: List<LPoi>, preferCoMaps: Boolean = false): Boolean {
    if (points.isEmpty()) return false
    val sb = StringBuilder("map?v=1&appname=Proximo")
    for (p in points.take(150)) sb.append("&ll=").append("%.5f,%.5f".format(Locale.US, p.lat, p.lon)).append("&n=").append(Uri.encode("${poiEmoji(p.cat)} ${poiLabel(p.cat)} : ${p.name}".take(64))).append("&s=").append(omStyle(p.cat))
    // « om:// » ouvre Organic Maps, « cm:// » ouvre CoMaps (même lien, autre nom). On essaie d'abord l'appli demandée, puis l'autre.
    for (scheme in if (preferCoMaps) listOf("cm", "om") else listOf("om", "cm")) {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://$sb")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (_: Exception) {}
    }
    return false
}

/** Le plan : moi au centre, nord en haut, deux cercles de distance, un rond de couleur par point. */
@Composable
private fun Plan(points: List<Triple<LPoi, Float?, Float>>, range: Float) {
    Canvas(Modifier.fillMaxWidth().aspectRatio(1.25f).clip(RoundedCornerShape(14.dp)).background(Color(0xFF0E1A2D))) {
        val c = center; val radius = size.minDimension / 2 * 0.9f
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.argb(200, 148, 163, 184); textSize = 11.sp.toPx(); isAntiAlias = true }
        val label = android.graphics.Paint().apply { color = android.graphics.Color.WHITE; textSize = 11.sp.toPx(); isAntiAlias = true }
        for (f in listOf(0.5f, 1f)) { drawCircle(Color(0x3394A3B8), radius * f, c, style = Stroke(2f)); drawContext.canvas.nativeCanvas.drawText(Locations.distanceText(range * f), c.x + 6f, c.y - radius * f + paint.textSize + 2f, paint) }
        drawContext.canvas.nativeCanvas.drawText("N", c.x - paint.textSize / 3, c.y - radius - 4f, paint)
        drawCircle(Px.Accent, 9f, c); drawCircle(Color.White, 9f, c, style = Stroke(3f))
        for ((p, d, b) in points) {
            val dist = d ?: continue
            val a = Math.toRadians(b.toDouble()); val r = radius * (dist / range).coerceAtMost(1f)
            val o = Offset(c.x + (r * sin(a)).toFloat(), c.y - (r * cos(a)).toFloat())
            drawCircle(poiColor(p.cat), 11f, o); drawCircle(Color.Black, 11f, o, style = Stroke(2f))
            drawContext.canvas.nativeCanvas.drawText(p.name.take(16), (o.x + 15f).coerceAtMost(size.width - 90f), o.y + 5f, label)
        }
    }
}

@Composable
private fun PoiDialog(lib: Library, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val svc by serviceState()
    val scope = rememberCoroutineScope()
    var cat by remember { mutableStateOf("eau") }
    var name by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var days by remember { mutableIntStateOf(30) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onClose, containerColor = Px.Card, title = { Text("Ajouter un point ici", color = Color.White) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Le point est posé là où tu es maintenant : place-toi devant l'endroit.", color = Px.Muted, fontSize = 13.sp)
            LibRecords.POI_CATS.chunked(2).forEach { row -> Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { row.forEach { (c, l) -> QChip("${poiEmoji(c)} $l", cat == c) { cat = c } } } }
            OutlinedTextField(name, { name = it.take(80) }, label = { Text("Nom (ex. : fontaine de la place)") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            OutlinedTextField(text, { text = it.take(400) }, label = { Text("Précisions (horaires, accès… facultatif)") }, minLines = 2, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            DaysRow(listOf(1, 7, 30, 90), days) { days = it }
            Text("Tout le monde autour verra ce point et sa position.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        } },
        confirmButton = { TextButton(enabled = name.isNotBlank() && !busy, onClick = {
            busy = true
            scope.launch {
                val l = Locations.current(ctx)
                // Une position vieille de plus de 5 minutes n'est sans doute pas l'endroit où je me tiens.
                if (l == null || System.currentTimeMillis() - l.time > 5 * 60_000L) { svc?.messenger?.event("Position introuvable : sors à ciel ouvert, attends un peu et réessaie"); busy = false; return@launch }
                val id = withContext(Dispatchers.IO) { lib.quartier.savePoi(cat, name, text, l.latitude, l.longitude, days) }
                svc?.messenger?.event(if (id != null) "Point ajouté à la carte" else "Point impossible à ajouter : vérifie la date et l'heure du téléphone"); busy = false; if (id != null) onClose()
            }
        }) { Text(if (busy) "Recherche de la position…" else "Ajouter", fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onClose) { Text("Annuler", color = Px.Muted) } })
}

// ===================== Compétences =====================
@Composable
private fun SkillsTab(onOpenChat: (String) -> Unit) {
    val svc by serviceState()
    val lib = svc?.library ?: return
    val skills by libState(emptyList<LSkill>()) { it.quartier.skills() }
    val mine by libState<LSkill?>(null) { it.quartier.mySkill() }
    var cat by rememberSaveable { mutableStateOf("") }
    var open by remember { mutableStateOf<LSkill?>(null) }
    var edit by remember { mutableStateOf(false) }
    val me = lib.quartier.myId
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 0.dp, 12.dp, 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        QChip("Tout", cat == "") { cat = "" }
        LibRecords.SKILL_CATS.forEach { (c, l) -> QChip("${skillEmoji(c)} $l", cat == c) { cat = if (cat == c) "" else c } }
    }
    val shown = skills.filter { cat == "" || cat in it.cats }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Button(onClick = { edit = true }, modifier = Modifier.fillMaxWidth()) { Text(if (mine?.cats.isNullOrEmpty()) "🛠️  Dire ce que je sais faire" else "🛠️  Modifier mes compétences", fontWeight = FontWeight.Bold) } }
        if (shown.isEmpty()) item { Text("Personne ne s'est encore inscrit. Soins, électricité, mécanique, potager, traduction… Dis ce que tu sais faire : en cas de coup dur, le quartier saura à qui demander.", color = Px.Muted, fontSize = 13.sp, modifier = Modifier.padding(8.dp)) }
        items(shown, key = { it.author }) { s ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Px.Card).clickable { open = s }.padding(12.dp)) {
                Text(if (s.author == me) "${s.authorName} (toi)" else s.authorName, color = Color.White, fontWeight = FontWeight.Bold)
                Text(s.cats.joinToString(" · ") { "${skillEmoji(it)} ${skillLabel(it)}" }, color = Px.AccentSoft, fontSize = 13.sp)
                if (s.text.isNotBlank()) Text(s.text, color = Px.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    open?.let { s ->
        AlertDialog(onDismissRequest = { open = null }, containerColor = Px.Card, title = { Text(s.authorName, color = Color.White) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                s.cats.forEach { Text("${skillEmoji(it)} ${skillLabel(it)}", color = Px.AccentSoft, fontSize = 14.sp) }
                if (s.text.isNotBlank()) Text(s.text, color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                if (s.contact.isNotBlank()) Text("Où le trouver : ${s.contact}", color = Px.Accent, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                Text("Mis à jour ${stamp(s.time)}", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                if (s.author != me) WriteButton(s.author, s.authorName) { open = null; onOpenChat(it) }
                ItemActions(lib, s.id, s.author, s.authorName, s.author == me, "cette fiche", onDelete = null) { open = null }
            } },
            confirmButton = { TextButton(onClick = { open = null }) { Text("Fermer", color = Px.Muted) } })
    }
    if (edit) SkillDialog(lib, mine) { edit = false }
}

@Composable
private fun SkillDialog(lib: Library, current: LSkill?, onClose: () -> Unit) {
    val svc by serviceState()
    val scope = rememberCoroutineScope()
    val cats = remember { mutableStateListOf<String>().apply { addAll(current?.cats ?: emptyList()) } }
    var text by remember { mutableStateOf(current?.text ?: "") }
    var contact by remember { mutableStateOf(current?.contact ?: "") }
    fun save(list: List<String>) { scope.launch { val ok = withContext(Dispatchers.IO) { lib.quartier.saveSkills(list, text, contact) }; svc?.messenger?.event(when { !ok -> "Enregistrement impossible : vérifie la date et l'heure du téléphone"; list.isEmpty() -> "Tu n'es plus dans l'annuaire"; else -> "Compétences enregistrées" }); if (ok) onClose() } }
    AlertDialog(onDismissRequest = onClose, containerColor = Px.Card, title = { Text("Ce que je sais faire", color = Color.White) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            LibRecords.SKILL_CATS.forEach { (c, l) ->
                Row(Modifier.fillMaxWidth().clickable { if (c in cats) cats.remove(c) else cats.add(c) }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(c in cats, { on -> if (on) { if (c !in cats) cats.add(c) } else cats.remove(c) }); Text("${skillEmoji(c)} $l", color = Color.White, fontSize = 14.sp) }
            }
            OutlinedTextField(text, { text = it.take(400) }, label = { Text("Précise (ex. : infirmier, 10 ans d'expérience)") }, minLines = 2, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            OutlinedTextField(contact, { contact = it.take(200) }, label = { Text("Où te trouver ? (facultatif)") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            Text("Tout le monde autour verra ton nom et cette fiche, même hors de tes contacts.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            if (!current?.cats.isNullOrEmpty()) TextButton(onClick = { save(emptyList()) }) { Text("Me retirer de l'annuaire", color = Px.Danger) }
        } },
        confirmButton = { TextButton(enabled = cats.isNotEmpty(), onClick = { save(cats.toList()) }) { Text("Enregistrer", fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onClose) { Text("Annuler", color = Px.Muted) } })
}
