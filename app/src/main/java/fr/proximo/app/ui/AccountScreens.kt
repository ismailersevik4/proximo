package fr.proximo.app.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import fr.proximo.app.core.Backup
import fr.proximo.app.core.Identity
import fr.proximo.app.core.Move
import fr.proximo.app.core.Settings
import fr.proximo.app.library.ChatFile
import fr.proximo.app.mesh.MeshService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
private fun Block(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).background(Px.Card, RoundedCornerShape(16.dp)).padding(16.dp), content = content)
@Composable
private fun Info(t: String, color: Color = Px.Muted) = Text(t, color = color, fontSize = 13.sp, modifier = Modifier.padding(vertical = 3.dp))
@Composable
private fun CheckLine(checked: Boolean, onChange: (Boolean) -> Unit, title: String, sub: String) = Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Checkbox(checked, onChange); Column { Text(title, color = Color.White, fontSize = 14.sp); Text(sub, color = Px.Muted, fontSize = 12.sp) }
}
/** L'écran reste allumé pendant un transfert. */
@Composable
private fun KeepOn() { val v = LocalView.current; DisposableEffect(Unit) { v.keepScreenOn = true; onDispose { v.keepScreenOn = false } } }

@Composable
private fun PasswordField(value: String, label: String, shown: Boolean, onChange: (String) -> Unit) = OutlinedTextField(
    value, { onChange(it.take(200)) }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
)

