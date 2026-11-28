package fr.proximo.app.ui

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import fr.proximo.app.library.LibItem
import fr.proximo.app.library.LibPlayerSource
import fr.proximo.app.library.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Lecteur vidéo et audio de la Bibliothèque : il lit aussi un fichier en cours de réception. */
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
        } else PlayerBody(lib, it, onBack)
    }
}

@Composable
private fun PlayerBody(lib: Library, item: LibItem, onBack: () -> Unit) {
    val source = remember(item.cid) { LibPlayerSource(lib, item.cid, item.size, item.pieceSize) }
    val player = remember(item.cid) { MediaPlayer() }
    var released by remember { mutableStateOf(false) }
    var prepared by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var duration by remember { mutableIntStateOf(0) }
    var position by remember { mutableIntStateOf(0) }
    var seeking by remember { mutableStateOf<Float?>(null) }
    var waiting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    var controls by remember { mutableStateOf(true) }
    val progFlow = lib.progress
    val prog by progFlow.collectAsState()
    val p = prog[item.cid]

    DisposableEffect(item.cid) {
        try {
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(if (item.isVideo) AudioAttributes.CONTENT_TYPE_MOVIE else AudioAttributes.CONTENT_TYPE_MUSIC).build())
            player.setOnPreparedListener { mp -> prepared = true; duration = mp.duration; mp.start(); playing = true }
            player.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) ratio = w.toFloat() / h }
            player.setOnCompletionListener { playing = false; controls = true }
            player.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) waiting = true else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) waiting = false
                false
            }
            player.setOnErrorListener { _, w, x -> error = "Lecture impossible ($w/$x). Si le fichier n'est pas fini de recevoir, réessaie un peu plus tard, ou ouvre-le avec une autre appli."; playing = false; true }
            player.setDataSource(source)
            player.prepareAsync()
        } catch (e: Exception) { error = "Lecture impossible : ${e.message}" }
        onDispose {
            released = true
            try { player.release() } catch (_: Exception) {}
            source.close()
        }
    }
    // Position et attente des morceaux, toutes les demi-secondes.
    LaunchedEffect(item.cid) {
        while (!released) {
            try { if (prepared && seeking == null) position = player.currentPosition } catch (_: Exception) {}
            waiting = source.waiting || (waiting && !prepared)
            delay(500)
        }
    }
    LaunchedEffect(controls, playing) { if (controls && playing) { delay(4000); controls = false } }

    Box(Modifier.fillMaxSize().clickable { controls = !controls }) {
        if (item.isVideo) {
            AndroidView(
                factory = { c ->
                    SurfaceView(c).apply {
                        keepScreenOn = true
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(h: SurfaceHolder) { if (!released) try { player.setDisplay(h) } catch (_: Exception) {} }
                            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
                            override fun surfaceDestroyed(h: SurfaceHolder) { if (!released) try { player.setDisplay(null) } catch (_: Exception) {} }
                        })
                    }
                },
                modifier = Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(ratio.coerceIn(0.3f, 4f)),
            )
        } else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                LibThumb(item, 220.dp)
                Spacer(Modifier.height(16.dp))
                Text(item.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Text(item.authorName, color = Px.Muted, fontSize = 13.sp)
            }
        }
        if (waiting || (!prepared && error == null)) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Px.Accent)
            Spacer(Modifier.height(10.dp))
            Text(if (p != null) "Arrivée des morceaux… (${p.have * 100 / maxOf(1, p.total)} % reçu)" else "Chargement…", color = Color.White, fontSize = 13.sp,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.5f)).padding(8.dp, 4.dp))
        }
        error?.let { Text(it, color = Px.Warn, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center).padding(24.dp).background(Color.Black.copy(alpha = 0.7f)).padding(12.dp)) }
        if (controls || !playing) {
            Row(Modifier.align(Alignment.TopStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).systemBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour", tint = Color.White) }
                Text(item.title, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).systemBarsPadding().padding(12.dp, 4.dp)) {
                if (p != null) Text("Reçu ${p.have * 100 / maxOf(1, p.total)} % · la lecture attend les morceaux qui manquent", color = Px.AccentSoft, fontSize = 11.sp)
                Slider(
                    value = seeking ?: if (duration > 0) position.toFloat() / duration else 0f,
                    onValueChange = { v -> seeking = v },
                    onValueChangeFinished = { seeking?.let { v -> if (prepared && duration > 0) try { player.seekTo((v * duration).toInt()); position = (v * duration).toInt() } catch (_: Exception) {} }; seeking = null },
                    enabled = prepared && duration > 0,
                    colors = SliderDefaults.colors(thumbColor = Px.Accent, activeTrackColor = Px.Accent, inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${clock(seeking?.let { (it * duration).toInt() } ?: position)} / ${clock(duration)}", color = Color.White, fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { if (prepared) try { player.seekTo(maxOf(0, player.currentPosition - 10_000)) } catch (_: Exception) {} }) { Icon(Icons.Filled.Replay10, "Reculer de 10 s", tint = Color.White) }
                        Box(Modifier.size(52.dp).background(Px.Accent, CircleShape).clickable(enabled = prepared) {
                            try { if (player.isPlaying) { player.pause(); playing = false } else { player.start(); playing = true } } catch (_: Exception) {}
                        }, contentAlignment = Alignment.Center) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Lecture", tint = Px.Bg, modifier = Modifier.size(30.dp)) }
                        IconButton(onClick = { if (prepared) try { player.seekTo(minOf(duration, player.currentPosition + 10_000)) } catch (_: Exception) {} }) { Icon(Icons.Filled.Forward10, "Avancer de 10 s", tint = Color.White) }
                    }
                    Spacer(Modifier.size(60.dp, 1.dp))
                }
            }
        }
    }
}

private fun clock(ms: Int): String {
    val s = maxOf(0, ms / 1000)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

