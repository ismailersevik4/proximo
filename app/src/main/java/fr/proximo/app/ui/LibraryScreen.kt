package fr.proximo.app.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.core.Db
import fr.proximo.app.library.LibCat
import fr.proximo.app.library.LibEntry
import fr.proximo.app.library.LibItem
import fr.proximo.app.library.LibProgress
import fr.proximo.app.library.LibReasons
import fr.proximo.app.library.LibScope
import fr.proximo.app.library.Library
import fr.proximo.app.library.LibraryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Observe la Bibliothèque : relance `load` quand ses fiches, les contacts ou les voisins changent. */
@Composable
fun <T> libState(initial: T, load: (Library) -> T): State<T> {
    val ctx = LocalContext.current
    val svc by serviceState()
    val lib = svc?.library
    val tick by LibraryDb.get(ctx).changes.collectAsState()
    val dbTick by Db.get(ctx).changes.collectAsState()
    val availFlow = lib?.availTick ?: remember { MutableStateFlow(0L) }
    val avail by availFlow.collectAsState()
    return produceState(initial, lib, tick, dbTick, avail) { value = if (lib == null) initial else withContext(Dispatchers.IO) { try { load(lib) } catch (e: Exception) { initial } } }
}

fun sizeText(b: Long): String = when {
    b >= 1_000_000_000 -> "%.1f Go".format(java.util.Locale.FRANCE, b / 1e9)
    b >= 1_000_000 -> "${b / 1_000_000} Mo"
    b >= 1000 -> "${b / 1000} Ko"
    else -> "$b o"
}

@Composable
fun LibThumb(item: LibItem, size: Dp) {
    val bmp = remember(item.recordId) { item.thumb?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() } }
    Box(Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(Px.Card2), contentAlignment = Alignment.Center) {
        if (bmp != null) Image(bmp.asImageBitmap(), item.title, Modifier.size(size), contentScale = ContentScale.Crop)
        else Text(LibCat.emoji(item.cat), fontSize = (size.value / 2.4).sp)
    }
}