@Composable
private fun JobView(j: Backup.Job) {
    Text(j.text, color = if (j.error) Px.Danger else if (j.done) Px.Ok else Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    if (!j.done) { KeepOn(); LinearProgressIndicator(progress = { j.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = Px.Accent, trackColor = Px.Card2) }
}

/** « jamais », « aujourd'hui », « il y a 12 jours ». */
fun backupAge(at: Long): String { val d = (System.currentTimeMillis() - at) / 86_400_000; return when { at <= 0 -> "Jamais faite"; d < 1 -> "Faite aujourd'hui"; d < 2 -> "Faite hier"; else -> "Il y a $d jours" } }
/** Rappel de temps en temps : jamais sauvegardé avec au moins un contact, plus de 30 jours, ou 3 nouveaux contacts. */
fun backupDue(s: Settings, contacts: Int): Boolean = contacts > 0 && System.currentTimeMillis() > s.backupLater &&
    (s.lastBackupAt == 0L || System.currentTimeMillis() - s.lastBackupAt > 30L * 86_400_000 || contacts >= s.backupContacts + 3)

/** Profil → Sauvegarder mon compte. */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val s = remember { Settings.get(ctx) }
    val tick by s.changes.collectAsState()
    val job by Backup.job.collectAsState()
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    var msgs by rememberSaveable { mutableStateOf(true) }
    val media by produceState(0L) { value = withContext(Dispatchers.IO) { Backup.mediaBytes(ctx) } }
    LaunchedEffect(Unit) { if (Backup.job.value?.done == true) Backup.job.value = null }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null && a.length >= Backup.MIN_PASSWORD) { Backup.save(ctx, uri, a, msgs); a = ""; b = "" }
        // Android a fermé Proximo pendant le choix du dossier : le mot de passe (jamais écrit sur le disque) est à retaper.
        else if (uri != null) { try { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri) } catch (_: Exception) {}; Backup.job.value = Backup.Job("Rien n'a été enregistré : retape ton mot de passe et recommence", 0, done = true, error = true) }
    }
    val busy = job?.done == false
    Column(Modifier.fillMaxSize().background(Px.Bg).imePadding()) {
        ScreenHeader("Sauvegarder mon compte", onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Block {
                Text("Un fichier fermé par un mot de passe", color = Color.White, fontWeight = FontWeight.Bold)
                Info("Si tu perds ou changes ton téléphone, ce fichier te rend ton compte : pseudo, photo, contacts, groupes, réglages, ta page et tes annonces.")
                Info("Range-le ailleurs que sur ce téléphone : ordinateur, clé USB, autre téléphone…")
                Info("Dernière sauvegarde : " + remember(tick) { backupAge(s.lastBackupAt) }.replaceFirstChar { it.lowercase() }, Px.AccentSoft)
            }
            job?.let { Block { JobView(it) } }
            Block {
                CheckLine(msgs, { msgs = it }, "Ajouter mes discussions", "Messages, photos, vocaux, petits fichiers et jeux" + if (media > 0) " (environ ${ChatFile.sizeLabel(media)})" else "")
                Info("Les films de la Bibliothèque et les gros fichiers des discussions ne sont jamais dedans.")
                PasswordField(a, "Mot de passe (8 caractères au moins)", shown) { a = it }
                PasswordField(b, "Le même encore une fois", shown) { b = it }
                TextButton(onClick = { shown = !shown }) { Text(if (shown) "Cacher" else "Voir ce que j'écris") }
                Info("⚠️ Note bien ce mot de passe : s'il est perdu, la sauvegarde est perdue. Personne ne peut l'ouvrir à ta place.", Px.Warn)
                if (b.isNotEmpty() && a != b) Info("Les deux mots de passe sont différents", Px.Danger)
                Button(enabled = !busy && a.length >= Backup.MIN_PASSWORD && a == b, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(50.dp), onClick = {
                    try { create.launch("Proximo-sauvegarde-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) + "." + Backup.EXT) }
                    catch (e: Exception) { Backup.job.value = Backup.Job("Ce téléphone n'a pas d'appli Fichiers pour choisir où l'enregistrer", 0, done = true, error = true) }
                }) { Text("Choisir où l'enregistrer", fontWeight = FontWeight.Bold) }
            }
        }
    }
}

/** Ancien téléphone : Profil → Passer sur un nouveau téléphone. */
@Composable
fun MoveScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val st by Move.state.collectAsState()
    var msgs by rememberSaveable { mutableStateOf(true) }
    var offer by remember { mutableStateOf<Move.Offer?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scan = rememberLauncherForActivityResult(ScanContract()) { r ->
        val t = r.contents ?: return@rememberLauncherForActivityResult
        val o = Move.parse(t)
        when { o == null -> error = "Ce n'est pas le QR code d'un nouveau téléphone. Il s'affiche là-bas dans « J'ai déjà un compte »."
            o.app < fr.proximo.app.BuildConfig.VERSION_CODE -> error = "Le nouveau téléphone a un Proximo plus ancien : mets-le à jour d'abord."
            else -> { error = null; offer = o } }
    }
    fun ready(): Boolean { error = Move.problem(ctx); return error == null }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Vise le QR code affiché par ton nouveau téléphone").setBeepEnabled(false).setOrientationLocked(true)) else error = "Appareil photo refusé : autorise-le dans les réglages Android de Proximo"
    }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (ready()) camera.launch(android.Manifest.permission.CAMERA) }
    val working = st.step == Move.Step.WORKING
    BackHandler(working) {}
    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        ScreenHeader("Nouveau téléphone", { if (!working) onBack() })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            if (working) { KeepOn(); Block { Text(st.text, color = Color.White, fontWeight = FontWeight.Bold); if (st.percent >= 0) LinearProgressIndicator(progress = { st.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = Px.Accent, trackColor = Px.Card2); Info("Garde les deux téléphones l'un à côté de l'autre, écrans allumés.") }; return@Column }
            Block {
                Text("Tout passe d'un téléphone à l'autre, sans Internet", color = Color.White, fontWeight = FontWeight.Bold)
                Info("1. Installe Proximo sur le nouveau téléphone et ouvre-le.")
                Info("2. Là-bas : « J'ai déjà un compte », puis « Depuis mon ancien téléphone ». Un QR code s'affiche.")
                Info("3. Ici : scanne-le.")
                Info("À la fin, Proximo s'arrête sur ce téléphone : un compte ne marche que sur un seul téléphone à la fois. Rien n'est effacé ici sans ton accord.")
                Info("Les films de la Bibliothèque et les gros fichiers des discussions ne passent pas.")
            }
            Block { CheckLine(msgs, { msgs = it }, "Passer aussi mes discussions", "Messages, photos, vocaux, petits fichiers et jeux") }
            (error ?: st.text.takeIf { st.step == Move.Step.ERROR })?.let { Block { Info(it, Px.Danger) } }
            Button(onClick = { Move.stop(); if (Move.permitted(ctx)) { if (ready()) camera.launch(android.Manifest.permission.CAMERA) } else perm.launch(Move.permission()) }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Scanner le QR code", fontWeight = FontWeight.Bold) }
        }
    }
    offer?.let { o -> AlertDialog(
        onDismissRequest = { offer = null }, containerColor = Px.Card,
        title = { Text("Passer ton compte sur ce téléphone ?", color = Color.White) },
        text = { Text("Le téléphone qui affiche ce QR code va recevoir ton compte « ${Identity.get(ctx).name} » et pourra écrire à ta place. Continue seulement si c'est ton nouveau téléphone, dans tes mains.", color = Px.Muted) },
        confirmButton = { TextButton(onClick = { offer = null; Move.send(ctx, o, msgs) }) { Text("Oui, c'est le mien") } },
        dismissButton = { TextButton(onClick = { offer = null }) { Text("Annuler", color = Px.Muted) } },
    ) }
}

