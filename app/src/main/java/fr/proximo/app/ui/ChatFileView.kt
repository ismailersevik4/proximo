package fr.proximo.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import fr.proximo.app.core.Db
import fr.proximo.app.core.Message
import fr.proximo.app.library.ChatFile
import fr.proximo.app.library.LibCat
import fr.proximo.app.library.LibProgress
import fr.proximo.app.msg.Messenger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun fileEmoji(f: ChatFile): String = when {
    f.mime.startsWith("video/") -> "🎬"; f.mime.startsWith("audio/") -> "🎵"; f.mime.startsWith("image/") -> "🖼️"; f.mime == "application/pdf" -> "📕"
    f.item.isApk -> "📲"; f.item.ext in setOf("zip", "rar", "7z", "gz", "tar") -> "📦"; f.item.ext in setOf("doc", "docx", "odt", "txt", "rtf") -> "📝"; f.item.ext in setOf("xls", "xlsx", "ods", "csv") -> "📊"; else -> "📄"
}

private class FileInfo(val f: ChatFile?, val local: fr.proximo.app.library.LibLocal?, val near: Int, val group: Boolean, val handed: Int)

/** Contenu de la bulle d'un message avec fichier joint. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileContent(m: Message, onPlay: (String) -> Unit, saver: SaveActions, onView: () -> Unit, onLong: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val svc by serviceState()
    val lib = svc?.library
    fun load(l: fr.proximo.app.library.Library): FileInfo { val f = l.chatFile(m.mid); return FileInfo(f, f?.let { l.db.local(it.cid) }, f?.let { l.near(it.cid) } ?: 0, Db.get(ctx).let { d -> d.contact(m.chat) == null && d.group(m.chat) != null }, f?.let { l.carrier.handed(it.cid) } ?: 0) }
    // Lue tout de suite une première fois (trois petites lectures) : la bulle a sa vraie taille dès le départ et la liste ne saute pas.
    val first = remember(lib, m.mid) { lib?.let { try { load(it) } catch (e: Exception) { null } } }
    val now by libState<FileInfo?>(null) { l -> load(l) }
    val info = now ?: first
    val progress by (lib?.progress ?: remember { MutableStateFlow(emptyMap()) }).collectAsState()
    fun toast(t: String) { svc?.messenger?.event(t) }
    val x = info
    val f = x?.f
    if (x == null || f == null) {
        Text(Messenger.fileLine(m.body), color = Color.White, fontSize = 15.sp)
        if (lib == null || x != null) Text(if (lib == null) "Le réseau Proximo ne tourne pas" else "Fichier absent de ce téléphone", color = Px.Muted, fontSize = 12.sp)
        return
    }
    val local = x.local; val near = x.near
    val p = progress[f.cid]
    val ready = local?.complete == true || local?.own == true
    val playable = f.item.isVideo || f.item.isAudio
    var apk by remember { mutableStateOf(false) }
    fun view(uri: Uri, mime: String) = openSafely(ctx, Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    fun open() {
        if (!ready) { if (playable && p != null && p.have > 0) onPlay(f.cid); return }
        if (playable) { onPlay(f.cid); return }
        if (f.item.isApk) { apk = true; return }
        if (f.mime.startsWith("image/") && f.size < 40_000_000) { onView(); return }
        lib?.shareUri(f.cid)?.let { view(it, f.mime) }
    }
    fun get() { scope.launch { withContext(Dispatchers.IO) { lib?.download(f.cid) }?.let { toast(it) } } }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(f.mime)) { uri ->
        // Dans la tâche de fond de l'appli : la copie d'un gros fichier continue si on quitte la discussion.
        if (uri != null) fr.proximo.app.core.Backup.scope.launch {
            toast("Copie de « ${f.name} »…")
            val ok = try { lib!!.copyTo(f.cid, uri); true } catch (e: Exception) { false }
            toast(if (ok) "« ${f.name} » enregistré" else "Copie impossible")
        }
    }

    Column(Modifier.combinedClickable(onLongClick = onLong) { open() }) {
        val picture = ready && f.mime.startsWith("image/") && f.size < 40_000_000
        val thumb = remember(f.cid) { f.thumb?.let { try { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) } catch (_: Exception) { null } } }
        if (picture || (thumb != null && !f.item.isAudio)) Box(Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(12.dp)).background(Px.Card), contentAlignment = Alignment.Center) {
            val src: Any? = remember(f.cid, local) { if (!picture) null else local?.path?.let { java.io.File(it) } ?: local?.uri?.let { Uri.parse(it) } }
            if (src != null) AsyncImage(src, f.name, Modifier.fillMaxWidth().height(180.dp), contentScale = ContentScale.Fit)
            else thumb?.let { Image(it.asImageBitmap(), f.name, Modifier.fillMaxWidth().height(180.dp), contentScale = ContentScale.Fit) }
            if (f.item.isVideo && (ready || (p != null && p.have > 0))) Box(Modifier.size(54.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) { Icon(Icons.Filled.PlayArrow, "Lire", tint = Color.White, modifier = Modifier.size(32.dp)) }
        }
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(fileEmoji(f), fontSize = 26.sp)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(ChatFile.sizeLabel(f.size) + (if (f.secs > 0) " · " + (if (f.secs >= 3600) "${f.secs / 3600}:%02d:%02d".format(f.secs % 3600 / 60, f.secs % 60) else "${f.secs / 60}:%02d".format(f.secs % 60)) else ""), color = Px.AccentSoft, fontSize = 12.sp)
            }
        }
        when {
            ready && f.mine -> if (!f.inline) Text(
                when { f.got.isEmpty() -> if (x.handed > 0) "Confié à ${x.handed} porteur${if (x.handed > 1) "s" else ""}, en route" else "Il partira dès que ${if (x.group) "un membre" else "ton contact"} ou un porteur sera à portée en Wi-Fi"; x.group -> "Récupéré par ${f.got.size} membre(s) ✓"; else -> "Récupéré ✓" },
                color = if (f.got.isEmpty()) Px.Warn else Px.AccentSoft, fontSize = 12.sp,
            )
            ready -> Row {
                TextButton(onClick = { open() }) { Text(if (playable) "Lire" else "Ouvrir") }
                TextButton(onClick = { save.launch(f.name) }) { Text("Enregistrer") }
                if (f.item.isVideo || f.mime.startsWith("image/")) TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { fr.proximo.app.core.Gallery.one(ctx, m.mid) }?.let { saver.gallery(listOf(it)) } } }) { Text("Galerie") }
            }
            p != null -> {
                LinearProgressIndicator(progress = { p.have / maxOf(1, p.total).toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp), color = Px.Accent, trackColor = Color.Black.copy(alpha = 0.3f))
                Text("${p.have * 100 / maxOf(1, p.total)} %" + (if (p.bytesPerSec > 0) " · ${sizeText(p.bytesPerSec)}/s · reste ~${etaText((f.size * (p.total - p.have) / maxOf(1, p.total)) / p.bytesPerSec)}" else "") + (p.note?.let { " · $it" } ?: ""), color = Px.AccentSoft, fontSize = 12.sp)
                BoxHint(p, f.size)
                if (playable && p.have > 0) TextButton(onClick = { onPlay(f.cid) }) { Text(if (f.item.isVideo) "Regarder pendant la réception" else "Écouter pendant la réception") }
                TextButton(onClick = { scope.launch(Dispatchers.IO) { lib?.pause(f.cid) } }) { Text("Pause") }
            }
            else -> {
                TextButton(onClick = { get() }) { Text(if (local != null) "Reprendre (${local.count() * 100 / maxOf(1, local.pieces)} %)" else "Récupérer (${ChatFile.sizeLabel(f.size)})") }
                if (near == 0) Text("Pas à portée : ça commencera dès que quelqu'un qui l'a, ou qui le porte, sera près de toi", color = Px.Muted, fontSize = 11.sp)
            }
        }
    }
    if (apk) AlertDialog(
        onDismissRequest = { apk = false }, containerColor = Px.Card,
        title = { Text("Installer cette appli ?", color = Color.White) },
        text = { Text("« ${f.name} » est une appli Android. N'installe que si tu fais confiance à la personne qui te l'envoie.", color = Px.Muted) },
        confirmButton = { TextButton(onClick = {
            apk = false
            if (!ctx.packageManager.canRequestPackageInstalls()) { toast("Autorise Proximo à installer des applis, puis reviens ici"); openSafely(ctx, Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            else lib?.shareUri(f.cid)?.let { view(it, LibCat.APK_MIME) }
        }) { Text("Installer") } },
        dismissButton = { TextButton(onClick = { apk = false }) { Text("Annuler", color = Px.Muted) } },
    )
}

/** Ce téléphone est-il connecté à une box (ou à un autre Wi-Fi ordinaire) ? */
@Suppress("DEPRECATION")
private fun onBox(ctx: android.content.Context): Boolean = try {
    val cm = ctx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
    cm.allNetworks.any { n -> cm.getNetworkCapabilities(n)?.let { it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) && it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) } == true }
} catch (e: Exception) { false }