@Composable
fun LibraryScreen(onOpen: (String) -> Unit, onModeration: () -> Unit, onOpenPage: (String) -> Unit = {}, onOpenPost: (String) -> Unit = {}, onEditMyPage: () -> Unit = {}, onOpenChat: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    val svc by serviceState()
    val lib = svc?.library
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var cat by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(0) } // 0 = tout, 1 = à portée, 2 = sur mon téléphone
    var section by rememberSaveable { mutableStateOf(0) } // 0 = fichiers, 1 = pages du quartier, 2 = quartier (annonces, carte, compétences)
    val entries by libState(emptyList<LibEntry>()) { it.catalogue() }
    val canMod by libState(false) { it.canModerate() }
    val pendingReports by libState(0) { if (it.canModerate()) it.mod().pending.size else 0 }
    val progFlow = lib?.progress ?: remember { MutableStateFlow(emptyMap()) }
    val progress by progFlow.collectAsState()
    val addingFlow = lib?.adding ?: remember { MutableStateFlow(null) }
    val adding by addingFlow.collectAsState()
    var picked by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) picked = uri }

    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 14.dp, 8.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Bibliothèque", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("L'Internet du quartier, sans Internet", color = Px.Muted, fontSize = 12.sp)
            }
            if (canMod) IconButton(onClick = onModeration) {
                if (pendingReports > 0) BadgedBox(badge = { Badge(containerColor = Px.Danger, contentColor = Color.White) { Text("$pendingReports") } }) { Icon(Icons.Filled.Shield, "Modération", tint = Px.Warn) }
                else Icon(Icons.Filled.Shield, "Modération", tint = Px.Muted)
            }
            if (section == 0) Button(onClick = { picker.launch(arrayOf("*/*")) }, enabled = lib != null, contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp, 6.dp)) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Ajouter", fontWeight = FontWeight.Bold)
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 2.dp, 12.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Films, musique, revues, livres, applis… Les annonces, la carte et les pages sont dans l'onglet Quartier.", color = Px.Muted, fontSize = 12.sp)
        }
        if (lib == null) {
            Text("Le réseau Proximo ne tourne pas : la Bibliothèque a besoin de lui pour trouver les fichiers des voisins.", color = Px.Warn, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
            return@Column
        }
        if (section == 1) { PagesTab(onOpenPage, onOpenPost, onEditMyPage); return@Column }
        if (section == 2) { QuartierTab(onOpenChat); return@Column }
        OutlinedTextField(query, { query = it.take(60) }, placeholder = { Text("Chercher un titre, un auteur…") }, singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Px.Muted) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("Tout", cat == "") { cat = "" }
            LibCat.ALL.forEach { (c, label) -> Chip("${LibCat.emoji(c)} $label", cat == c) { cat = if (cat == c) "" else c } }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp, 0.dp, 12.dp, 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("Tous les fichiers", filter == 0) { filter = 0 }
            Chip("À portée", filter == 1) { filter = 1 }
            Chip("Sur mon téléphone", filter == 2) { filter = 2 }
        }
        adding?.let { (t, pc) ->
            Column(Modifier.fillMaxWidth().padding(16.dp, 4.dp)) {
                Text("Préparation de « $t »… $pc %", color = Px.AccentSoft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(progress = { pc / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp), color = Px.Accent, trackColor = Px.Card2)
            }
        }
        val q = query.trim().lowercase()
        val shown = entries.filter { e ->
            (cat == "" || e.item.cat == cat) &&
                (q.isEmpty() || e.item.title.lowercase().contains(q) || e.item.authorName.lowercase().contains(q) || e.item.desc.lowercase().contains(q)) &&
                when (filter) { 1 -> e.sources > 0 || e.local?.complete == true || e.local?.own == true; 2 -> e.local != null; else -> true }
        }
        if (shown.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("📚", fontSize = 44.sp)
                Spacer(Modifier.height(8.dp))
                Text(if (entries.isEmpty()) "La Bibliothèque est vide pour l'instant." else "Rien ne correspond.", color = Color.White, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    if (entries.isEmpty()) "Ajoute un film, une musique, une revue ou un livre avec « Ajouter » : il apparaîtra chez tous les voisins. Les fichiers des autres arrivent ici dès que vous êtes à portée."
                    else "Essaie une autre catégorie ou un autre mot.",
                    color = Px.Muted, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 4.dp, 12.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shown, key = { it.item.cid }) { e -> EntryRow(e, progress[e.item.cid]) { onOpen(e.item.cid) } }
        }
    }

    picked?.let { uri ->
        AddDialog(uri, onDismiss = { picked = null }) { title, c, desc, sc ->
            picked = null
            lib?.startAdd(uri, title, c, desc, sc)
        }
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(text, color = if (selected) Px.Bg else Color.White, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (selected) Px.Accent else Px.Card).clickable(onClick = onClick).padding(12.dp, 7.dp))
}

/** État d'un fichier en une ligne : sur mon téléphone, en réception, à portée, ou pas à portée. */
fun statusText(e: LibEntry, p: LibProgress?): Pair<String, Color> = when {
    e.local?.own == true -> (if (e.item.scope == LibScope.PRIVATE) "Mon fichier · privé" else "Mon fichier · partagé") to Px.Ok
    e.local?.complete == true -> "Sur ton téléphone ✓" to Px.Ok
    p != null -> ("Réception ${p.have * 100 / maxOf(1, p.total)} %" + (p.note?.let { " · $it" } ?: "")) to Px.AccentSoft
    e.local != null -> "En pause · ${e.local.count() * 100 / maxOf(1, e.local.pieces)} %" to Px.Warn
    e.sources > 0 -> "À portée · ${e.sources} voisin(s)" + (if (!e.item.bleOk) " · Wi-Fi" else "") to Px.Accent
    else -> "Pas à portée en ce moment" to Px.Muted
}