/** Ancien téléphone, une fois le compte parti. */
@Composable
fun MovedScreen() {
    val ctx = LocalContext.current
    var erase by remember { mutableStateOf(false) }
    var back by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Px.Bg).systemBarsPadding().verticalScroll(rememberScrollState()).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Logo(90.dp); Spacer(Modifier.height(20.dp))
        Text("Compte déplacé", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text("Ton compte est maintenant sur ton nouveau téléphone. Ici, Proximo est arrêté : il n'envoie et ne reçoit plus rien.\n\nVérifie que tout est bien là-bas avant d'effacer quoi que ce soit.", color = Px.Muted, textAlign = TextAlign.Center, fontSize = 14.sp)
        Spacer(Modifier.height(24.dp))
        Button(onClick = { erase = true }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Effacer Proximo de ce téléphone", fontWeight = FontWeight.Bold) }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = { back = true }) { Text("Le nouveau téléphone n'a pas mon compte", color = Px.Muted) }
    }
    if (erase) AlertDialog(
        onDismissRequest = { erase = false }, containerColor = Px.Card,
        title = { Text("Tout effacer ici ?", color = Color.White) },
        text = { Text("Compte, discussions, photos et films de la Bibliothèque reçus sur CE téléphone seront effacés pour de bon. L'appli reste installée, comme neuve.", color = Px.Muted) },
        confirmButton = { TextButton(onClick = { (ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).clearApplicationUserData() }) { Text("Tout effacer", color = Px.Danger) } },
        dismissButton = { TextButton(onClick = { erase = false }) { Text("Annuler", color = Px.Muted) } },
    )
    if (back) AlertDialog(
        onDismissRequest = { back = false }, containerColor = Px.Card,
        title = { Text("Reprendre le compte ici ?", color = Color.White) },
        text = { Text("Seulement si le nouveau téléphone n'a PAS repris ton compte. S'il l'a, vos deux Proximo se gêneraient et des messages se perdraient.", color = Px.Warn) },
        confirmButton = { TextButton(onClick = { Settings.get(ctx).movedAt = 0L; Move.stop(); MeshService.start(ctx) }) { Text("Reprendre ici") } },
        dismissButton = { TextButton(onClick = { back = false }) { Text("Annuler", color = Px.Muted) } },
    )
}

