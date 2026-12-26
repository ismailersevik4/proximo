package fr.proximo.app.ui

import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import coil.compose.AsyncImage
import fr.proximo.app.MainActivity
import fr.proximo.app.core.Db
import fr.proximo.app.msg.Messenger
import fr.proximo.app.core.Message
import fr.proximo.app.mesh.MeshService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun ChatScreen(chat: String, onBack: (() -> Unit)?, onOpenContacts: () -> Unit, onGames: (String) -> Unit = {}, onPlay: (String) -> Unit = {}, onGallery: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    val svc by serviceState()
    val db = remember { Db.get(ctx) }
    val isAll = chat == Db.ALL
    val group by dbState<fr.proximo.app.core.Group?>(null) { it.group(chat) }
    val contact by dbState<fr.proximo.app.core.Contact?>(null) { it.contact(chat) }
    val messages by dbState(emptyList<Message>()) { it.messages(chat) }
    val peers by peersState()
    val names by dbState(emptyMap<String, String>()) { d -> d.contacts().associate { c -> c.id to c.name } }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    // Le brouillon est gardé par discussion : on le retrouve en revenant, même après avoir fermé l'appli.
    val store = remember { fr.proximo.app.core.Settings.get(ctx) }
    var text by rememberSaveable(chat) { mutableStateOf(store.draft(chat)) }
    val textNow by androidx.compose.runtime.rememberUpdatedState(text)
    DisposableEffect(chat) { onDispose { store.setDraft(chat, textNow) } }
    /** Message auquel on est en train de répondre. */
    var replyTo by remember(chat) { mutableStateOf<Message?>(null) }
    var membersDialog by remember { mutableStateOf(false) }
    var blockSender by remember { mutableStateOf<Message?>(null) }
    val reactions by dbState(emptyMap<String, List<String>>()) { it.reactions(chat) }
    val myReactions by dbState(emptyMap<String, String>()) { it.reactionsOf(chat, fr.proximo.app.core.Identity.get(ctx).id) }
    val accepted by dbState(emptyList<fr.proximo.app.core.Contact>()) { it.acceptedContacts() }
    // Prise Wi-Fi directe ouverte avec ce contact ? (relu toutes les 3 s)
    val wifiLink by androidx.compose.runtime.produceState(false, svc, chat) {
        while (true) { value = svc?.core?.hasWifiLink(chat) == true; kotlinx.coroutines.delay(3000) }
    }
    // Appel possible avec ce contact (en direct ou via un voisin) ? Recalculé toutes les 3 s hors du fil d'affichage, et vérifié pour de bon au toucher.
    val can by androidx.compose.runtime.produceState(false, svc, chat) {
        while (true) { value = withContext(Dispatchers.IO) { svc?.calls?.canCall(chat) == true }; kotlinx.coroutines.delay(3000) }
    }
    var removeMember by remember { mutableStateOf<String?>(null) }
    /** Liaison en Bluetooth seulement : photos et vocaux sont compressés plus fort pour partir vite. */
    fun lightMedia(): Boolean = svc?.core?.let { k -> if (chat == Db.ALL || group != null) k.wifiLinkedPeers().isEmpty() else !k.hasWifiLink(chat) } ?: true
    var recording by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var sosDialog by remember { mutableStateOf(false) }
    var pollDialog by remember { mutableStateOf(false) }
    var clearDialog by remember { mutableStateOf(false) }
    var leaveDialog by remember { mutableStateOf(false) }
    var blockDialog by remember { mutableStateOf(false) }
    val recorder = remember { VoiceRecorder(ctx) }
    // L'écran change pendant un enregistrement (appel entrant…) : le micro est toujours libéré.
    DisposableEffect(Unit) { onDispose { recorder.cancel() } }

    // Discussion d'un téléphone qui n'est pas dans les contacts : son pseudo tel qu'il s'est présenté.
    val unknownName = peers.firstOrNull { it.id == chat }?.name ?: messages.lastOrNull { !it.mine && it.senderName.isNotBlank() }?.senderName
    val title = when { isAll -> "Tout le monde"; group != null -> group!!.name; else -> contact?.name ?: unknownName ?: "Discussion" }
    val peer = peers.firstOrNull { it.id == chat }
    val subtitle = when {
        isAll -> if (peers.isEmpty()) "Personne à portée pour l'instant" else "${peers.size} téléphone(s) à portée · messages publics"
        group != null -> "${group!!.members.size} membres · ${group!!.members.count { m -> peers.any { it.id == m } }} à portée"
        peer != null && peer.limited -> "Ancienne version de Proximo : il doit se mettre à jour pour recevoir tes messages"
        peer != null -> if (peer.linked) "Joignable" + (peer.meters?.let { " · $it m" } ?: if (peer.lan && !peer.wifi) " · Wi-Fi commun" else " · Wi-Fi direct") + (if (!wifiLink) (if (can) " · Bluetooth, Wi-Fi à la demande" else " · Bluetooth seul : ni appel ni vidéo") else "") else "À portée · liaison en attente (téléphone en veille ?)"
        else -> "Hors de portée · les messages partiront dès que possible"
    }

    // Marquer comme lu et dire à la messagerie que cette discussion est ouverte
    // (Seulement quand l'écran est vraiment affiché : téléphone en poche avec la discussion restée ouverte, les messages
    //  doivent sonner, notifier et rester « non lus ».)
    val lastMid = messages.lastOrNull()?.mid
    // (Passe par la messagerie quand elle tourne : elle prévient l'expéditeur que ses messages privés ont été lus.)
    LaunchedEffect(chat, lastMid) { if (MainActivity.isForeground) withContext(Dispatchers.IO) { svc?.messenger?.markChatRead(chat) ?: db.markRead(chat) } }
    LifecycleResumeEffect(chat, svc) {
        val m = svc?.messenger
        m?.openChat = chat
        scope.launch(Dispatchers.IO) { m?.markChatRead(chat) ?: db.markRead(chat) }
        // Le brouillon a pu être envoyé ou changé depuis une autre page de la même discussion.
        store.draft(chat).let { if (it != text) text = it }
        onPauseOrDispose { store.setDraft(chat, textNow); if (m?.openChat == chat) m.openChat = null }
    }
    // Aller en bas à chaque nouveau dernier message (y compris au-delà de 500 messages) ; sans animation à l'ouverture.
    var firstScroll by remember(chat) { mutableStateOf(true) }
    LaunchedEffect(lastMid) {
        // Venu de la galerie : on montre le message de cette photo, pas le dernier.
        ChatFocus.mid?.let { f -> val i = messages.indexOfFirst { it.mid == f }; if (lastMid != null) { ChatFocus.mid = null; if (i >= 0) { listState.scrollToItem(i); firstScroll = false; return@LaunchedEffect } } }
        if (lastMid != null) { if (firstScroll) listState.scrollToItem(messages.size - 1) else listState.animateScrollToItem(messages.size - 1); firstScroll = false }
        // La bulle d'un fichier grandit une fois sa fiche lue : on redescend jusqu'en bas.
        if (messages.lastOrNull()?.kind == Message.FILE) { kotlinx.coroutines.delay(500); listState.scrollToItem(messages.size - 1, 100_000) }
    }

    // Photos, vidéos et fichiers choisis sur le téléphone : un seul part tout de suite ; plusieurs passent par un écran de contrôle.
    var review by remember(chat) { mutableStateOf<Pair<List<Uri>, Boolean>?>(null) }
    fun picked(l: List<Uri>, asFiles: Boolean) { val u = l.distinct(); if (u.size == 1) svc?.messenger?.sendMany(chat, u, lightMedia(), asFiles) else if (u.isNotEmpty()) review = u to asFiles }
    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> picked(l, false) }
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { l -> picked(l, false) }
    // Fichiers sans limite de taille (discussions privées et groupes).
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> picked(l, true) }
    review?.let { (l, asFiles) -> SendManyDialog(l, title = when { isAll -> "Tout le monde"; group != null -> group!!.name; else -> contact?.name ?: "ce téléphone" }, photosReduced = !asFiles, onDismiss = { review = null }) { left -> review = null; svc?.messenger?.sendMany(chat, left, lightMedia(), asFiles) } }
    val save = rememberSaveActions()
    var viewing by remember(chat) { mutableStateOf<String?>(null) }
    var deleteOne by remember(chat) { mutableStateOf<Message?>(null) }
    val longFile = remember { File(ctx.cacheDir, "video-longue.mp4") }
    val longUri = remember { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", longFile) }
    val captureLong = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { _ ->
        // (Certains appareils photo répondent « annulé » alors que la vidéo est bien là : on regarde le fichier.)
        if (longFile.length() > 0) {
            val own = File(ctx.cacheDir, "Vidéo du ${java.text.SimpleDateFormat("d-MM HH'h'mm", java.util.Locale.FRANCE).format(java.util.Date())}-${System.currentTimeMillis() % 100000}.mp4")
            if (longFile.renameTo(own)) svc?.messenger?.sendFile(chat, null, own) else svc?.messenger?.event("Vidéo illisible")
        }
    }
    val askCameraLong = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) { longFile.delete(); captureLong.launch(longUri) } else svc?.messenger?.event("Appareil photo refusé : autorise-le dans les réglages Android de Proximo") }
    var emojis by remember { mutableStateOf(false) }
    // Sélection de plusieurs bulles à supprimer d'un coup.
    var picks by remember(chat) { mutableStateOf(emptySet<String>()) }
    var deletePicks by remember(chat) { mutableStateOf(false) }
    // (Un message supprimé ou sorti de la liste entre-temps ne compte plus.)
    val chosen = remember(picks, messages) { messages.filter { it.mid in picks }.map { it.mid } }
    fun toggle(mid: String) { picks = if (mid in picks) picks - mid else picks + mid }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val photoFile = remember { File(ctx.cacheDir, "photo.jpg") }
    val photoUri = remember { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", photoFile) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) scope.launch { val b = withContext(Dispatchers.IO) { Photos.compress(ctx, photoUri, lightMedia()) }; if (b != null) svc?.messenger?.sendPhoto(chat, b) }
    }
    val cameraDenied = "Appareil photo refusé : autorise-le dans les réglages Android de Proximo"
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) takePhoto.launch(photoUri) else svc?.messenger?.event(cameraDenied) }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> svc?.messenger?.event(if (ok) "Position autorisée : appuie de nouveau sur « Ma position »" else "Position refusée : autorise-la dans les réglages Android de Proximo") }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (!ok) svc?.messenger?.event("Micro refusé : autorise-le dans les réglages Android de Proximo") }
    // Vidéos : filmées directement en basse qualité (15 s), ou choisies dans la galerie si elles sont légères.
    val videoFile = remember { File(ctx.cacheDir, "video.mp4") }
    val videoUri = remember { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", videoFile) }
    fun sendVideoFrom(uri: Uri) = scope.launch {
        // Privé et groupe : un fichier joint comme les autres (il peut être porté par les voisins).
        if (!isAll) {
            val own = File(ctx.cacheDir, "Vidéo du ${java.text.SimpleDateFormat("d-MM HH'h'mm", java.util.Locale.FRANCE).format(java.util.Date())}-${System.currentTimeMillis() % 100000}.mp4")
            if (videoFile.length() > 0 && videoFile.renameTo(own)) svc?.messenger?.sendFile(chat, null, own) else svc?.messenger?.event("Vidéo illisible")
            return@launch
        }
        val (res, err) = withContext(Dispatchers.IO) { Videos.load(ctx, uri) }
        if (res != null) svc?.messenger?.sendVideo(chat, res.first, res.second) else svc?.messenger?.event(err ?: "Vidéo illisible")
    }
    val videoContract = remember {
        object : ActivityResultContracts.CaptureVideo() {
            override fun createIntent(context: android.content.Context, input: Uri): Intent = super.createIntent(context, input)
                .putExtra(android.provider.MediaStore.EXTRA_DURATION_LIMIT, Videos.MAX_SECONDS)
                .putExtra(android.provider.MediaStore.EXTRA_VIDEO_QUALITY, 0)
                .putExtra(android.provider.MediaStore.EXTRA_SIZE_LIMIT, Videos.MAX_BYTES)
        }
    }
    val captureVideo = rememberLauncherForActivityResult(videoContract) { ok -> if (ok) sendVideoFrom(videoUri) }
    val askCameraVideo = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) captureVideo.launch(videoUri) else svc?.messenger?.event(cameraDenied) }
    fun videoGuard(action: () -> Unit) {
        if (!isAll || svc?.messenger?.canSendVideo(chat) == true) action() else svc?.messenger?.event("Vidéo impossible pour l'instant, le Bluetooth est trop lent. Envoie une photo ou un vocal.")
    }

    var field by remember(chat) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(text, androidx.compose.ui.text.TextRange(text.length))) }
    androidx.activity.compose.BackHandler(emojis) { emojis = false }
    androidx.activity.compose.BackHandler(chosen.isNotEmpty()) { picks = emptySet() }

    // Wizz (envoyé ou reçu) : la discussion tremble.
    val shake = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(svc, chat) {
        svc?.messenger?.wizz?.collect { w ->
            if (w != null && w.chat == chat && System.currentTimeMillis() - w.at < 3000) {
                repeat(12) { i -> shake.animateTo(if (i % 2 == 0) 12f else -12f, androidx.compose.animation.core.tween(45)) }
                shake.animateTo(0f, androidx.compose.animation.core.tween(45))
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Px.Bg).imePadding().graphicsLayer { translationX = shake.value.dp.toPx() }) {
        // ---- en-tête ----
        if (chosen.isNotEmpty()) Row(Modifier.fillMaxWidth().background(Px.AccentDark).padding(8.dp, 10.dp, 8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { picks = emptySet() }) { Icon(Icons.Filled.Close, "Annuler la sélection", tint = Color.White) }
            Text(if (chosen.size == 1) "1 message sélectionné" else "${chosen.size} messages sélectionnés", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (chosen.size < messages.size) TextButton(onClick = { picks = messages.map { it.mid }.toSet() }) { Text("Tout", color = Color.White, fontWeight = FontWeight.Bold) }
            IconButton(onClick = { deletePicks = true }) { Icon(Icons.Filled.Delete, "Supprimer la sélection", tint = Color.White) }
        } else Row(Modifier.fillMaxWidth().background(Px.Bar).padding(8.dp, 10.dp, 8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour", tint = Color.White) } else Spacer(Modifier.width(8.dp))
            if (isAll) Box(Modifier.size(42.dp).background(Px.AccentDark, CircleShape), contentAlignment = Alignment.Center) { Text("👥", fontSize = 20.sp) }
            else Avatar(title, 42.dp, online = if (group != null) null else peer != null, square = group != null, id = if (group != null) null else chat)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = if (peer != null || isAll || group != null) Px.AccentSoft else Px.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!isAll) Icon(Icons.Filled.Lock, "Chiffré", tint = Px.Accent, modifier = Modifier.size(18.dp))
            if (!isAll && group == null && contact?.blocked != true) {
                IconButton(onClick = { if (svc?.calls?.canCall(chat) == true) svc?.calls?.call(chat) else svc?.messenger?.event(
                    if (peer?.linked == true && !wifiLink) "Appel impossible" + (if (contact?.accepted != true) " : il faut d'abord être en contact" else svc?.p2p?.whyNot(chat)?.let { " : $it" } ?: "") + ". Utilise le talkie-walkie."
                    else if (peer != null && !peer.linked && !peer.limited) "La liaison Bluetooth avec $title est en train de se rétablir : attends « Joignable » en haut, puis réessaie."
                    else "Trop loin pour un appel (pas de Wi-Fi direct, même via un voisin) : utilise le talkie-walkie") }) {
                    Icon(Icons.Filled.Call, "Appeler", tint = if (can) Px.Accent else Px.Muted)
                }
            }
            if (isAll) TextButton(onClick = { sosDialog = true }) { Text("🆘 SOS", color = Px.Danger, fontWeight = FontWeight.Bold) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Menu", tint = Color.White) }
                DropdownMenu(menu, { menu = false }) {
                    if (group != null) DropdownMenuItem(text = { Text("Membres du groupe (${group!!.members.size})") }, onClick = { menu = false; membersDialog = true })
                    if (!isAll && (group != null || contact?.accepted == true)) DropdownMenuItem(text = { Text("🎮 Jouer ensemble") }, onClick = { menu = false; onGames(chat) })
                    if (isAll || group != null || contact?.accepted == true) DropdownMenuItem(text = { Text("📊 Faire un sondage") }, onClick = { menu = false; pollDialog = true })
                    if (!isAll && group == null && contact?.accepted == true) DropdownMenuItem(text = { Text("Tester la liaison") }, onClick = { menu = false; svc?.messenger?.let { m -> Thread { m.testLink(chat) }.start() } })
                    DropdownMenuItem(text = { Text("🖼️ Photos et vidéos") }, onClick = { menu = false; onGallery(chat) })
                    DropdownMenuItem(text = { Text("Effacer la discussion") }, onClick = { menu = false; clearDialog = true })
                    if (!isAll && group == null && contact?.blocked != true) DropdownMenuItem(text = { Text(if (contact != null) "Bloquer ce contact" else "Bloquer ce téléphone", color = Px.Danger) }, onClick = { menu = false; blockDialog = true })
                    if (group != null) DropdownMenuItem(text = { Text("Quitter le groupe", color = Px.Danger) }, onClick = { menu = false; leaveDialog = true })
                }
            }
        }

        // ---- messages ----
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 8.dp)) {
            itemsIndexed(messages, key = { _, m -> m.mid }) { i, m ->
                val day = dayLabel(m.shownAt)
                if (i == 0 || dayLabel(messages[i - 1].shownAt) != day) DaySeparator(day)
                val picked = m.mid in picks
                Box { Bubble(
                    m, onSelect = { focus.clearFocus(); emojis = false; toggle(m.mid) }, showName = isAll || group != null, contactName = { id -> names[id] ?: peers.firstOrNull { it.id == id }?.name },
                    reactions = reactions[m.mid].orEmpty(), myReaction = myReactions[m.mid],
                    onReply = { replyTo = m }, onPlay = onPlay, save = save, onView = { viewing = m.mid }, onDelete = { deleteOne = m },
                    onReact = { e -> svc?.messenger?.react(chat, m, e) },
                    // Expéditeur qui n'est pas dans mes contacts (« Tout le monde », groupe, inconnu) : on peut le bloquer d'ici.
                    onBlock = if (!m.mine && names[m.from] == null) ({ blockSender = m }) else null,
                )
                // Pendant la sélection, toucher n'importe où sur la ligne coche ou décoche (rien ne s'ouvre).
                if (chosen.isNotEmpty()) Box(Modifier.matchParentSize().background(if (picked) Px.Accent.copy(alpha = 0.22f) else Color.Transparent, RoundedCornerShape(12.dp)).clickable { toggle(m.mid) }.padding(6.dp), contentAlignment = if (m.mine) Alignment.CenterStart else Alignment.CenterEnd) {
                    Box(Modifier.size(26.dp).background(if (picked) Px.Accent else Px.Card, CircleShape), contentAlignment = Alignment.Center) { if (picked) Icon(Icons.Filled.Check, "Sélectionné", tint = Px.Bg, modifier = Modifier.size(18.dp)) }
                } }
            }
            if (messages.isEmpty()) item {
                Text(
                    if (isAll) "Ici, tout le monde à portée lit tes messages, même sans être dans tes contacts. Pratique pour un groupe, un événement ou un SOS."
                    else if (contact?.status == 0) "Demande de contact envoyée. Tu pourras écrire dès que ${contact?.name} aura accepté."
                    else "Messages chiffrés de bout en bout. Ils passent par les téléphones voisins jusqu'à ${title}.",
                    color = Px.Muted, fontSize = 13.sp, modifier = Modifier.padding(16.dp),
                )
            }
        }

        // ---- barre de saisie ----
        // Gros fichier en préparation (calcul des empreintes) : on montre que ça avance.
        val adding = svc?.library?.adding?.collectAsState()?.value
        val batch = svc?.messenger?.batch?.collectAsState()?.value
        if (batch != null) Text("Envoi de ${batch.first} sur ${batch.second}…", color = Px.AccentSoft, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().background(Px.Bar).padding(14.dp, 6.dp, 14.dp, 0.dp))
        if (adding != null) Text("Préparation de « ${adding.first} »… ${adding.second} %", color = Px.AccentSoft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().background(Px.Bar).padding(14.dp, 6.dp))
        // ---- réponse en cours ----
        replyTo?.let { r ->
            val who = if (r.mine) fr.proximo.app.core.Identity.get(ctx).name else names[r.from] ?: r.senderName.ifBlank { "?" }
            Row(Modifier.fillMaxWidth().background(Px.Card).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Messenger.quoteLine(who, r), color = Px.AccentSoft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                IconButton(onClick = { replyTo = null }) { Icon(Icons.Filled.Close, "Annuler la réponse", tint = Px.Muted) }
            }
        }
        if (contact?.blocked == true) {
            Row(Modifier.fillMaxWidth().background(Px.Bar).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${contact?.name} est bloqué : tu ne reçois plus rien de lui.", color = Px.Warn, modifier = Modifier.weight(1f), fontSize = 14.sp)
                TextButton(onClick = { val m = svc?.messenger; if (m != null) Thread { m.unblockContact(chat) }.start() }) { Text("Débloquer") }
            }
        } else if (contact?.status == 0) {
            Text("En attente de l'acceptation de ${contact?.name}…", color = Px.Warn, modifier = Modifier.fillMaxWidth().background(Px.Bar).padding(16.dp), fontSize = 14.sp)
        } else if (contact?.status == 2) {
            Row(Modifier.fillMaxWidth().background(Px.Bar).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${contact?.name} veut t'ajouter", color = Color.White, modifier = Modifier.weight(1f))
                TextButton(onClick = { svc?.messenger?.refuseContact(chat); onBack?.invoke() }) { Text("Refuser", color = Px.Muted) }
                TextButton(onClick = { svc?.messenger?.acceptContact(chat) }) { Text("Accepter") }
            }
        } else Row(Modifier.fillMaxWidth().background(Px.Bar).padding(8.dp, 8.dp, 8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            var attach by remember { mutableStateOf(false) }
            val focus = androidx.compose.ui.platform.LocalFocusManager.current
            Box {
                RoundButton(Icons.Filled.AttachFile, "Joindre", Px.Card, Px.Accent) { attach = true }
                DropdownMenu(attach, { attach = false }) {
                    DropdownMenuItem(text = { Text("Prendre une photo") }, leadingIcon = { Icon(Icons.Filled.PhotoCamera, null) }, onClick = { attach = false; askCamera.launch(android.Manifest.permission.CAMERA) })
                    @Composable fun several(t: String) = Column { Text(t); Text("Appui long pour en choisir plusieurs", color = Px.Muted, fontSize = 11.sp) }
                    if (isAll) DropdownMenuItem(text = { several("Photos ou GIF de la galerie") }, leadingIcon = { Icon(Icons.Filled.Image, null) }, onClick = { attach = false; pickImages.launch("image/*") })
                    else DropdownMenuItem(text = { several("Photos et vidéos de la galerie") }, leadingIcon = { Icon(Icons.Filled.Image, null) }, onClick = { attach = false; pickMedia.launch(arrayOf("image/*", "video/*")) })
                    if (!isAll) {
                        DropdownMenuItem(text = { several("Fichiers (PDF, musique, zip…)") }, leadingIcon = { Icon(Icons.Filled.AttachFile, null) }, onClick = { attach = false; pickFile.launch(arrayOf("*/*")) })
                        DropdownMenuItem(text = { Text("Filmer une vidéo") }, leadingIcon = { Icon(Icons.Filled.Videocam, null) }, onClick = { attach = false; askCameraLong.launch(android.Manifest.permission.CAMERA) })
                    }
                    DropdownMenuItem(text = { Text(if (isAll) "Filmer une vidéo (15 s)" else "Filmer 15 s (part plus vite)") }, leadingIcon = { Icon(Icons.Filled.Videocam, null) }, onClick = { attach = false; videoGuard { askCameraVideo.launch(android.Manifest.permission.CAMERA) } })
                    if (isAll) DropdownMenuItem(text = { several("Vidéos de la galerie (3,5 Mo max)") }, leadingIcon = { Icon(Icons.Filled.Videocam, null) }, onClick = { attach = false; videoGuard { pickImages.launch("video/*") } })
                    DropdownMenuItem(text = { Text("Ma position") }, leadingIcon = { Icon(Icons.Filled.Place, null) }, onClick = {
                        attach = false
                        if (!Locations.allowed(ctx)) askLocation.launch(android.Manifest.permission.ACCESS_FINE_LOCATION)
                        else {
                            svc?.messenger?.event("Recherche de la position…")
                            scope.launch { val l = Locations.current(ctx); if (l != null) svc?.messenger?.sendLocation(chat, l.latitude, l.longitude) else svc?.messenger?.event("Position introuvable (GPS éteint ?)") }
                        }
                    })
                }
            }
            Spacer(Modifier.width(6.dp))
            // Le curseur est suivi ici, pour poser un emoji au bon endroit ; le texte lui-même reste « text » (brouillon, réponse…).
            if (field.text != text) field = androidx.compose.ui.text.input.TextFieldValue(text, androidx.compose.ui.text.TextRange(text.length))
            OutlinedTextField(
                field, { field = it; text = it.text }, modifier = Modifier.weight(1f).onFocusChanged { if (it.isFocused) emojis = false },
                leadingIcon = { IconButton(onClick = { if (!emojis) focus.clearFocus(); emojis = !emojis }) { Icon(Icons.Filled.EmojiEmotions, if (emojis) "Fermer les emojis" else "Emojis", tint = if (emojis) Px.Accent else Px.Muted) } }, placeholder = { Text(if (recording) "Parle… relâche pour envoyer" else "Message…", color = Px.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = false, maxLines = 4, shape = RoundedCornerShape(22.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default),
                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = Px.Card, unfocusedContainerColor = Px.Card, focusedBorderColor = Px.Accent, unfocusedBorderColor = Px.Card2, cursorColor = Px.Accent, focusedTextColor = Color.White, unfocusedTextColor = Color.White),
            )
            Spacer(Modifier.width(6.dp))
            if (text.isBlank() && !isAll && group == null) {
                // Wizz : fait sonner et vibrer le téléphone du contact, même en silencieux
                RoundButton(Icons.Filled.Vibration, "Wizz : faire sonner et vibrer son téléphone", Px.Card, Px.Warn) { svc?.messenger?.sendWizz(chat) }
                Spacer(Modifier.width(6.dp))
            }
            if (text.isBlank()) {
                // Talkie-walkie : maintenir pour parler
                Box(
                    Modifier.size(if (recording) 56.dp else 46.dp).background(if (recording) Px.Danger else Px.Card, CircleShape).pointerInput(Unit) {
                        detectTapGestures(onPress = {
                            // Micro pas encore autorisé : on le demande (au lieu d'un « Micro indisponible » sans suite).
                            if (ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) { askMic.launch(android.Manifest.permission.RECORD_AUDIO); return@detectTapGestures }
                            if (recorder.start(lightMedia())) {
                                recording = true
                                try { tryAwaitRelease() } finally { recording = false }
                                val r = recorder.stop()
                                if (r != null) svc?.messenger?.sendVoice(chat, r.first, r.second) else svc?.messenger?.event("Trop court : maintiens le bouton en parlant")
                            } else svc?.messenger?.event("Micro indisponible")
                        })
                    },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.Mic, "Talkie-walkie : maintenir pour parler", tint = if (recording) Color.White else Px.Accent) }
            } else RoundButton(Icons.AutoMirrored.Filled.Send, "Envoyer", Px.Accent, Px.Bg) {
                // Réseau arrêté : le texte reste dans le champ au lieu de disparaître sans partir.
                val m = svc?.messenger
                if (m != null) {
                    // Réponse à un message : sa première ligne cite le message (lisible aussi sur une version plus ancienne).
                    val r = replyTo
                    val who = if (r == null) "" else if (r.mine) fr.proximo.app.core.Identity.get(ctx).name else names[r.from] ?: r.senderName.ifBlank { "?" }
                    m.sendText(chat, if (r != null) Messenger.quoteLine(who, r) + "\n" + text.trim() else text)
                    text = ""; replyTo = null; store.setDraft(chat, "")
                }
            }
        }
        if (emojis && contact?.blocked != true) EmojiPanel(
            onPick = { e ->
                val a = field.selection.min; val b = field.selection.max; val t = text.substring(0, a) + e + text.substring(b)
                field = androidx.compose.ui.text.input.TextFieldValue(t, androidx.compose.ui.text.TextRange(a + e.length)); text = t
            },
            onErase = {
                val a = field.selection.min; val b = field.selection.max
                // Un emoji peut faire plusieurs caractères : on l'enlève en entier.
                val from = if (a < b) a else android.icu.text.BreakIterator.getCharacterInstance().run { setText(text); if (a > 0) preceding(a) else 0 }
                val t = text.removeRange(from, b); field = androidx.compose.ui.text.input.TextFieldValue(t, androidx.compose.ui.text.TextRange(from)); text = t
            },
        )
    }

    if (clearDialog) {
        AlertDialog(
            onDismissRequest = { clearDialog = false }, containerColor = Px.Card,
            title = { Text("Effacer la discussion ?", color = Color.White) },
            text = { Column { Text(if (isAll) "Ton historique de « Tout le monde » sera vidé sur ce téléphone, avec ses photos et vidéos. Le canal reste, les prochains messages arriveront normalement." else "Les messages, photos, vidéos et fichiers seront effacés de ce téléphone uniquement ; l'autre garde sa copie.", color = Px.Muted); NotFetchedWarning(chat) } },
            confirmButton = { TextButton(onClick = { clearDialog = false; scope.launch(Dispatchers.IO) { db.clearChat(chat) } }) { Text("Effacer", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { clearDialog = false }) { Text("Annuler", color = Px.Muted) } },
        )
    }

    if (blockDialog) {
        AlertDialog(
            onDismissRequest = { blockDialog = false }, containerColor = Px.Card,
            title = { Text("Bloquer ${contact?.name ?: unknownName ?: "ce téléphone"} ?", color = Color.White) },
            text = { Text("Tu ne recevras plus rien de lui : ni messages, ni appels, ni wizz, ni demandes de contact. Sa discussion sera cachée (les messages sont gardés). Tu pourras le débloquer dans Contacts.", color = Px.Muted) },
            confirmButton = { TextButton(onClick = { blockDialog = false; val m = svc?.messenger; if (m != null) { val nm = contact?.name ?: unknownName ?: "Inconnu"; Thread { m.blockSender(chat, nm) }.start(); onBack?.invoke() } }) { Text("Bloquer", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { blockDialog = false }) { Text("Annuler", color = Px.Muted) } },
        )
    }

    blockSender?.let { bm ->
        val nm = bm.senderName.ifBlank { "ce téléphone" }
        AlertDialog(
            onDismissRequest = { blockSender = null }, containerColor = Px.Card,
            title = { Text("Bloquer $nm ?", color = Color.White) },
            text = { Text("Tu ne verras plus ses messages, ni ici ni ailleurs, et il ne pourra plus te joindre (messages, SOS, appels, demandes de contact). Tu pourras le débloquer dans Contacts.", color = Px.Muted) },
            confirmButton = { TextButton(onClick = { blockSender = null; val m = svc?.messenger; if (m != null) Thread { m.blockSender(bm.from, bm.senderName) }.start() }) { Text("Bloquer", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { blockSender = null }) { Text("Annuler", color = Px.Muted) } },
        )
    }

    removeMember?.let { id ->
        AlertDialog(
            onDismissRequest = { removeMember = null }, containerColor = Px.Card,
            title = { Text("Retirer ${names[id] ?: "ce membre"} du groupe ?", color = Color.White) },
            text = { Text("Il sera prévenu, le groupe disparaîtra de son téléphone avec ses messages, et il ne pourra plus lire la suite. Tu pourras le rajouter plus tard.", color = Px.Muted) },
            confirmButton = { TextButton(onClick = { removeMember = null; val m = svc?.messenger; if (m != null) Thread { m.removeFromGroup(chat, id) }.start() }) { Text("Retirer", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { removeMember = null }) { Text("Annuler", color = Px.Muted) } },
        )
    }

    if (membersDialog) group?.let { g ->
        val myId = svc?.core?.myId()
        val owner = g.owner == myId
        AlertDialog(
            onDismissRequest = { membersDialog = false }, containerColor = Px.Card,
            title = { Text("Membres du groupe", color = Color.White) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    for (id in g.members) Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text((if (id == myId) "Moi" else names[id] ?: "Inconnu") + (if (id == g.owner) " · créateur" else ""), color = Color.White, modifier = Modifier.weight(1f))
                        if (owner && id != myId) IconButton(onClick = { removeMember = id }) { Icon(Icons.Filled.Close, "Retirer du groupe", tint = Px.Danger) }
                    }
                    if (owner) {
                        val addable = accepted.filter { it.id !in g.members }
                        Spacer(Modifier.height(10.dp))
                        Text(if (addable.isEmpty()) "Tous tes contacts sont déjà dans le groupe." else "Ajouter un contact", color = Px.AccentSoft, fontSize = 13.sp)
                        for (c in addable) Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(c.name, color = Color.White, modifier = Modifier.weight(1f))
                            TextButton(onClick = { val m = svc?.messenger; if (m != null) Thread { m.addToGroup(chat, listOf(c.id)) }.start() }) { Text("Ajouter") }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("Retirer quelqu'un change la clé du groupe : il ne peut plus lire la suite.", color = Px.Muted, fontSize = 12.sp)
                    } else Text("Seul le créateur du groupe peut ajouter ou retirer des membres.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton(onClick = { membersDialog = false }) { Text("Fermer") } },
        )
    }

    if (leaveDialog) {
        AlertDialog(
            onDismissRequest = { leaveDialog = false }, containerColor = Px.Card,
            title = { Text("Quitter le groupe ?", color = Color.White) },
            text = { Column { Text("Ses messages seront effacés de ce téléphone et tu ne pourras plus y revenir sans une nouvelle invitation.", color = Px.Muted); NotFetchedWarning(chat) } },
            confirmButton = { TextButton(onClick = { leaveDialog = false; val m = svc?.messenger; if (m != null) { Thread { m.leaveGroup(chat) }.start(); onBack?.invoke() } }) { Text("Quitter", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { leaveDialog = false }) { Text("Annuler", color = Px.Muted) } },
        )
    }

    viewing?.let { v ->
        // Lue une fois à l'ouverture, puis à chaque suppression ; « null » tant que ce n'est pas fait.
        val media by dbState<List<fr.proximo.app.core.MediaItem>?>(null) { fr.proximo.app.core.Gallery.list(ctx, chat).asReversed() }
        media?.let { l -> MediaViewer(l, v, names, onClose = { viewing = null }, onPlay = { viewing = null; onPlay(it) }) }
    }
    deleteOne?.let { d ->
        AlertDialog(
            onDismissRequest = { deleteOne = null }, containerColor = Px.Card,
            title = { Text("Supprimer ce fichier ?", color = Color.White) },
            text = { NotFetchedWarning(chat, setOf(d.mid)) },
            confirmButton = { TextButton(onClick = { deleteOne = null; Thread { db.deleteMessage(d.mid) }.start() }) { Text("Supprimer", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { deleteOne = null }) { Text("Annuler", color = Px.Muted) } },
        )
    }
    if (deletePicks && chosen.isNotEmpty()) AlertDialog(
        onDismissRequest = { deletePicks = false }, containerColor = Px.Card,
        title = { Text(if (chosen.size == 1) "Supprimer ce message ?" else "Supprimer ${chosen.size} messages ?", color = Color.White) },
        text = { Column { Text("Sur ce téléphone seulement : les autres gardent les leurs. Les photos et les fichiers de ces messages sont supprimés aussi.", color = Px.Muted); NotFetchedWarning(chat, chosen.toSet()) } },
        confirmButton = { TextButton(onClick = { val l = chosen; deletePicks = false; picks = emptySet(); Thread { db.deleteMessages(l) }.start() }) { Text("Supprimer", color = Px.Danger) } },
        dismissButton = { TextButton(onClick = { deletePicks = false }) { Text("Annuler", color = Px.Muted) } },
    )
    if (sosDialog) SosDialog { sosDialog = false }
    if (pollDialog) PollDialog({ pollDialog = false }) { q, o -> svc?.messenger?.sendPoll(chat, q, o) }
}

fun openSafely(ctx: android.content.Context, intent: Intent) {
    try { ctx.startActivity(intent) } catch (e: Exception) { MeshService.instance?.messenger?.event("Aucune application ne peut ouvrir ceci") }
}

@Composable
fun RoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, bg: Color, tint: Color, onClick: () -> Unit) {
    Box(Modifier.size(46.dp).background(bg, CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) { Icon(icon, desc, tint = tint) }
}

@Composable
private fun DaySeparator(day: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(day, color = Px.Muted, fontSize = 11.sp, modifier = Modifier.background(Px.Card, RoundedCornerShape(999.dp)).padding(12.dp, 4.dp))
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: Message, onSelect: () -> Unit, showName: Boolean, contactName: (String) -> String?, reactions: List<String> = emptyList(), myReaction: String? = null, onReply: () -> Unit = {}, onReact: (String) -> Unit = {}, onBlock: (() -> Unit)? = null, onPlay: (String) -> Unit = {}, save: SaveActions, onView: () -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    if (m.kind == Message.SYS) { Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) { Text(m.body, color = Px.Muted, fontSize = 12.sp) }; return }
    val isSos = m.kind == Message.SOS
    val bg = when { isSos -> Px.Danger.copy(alpha = 0.25f); m.mine -> Px.AccentDark; else -> Px.Card2 }
    val shape = if (m.mine) RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp) else RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)
    var menu by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    if (details) MessageDetails(m, contactName) { details = false }
    Box(Modifier.fillMaxWidth().padding(vertical = 3.dp), contentAlignment = if (m.mine) Alignment.CenterEnd else Alignment.CenterStart) {
        DropdownMenu(menu, { menu = false }) {
            // Réactions rapides, puis répondre en citant le message.
            // Pas de 👍 sur un sondage : une réaction remplacerait le vote.
            if (m.kind != Message.POLL) Row(Modifier.padding(horizontal = 8.dp)) { for (e in REACTIONS) Text(e, fontSize = 24.sp, modifier = Modifier.clickable { menu = false; onReact(e) }.padding(8.dp)) }
            DropdownMenuItem(text = { Text("Répondre") }, onClick = { menu = false; onReply() })
            DropdownMenuItem(text = { Text("Détails") }, onClick = { menu = false; details = true })
            if (m.kind == Message.TEXT) DropdownMenuItem(text = { Text("Copier le texte") }, onClick = {
                menu = false
                (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Proximo", m.body))
                MeshService.instance?.messenger?.event("Texte copié")
            })
            if (m.mine && m.status == Message.FAILED) DropdownMenuItem(text = { Text("Renvoyer") }, onClick = { menu = false; MeshService.instance?.messenger?.resend(m.mid) })
            if (onBlock != null) DropdownMenuItem(text = { Text("Bloquer cet expéditeur", color = Px.Danger) }, onClick = { menu = false; onBlock() })
            // Photo ou vidéo (envoyée ou reçue) déjà entière sur ce téléphone.
            if (m.kind == Message.PHOTO || m.kind == Message.VIDEO || m.kind == Message.FILE) {
                val item by androidx.compose.runtime.produceState<fr.proximo.app.core.MediaItem?>(null, m.mid) { value = withContext(Dispatchers.IO) { try { fr.proximo.app.core.Gallery.one(ctx, m.mid) } catch (e: Exception) { null } } }
                item?.let { SaveMenuItems(listOf(it), save) { menu = false } }
            }
            DropdownMenuItem(text = { Text("Sélectionner plusieurs") }, onClick = { menu = false; onSelect() })
            DropdownMenuItem(text = { Text("Supprimer", color = Px.Danger) }, onClick = {
                menu = false
                // Gros fichier que l'autre n'a pas encore : on prévient d'abord.
                Thread { if (m.kind == Message.FILE && m.mine && try { fr.proximo.app.core.Gallery.notFetched(ctx, m.chat, setOf(m.mid)) > 0 } catch (e: Exception) { false }) onDelete() else Db.get(ctx).deleteMessage(m.mid) }.start()
            })
        }
        // Position partagée ou SOS avec position : toucher n'importe où dans la bulle ouvre la carte.
        val place: Pair<Double, Double>? = remember(m.kind, m.body) {
            when (m.kind) {
                Message.LOC -> m.body.split(",").let { l -> val a = l.getOrNull(0)?.toDoubleOrNull(); val b = l.getOrNull(1)?.toDoubleOrNull(); if (l.size == 2 && a != null && b != null && okPos(a, b)) a to b else null }
                Message.SOS -> Db.jsonObj(m.body).let { o -> if (o.has("lat") && o.has("lon") && okPos(o.optDouble("lat"), o.optDouble("lon"))) o.optDouble("lat") to o.optDouble("lon") else null }
                else -> null
            }
        }
        fun openPlace() { place?.let { (a, b) -> openSafely(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("geo:$a,$b?q=$a,$b")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        Column(Modifier.widthIn(max = 300.dp).background(bg, shape).combinedClickable(onClick = { openPlace() }, onLongClick = { menu = true }).padding(12.dp, 8.dp)) {
            if (showName && !m.mine) Text(contactName(m.from) ?: m.senderName.ifEmpty { "Inconnu" }, color = Px.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            when (m.kind) {
                Message.PHOTO -> m.file?.let { Box {
                    AsyncImage(File(it), "Photo", modifier = Modifier.fillMaxWidth().height(200.dp).background(Px.Card, RoundedCornerShape(12.dp)).combinedClickable(onLongClick = { menu = true }) { onView() })
                    if (!m.mine) SaveCorner(m.mid, save, Modifier.align(Alignment.TopEnd))
                } }
                Message.VOICE -> VoiceRow(m)
                Message.FILE -> FileContent(m, onPlay, save, onView) { menu = true }
                Message.VIDEO -> m.file?.let { path ->
                    val thumb by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, path) { value = withContext(Dispatchers.IO) { Videos.thumbnail(path) } }
                    Box(Modifier.fillMaxWidth().height(200.dp).background(Px.Card, RoundedCornerShape(12.dp)).combinedClickable(onLongClick = { menu = true }) {
                        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(path))
                        openSafely(ctx, Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }, contentAlignment = Alignment.Center) {
                        thumb?.let { androidx.compose.foundation.Image(it.asImageBitmap(), "Vidéo", Modifier.fillMaxWidth().height(200.dp), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                        Box(Modifier.size(54.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) { Icon(Icons.Filled.PlayArrow, "Lire", tint = Color.White, modifier = Modifier.size(32.dp)) }
                        Text("🎬 ${m.body} s", color = Color.White, fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(6.dp)).padding(6.dp, 2.dp))
                        if (!m.mine) SaveCorner(m.mid, save, Modifier.align(Alignment.TopEnd))
                    }
                }
                Message.LOC -> {
                    Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Filled.Place, null, tint = if (m.mine) Color.White else Px.Accent); Spacer(Modifier.width(6.dp)); Text("Position partagée", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                    if (!m.mine && place != null) PositionInfo(place.first, place.second)
                    if (place != null) MapButton(m.mine, onLong = { menu = true }) { openPlace() }
                }
                Message.SOS -> {
                    val o = Db.jsonObj(m.body)
                    Text("🆘 SOS : " + o.optString("t", m.body), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    if (!m.mine && place != null) PositionInfo(place.first, place.second)
                    if (place != null) MapButton(m.mine, onLong = { menu = true }) { openPlace() }
                    val ended by dbState(false) { it.sosEnded(m.from) >= m.time }
                    if (ended) Text("✅ SOS terminé", color = Px.Ok, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                    else if (m.mine) SosOkButton()
                }
                Message.POLL -> {
                    val poll = remember(m.body) { Messenger.parsePoll(m.body) }
                    if (poll == null) Text(m.body, color = Color.White, fontSize = 15.sp) else PollView(poll.first, poll.second, reactions, myReaction, onReact)
                }
                Message.WIZZ -> {
                    Text(if (m.mine) "👋 Wizz envoyé" else "👋 Wizz !", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    if (!m.mine && m.received - m.time > fr.proximo.app.msg.Messenger.WIZZ_FRESH_MS) Text("Arrivé en retard : n'a pas sonné", color = Px.Warn, fontSize = 11.sp)
                }
                else -> {
                    // Réponse à un autre message : la ligne citée s'affiche dans un encadré, au-dessus du texte.
                    val q = Messenger.splitQuote(m.body)
                    if (q != null) {
                        Text(q.first, color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.background(Color.Black.copy(alpha = 0.22f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
                        Spacer(Modifier.height(4.dp))
                        Text(q.second, color = Color.White, fontSize = 15.sp)
                    } else Text(m.body, color = Color.White, fontSize = 15.sp)
                }
            }
            // Sous un sondage, les chiffres sont des votes (déjà comptés dans les barres) : seules les autres réactions s'affichent.
            val shown = if (m.kind == Message.POLL) reactions.filter { it !in Messenger.POLL_KEYS } else reactions
            if (shown.isNotEmpty()) Text(
                shown.groupingBy { it }.eachCount().entries.joinToString("  ") { (e, n) -> if (n > 1) "$e $n" else e },
                fontSize = 14.sp, modifier = Modifier.padding(top = 3.dp).background(Color.Black.copy(alpha = 0.22f), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
            )
            if (m.late) Text("Reçu ${stamp(m.received).lowercase()} · écrit ${stamp(m.time).lowercase()}", color = Px.Warn, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
            Row(Modifier.fillMaxWidth().combinedClickable(onLongClick = { menu = true }) { details = true }, horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Text(stamp(m.time), color = if (m.mine) Px.AccentSoft else Px.Muted, fontSize = 11.sp)
                if (m.mine) {
                    Spacer(Modifier.width(6.dp))
                    val (label, color) = when (m.status) {
                        Message.READ -> "✓✓ Lu" to Px.Accent
                        Message.DELIVERED -> "✓✓ " + (m.route.ifEmpty { "Reçu" }) to Px.AccentSoft
                        Message.RELAYED -> "✓ " + (m.route.ifEmpty { "Relayé" }) to Px.Warn
                        Message.FAILED -> "Échec · appui long pour renvoyer" to Px.Danger
                        else -> "⏳ En attente" to Px.Warn
                    }
                    Text(label, color = color, fontSize = 11.sp)
                } else if (m.route.isNotEmpty() && m.route != "direct") { Spacer(Modifier.width(6.dp)); Text("· ${m.route}", color = Px.Muted, fontSize = 11.sp) }
            }
        }
    }
}

/** Coordonnées plausibles (faux pour NaN, l'infini ou hors de la Terre). */
private fun okPos(la: Double, lo: Double) = la in -90.0..90.0 && lo in -180.0..180.0

/**
 * Sous une position reçue : les coordonnées (utiles sans carte ni Internet), puis la distance et la direction
 * depuis la dernière position connue de ce téléphone.
 */
@Composable
private fun PositionInfo(lat: Double, lon: Double) {
    val ctx = LocalContext.current
    val mine by androidx.compose.runtime.produceState<android.location.Location?>(null, lat, lon) { value = withContext(Dispatchers.IO) { Locations.lastKnown(ctx) } }
    Text("%.5f, %.5f".format(java.util.Locale.US, lat, lon), color = Px.Muted, fontSize = 12.sp)
    val me = mine
    if (me == null) Text("Distance inconnue : la position de ce téléphone n'est pas disponible", color = Px.Muted, fontSize = 12.sp)
    else {
        val res = FloatArray(2)
        android.location.Location.distanceBetween(me.latitude, me.longitude, lat, lon, res)
        val ageMin = (System.currentTimeMillis() - me.time) / 60_000
        val age = when { ageMin < 5 -> ""; ageMin < 90 -> " (d'après ta position d'il y a $ageMin min)"; ageMin < 48 * 60 -> " (d'après ta position d'il y a ${ageMin / 60} h)"; else -> " (d'après ta position d'il y a ${ageMin / 1440} jours)" }
        Text("À ${Locations.distanceText(res[0])} · direction ${Locations.compassText(res[1])}$age", color = if (ageMin < 90) Px.AccentSoft else Px.Warn, fontSize = 12.sp)
    }
}

@Composable
private fun MessageDetails(m: Message, contactName: (String) -> String?, onClose: () -> Unit) {
    val lines = buildList {
        add("Écrit : " + fullStamp(m.time))
        if (!m.mine && m.received > 0) add("Reçu : " + fullStamp(m.received) + if (m.late) "  (en retard)" else "")
        if (!m.mine) add("De : " + (contactName(m.from) ?: m.senderName.ifEmpty { "Inconnu" }))
        add("Chemin : " + m.route.ifEmpty { if (m.mine) when (m.status) { Message.READ -> "lu"; Message.DELIVERED -> "reçu"; Message.RELAYED -> "relayé"; Message.FAILED -> "échec"; else -> "en attente" } else "direct" })
        add("Type : " + when (m.kind) { Message.PHOTO -> "photo"; Message.VOICE -> "vocal (${m.body} s)"; Message.VIDEO -> "vidéo (${m.body} s)"; Message.LOC -> "position"; Message.SOS -> "SOS"; Message.WIZZ -> "wizz"; Message.POLL -> "sondage"; Message.FILE -> "fichier"; else -> "texte" })
        m.file?.let { f -> val size = File(f).length(); if (size > 0) add("Taille : " + if (size > 1_000_000) "${size / 1_000_000} Mo" else "${size / 1000} Ko") }
    }
    AlertDialog(
        onDismissRequest = onClose, containerColor = Px.Card,
        title = { Text("Détails du message", color = Color.White) },
        text = { Column { lines.forEach { Text(it, color = Px.Muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 2.dp)) } } },
        confirmButton = { TextButton(onClick = onClose) { Text("Fermer") } },
    )
}

@Composable
private fun VoiceRow(m: Message) {
    var playing by remember { mutableStateOf(false) }
    val player = remember { mutableStateOf<MediaPlayer?>(null) }
    DisposableEffect(Unit) { onDispose { player.value?.release() } }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable {
        val f = m.file ?: return@clickable
        if (playing) { player.value?.stop(); player.value?.release(); player.value = null; playing = false; return@clickable }
        try {
            val mp = MediaPlayer(); mp.setDataSource(f); mp.setOnCompletionListener { playing = false; it.release(); player.value = null }; mp.prepare(); mp.start()
            player.value = mp; playing = true
        } catch (e: Exception) { playing = false }
    }) {
        Box(Modifier.size(36.dp).background(Color.White.copy(alpha = 0.15f), CircleShape), contentAlignment = Alignment.Center) { Icon(if (playing) Icons.Filled.Stop else Icons.Filled.PlayArrow, "Écouter", tint = Color.White) }
        Spacer(Modifier.width(10.dp))
        Text("Vocal · ${m.body} s", color = Color.White, fontSize = 14.sp)
    }
}

/** Réactions rapides proposées dans le menu d'un message. */
private val REACTIONS = listOf("👍", "❤️", "😂", "😮", "🙏")

/** Bouton bien visible sous une position partagée ou un SOS. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MapButton(mine: Boolean, onLong: () -> Unit, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp).background(if (mine) Color.White else Px.Accent, RoundedCornerShape(12.dp)).combinedClickable(onLongClick = onLong, onClick = onClick).padding(12.dp, 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) { Text("🗺️  Voir sur la carte", color = Px.Bg, fontWeight = FontWeight.Bold, fontSize = 15.sp) }
}