/**
 * Conseil quand un gros transfert par le Wi-Fi de secours ou par la box est lent alors que le téléphone est aussi sur une box
 * (mesuré : 6 Mo/s sur la box, 35 Mo/s hors de la box). Affiché après 8 s de lenteur, retiré quand ça va mieux.
 */
@Composable
fun BoxHint(p: LibProgress, size: Long) {
    val ctx = LocalContext.current
    val svc by serviceState()
    val now by rememberUpdatedState(p)
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        var slow = 0
        while (true) {
            delay(2000)
            val left = size * (now.total - now.have) / maxOf(1, now.total)
            val bad = now.bytesPerSec in 1..15_000_000 && left > 50_000_000 && svc?.core?.let { k -> k.connectedPeerIds().any { k.peer(it)?.lan == true } || svc?.p2p?.connectedPeers()?.isNotEmpty() == true } == true && withContext(Dispatchers.IO) { onBox(ctx) }
            slow = if (bad) slow + 1 else 0
            show = slow >= 4 || (show && bad)
        }
    }
    if (show) Text("💡 Pour aller plus vite, déconnecte les deux téléphones de la box en gardant le Wi-Fi allumé.", color = Px.Warn, fontSize = 12.sp,
        modifier = Modifier.padding(top = 6.dp).background(Color.Black.copy(alpha = 0.25f), RoundedCornerShape(10.dp)).padding(8.dp))
}