/** Premier démarrage → J'ai déjà un compte. */
@Composable
fun RestoreScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val st by Move.state.collectAsState()
    val job by Backup.job.collectAsState()
    var file by remember { mutableStateOf<Uri?>(null) }
    var pw by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) { file = it; Backup.job.value = null } }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { Move.receive(ctx) }
    val busy = job?.let { !it.done || !it.error } == true || st.step == Move.Step.WORKING || st.step == Move.Step.DONE
    BackHandler { if (!busy && st.step != Move.Step.UNSURE) { Move.stop(); onBack() } }
    Column(Modifier.fillMaxSize().background(Px.Bg).systemBarsPadding().imePadding()) {
        ScreenHeader("J'ai déjà un compte", { if (!busy && st.step != Move.Step.UNSURE) { Move.stop(); onBack() } })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            when (st.step) {
                Move.Step.PREPARING, Move.Step.WORKING, Move.Step.DONE -> { KeepOn(); Block { Text(st.text, color = if (st.step == Move.Step.DONE) Px.Ok else Color.White, fontWeight = FontWeight.Bold); if (st.percent >= 0) LinearProgressIndicator(progress = { st.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = Px.Accent, trackColor = Px.Card2) }; return@Column }
                Move.Step.SHOW -> { ShowQr(st); return@Column }
                Move.Step.UNSURE -> {
                    Block {
                        Text("Regarde l'ancien téléphone", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Info("Le compte de « ${st.text} » est bien arrivé ici, mais la liaison s'est coupée juste à la fin. L'ancien téléphone affiche-t-il « Compte déplacé » ?", Color.White)
                        Button(onClick = { Move.answer(ctx, true) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Oui : terminer ici") }
                        OutlinedButton(onClick = { Move.answer(ctx, false) }, modifier = Modifier.fillMaxWidth()) { Text("Non : tout annuler ici") }
                    }
                    return@Column
                }
                else -> {}
            }
            if (job?.let { !it.done || !it.error } != true) Block {
                Text("Depuis mon ancien téléphone", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Info("Les deux téléphones côte à côte, Android 10 ou plus. Sans Internet et sans mot de passe.")
                if (st.step == Move.Step.ERROR) Info(st.text, Px.Danger)
                Button(onClick = { if (Move.permitted(ctx)) Move.receive(ctx) else perm.launch(Move.permission()) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(50.dp)) { Text("Afficher le QR code", fontWeight = FontWeight.Bold) }
            }
            Block {
                Text("Depuis une sauvegarde", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Info("Le fichier « Proximo-sauvegarde » et son mot de passe.")
                job?.let { JobView(it) }
                if (!busy) {
                    OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text(if (file == null) "Choisir le fichier" else "Fichier choisi ✓ (changer)") }
                    if (file != null) {
                        PasswordField(pw, "Mot de passe de la sauvegarde", shown) { pw = it }
                        TextButton(onClick = { shown = !shown }) { Text(if (shown) "Cacher" else "Voir ce que j'écris") }
                        Info("⚠️ Si l'ancien téléphone marche encore, ne garde pas Proximo actif sur les deux avec le même compte.", Px.Warn)
                        Button(enabled = pw.isNotEmpty(), onClick = { file?.let { Backup.restore(ctx, it, pw) } }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(50.dp)) { Text("Récupérer mon compte", fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShowQr(st: Move.State) {
    KeepOn()
    val bmp by produceState<android.graphics.Bitmap?>(null, st.qr) { value = st.qr?.let { withContext(Dispatchers.Default) { qrBitmap(it, 800) } } }
    var left by remember { mutableLongStateOf(0L) }
    LaunchedEffect(st.until) { while (true) { left = (st.until - System.currentTimeMillis()).coerceAtLeast(0) / 1000; delay(500) } }
    if (st.text.isNotEmpty()) Block { Info(st.text, Px.Warn) }
    Column(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(18.dp)).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) { bmp?.let { Image(it.asImageBitmap(), "QR code de transfert", Modifier.size(290.dp)) } ?: Spacer(Modifier.size(290.dp)) }
    Spacer(Modifier.height(12.dp))
    Block {
        Text("Sur l'ancien téléphone", color = Color.White, fontWeight = FontWeight.Bold)
        Info("Profil → « Passer sur un nouveau téléphone » → scanne ce code.")
        Info("Encore valable ${left / 60} min ${"%02d".format(left % 60)} s, une seule fois. Ne l'envoie à personne.")
    }
}