@Composable
private fun EntryRow(e: LibEntry, p: LibProgress?, onClick: () -> Unit) {
    val (status, color) = statusText(e, p)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Px.Card).clickable(onClick = onClick).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        LibThumb(e.item, 64.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.item.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${LibCat.label(e.item.cat)} · ${sizeText(e.item.size)} · ${e.item.authorName}", color = Px.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(status, color = color, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (p != null) LinearProgressIndicator(progress = { p.have / maxOf(1, p.total).toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp), color = Px.Accent, trackColor = Px.Card2)
        }
    }
}

/** Ajout d'un fichier : titre, catégorie, description, portée, et le rappel sur les droits. */
@Composable
private fun AddDialog(uri: Uri, onDismiss: () -> Unit, onAdd: (String, String, String, String) -> Unit) {
    val ctx = LocalContext.current
    val info = remember(uri) {
        var name = "fichier"; var size = 0L
        try { ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) { c.getString(0)?.let { name = it }; if (!c.isNull(1)) size = c.getLong(1) } } } catch (_: Exception) {}
        Triple(name, size, ctx.contentResolver.getType(uri))
    }
    var title by remember { mutableStateOf(info.first.substringBeforeLast('.').replace('_', ' ').replace('.', ' ').trim().take(120)) }
    var cat by remember { mutableStateOf(LibCat.guess(info.third, info.first)) }
    var desc by remember { mutableStateOf("") }
    var sc by remember { mutableStateOf(LibScope.ALL) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Px.Card,
        title = { Text("Ajouter à la Bibliothèque", color = Color.White) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("${info.first} · ${sizeText(info.second)}", color = Px.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(title, { title = it.take(120) }, label = { Text("Titre") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                Text("Catégorie", color = Px.Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LibCat.ALL.forEach { (c, label) -> Chip("${LibCat.emoji(c)} $label", cat == c) { cat = c } }
                }
                OutlinedTextField(desc, { desc = it.take(600) }, label = { Text("Description (facultatif)") }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 4)
                Spacer(Modifier.height(10.dp))
                Text("Qui peut le voir ?", color = Px.Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                listOf(LibScope.ALL, LibScope.CONTACTS, LibScope.PRIVATE).forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { sc = s }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(sc == s, { sc = s }); Text(LibScope.label(s), color = Color.White, fontSize = 14.sp)
                    }
                }
                if (info.second > Library.BLE_MAX_BYTES) Text("Gros fichier : il passera seulement en Wi-Fi (Proximo l'ouvre tout seul quand il peut).", color = Px.Muted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Text("Partage seulement ce que tu as le droit de partager : tes propres vidéos et photos, des contenus libres de droits. Les films et la musique du commerce, c'est du piratage, même sans Internet.", color = Px.Warn, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = { onAdd(title.trim().ifBlank { info.first }, cat, desc, sc) }, enabled = title.isNotBlank()) { Text(if (sc == LibScope.PRIVATE) "Ajouter" else "Partager") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler", color = Px.Muted) } },
    )
}

/** Fiche d'un fichier : tout ce qu'on peut en faire. */
@Composable
fun LibraryDetail(cid: String, onBack: () -> Unit, onPlay: (String) -> Unit) {
    val ctx = LocalContext.current
    val svc by serviceState()
    val lib = svc?.library
    val scope = rememberCoroutineScope()
    val loaded by libState<Pair<Boolean, LibEntry?>>(false to null) { l -> true to l.catalogue().firstOrNull { it.item.cid == cid } }
    val entry = loaded.second
    val hidden by libState(false) { it.mod().isHidden(cid) }
    val canMod by libState(false) { it.canModerate() }
    val isAdmin by libState(false) { it.isAdmin }
    val myId = remember { fr.proximo.app.core.Identity.get(ctx).id }
    val progFlow = lib?.progress ?: remember { MutableStateFlow(emptyMap()) }
    val progress by progFlow.collectAsState()
    var reportOpen by remember { mutableStateOf(false) }
    var hideOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmBan by remember { mutableStateOf(false) }
    fun toast(t: String) = svc?.messenger?.event(t)

    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        ScreenHeader("Bibliothèque", onBack)
        val e = entry
        if (!loaded.first) { Text("Chargement…", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        if (e == null) {
            Text(if (hidden) "Ce fichier a été masqué par la modération." else "Fichier introuvable (retiré ou pas encore arrivé sur ce téléphone).", color = Px.Muted, modifier = Modifier.padding(20.dp))
            if (hidden && canMod) TextButton(onClick = { scope.launch { if (withContext(Dispatchers.IO) { lib?.unhide(cid) } == true) toast("Fichier réaffiché pour tout le monde") } }, modifier = Modifier.padding(horizontal = 12.dp)) { Text("Réafficher pour tout le monde") }
            return@Column
        }
        val it = e.item
        val p = progress[cid]
        val l = e.local
        val mine = it.author == myId
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                LibThumb(it, 110.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(it.title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text("${LibCat.emoji(it.cat)} ${LibCat.label(it.cat)} · ${sizeText(it.size)}", color = Px.Muted, fontSize = 13.sp)
                    Text("Partagé par ${if (mine) "toi" else it.authorName} · ${dayLabel(it.time)}", color = Px.Muted, fontSize = 13.sp)
                    if (e.alsoBy.isNotEmpty()) Text("Aussi partagé par ${e.alsoBy.joinToString(", ")}", color = Px.Muted, fontSize = 12.sp)
                    Text(LibScope.label(it.scope), color = Px.Muted, fontSize = 12.sp)
                }
            }
            if (it.desc.isNotBlank()) { Spacer(Modifier.height(12.dp)); Text(it.desc, color = Color(0xFFCBD5E1), fontSize = 14.sp) }
            if (it.isVideo) {
                val subs by libState(0) { l -> l.subtitlesFor(cid).size }
                Spacer(Modifier.height(8.dp))
                Text(if (subs > 0) "💬 $subs sous-titre(s) partagé(s) avec cette vidéo : choisis-les dans le lecteur (bouton CC)" else "💬 Sous-titres : ajoute-les depuis le lecteur (bouton CC)", color = Px.Muted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(14.dp))
            val (status, color) = statusText(e, p)
            Text(status, color = color, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            if (p != null) {
                LinearProgressIndicator(progress = { p.have / maxOf(1, p.total).toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp), color = Px.Accent, trackColor = Px.Card2)
                Text("${p.sources} source(s)" + (if (p.bytesPerSec > 0) " · ${sizeText(p.bytesPerSec)}/s" else "") + (if (p.bytesPerSec > 0) " · reste ~${etaText((it.size * (p.total - p.have) / maxOf(1, p.total)) / p.bytesPerSec)}" else ""), color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(14.dp))
            val playable = it.isVideo || it.isAudio
            val onPhone = l?.complete == true || l?.own == true
            var apkConfirm by remember { mutableStateOf(false) }
            val isContact by dbState(false) { db -> db.contact(it.author)?.accepted == true }
            fun openExternal() {
                // Une appli à installer : on demande d'abord confirmation (n'importe qui peut partager un fichier .apk).
                if (it.isApk) { apkConfirm = true; return }
                val uri = lib?.shareUri(cid) ?: return
                openSafely(ctx, Intent(Intent.ACTION_VIEW).setDataAndType(uri, it.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
            fun installApk() {
                val uri = lib?.shareUri(cid) ?: return
                // Android 8 et plus : Proximo doit être autorisé à installer des applis (le même réglage que pour ses mises à jour).
                if (android.os.Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
                    svc?.messenger?.event("Autorise Proximo à installer des applis, puis reviens appuyer sur « Installer »")
                    openSafely(ctx, Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return
                }
                openSafely(ctx, Intent(Intent.ACTION_VIEW).setDataAndType(uri, LibCat.APK_MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            if (apkConfirm) AlertDialog(
                onDismissRequest = { apkConfirm = false }, containerColor = Px.Card,
                title = { Text("Installer cette appli ?", color = Color.White) },
                text = { Text("« ${it.title} » est une appli Android partagée par ${if (mine) "toi" else it.authorName}. ${if (mine) "" else if (isContact) "Cette personne est dans tes contacts. " else "⚠️ Cette personne n'est pas dans tes contacts, et le nom affiché n'est pas vérifié. "}Une appli peut lire tes données ou abîmer ton téléphone : installe-la seulement si tu fais confiance à la personne qui la partage. Android te demandera ensuite de confirmer.", color = Px.Muted) },
                confirmButton = { TextButton(onClick = { apkConfirm = false; installApk() }) { Text("Installer", fontWeight = FontWeight.Bold) } },
                dismissButton = { TextButton(onClick = { apkConfirm = false }) { Text("Annuler", color = Px.Muted) } },
            )
            when {
                onPhone -> {
                    if (playable) BigButton(if (it.isVideo) "▶  Regarder" else "▶  Écouter") { onPlay(cid) }
                    else BigButton(if (it.isApk) "Installer l'appli" else "Ouvrir") { openExternal() }
                    if (playable) OutlinedButton(onClick = { openExternal() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Ouvrir avec une autre appli") }
                }
                p != null -> {
                    if (playable) BigButton(if (it.isVideo) "▶  Regarder pendant la réception" else "▶  Écouter pendant la réception") { onPlay(cid) }
                    OutlinedButton(onClick = { scope.launch(Dispatchers.IO) { lib?.pause(cid) } }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Mettre en pause") }
                }
                l != null -> BigButton("Reprendre la réception") { scope.launch { withContext(Dispatchers.IO) { lib?.download(cid) }?.let { m -> toast(m) } } }
                else -> {
                    BigButton("Récupérer") { scope.launch { val err = withContext(Dispatchers.IO) { lib?.download(cid) }; toast(err ?: if (e.sources > 0) "Réception lancée" else "Réception lancée : elle commencera dès qu'un voisin qui a ce fichier sera à portée") } }
                    if (!it.bleOk) Text("Gros fichier : il arrive seulement en Wi-Fi. Proximo l'ouvre tout seul avec le voisin qui a le fichier (Android 10 et Wi-Fi allumé des deux côtés).", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
            if (l != null) OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text(if (l.own) "Ne plus partager depuis mon téléphone" else if (l.complete) "Supprimer de mon téléphone" else "Annuler et supprimer", color = Px.Danger) }
            if (mine && l?.own == true) {
                Spacer(Modifier.height(16.dp))
                Text("Qui peut le voir ?", color = Px.Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                listOf(LibScope.ALL, LibScope.CONTACTS, LibScope.PRIVATE).forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { scope.launch(Dispatchers.IO) { lib?.changeScope(cid, s) } }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(it.scope == s, { scope.launch(Dispatchers.IO) { lib?.changeScope(cid, s) } }); Text(LibScope.label(s), color = Color.White, fontSize = 14.sp)
                    }
                }
                if (it.scope != LibScope.ALL) Text("Les voisins qui l'ont déjà reçu le gardent.", color = Px.Muted, fontSize = 12.sp)
            }
            if (!mine) TextButton(onClick = { reportOpen = true }, modifier = Modifier.padding(top = 10.dp)) { Text("⚑ Signaler ce fichier", color = Px.Warn) }
            if (canMod) {
                Spacer(Modifier.height(12.dp))
                Column(Modifier.fillMaxWidth().background(Px.Card, RoundedCornerShape(16.dp)).padding(12.dp)) {
                    Text(if (isAdmin) "Modération · super admin" else "Modération", color = Px.Warn, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    TextButton(onClick = { hideOpen = true }) { Text("Masquer pour tout le monde", color = Px.Danger) }
                    if (!mine && it.author != fr.proximo.app.library.LibRecords.ADMIN_ID) TextButton(onClick = { confirmBan = true }) { Text("Bloquer ${it.authorName} sur tout le réseau", color = Px.Danger) }
                }
            }
        }
        if (reportOpen) ReasonDialog("Signaler ce fichier", "Le signalement part vers le super admin et les modérateurs.", "Signaler", onDismiss = { reportOpen = false }) { r ->
            reportOpen = false; scope.launch(Dispatchers.IO) { lib?.report(cid, r) }; toast("Merci : signalement envoyé")
        }
        if (hideOpen) ReasonDialog("Masquer pour tout le monde", "Le fichier disparaît de la Bibliothèque de tous les téléphones, et les copies reçues sont effacées.", "Masquer", onDismiss = { hideOpen = false }) { r ->
            hideOpen = false; scope.launch(Dispatchers.IO) { val ok = lib?.hide(cid, r) == true; withContext(Dispatchers.Main) { toast(if (ok) "Fichier masqué pour tout le monde" else "Action refusée : tu n'es plus modérateur") } }
        }
        if (confirmDelete && l != null) AlertDialog(
            onDismissRequest = { confirmDelete = false }, containerColor = Px.Card,
            title = { Text(if (l.own) "Ne plus partager ?" else "Supprimer ?", color = Color.White) },
            text = { Text(if (l.own) "Ton fichier n'est pas effacé de ton téléphone. Il disparaît de la Bibliothèque pour ceux qui ne l'ont pas encore ; ceux qui l'ont déjà récupéré le gardent et peuvent continuer à le partager, sous leur nom. Comme sur Internet : ce qui a été donné ne se reprend pas." else "Le fichier reçu est effacé de ton téléphone. Tu pourras le récupérer de nouveau chez un voisin.", color = Px.Muted) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; scope.launch(Dispatchers.IO) { lib?.remove(cid) } }) { Text(if (l.own) "Ne plus partager" else "Supprimer", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Annuler", color = Px.Muted) } },
        )
        if (confirmBan) AlertDialog(
            onDismissRequest = { confirmBan = false }, containerColor = Px.Card,
            title = { Text("Bloquer ${it.authorName} ?", color = Color.White) },
            text = { Text("Ses fichiers disparaissent de la Bibliothèque de tout le monde et ses nouveaux ajouts ne circulent plus. Tu pourras le débloquer depuis l'écran Modération.", color = Px.Muted) },
            confirmButton = { TextButton(onClick = { confirmBan = false; scope.launch(Dispatchers.IO) { val ok = lib?.ban(it.author, it.authorName) == true; withContext(Dispatchers.Main) { toast(if (ok) "${it.authorName} est bloqué sur tout le réseau" else "Action refusée") } } }) { Text("Bloquer", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { confirmBan = false }) { Text("Annuler", color = Px.Muted) } },
        )
    }
}

fun etaText(s: Long): String = when { s < 60 -> "$s s"; s < 3600 -> "${s / 60} min"; else -> "${s / 3600} h ${(s % 3600) / 60} min" }

@Composable
fun BigButton(text: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = Px.Accent, contentColor = Px.Bg)) { Text(text, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
}

/** Choix d'une raison (signalement, masquage). */
@Composable
fun ReasonDialog(title: String, info: String, action: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var reason by remember { mutableStateOf(LibReasons.ALL.first()) }
    var other by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Px.Card,
        title = { Text(title, color = Color.White) },
        text = {
            Column {
                Text(info, color = Px.Muted, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                LibReasons.ALL.forEach { r -> Row(Modifier.fillMaxWidth().clickable { reason = r }, verticalAlignment = Alignment.CenterVertically) { RadioButton(reason == r, { reason = r }); Text(r, color = Color.White, fontSize = 14.sp) } }
                if (reason == LibReasons.ALL.last()) OutlinedTextField(other, { other = it.take(150) }, label = { Text("Précise") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(if (reason == LibReasons.ALL.last() && other.isNotBlank()) "Autre : ${other.trim()}" else reason) }) { Text(action, color = Px.Danger) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler", color = Px.Muted) } },
    )
}