private val EMOJIS = listOf(
    "😀" to "😀 😃 😄 😁 😆 😅 😂 🤣 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😗 😋 😛 😜 🤪 🤨 🧐 🤓 😎 🥳 😏 😒 😞 😔 😟 😕 🙁 😣 😖 😫 😩 🥺 😢 😭 😤 😠 😡 🤬 🤯 😳 🥵 🥶 😱 😨 😰 😥 😓 🤗 🤔 🤭 🤫 🤥 😶 😐 😑 😬 🙄 😯 😲 🥱 😴 🤤 😪 😵 🤐 🥴 🤢 🤮 🤧 😷 🤒 🤕 🤑 🤠 😈 👻 💀 👽 🤖 💩 🎃",
    "👍" to "👍 👎 👌 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ ✋ 🤚 🖐️ 🖖 👋 🤏 👊 ✊ 🤛 🤜 👏 🙌 👐 🤲 🤝 🙏 ✍️ 💪 👀 👂 👃 🧠 👄 👶 👦 👧 👨 👩 👴 👵 🧔 👮 👷 👨‍🍳 👩‍🍳 🧑‍🚀 🤷 🤦 🙋 🙅 🙆 💃 🕺 🏃 🚶 👨‍👩‍👧 👨‍👩‍👧‍👦",
    "❤️" to "❤️ 🧡 💛 💚 💙 💜 🖤 🤍 🤎 💔 ❣️ 💕 💞 💓 💗 💖 💘 💝 💟 💌 💋 💯 💢 💥 💫 💦 💨 🔥 ⭐ 🌟 ✨ ⚡ ☀️ 🌙 ☪️ 🕌 🌈 ☁️ 🌧️ ❄️ ⛄ 🌊",
    "🍕" to "🍏 🍎 🍐 🍊 🍋 🍌 🍉 🍇 🍓 🍒 🍑 🥭 🍍 🥥 🥝 🍅 🍆 🥑 🥕 🌽 🌶️ 🥒 🥔 🧅 🧄 🍞 🥐 🥖 🧀 🥚 🍳 🥩 🍗 🍖 🌭 🍔 🍟 🍕 🥙 🌮 🌯 🥗 🍝 🍜 🍲 🍣 🍤 🍚 🍦 🍩 🍪 🎂 🍰 🍫 🍬 🍿 🥛 ☕ 🍵 🧃 🥤 🍽️",
    "🐶" to "🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🐔 🐧 🐦 🦅 🦉 🐺 🐴 🦄 🐝 🦋 🐌 🐞 🐜 🕷️ 🐢 🐍 🐙 🐠 🐬 🐳 🦈 🐊 🐘 🐪 🐑 🐐 🐓 🌵 🎄 🌳 🌴 🌱 🍀 🌷 🌹 🌻 🌸",
    "⚽" to "⚽ 🏀 🏈 ⚾ 🎾 🏐 🏓 🥊 🥋 ⛳ 🎣 🏋️ 🚴 🏊 🏆 🥇 🥈 🥉 🎯 🎮 🎲 ♟️ 🎳 🎤 🎧 🎸 🥁 🎹 🎬 🎨 🎁 🎈 🎉 🎊 🚗 🚕 🚌 🚓 🚑 🚒 🚚 🏍️ 🚲 🚆 ✈️ 🚀 ⛵ 🏠 🏪 🏥 🏖️ ⛰️ 🗺️ 🇫🇷 🇹🇷",
    "💡" to "📱 💻 ⌚ 📷 🎥 📞 📺 📻 🔋 🔌 💡 🔦 🛒 💶 💳 🔧 🔨 🔩 ⚙️ 🔑 🔒 🔓 📦 📌 📎 ✂️ 📝 📅 📊 📚 📕 ✉️ 🔔 🔕 🔊 🔇 ⏰ ⏳ 💊 🩹 🚬 🗑️ ✅ ❌ ❓ ❗ ⚠️ 🚫 ♻️ 🆗 🆘 ➕ ➖ ➡️ ⬅️ ⬆️ ⬇️ 🔄 🔴 🟠 🟡 🟢 🔵 ⚫ ⚪",
).map { (k, v) -> k to v.split(' ') }

