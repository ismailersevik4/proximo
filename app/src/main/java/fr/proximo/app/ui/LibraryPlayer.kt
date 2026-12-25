package fr.proximo.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import fr.proximo.app.library.LibCat
import fr.proximo.app.library.LibEntry
import fr.proximo.app.library.LibItem
import fr.proximo.app.library.Library
import fr.proximo.app.library.Subs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File

/**
 * Lecteur de la Bibliothèque, avec le moteur de VLC : il lit tous les formats (MKV, AVI, MP4, AC3, DTS…),
 * même pendant la réception, et gère les sous-titres (pistes du fichier, fichiers ajoutés depuis le téléphone,
 * sous-titres partagés par les voisins avec la vidéo).
 */
@Composable
fun LibraryPlayer(cid: String, onBack: () -> Unit) {
    val svc by serviceState()
    val lib = svc?.library
    val item by produceState<LibItem?>(null, lib) { value = lib?.let { l -> withContext(Dispatchers.IO) { l.itemFor(cid) } } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val it = item
        if (lib == null || it == null) {
            Text(if (lib == null) "Le réseau Proximo ne tourne pas." else "Chargement…", color = Color.White, modifier = Modifier.align(Alignment.Center))
            IconButton(onClick = onBack, modifier = Modifier.systemBarsPadding().padding(8.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour", tint = Color.White) }
        } else VlcBody(lib, it, onBack)
    }
}

private val SCALES = listOf(MediaPlayer.ScaleType.SURFACE_BEST_FIT to "Image entière", MediaPlayer.ScaleType.SURFACE_FILL to "Plein écran", MediaPlayer.ScaleType.SURFACE_16_9 to "16:9", MediaPlayer.ScaleType.SURFACE_4_3 to "4:3")

@Composable
private fun VlcBody(lib: Library, item: LibItem, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val vlc = remember(item.cid) { LibVLC(ctx.applicationContext, arrayListOf("--audio-time-stretch", "--freetype-rel-fontsize=16", "--sub-autodetect-fuzzy=0")) }
    val player = remember(item.cid) { MediaPlayer(vlc) }
    var released by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var length by remember { mutableLongStateOf(0L) }
    var time by remember { mutableLongStateOf(0L) }
    var seeking by remember { mutableStateOf<Float?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var started by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var controls by remember { mutableStateOf(true) }
    var scaleIdx by remember { mutableIntStateOf(0) }
    var subsOpen by remember { mutableStateOf(false) }
    var audioOpen by remember { mutableStateOf(false) }
    var subDelayMs by remember { mutableLongStateOf(0L) }
    var currentSub by remember { mutableStateOf("Aucun") }
    var shareSub by remember { mutableStateOf<File?>(null) }
    val prog by lib.progress.collectAsState()
    val p = prog[item.cid]
    var waitingPieces by remember { mutableStateOf(false) }
    fun toast(t: String) = fr.proximo.app.mesh.MeshService.instance?.messenger?.event(t)

    // Plein écran : barre d'état (réseau, batterie) et barre de navigation cachées pendant la lecture ;
    // un glissement depuis le bord les fait réapparaître un instant. Tout revient comme avant en quittant le lecteur.
    val activity = ctx as? android.app.Activity
    var landscape by remember { mutableStateOf(false) }
    DisposableEffect(activity) {
        val w = activity?.window
        val oldCutout = if (w != null && android.os.Build.VERSION.SDK_INT >= 28) w.attributes.layoutInDisplayCutoutMode else 0
        val oldOrientation = activity?.requestedOrientation ?: android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (w != null) {
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false)
            if (android.os.Build.VERSION.SDK_INT >= 28) w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
            androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).apply {
                systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (w != null) {
                androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, true)
                if (android.os.Build.VERSION.SDK_INT >= 28) w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = oldCutout }
            }
            activity?.requestedOrientation = oldOrientation
        }
    }

    DisposableEffect(item.cid) {
        try {
            player.setEventListener { ev ->
                when (ev.type) {
                    MediaPlayer.Event.Playing -> { playing = true; started = true; ended = false; buffering = false }
                    MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> playing = false
                    MediaPlayer.Event.EndReached -> { playing = false; ended = true; controls = true }
                    MediaPlayer.Event.Buffering -> buffering = ev.buffering < 100f
                    MediaPlayer.Event.TimeChanged -> if (seeking == null) time = ev.timeChanged
                    MediaPlayer.Event.LengthChanged -> length = ev.lengthChanged
                    MediaPlayer.Event.EncounteredError -> { error = "Lecture impossible. Si le fichier n'est pas encore entièrement reçu, réessaie un peu plus tard."; playing = false }
                }
            }
            val media = Media(vlc, Uri.parse(lib.stream.url(item.cid, item.ext)))
            media.setHWDecoderEnabled(true, false)
            media.addOption(":network-caching=2500")
            player.media = media
            media.release()
            player.play()
        } catch (e: Exception) { error = "Lecture impossible : ${e.message}" }
        onDispose {
            released = true
            try { player.setEventListener(null) } catch (_: Exception) {}
            try { player.stop() } catch (_: Exception) {}
            try { player.detachViews() } catch (_: Exception) {}
            try { player.release() } catch (_: Exception) {}
            try { vlc.release() } catch (_: Exception) {}
        }
    }
    LaunchedEffect(item.cid) { while (!released) { waitingPieces = item.cid in lib.stream.waiting; delay(400) } }
    LaunchedEffect(controls, playing) { if (controls && playing) { delay(4000); controls = false } }

    // Sous-titres : fichiers déjà rangés pour cette vidéo, et ceux de la Bibliothèque.
    var subsTick by remember { mutableIntStateOf(0) }
    val localSubs by produceState(emptyList<File>(), subsTick) { value = withContext(Dispatchers.IO) { Subs.list(ctx, item.cid) } }
    val libSubs by libState(emptyList<LibEntry>()) { it.subtitlesFor(item.cid) }
    fun useSubFile(f: File, label: String) {
        try { if (player.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(f), true)) { currentSub = label; toast("Sous-titres : $label") } else toast("Ces sous-titres ne passent pas") } catch (e: Exception) { toast("Ces sous-titres ne passent pas") }
    }
    val pickSub = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val name = withContext(Dispatchers.IO) {
                try { ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } } catch (e: Exception) { null }
            } ?: "sous-titres.srt"
            val f = withContext(Dispatchers.IO) { try { Subs.import(ctx, item.cid, uri, name) } catch (e: Exception) { null } }
            if (f == null) { toast("Pas de sous-titres dans ce fichier (formats : SRT, ASS, SSA, VTT, SUB, ou un .zip qui en contient)"); return@launch }
            subsTick++
            useSubFile(f, f.nameWithoutExtension)
            if (!lib.isChat(item.cid)) shareSub = f // une vidéo privée ne donne pas de sous-titres publics
        }
    }

    Box(Modifier.fillMaxSize().clickable { controls = !controls }) {
        AndroidView(
            factory = { c -> VLCVideoLayout(c).also { v -> v.keepScreenOn = true; try { player.attachViews(v, null, true, false) } catch (_: Exception) {} } },
            modifier = Modifier.fillMaxSize(),
        )
        if (!item.isVideo) Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            LibThumb(item, 220.dp)
            Spacer(Modifier.height(16.dp))
            Text(item.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(item.authorName, color = Px.Muted, fontSize = 13.sp)
        }
        if (error == null && !ended && (waitingPieces || (buffering && !playing) || !started)) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Px.Accent)
            Spacer(Modifier.height(10.dp))
            Text(if (waitingPieces && p != null) "Arrivée des morceaux… (${p.have * 100 / maxOf(1, p.total)} % reçu)" else "Chargement…", color = Color.White, fontSize = 13.sp,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.5f)).padding(8.dp, 4.dp))
        }
        error?.let { Text(it, color = Px.Warn, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center).padding(24.dp).background(Color.Black.copy(alpha = 0.7f)).padding(12.dp)) }
        if (controls || !playing) {
            Row(Modifier.align(Alignment.TopStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).systemBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour", tint = Color.White) }
                Text(item.title, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (item.isVideo) IconButton(onClick = {
                    landscape = !landscape
                    activity?.requestedOrientation = if (landscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }) { Icon(Icons.Filled.ScreenRotation, if (landscape) "Revenir en vertical" else "Passer à l'horizontale", tint = if (landscape) Px.Accent else Color.White) }
                if (item.isVideo) IconButton(onClick = { scaleIdx = (scaleIdx + 1) % SCALES.size; try { player.videoScale = SCALES[scaleIdx].first } catch (_: Exception) {}; toast(SCALES[scaleIdx].second) }) { Icon(Icons.Filled.AspectRatio, "Format de l'image", tint = Color.White) }
                IconButton(onClick = { audioOpen = true }) { Icon(Icons.Filled.Audiotrack, "Piste audio", tint = Color.White) }
                if (item.isVideo) IconButton(onClick = { subsOpen = true }) { Icon(Icons.Filled.ClosedCaption, "Sous-titres", tint = if (currentSub != "Aucun") Px.Accent else Color.White) }
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).systemBarsPadding().padding(12.dp, 4.dp)) {
                if (p != null) Text("Reçu ${p.have * 100 / maxOf(1, p.total)} % · la lecture attend les morceaux qui manquent", color = Px.AccentSoft, fontSize = 11.sp)
                Slider(
                    value = seeking ?: if (length > 0) (time.toFloat() / length).coerceIn(0f, 1f) else 0f,
                    onValueChange = { v -> seeking = v },
                    onValueChangeFinished = { seeking?.let { v -> if (length > 0) try { val t = (v * length).toLong(); player.setTime(t); time = t } catch (_: Exception) {} }; seeking = null },
                    enabled = length > 0,
                    colors = SliderDefaults.colors(thumbColor = Px.Accent, activeTrackColor = Px.Accent, inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${clock(seeking?.let { (it * length).toLong() } ?: time)} / ${clock(length)}", color = Color.White, fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { try { player.setTime(maxOf(0L, player.time - 10_000)) } catch (_: Exception) {} }) { Icon(Icons.Filled.Replay10, "Reculer de 10 s", tint = Color.White) }
                        Box(Modifier.size(52.dp).background(Px.Accent, CircleShape).clickable {
                            try {
                                if (ended) { ended = false; player.stop(); player.play() }
                                else if (player.isPlaying) player.pause() else player.play()
                            } catch (_: Exception) {}
                        }, contentAlignment = Alignment.Center) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Lecture", tint = Px.Bg, modifier = Modifier.size(30.dp)) }
                        IconButton(onClick = { try { player.setTime(minOf(length, player.time + 10_000)) } catch (_: Exception) {} }) { Icon(Icons.Filled.Forward10, "Avancer de 10 s", tint = Color.White) }
                    }
                    Spacer(Modifier.size(60.dp, 1.dp))
                }
            }
        }
    }

    if (subsOpen) AlertDialog(
        onDismissRequest = { subsOpen = false }, containerColor = Px.Card,
        title = { Text("Sous-titres", color = Color.White) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("En ce moment : $currentSub", color = Px.Muted, fontSize = 12.sp)
                MenuLine("Aucun") { try { player.setSpuTrack(-1) } catch (_: Exception) {}; currentSub = "Aucun"; subsOpen = false }
                val tracks = remember(subsOpen) { try { player.spuTracks?.filter { it.id != -1 } ?: emptyList() } catch (e: Exception) { emptyList() } }
                if (tracks.isNotEmpty()) {
                    SubHeader("Dans la vidéo")
                    tracks.forEach { t -> MenuLine(t.name ?: "Piste ${t.id}") { try { player.setSpuTrack(t.id) } catch (_: Exception) {}; currentSub = t.name ?: "Piste ${t.id}"; subsOpen = false } }
                }
                if (localSubs.isNotEmpty()) {
                    SubHeader("Sur ton téléphone")
                    localSubs.forEach { f -> MenuLine(f.nameWithoutExtension) { useSubFile(f, f.nameWithoutExtension); subsOpen = false } }
                }
                val ready = libSubs.filter { it.local?.complete == true || it.local?.own == true }
                val notYet = libSubs.filter { it !in ready }
                if (ready.isNotEmpty()) {
                    SubHeader("Partagés avec la vidéo")
                    ready.forEach { e ->
                        val label = e.item.lang.ifBlank { e.item.title } + " · " + e.item.authorName
                        MenuLine(label) {
                            subsOpen = false
                            scope.launch {
                                val f = withContext(Dispatchers.IO) { lib.subtitleFile(e.item.cid)?.let { Subs.fromLibrary(ctx, item.cid, e.item.cid, it, e.item.lang.ifBlank { e.item.title }) } }
                                if (f != null) { subsTick++; useSubFile(f, label) } else toast("Sous-titres pas encore prêts")
                            }
                        }
                    }
                }
                if (notYet.isNotEmpty()) {
                    SubHeader("Chez les voisins")
                    notYet.forEach { e ->
                        val label = e.item.lang.ifBlank { e.item.title } + " · " + e.item.authorName
                        MenuLine("⬇ $label" + if (e.local != null) " (en cours)" else if (e.sources == 0) " (pas à portée)" else "") {
                            scope.launch { val err = withContext(Dispatchers.IO) { lib.download(e.item.cid) }; toast(err ?: "Récupération des sous-titres… ils apparaîtront dans « Partagés avec la vidéo »") }
                        }
                    }
                }
                HorizontalDivider(color = Px.Card2, modifier = Modifier.padding(vertical = 8.dp))
                MenuLine("＋ Ajouter un fichier du téléphone") { subsOpen = false; pickSub.launch(arrayOf("*/*")) }
                MenuLine("🌐 Chercher sur Internet") {
                    subsOpen = false
                    val q = Uri.encode(item.title)
                    openSafely(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.opensubtitles.org/fr/search2/sublanguageid-fre,tur/moviename-$q")))
                    toast("Télécharge le fichier (.srt ou .zip), puis reviens ici : « Ajouter un fichier du téléphone »")
                }
                SubHeader("Décalage : ${"%+.1f".format(java.util.Locale.FRANCE, subDelayMs / 1000.0)} s")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-500L to "−0,5 s", 500L to "+0,5 s", 0L to "Remettre").forEach { (d, l) ->
                        TextButton(onClick = { subDelayMs = if (d == 0L) 0L else subDelayMs + d; try { player.setSpuDelay(subDelayMs * 1000) } catch (_: Exception) {} }) { Text(l) }
                    }
                }
                Text("Si les sous-titres arrivent trop tôt, ajoute du décalage (+) ; trop tard, enlève-en (−).", color = Px.Muted, fontSize = 11.sp)
            }
        },
        confirmButton = { TextButton(onClick = { subsOpen = false }) { Text("Fermer") } },
    )
    if (audioOpen) AlertDialog(
        onDismissRequest = { audioOpen = false }, containerColor = Px.Card,
        title = { Text("Piste audio", color = Color.White) },
        text = {
            val tracks = remember(audioOpen) { try { player.audioTracks?.toList() ?: emptyList() } catch (e: Exception) { emptyList() } }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (tracks.isEmpty()) Text("Pas d'autre piste audio dans ce fichier.", color = Px.Muted)
                tracks.forEach { t -> MenuLine(if (t.id == -1) "Sans le son" else t.name ?: "Piste ${t.id}") { try { player.setAudioTrack(t.id) } catch (_: Exception) {}; audioOpen = false } }
            }
        },
        confirmButton = { TextButton(onClick = { audioOpen = false }) { Text("Fermer") } },
    )
    shareSub?.let { f ->
        var lang by remember(f) { mutableStateOf("Français") }
        AlertDialog(
            onDismissRequest = { shareSub = null }, containerColor = Px.Card,
            title = { Text("Partager ces sous-titres ?", color = Color.White) },
            text = {
                Column {
                    Text("Les voisins qui regardent « ${item.title} » pourront les récupérer avec la vidéo.", color = Px.Muted, fontSize = 13.sp)
                    OutlinedTextField(lang, { lang = it.take(30) }, label = { Text("Langue") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                        listOf("Français", "Türkçe", "English", "العربية").forEach { l -> TextButton(onClick = { lang = l }) { Text(l, fontSize = 12.sp) } }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { shareSub = null; lib.startAdd(Uri.fromFile(f), "Sous-titres ${lang.trim()} · ${item.title}".take(120), LibCat.SUB, "", item.scope, item.cid, lang) }) { Text("Partager") } },
            dismissButton = { TextButton(onClick = { shareSub = null }) { Text("Garder pour moi", color = Px.Muted) } },
        )
    }
}

@Composable
private fun MenuLine(text: String, onClick: () -> Unit) {
    Text(text, color = Color.White, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp))
}

@Composable
private fun SubHeader(text: String) { Text(text, color = Px.Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp)) }

private fun clock(ms: Long): String {
    val s = maxOf(0L, ms / 1000)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
