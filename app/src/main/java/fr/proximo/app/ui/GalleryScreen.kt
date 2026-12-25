package fr.proximo.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import fr.proximo.app.core.Db
import fr.proximo.app.core.Gallery
import fr.proximo.app.core.MediaItem
import fr.proximo.app.core.Saver
import fr.proximo.app.library.LibraryDb
import fr.proximo.app.mesh.MeshService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Message à montrer en ouvrant sa discussion (depuis la galerie). */
object ChatFocus { @Volatile var mid: String? = null }

private fun durText(s: Int) = if (s >= 3600) "${s / 3600}:%02d:%02d".format(s % 3600 / 60, s % 60) else "${s / 60}:%02d".format(s % 60)
private fun uriOf(ctx: Context, m: MediaItem): Uri = if (m.path != null) FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(m.path)) else Uri.parse(m.uri)

/** Lit une vidéo : dans Proximo pour un fichier joint, sinon avec le lecteur du téléphone. */
fun playMedia(ctx: Context, m: MediaItem, onPlay: (String) -> Unit) {
    if (m.cid != null) onPlay(m.cid) else openSafely(ctx, Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(ctx, m), m.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
}
private fun share(ctx: Context, l: List<MediaItem>) {
    try {
        val uris = ArrayList(l.map { uriOf(ctx, it) })
        val type = when { l.all { it.isVideo } -> "video/*"; l.none { it.isVideo } -> "image/*"; else -> "*/*" }
        val i = (if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)).setType(type)
        // Le droit de lire suit la liste jointe (toutes les images, pas seulement la première).
        i.clipData = android.content.ClipData.newRawUri("", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(android.content.ClipData.Item(it)) } }
        ctx.startActivity(Intent.createChooser(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Partager").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) { MeshService.instance?.messenger?.event("Partage impossible") }
}

/** Enregistrer hors de Proximo : [gallery] dans la galerie du téléphone, [folder] à l'endroit choisi. */
class SaveActions(val gallery: (List<MediaItem>) -> Unit, val folder: (List<MediaItem>) -> Unit)

@Composable
fun rememberSaveActions(onStarted: () -> Unit = {}): SaveActions {
    val ctx = LocalContext.current
    var waiting by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    /** Beaucoup à copier, ou pas assez de place : on le dit avant. Second élément : « dans un dossier ». */
    var confirm by remember { mutableStateOf<Pair<List<MediaItem>, Boolean>?>(null) }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) { Saver.save(ctx, waiting, u); onStarted() }; waiting = emptyList() }
    val single = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> r.data?.data?.let { u -> waiting.firstOrNull()?.let { Saver.saveAs(ctx, it, u); onStarted() } }; waiting = emptyList() }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { Saver.save(ctx, waiting, null); onStarted() } else MeshService.instance?.messenger?.event("Stockage refusé : autorise-le dans les réglages Android de Proximo")
        waiting = emptyList()
    }
    fun go(l: List<MediaItem>, folder: Boolean) {
        when {
            !folder && Saver.needsPermission(ctx) -> { waiting = l; ask.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) }
            !folder -> { Saver.save(ctx, l, null); onStarted() }
            else -> { waiting = l; try {
                // Une seule : l'écran d'Android permet aussi de changer son nom. Plusieurs : on choisit le dossier une fois pour toutes.
                if (l.size == 1) single.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(l[0].mime).putExtra(Intent.EXTRA_TITLE, l[0].name)) else tree.launch(null)
            } catch (e: Exception) { MeshService.instance?.messenger?.event("Aucune application ne peut choisir un dossier") } }
        }
    }
    fun start(l: List<MediaItem>, folder: Boolean) {
        if (l.isEmpty()) return
        val total = l.sumOf { it.size }
        if (l.size > 1 || total > 100_000_000 || !Saver.fits(total)) confirm = l to folder else go(l, folder)
    }
    confirm?.let { (l, folder) ->
        val total = l.sumOf { it.size }; val fits = Saver.fits(total)
        AlertDialog(
            onDismissRequest = { confirm = null }, containerColor = Px.Card,
            title = { Text(if (fits) "Enregistrer sur le téléphone ?" else "Pas assez de place", color = Color.White) },
            text = { Text((if (l.size > 1) "${l.size} éléments, " else "") + "${sizeText(total)} en tout. Il reste ${sizeText(Saver.free())} sur ce téléphone.\n\n" +
                if (fits) "C'est une copie : ce qui est dans Proximo y reste aussi." + (if (folder && l.size > 1) " Choisis ensuite un dossier (Android peut refuser « Téléchargements » lui-même : crée ou choisis un dossier dedans)." else "") else "Libère de la place, ou choisis-en moins.", color = Px.Muted) },
            confirmButton = { if (fits) TextButton(onClick = { confirm = null; go(l, folder) }) { Text(if (folder) "Choisir le dossier" else "Enregistrer") } else TextButton(onClick = { confirm = null }) { Text("OK") } },
            dismissButton = { if (fits) TextButton(onClick = { confirm = null }) { Text("Annuler", color = Px.Muted) } },
        )
    }
    return SaveActions({ start(it, false) }, { start(it, true) })
}