/** Panneau d'emojis sous la barre de saisie ; les derniers utilisés d'abord. */
@Composable
fun EmojiPanel(onPick: (String) -> Unit, onErase: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { fr.proximo.app.core.Settings.get(ctx) }
    var recent by remember { mutableStateOf(store.recentEmojis) }
    var tab by remember { mutableIntStateOf(if (recent.isEmpty()) 1 else 0) }
    Column(Modifier.fillMaxWidth().height(260.dp).background(Px.Bar)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                (listOf("🕘") + EMOJIS.map { it.first }).forEachIndexed { i, e ->
                    Text(e, fontSize = 20.sp, modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (tab == i) Px.Card2 else Color.Transparent).clickable { tab = i }.padding(9.dp, 7.dp))
                }
            }
            IconButton(onClick = onErase) { Icon(Icons.AutoMirrored.Filled.Backspace, "Effacer", tint = Px.Muted) }
        }
        val list = if (tab == 0) recent else EMOJIS[tab - 1].second
        if (list.isEmpty()) Text("Tes derniers emojis s'afficheront ici.", color = Px.Muted, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
        LazyVerticalGrid(GridCells.Adaptive(44.dp), Modifier.fillMaxWidth().weight(1f)) {
            items(list) { e ->
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).clickable {
                    onPick(e); val l = (listOf(e) + store.recentEmojis.filter { it != e }).take(32); store.recentEmojis = l
                    if (tab != 0) recent = l // la liste ouverte ne bouge pas sous le doigt
                }, contentAlignment = Alignment.Center) { Text(e, fontSize = 26.sp) }
            }
        }
    }
}
