package fr.proximo.app.ui

import android.graphics.BitmapFactory
import android.net.Uri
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.library.LComment
import fr.proximo.app.library.LPage
import fr.proximo.app.library.LPost
import fr.proximo.app.library.LibRecords
import fr.proximo.app.library.Pages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun catLabel(c: String) = LibRecords.PAGE_CATS.firstOrNull { it.first == c }?.second ?: "Blogs"
private fun catEmoji(c: String) = when (c) { "services" -> "🛠️"; "troc" -> "🤝"; "infos" -> "📢"; "asso" -> "🏛️"; "boutique" -> "🏪"; else -> "✍️" }

@Composable
private fun Photo(bytes: ByteArray?, modifier: Modifier, fallback: String = "📄", key: Any? = null) {
    val bmp = remember(key ?: bytes?.size) { bytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() } }
    Box(modifier.background(Px.Card2), contentAlignment = Alignment.Center) {
        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(fallback, fontSize = 30.sp)
    }
}

@Composable
private fun PillChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(text, color = if (selected) Px.Bg else Color.White, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (selected) Px.Accent else Px.Card).clickable(onClick = onClick).padding(12.dp, 7.dp))
}

/** Onglet « Pages » de la Bibliothèque : annuaire des pages du quartier et fil des derniers articles. */
@Composable
fun PagesTab(onOpenPage: (String) -> Unit, onOpenPost: (String) -> Unit, onEditMyPage: () -> Unit) {
    var view by rememberSaveable { mutableStateOf(0) } // 0 = annuaire, 1 = fil
    var cat by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var onlyFollowed by rememberSaveable { mutableStateOf(false) }
    val pages by libState(emptyList<LPage>()) { it.pages.pages() }
    val mine by libState<LPage?>(null) { it.pages.myPage() }
    val feed by libState(emptyList<Pair<LPost, Int>>()) { l -> l.pages.feed(onlyFollowed).take(100).map { it to l.pages.commentCount(it.id) } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp, 0.dp, 12.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PillChip("Annuaire", view == 0) { view = 0 }
                PillChip("Fil", view == 1) { view = 1 }
            }
            Button(onClick = { if (mine == null) onEditMyPage() else onOpenPage(mine!!.id) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp, 6.dp)) {
                Text(if (mine == null) "Créer ma page" else "Ma page", fontWeight = FontWeight.Bold)
            }
        }
        if (view == 0) {
            OutlinedTextField(query, { query = it.take(60) }, placeholder = { Text("Chercher une page, un service…") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PillChip("Tout", cat == "") { cat = "" }
                LibRecords.PAGE_CATS.forEach { (c, l) -> PillChip("${catEmoji(c)} $l", cat == c) { cat = if (cat == c) "" else c } }
            }
            val q = query.trim().lowercase()
            val shown = pages.filter { (cat == "" || it.cat == cat) && (q.isEmpty() || "${it.title} ${it.desc} ${it.place} ${it.authorName}".lowercase().contains(q)) }
            if (shown.isEmpty()) EmptyPages(if (pages.isEmpty()) "Aucune page pour l'instant. Crée la tienne : tes services, ton troc, les infos de ta rue, ton blog… Elle apparaîtra chez tous les voisins." else "Rien ne correspond.")
            LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 0.dp, 12.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, key = { it.id }) { p ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Px.Card).clickable { onOpenPage(p.id) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Photo(p.cover, Modifier.size(60.dp).clip(RoundedCornerShape(12.dp)), catEmoji(p.cat), p.recordId)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${catEmoji(p.cat)} ${catLabel(p.cat)}" + (if (p.place.isNotBlank()) " · ${p.place}" else ""), color = Px.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (p.desc.isNotBlank()) Text(p.desc, color = Color(0xFFCBD5E1), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(12.dp, 0.dp, 12.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PillChip("Tous les articles", !onlyFollowed) { onlyFollowed = false }
                PillChip("Mes abonnements", onlyFollowed) { onlyFollowed = true }
            }
            if (feed.isEmpty()) EmptyPages(if (onlyFollowed) "Rien de tes abonnements pour l'instant. Abonne-toi à une page avec « S'abonner »." else "Aucun article pour l'instant.")
            LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 0.dp, 12.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(feed, key = { it.first.id }) { (p, n) -> PostCard(p, n, showAuthor = true, onAuthor = { onOpenPage(p.pageId) }) { onOpenPost(p.id) } }
            }
        }
    }
}