/** Les deux choix d'enregistrement, dans un menu. */
@Composable
fun SaveMenuItems(items: List<MediaItem>, save: SaveActions, close: () -> Unit) {
    DropdownMenuItem(text = { Text("Enregistrer dans la galerie") }, onClick = { close(); save.gallery(items) })
    DropdownMenuItem(text = { Text("Enregistrer dans un dossier…") }, onClick = { close(); save.folder(items) })
}

/** Petite flèche posée sur une photo ou une vidéo d'une discussion. */
@Composable
fun SaveCorner(mid: String, save: SaveActions, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf<MediaItem?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Box(modifier) {
        Box(Modifier.size(44.dp).clickable { scope.launch { open = withContext(Dispatchers.IO) { try { Gallery.one(ctx, mid) } catch (e: Exception) { null } } } }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(32.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) { Icon(Icons.Filled.Download, "Enregistrer", tint = Color.White, modifier = Modifier.size(20.dp)) }
        }
        DropdownMenu(open != null, { open = null }) { open?.let { SaveMenuItems(listOf(it), save) { open = null } } }
    }
}
/** Prévient avant d'effacer une discussion dont un gros fichier n'a pas encore été récupéré. */
@Composable
fun NotFetchedWarning(chat: String, mids: Set<String>? = null) {
    val ctx = LocalContext.current
    val n by dbState(0) { try { Gallery.notFetched(ctx, chat, mids) } catch (e: Exception) { 0 } }
    if (n > 0) Text("⚠️ " + (if (n == 1) "Un fichier que tu as envoyé n'a pas encore été récupéré par tout le monde. Si tu effaces, ton téléphone ne pourra plus le donner." else "$n fichiers que tu as envoyés n'ont pas encore été récupérés par tout le monde. Si tu effaces, ton téléphone ne pourra plus les donner."), color = Px.Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun Thumb(m: MediaItem, modifier: Modifier) {
    val given = remember(m.mid) { m.thumb?.let { try { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) } catch (_: Exception) { null } } }
    if (m.isVideo) {
        val bmp by produceState(given, m.mid) { if (value == null && m.path != null) value = withContext(Dispatchers.IO) { Videos.thumbnail(m.path) } }
        bmp?.let { Image(it.asImageBitmap(), m.name, modifier, contentScale = ContentScale.Crop) }
    } else AsyncImage(remember(m.mid) { if (m.path != null) File(m.path) else Uri.parse(m.uri) }, m.name, modifier, contentScale = ContentScale.Crop)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryScreen(chat: String?, onBack: () -> Unit, onPlay: (String) -> Unit, onOpenChat: (String) -> Unit) {
    val ctx = LocalContext.current
    val libTick by LibraryDb.get(ctx).changes.collectAsState(); val dbTick by Db.get(ctx).changes.collectAsState()
    val all by produceState<List<MediaItem>?>(null, chat, libTick, dbTick) { value = withContext(Dispatchers.IO) { try { Gallery.list(ctx, chat) } catch (e: Exception) { emptyList() } } }
    val names by dbState(emptyMap<String, String>()) { d -> d.contacts().associate { it.id to it.name } + d.groups().associate { it.id to it.name } + (Db.ALL to "Tout le monde") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var bySize by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var saveMenu by remember { mutableStateOf(false) }
    val save = rememberSaveActions { picked = emptyList() }
    val running by Saver.progress.collectAsState()

    val shown = remember(all, filter, bySize) { all.orEmpty().filter { filter == 0 || it.kind == filter }.let { l -> if (bySize) l.sortedByDescending { it.taken } else l } }
    val sel = remember(all, picked) { val s = picked.toSet(); all.orEmpty().filter { it.mid in s } }
    BackHandler(sel.isNotEmpty()) { picked = emptyList() }
    fun toggle(m: MediaItem) { picked = if (m.mid in picked) picked - m.mid else picked + m.mid }

    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        if (sel.isEmpty()) ScreenHeader(if (chat == null) "Galerie" else "Photos et vidéos · ${names[chat] ?: "Discussion"}", onBack)
        else Row(Modifier.fillMaxWidth().background(Px.Bar).padding(4.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { picked = emptyList() }) { Icon(Icons.Filled.Close, "Annuler la sélection", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text("${sel.size} choisi${if (sel.size > 1) "s" else ""}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1)
                Text(sizeText(sel.sumOf { it.size }), color = Px.Muted, fontSize = 12.sp)
            }
            Box {
                IconButton(onClick = { saveMenu = true }) { Icon(Icons.Filled.Download, "Enregistrer sur le téléphone", tint = Px.Accent) }
                DropdownMenu(saveMenu, { saveMenu = false }) { SaveMenuItems(sel, save) { saveMenu = false } }
            }
            IconButton(onClick = { share(ctx, sel) }) { Icon(Icons.Filled.Share, "Partager", tint = Color.White) }
            IconButton(onClick = { deleting = sel }) { Icon(Icons.Filled.Delete, "Supprimer", tint = Px.Danger) }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 10.dp, 12.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            @Composable fun chip(label: String, on: Boolean, f: () -> Unit) = Text(label, color = if (on) Px.Bg else Color.White, fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (on) Px.Accent else Px.Card2).clickable(onClick = f).padding(13.dp, 9.dp))
            for ((v, label) in listOf(0 to "Tout", MediaItem.PHOTO to "Photos", MediaItem.VIDEO to "Vidéos", MediaItem.GIF to "GIF")) chip(label, filter == v) { filter = v }
            chip(if (bySize) "Tri : les plus gros" else "Tri : les plus récents", false) { bySize = !bySize }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 8.dp, 0.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(running?.let { "Enregistrement : ${it.first} sur ${it.second}…" } ?: ("${shown.size} élément${if (shown.size > 1) "s" else ""} · ${sizeText(shown.sumOf { it.taken })} dans Proximo"), color = Px.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            if (shown.isNotEmpty()) { val every = shown.all { it.mid in picked }; TextButton(onClick = { picked = if (every) emptyList() else shown.map { it.mid } }) { Text(if (every) "Tout désélectionner" else "Tout sélectionner") } }
        }
        if (all != null && shown.isEmpty()) Text(if (all!!.isEmpty()) "Les photos, vidéos et GIF de tes discussions s'affichent ici tout seuls." else "Rien de ce type pour l'instant.", color = Px.Muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(28.dp))
        LazyVerticalGrid(GridCells.Adaptive(108.dp), Modifier.weight(1f).fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(shown, key = { it.mid }) { m ->
                val on = m.mid in picked
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(Px.Card).combinedClickable(onLongClick = { toggle(m) }) { if (sel.isNotEmpty()) toggle(m) else viewing = m.mid }) {
                    Thumb(m, Modifier.fillMaxSize())
                    if (m.isVideo) Icon(Icons.Filled.PlayArrow, "Vidéo", tint = Color.White, modifier = Modifier.align(Alignment.Center).size(34.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape).padding(4.dp))
                    val label = when { bySize -> sizeText(m.size); m.isVideo && m.secs > 0 -> durText(m.secs); m.kind == MediaItem.GIF -> "GIF"; else -> null }
                    if (label != null) Text(label, color = Color.White, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(5.dp)).padding(5.dp, 1.dp))
                    if (on) Box(Modifier.fillMaxSize().background(Px.Accent.copy(alpha = 0.3f)).border(3.dp, Px.Accent, RoundedCornerShape(8.dp)))
                    if (sel.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).background(if (on) Px.Accent else Color.Black.copy(alpha = 0.45f), CircleShape).border(1.5.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) { if (on) Text("✓", color = Px.Bg, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
    viewing?.let { v -> if (all != null) MediaViewer(shown, v, names, onClose = { viewing = null }, onPlay = { viewing = null; onPlay(it) }, onOpenChat = if (chat == null) ({ m -> viewing = null; ChatFocus.mid = m.mid; onOpenChat(m.chat) }) else null) }
    if (deleting.isNotEmpty()) DeleteMediaDialog(deleting) { done -> deleting = emptyList(); if (done) picked = emptyList() }
}

@Composable
private fun DeleteMediaDialog(l: List<MediaItem>, close: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = { close(false) }, containerColor = Px.Card,
        title = { Text(if (l.size == 1) "Supprimer de Proximo ?" else "Supprimer ${l.size} éléments de Proximo ?", color = Color.White) },
        text = { Column {
            Text("${if (l.size == 1) "Il disparaît" else "Ils disparaissent"} aussi de la discussion, sur ce téléphone seulement. Ce que tu as enregistré sur le téléphone reste.", color = Px.Muted)
            for ((c, g) in l.filter { it.mine && it.cid != null }.groupBy { it.chat }) NotFetchedWarning(c, g.map { it.mid }.toSet())
        } },
        confirmButton = { TextButton(onClick = { val mids = l.map { it.mid }; Thread { val db = Db.get(ctx); mids.forEach { db.deleteMessage(it) } }.start(); close(true) }) { Text("Supprimer", color = Px.Danger) } },
        dismissButton = { TextButton(onClick = { close(false) }) { Text("Annuler", color = Px.Muted) } },
    )
}

/** Photo ou vidéo en grand ; on glisse pour passer à la suivante, on écarte deux doigts pour agrandir. */
@Composable
fun MediaViewer(items: List<MediaItem>, start: String, names: Map<String, String>, onClose: () -> Unit, onPlay: (String) -> Unit, onOpenChat: ((MediaItem) -> Unit)? = null) {
    val ctx = LocalContext.current
    // (Photo dont le fichier a disparu : rien à montrer. Une photo supprimée pendant qu'on regarde laisse la place à sa voisine.)
    val found = remember { items.any { it.mid == start } }
    if (items.isEmpty() || !found) { androidx.compose.runtime.LaunchedEffect(Unit) { onClose() }; return }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val pager = rememberPagerState(items.indexOfFirst { it.mid == start }.coerceAtLeast(0)) { items.size }
        var zoomed by remember { mutableStateOf(false) }
        var saveMenu by remember { mutableStateOf(false) }
        var deleting by remember { mutableStateOf<MediaItem?>(null) }
        val save = rememberSaveActions()
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, key = { items.getOrNull(it)?.mid ?: it }) { i ->
                val m = items.getOrNull(i) ?: return@HorizontalPager
                if (m.isVideo) Box(Modifier.fillMaxSize().clickable { playMedia(ctx, m, onPlay) }, contentAlignment = Alignment.Center) {
                    Thumb(m, Modifier.fillMaxWidth().aspectRatio(1.4f))
                    Box(Modifier.size(76.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape), contentAlignment = Alignment.Center) { Icon(Icons.Filled.PlayArrow, "Lire", tint = Color.White, modifier = Modifier.size(46.dp)) }
                } else ZoomImage(m, active = pager.currentPage == i) { zoomed = it }
            }
            val cur = items.getOrNull(pager.currentPage)
            Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).systemBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour", tint = Color.White) }
                if (cur != null) Column(Modifier.weight(1f)) {
                    Text(if (cur.mine) "Moi" else names[cur.from] ?: cur.fromName.ifBlank { "Inconnu" }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${stamp(cur.time)} · ${sizeText(cur.size)}", color = Px.Muted, fontSize = 12.sp, maxLines = 1)
                }
            }
            if (cur != null) Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).systemBarsPadding().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                @Composable fun act(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: Color = Color.White, f: () -> Unit) = Column(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = f).padding(10.dp, 6.dp), horizontalAlignment = Alignment.CenterHorizontally) { Icon(icon, null, tint = tint); Text(label, color = tint, fontSize = 11.sp) }
                Box { act(Icons.Filled.Download, "Enregistrer", Px.Accent) { saveMenu = true }; DropdownMenu(saveMenu, { saveMenu = false }) { SaveMenuItems(listOf(cur), save) { saveMenu = false } } }
                act(Icons.Filled.Share, "Partager") { share(ctx, listOf(cur)) }
                if (onOpenChat != null) act(Icons.AutoMirrored.Filled.Chat, "Discussion") { onOpenChat(cur) }
                act(Icons.Filled.Delete, "Supprimer", Px.Danger) { deleting = cur }
            }
            // Les messages de l'appli s'affichent sous cette fenêtre : on les répète ici.
            EventToast(Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 84.dp))
        }
        deleting?.let { d -> DeleteMediaDialog(listOf(d)) { done -> deleting = null; if (done && items.size <= 1) onClose() } }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ZoomImage(m: MediaItem, active: Boolean, onZoom: (Boolean) -> Unit) {
    var scale by remember(m.mid) { mutableFloatStateOf(1f) }
    var shift by remember(m.mid) { mutableStateOf(Offset.Zero) }
    fun set(s: Float, o: Offset) { scale = s; shift = if (s <= 1f) Offset.Zero else o; if (active) onZoom(s > 1f) }
    androidx.compose.runtime.LaunchedEffect(active) { if (!active) { scale = 1f; shift = Offset.Zero } else onZoom(scale > 1f) }
    val state = rememberTransformableState { z, pan, _ -> val s = (scale * z).coerceIn(1f, 6f); val lim = 700f * s; set(s, Offset((shift.x + pan.x).coerceIn(-lim, lim), (shift.y + pan.y).coerceIn(-lim, lim))) }
    AsyncImage(
        remember(m.mid) { if (m.path != null) File(m.path) else Uri.parse(m.uri) }, m.name, contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize().pointerInput(m.mid) { detectTapGestures(onDoubleTap = { if (scale > 1f) set(1f, Offset.Zero) else set(2.5f, Offset.Zero) }) }
            // À taille normale, un doigt qui glisse passe à la photo suivante ; agrandie, il la déplace.
            .transformable(state, canPan = { scale > 1f }).graphicsLayer { scaleX = scale; scaleY = scale; translationX = shift.x; translationY = shift.y },
    )
}

/** Un élément choisi sur le téléphone, avant l'envoi. */
private class Picked(val uri: Uri, val name: String, val size: Long, val mime: String)

/** Avant d'envoyer plusieurs éléments : ce qui part, la taille totale, et de quoi en retirer. */
@Composable
fun SendManyDialog(uris: List<Uri>, title: String, photosReduced: Boolean, onDismiss: () -> Unit, onSend: (List<Uri>) -> Unit) {
    val ctx = LocalContext.current
    var out by remember(uris) { mutableStateOf<Set<Uri>>(emptySet()) }
    val info by produceState<List<Picked>?>(null, uris) {
        value = withContext(Dispatchers.IO) { uris.map { u ->
            var n = ""; var s = -1L
            try { ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) { n = c.getString(0) ?: ""; if (!c.isNull(1)) s = c.getLong(1) } } } catch (_: Exception) {}
            Picked(u, n.ifBlank { u.lastPathSegment?.substringAfterLast('/') ?: "fichier" }, s, try { ctx.contentResolver.getType(u) } catch (e: Exception) { null } ?: "")
        } }
    }
    val left = uris.filter { it !in out }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Px.Card,
        title = { Text("Envoyer à $title", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                val l = info?.filter { it.uri !in out }
                Text(if (l == null) "Lecture…" else "${l.size} élément${if (l.size > 1) "s" else ""}" + l.sumOf { maxOf(0L, it.size) }.let { if (it > 0) " · ${sizeText(it)}" else "" } + (if (photosReduced && l.any { it.mime.startsWith("image/") && it.mime != "image/gif" }) " (moins en réalité : les photos sont réduites à l'envoi)" else ""), color = Px.AccentSoft, fontSize = 13.sp)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp).padding(top = 8.dp)) {
                    itemsIndexed(l.orEmpty(), key = { _, p -> p.uri.toString() }) { _, p ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(46.dp).clip(RoundedCornerShape(8.dp)).background(Px.Card2), contentAlignment = Alignment.Center) {
                                if (p.mime.startsWith("image/")) AsyncImage(p.uri, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                else Text(if (p.mime.startsWith("video/")) "🎬" else if (p.mime.startsWith("audio/")) "🎵" else "📄", fontSize = 22.sp)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) { Text(p.name, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis); if (p.size > 0) Text(sizeText(p.size), color = Px.Muted, fontSize = 12.sp) }
                            IconButton(onClick = { out = out + p.uri }) { Icon(Icons.Filled.Close, "Retirer", tint = Px.Muted) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = left.isNotEmpty(), onClick = { onSend(left) }) { Text("Envoyer (${left.size})", fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler", color = Px.Muted) } },
    )
}