@Composable
private fun EmptyPages(text: String) {
    Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("📄", fontSize = 40.sp)
        Text(text, color = Px.Muted, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun PostCard(p: LPost, comments: Int, showAuthor: Boolean, onAuthor: () -> Unit = {}, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Px.Card).clickable(onClick = onClick)) {
        p.photos.firstOrNull()?.let { Photo(it, Modifier.fillMaxWidth().aspectRatio(16f / 9f), key = p.recordId + "0") }
        Column(Modifier.padding(12.dp)) {
            if (showAuthor) Text(p.authorName, color = Px.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable(onClick = onAuthor))
            if (p.title.isNotBlank()) Text(p.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            if (p.text.isNotBlank()) Text(p.text, color = Color(0xFFCBD5E1), fontSize = 14.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Text("${stamp(p.time)} · 💬 $comments" + if (p.photos.size > 1) " · 📷 ${p.photos.size}" else "", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** Une page : présentation, contact, abonnement, articles. */
@Composable
fun PageScreen(pageId: String, onBack: () -> Unit, onOpenPost: (String) -> Unit, onNewPost: () -> Unit, onEditPage: () -> Unit, onChat: (String) -> Unit) {
    val svc by serviceState()
    val lib = svc?.library
    val scope = rememberCoroutineScope()
    val loaded by libState<Pair<Boolean, LPage?>>(false to null) { true to it.pages.page(pageId) }
    val posts by libState(emptyList<Pair<LPost, Int>>()) { l -> l.pages.posts(pageId).map { it to l.pages.commentCount(it.id) } }
    val followed by libState(false) { l -> l.pages.page(pageId)?.author?.let { a -> a in l.pages.follows() } == true }
    val canMod by libState(false) { it.canModerate() }
    var report by remember { mutableStateOf(false) }
    var hide by remember { mutableStateOf(false) }
    fun toast(t: String) = svc?.messenger?.event(t)
    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        ScreenHeader("Page", onBack)
        val p = loaded.second
        if (!loaded.first) { Text("Chargement…", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        if (p == null) { Text("Page introuvable (retirée, masquée, ou pas encore arrivée sur ce téléphone).", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        val mine = p.author == lib?.pages?.myId
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Photo(p.cover, Modifier.fillMaxWidth().aspectRatio(2.2f), catEmoji(p.cat), p.recordId)
                Column(Modifier.padding(16.dp, 12.dp)) {
                    Text(p.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("${catEmoji(p.cat)} ${catLabel(p.cat)} · par ${if (mine) "toi" else p.authorName}", color = Px.Muted, fontSize = 13.sp)
                    if (p.place.isNotBlank()) Text("📍 ${p.place}", color = Color(0xFFCBD5E1), fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                    if (p.contact.isNotBlank()) Text("☎ ${p.contact}", color = Color(0xFFCBD5E1), fontSize = 14.sp)
                    if (p.desc.isNotBlank()) Text(p.desc, color = Color(0xFFCBD5E1), fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (mine) {
                            Button(onClick = onNewPost) { Text("Nouvel article", fontWeight = FontWeight.Bold) }
                            OutlinedButton(onClick = onEditPage) { Text("Modifier ma page") }
                        } else {
                            Button(onClick = { scope.launch(Dispatchers.IO) { lib?.pages?.setFollow(p.author, !followed) }; toast(if (followed) "Abonnement arrêté" else "Abonné : tu seras prévenu de ses nouveaux articles") }) { Text(if (followed) "Abonné ✓" else "S'abonner", fontWeight = FontWeight.Bold) }
                            OutlinedButton(onClick = { onChat(p.author) }) { Text("Message") }
                        }
                    }
                    if (!mine) TextButton(onClick = { report = true }) { Text("⚑ Signaler cette page", color = Px.Warn) }
                    if (canMod) TextButton(onClick = { hide = true }) { Text("Masquer cette page pour tout le monde", color = Px.Danger) }
                }
            }
            if (posts.isEmpty()) item { Text(if (mine) "Pas encore d'article : « Nouvel article » pour commencer." else "Pas encore d'article.", color = Px.Muted, modifier = Modifier.padding(16.dp)) }
            items(posts, key = { it.first.id }) { (post, n) -> Box(Modifier.padding(horizontal = 12.dp)) { PostCard(post, n, showAuthor = false) { onOpenPost(post.id) } } }
        }
        if (report) ReasonDialog("Signaler cette page", "Le signalement part vers le super admin et les modérateurs.", "Signaler", onDismiss = { report = false }) { r ->
            report = false; scope.launch(Dispatchers.IO) { lib?.report(p.id, r) }; toast("Merci : signalement envoyé")
        }
        if (hide) ReasonDialog("Masquer cette page", "La page et ses articles disparaissent chez tout le monde.", "Masquer", onDismiss = { hide = false }) { r ->
            hide = false; scope.launch { val ok = withContext(Dispatchers.IO) { lib?.hide(p.id, r) == true }; toast(if (ok) "Page masquée pour tout le monde" else "Action refusée") }
        }
    }
}

/** Un article en entier, avec ses commentaires. */
@Composable
fun PostScreen(postId: String, onBack: () -> Unit, onOpenPage: (String) -> Unit, onEdit: (String) -> Unit) {
    val svc by serviceState()
    val lib = svc?.library
    val scope = rememberCoroutineScope()
    val loaded by libState<Pair<Boolean, LPost?>>(false to null) { true to it.pages.post(postId) }
    val comments by libState(emptyList<LComment>()) { it.pages.comments(postId) }
    val canMod by libState(false) { it.canModerate() }
    val myId = lib?.pages?.myId
    var text by rememberSaveable { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<String?>(null) }
    var hide by remember { mutableStateOf<String?>(null) }
    fun toast(t: String) = svc?.messenger?.event(t)
    Column(Modifier.fillMaxSize().background(Px.Bg).imePadding()) {
        ScreenHeader("Article", onBack)
        val p = loaded.second
        if (!loaded.first) { Text("Chargement…", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        if (p == null) { Text("Article introuvable (supprimé ou masqué).", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        val mine = p.author == myId
        LazyColumn(Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 12.dp)) {
            item {
                p.photos.forEachIndexed { i, ph -> Photo(ph, Modifier.fillMaxWidth().aspectRatio(4f / 3f).padding(bottom = 4.dp), key = p.recordId + i) }
                Column(Modifier.padding(16.dp)) {
                    Text(p.authorName, color = Px.Accent, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { onOpenPage(p.pageId) })
                    if (p.title.isNotBlank()) Text(p.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(fullStamp(p.time), color = Px.Muted, fontSize = 12.sp)
                    if (p.text.isNotBlank()) Text(p.text, color = Color(0xFFE2E8F0), fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))
                    Row {
                        if (mine) { TextButton(onClick = { onEdit(p.id) }) { Text("Modifier") }; TextButton(onClick = { confirmDelete = true }) { Text("Supprimer", color = Px.Danger) } }
                        else TextButton(onClick = { report = p.id }) { Text("⚑ Signaler", color = Px.Warn) }
                        if (canMod && !mine) TextButton(onClick = { hide = p.id }) { Text("Masquer", color = Px.Danger) }
                    }
                    Text("Commentaires (${comments.size})", color = Px.Accent, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                }
            }
            items(comments, key = { it.id }) { c ->
                Column(Modifier.fillMaxWidth().padding(12.dp, 4.dp).background(Px.Card, RoundedCornerShape(14.dp)).padding(12.dp, 8.dp)) {
                    Text("${c.authorName} · ${stamp(c.time)}", color = Px.Muted, fontSize = 12.sp)
                    Text(c.text, color = Color.White, fontSize = 14.sp)
                    Row {
                        if (c.author == myId) Text("Supprimer", color = Px.Danger, fontSize = 12.sp, modifier = Modifier.clickable { scope.launch(Dispatchers.IO) { if (lib?.pages?.deleteComment(c) != true) toast("Impossible : vérifie la date et l'heure du téléphone") } }.padding(top = 4.dp, end = 12.dp))
                        else Text("Signaler", color = Px.Warn, fontSize = 12.sp, modifier = Modifier.clickable { report = c.id }.padding(top = 4.dp, end = 12.dp))
                        if (canMod && c.author != myId) Text("Masquer", color = Px.Danger, fontSize = 12.sp, modifier = Modifier.clickable { hide = c.id }.padding(top = 4.dp))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(Px.Bar).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(text, { text = it.take(600) }, placeholder = { Text("Ton commentaire…") }, modifier = Modifier.weight(1f), maxLines = 4)
            TextButton(onClick = { val t = text; text = ""; scope.launch { if (withContext(Dispatchers.IO) { lib?.pages?.comment(p.id, t) } != true) { toast("Impossible : vérifie la date et l'heure du téléphone"); if (text.isBlank()) text = t } } }, enabled = text.isNotBlank()) { Text("Envoyer") }
        }
        if (confirmDelete) AlertDialog(
            onDismissRequest = { confirmDelete = false }, containerColor = Px.Card,
            title = { Text("Supprimer cet article ?", color = Color.White) },
            text = { Text("Il disparaît chez tous les voisins (dès que la suppression leur arrive).", color = Px.Muted) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; scope.launch { if (withContext(Dispatchers.IO) { lib?.pages?.deletePost(p.id) } == true) onBack() else toast("Impossible : vérifie la date et l'heure du téléphone") } }) { Text("Supprimer", color = Px.Danger) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Annuler", color = Px.Muted) } },
        )
        report?.let { id -> ReasonDialog("Signaler", "Le signalement part vers le super admin et les modérateurs.", "Signaler", onDismiss = { report = null }) { r -> report = null; scope.launch(Dispatchers.IO) { lib?.report(id, r) }; toast("Merci : signalement envoyé") } }
        hide?.let { id -> ReasonDialog("Masquer pour tout le monde", "Il disparaît chez tous les voisins.", "Masquer", onDismiss = { hide = null }) { r -> hide = null; scope.launch { val ok = withContext(Dispatchers.IO) { lib?.hide(id, r) == true }; toast(if (ok) "Masqué pour tout le monde" else "Action refusée") } } }
    }
}

/** Créer ou modifier ma page. */
@Composable
fun EditPageScreen(onBack: () -> Unit, onSaved: (String) -> Unit) {
    val ctx = LocalContext.current
    val svc by serviceState()
    val lib = svc?.library
    val scope = rememberCoroutineScope()
    val loaded by libState<Pair<Boolean, LPage?>>(false to null) { true to it.pages.myPage() }
    Column(Modifier.fillMaxSize().background(Px.Bg).imePadding()) {
        ScreenHeader(if (loaded.second == null) "Créer ma page" else "Modifier ma page", onBack)
        if (!loaded.first || lib == null) { Text("Chargement…", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        val old = loaded.second
        var title by rememberSaveable { mutableStateOf(old?.title ?: "") }
        var cat by rememberSaveable { mutableStateOf(old?.cat ?: "services") }
        var desc by rememberSaveable { mutableStateOf(old?.desc ?: "") }
        var contact by rememberSaveable { mutableStateOf(old?.contact ?: "") }
        var place by rememberSaveable { mutableStateOf(old?.place ?: "") }
        var cover by remember { mutableStateOf(old?.cover) }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) scope.launch { cover = withContext(Dispatchers.IO) { Pages.smallPhoto(ctx, uri) } ?: cover }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Photo(cover, Modifier.fillMaxWidth().aspectRatio(2.2f).clip(RoundedCornerShape(16.dp)).clickable { pick.launch("image/*") }, "🖼️", cover?.size)
            TextButton(onClick = { pick.launch("image/*") }) { Text(if (cover == null) "Ajouter une photo de couverture" else "Changer la photo") }
            OutlinedTextField(title, { title = it.take(80) }, label = { Text("Nom de la page") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Catégorie", color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LibRecords.PAGE_CATS.forEach { (c, l) -> PillChip("${catEmoji(c)} $l", cat == c) { cat = c } }
            }
            OutlinedTextField(desc, { desc = it.take(3000) }, label = { Text("Présentation (ce que tu proposes, horaires…)") }, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8)
            OutlinedTextField(place, { place = it.take(120) }, label = { Text("Où (rue, quartier) — facultatif") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            OutlinedTextField(contact, { contact = it.take(300) }, label = { Text("Contact (code Proximo, téléphone…) — facultatif") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Text("Ta page est visible par tous les voisins Proximo et sur le serveur de quartier. N'y mets que ce que tu veux rendre public.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
            Spacer(Modifier.height(12.dp))
            BigButton(if (old == null) "Créer ma page" else "Enregistrer") {
                if (title.isBlank()) { svc?.messenger?.event("Donne un nom à ta page"); return@BigButton }
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { lib.pages.savePage(title, cat, desc, contact, place, cover) }
                    svc?.messenger?.event(if (ok) "Page enregistrée : elle part chez les voisins" else "Enregistrement impossible : vérifie la date et l'heure du téléphone")
                    if (ok) onSaved(lib.pages.myPageId)
                }
            }
        }
    }
}

/** Écrire ou modifier un article (jusqu'à 3 photos). */
@Composable
fun EditPostScreen(postId: String?, onBack: () -> Unit, onSaved: (String) -> Unit) {
    val ctx = LocalContext.current
    val svc by serviceState()
    val lib = svc?.library
    val scope = rememberCoroutineScope()
    val loaded by libState<Pair<Boolean, LPost?>>(false to null) { true to postId?.let { id -> it.pages.post(id) } }
    Column(Modifier.fillMaxSize().background(Px.Bg).imePadding()) {
        ScreenHeader(if (postId == null) "Nouvel article" else "Modifier l'article", onBack)
        if (!loaded.first || lib == null) { Text("Chargement…", color = Px.Muted, modifier = Modifier.padding(20.dp)); return@Column }
        val old = loaded.second
        var title by rememberSaveable { mutableStateOf(old?.title ?: "") }
        var text by rememberSaveable { mutableStateOf(old?.text ?: "") }
        val photos = remember { mutableStateListOf<ByteArray>().also { l -> old?.photos?.let { l.addAll(it) } } }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null && photos.size < 3) scope.launch { withContext(Dispatchers.IO) { Pages.smallPhoto(ctx, uri) }?.let { photos.add(it) } ?: svc?.messenger?.event("Photo illisible") }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            OutlinedTextField(title, { title = it.take(120) }, label = { Text("Titre (facultatif)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(text, { text = it.take(6000) }, label = { Text("Texte") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), minLines = 5, maxLines = 14)
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                photos.forEachIndexed { i, ph ->
                    Box {
                        Photo(ph, Modifier.size(90.dp).clip(RoundedCornerShape(12.dp)), key = ph.size + i)
                        Text("✕", color = Color.White, modifier = Modifier.align(Alignment.TopEnd).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(999.dp)).clickable { photos.removeAt(i) }.padding(6.dp, 2.dp))
                    }
                }
                if (photos.size < 3) Box(Modifier.size(90.dp).clip(RoundedCornerShape(12.dp)).background(Px.Card).clickable { pick.launch("image/*") }, contentAlignment = Alignment.Center) { Text("＋ Photo", color = Px.Muted) }
            }
            Text("Jusqu'à 3 photos, réduites pour circuler vite entre les téléphones.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(14.dp))
            BigButton(if (postId == null) "Publier" else "Enregistrer") {
                if (text.isBlank() && title.isBlank() && photos.isEmpty()) { svc?.messenger?.event("L'article est vide"); return@BigButton }
                scope.launch {
                    val id = withContext(Dispatchers.IO) { lib.pages.savePost(postId, title, text, photos.toList()) }
                    svc?.messenger?.event(if (id != null) "Article publié : il part chez les voisins" else if (lib.pages.myPage() == null) "Crée d'abord ta page" else "Impossible : vérifie la date et l'heure du téléphone")
                    if (id != null) onSaved(id)
                }
            }
        }
    }
}

