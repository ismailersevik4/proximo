package fr.proximo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.BuildConfig
import fr.proximo.app.core.Settings
import fr.proximo.app.mesh.MeshService
import fr.proximo.app.mesh.Modes

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val settings = remember { Settings.get(ctx) }
    val tick by settings.changes.collectAsState()
    val svc by serviceState()

    /** Import de la clé du super admin : caché, ouvert par un appui long sur « Version installée ». */
    var adminImport by remember { androidx.compose.runtime.mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        ScreenHeader("Réglages", onBack)
        if (tick < 0) return // lecture du compteur : l'écran se rafraîchit à chaque réglage changé
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Section("Mode de connexion") {
                ModeRow("Normal", "Recherche Bluetooth équilibrée, Wi-Fi direct actif. Bon compromis portée / batterie.", settings.mode == Modes.NORMAL) { settings.mode = Modes.NORMAL; svc?.updateMode(Modes.NORMAL) }
                ModeRow("Priorité portée", "Recherche Bluetooth rapide : les voisins apparaissent et se reconnectent plus vite. Consomme plus.", settings.mode == Modes.PORTEE) { settings.mode = Modes.PORTEE; svc?.updateMode(Modes.PORTEE) }
                ModeRow("Priorité batterie", "Recherche Bluetooth lente et entretien Wi-Fi moins fréquent, et (Android 12 et plus) le téléphone peut dormir quand personne n'est à portée. Les voisins mettent plus de temps à apparaître.", settings.mode == Modes.BATTERIE) { settings.mode = Modes.BATTERIE; svc?.updateMode(Modes.BATTERIE) }
            }
            Spacer(Modifier.height(14.dp))
            Section("Messages") {
                SwitchRow("Lire les vocaux à l'arrivée", "Comme un talkie-walkie : le vocal est joué au haut-parleur dès qu'il arrive.", settings.autoPlayVoice) { settings.autoPlayVoice = it }
                SwitchRow("Sons de notification", "Son à chaque nouveau message. L'alerte d'un SOS sonne toujours.", settings.sounds) { settings.sounds = it }
                SwitchRow("Sirène des SOS", "Sirène forte de 15 secondes quand un SOS de moins de 24 h arrive, même en silencieux. Désactivée, la notification d'alerte arrive quand même, avec un bip court.", settings.sosSiren) { settings.sosSiren = it }
                SwitchRow("Accusés de lecture", "Tes contacts voient « Lu » quand tu ouvres leurs messages privés. Désactivé, ils ne voient que « Reçu ».", settings.readReceipts) { settings.readReceipts = it }
                SwitchRow("Messages privés des inconnus", "Accepter les messages privés de téléphones qui ne sont pas dans tes contacts.", settings.allowUnknownDm) { settings.allowUnknownDm = it }
            }
            Spacer(Modifier.height(14.dp))
            Section("Photos et vidéos") { AutoSaveSettings(settings, svc) }
            Spacer(Modifier.height(14.dp))
            Section("Relais fixe") {
                SwitchRow("Ce téléphone sert de relais", "Pour un téléphone laissé branché à un endroit fixe (fenêtre, magasin) : il relaie les messages des autres à portée maximale, sans sonner, sans notification et sans prendre d'appel. Désactive-le pour t'en servir normalement.", settings.relayMode) { settings.relayMode = it }
            }
            Spacer(Modifier.height(14.dp))
            Section("Bibliothèque") { LibrarySettings(settings, svc, adminImport) { adminImport = it } }
            Spacer(Modifier.height(14.dp))
            Section("Wi-Fi de secours") {
                SwitchRow("Ouvrir un Wi-Fi quand il faut", "Dès qu'il y a des photos, des fichiers, la liste de la Bibliothèque, une vidéo ou un appel pour un téléphone relié seulement en Bluetooth : Proximo ouvre tout seul un petit Wi-Fi, jusqu'à 8 téléphones avec tes contacts en version 1.22, puis le ferme. Bluetooth éteint, bloqué ou trop loin : tes contacts déjà rencontrés avec la version 1.21 se retrouvent directement par ce Wi-Fi. Appels et vidéos avec tes contacts seulement. Il faut Android 10 et le Wi-Fi allumé, même sans box.", settings.fallbackWifi) { settings.fallbackWifi = it }
                if (settings.fallbackWifi && svc != null) svc?.p2p?.localProblem()?.let { Text("Impossible pour l'instant : $it.", color = Px.Warn, fontSize = 12.sp, modifier = Modifier.padding(16.dp, 0.dp, 16.dp, 10.dp)) }
                    ?: svc?.p2p?.aroundProblem()?.let { Text("Pour retrouver plus vite tes contacts quand le Bluetooth est éteint : $it (Android l'exige pour voir les Wi-Fi autour).", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(16.dp, 0.dp, 16.dp, 10.dp)) }
                Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Journal du Wi-Fi de secours", color = Color.White); Text("Si ça ne marche pas : les étapes des derniers essais. Ni message, ni mot de passe, ni pseudo dedans.", color = Px.Muted, fontSize = 12.sp) }
                    TextButton(onClick = {
                        fr.proximo.app.mesh.P2pLog.init(ctx)
                        val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, fr.proximo.app.mesh.P2pLog.text())
                        try { ctx.startActivity(android.content.Intent.createChooser(i, "Envoyer le journal")) } catch (_: Exception) {}
                    }) { Text("Envoyer") }
                }
            }
            Spacer(Modifier.height(14.dp))
            Section("Réseau et mises à jour") {
                SwitchRow("Démarrer avec le téléphone", "Le réseau Proximo se lance tout seul au démarrage.", settings.autoStart) { settings.autoStart = it }
                SwitchRow("Partager ma version aux voisins", "Un voisin qui a une version plus ancienne peut récupérer l'appli depuis mon téléphone (Wi-Fi direct ou Bluetooth).", settings.shareUpdates) { settings.shareUpdates = it }
                Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).pointerInput(Unit) { detectTapGestures(onLongPress = { if (MeshService.instance?.library?.isAdmin == false) adminImport = true }) }) { Text("Version installée", color = Color.White); Text("Appli ${BuildConfig.VERSION_NAME} · APK ${BuildConfig.VERSION_CODE}", color = Px.Muted, fontSize = 12.sp) }
                    TextButton(onClick = { svc?.messenger?.event("Vérification en cours…"); svc?.updater?.checkOnline(manual = true) }) { Text("Vérifier") }
                }
                Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Chercher une mise à jour chez les voisins", color = Color.White); Text("Demande aux téléphones à portée s'ils ont une version plus récente (Wi-Fi direct ou Bluetooth).", color = Px.Muted, fontSize = 12.sp) }
                    TextButton(onClick = { val n = svc?.updater?.askPeers() ?: 0; svc?.messenger?.event(if (n == 0) "Aucun téléphone connecté pour l'instant" else "Demande envoyée à $n téléphone(s)…") }) { Text("Chercher") }
                }
            }
            Spacer(Modifier.height(14.dp))
            Section("Réseau") {
                val act = ctx as? fr.proximo.app.MainActivity
                val exempt = act?.batteryOk ?: true // relu à chaque retour dans l'appli
                Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (exempt) "Arrière-plan autorisé ✓" else "Arrière-plan : à autoriser", color = if (exempt) Color.White else Px.Warn)
                        Text(if (exempt) "Android ne met pas Proximo en veille. Sur Samsung, vérifie aussi « Applications jamais mises en veille »." else "Sans ça, les messages n'arrivent plus quand l'écran est éteint.", color = Px.Muted, fontSize = 12.sp)
                    }
                    TextButton(onClick = {
                        if (!exempt) act?.requestBatteryExemption()
                        else try { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e: Exception) { act?.openAppSettings() }
                    }) { Text(if (exempt) "Réglages" else "Autoriser") }
                }
                val stopped = settings.stoppedManually
                Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (stopped) "Réseau arrêté" else "Arrêter le réseau", color = if (stopped) Px.Warn else Color.White)
                        Text(if (stopped) "Proximo ne cherche plus personne et ne reçoit rien. Appuie sur Démarrer pour reprendre." else "Coupe le Bluetooth et le Wi-Fi de Proximo jusqu'à ce que tu appuies sur Démarrer.", color = Px.Muted, fontSize = 12.sp)
                    }
                    if (stopped) TextButton(onClick = { MeshService.resume(ctx) }) { Text("Démarrer") }
                    else TextButton(onClick = { MeshService.stop(ctx) }) { Text("Arrêter", color = Px.Danger) }
                }
            }
            Spacer(Modifier.height(24.dp))
            Text("Proximo — conçu et développé par Ismail Ersevik", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Text("Lecteur vidéo : moteur VLC (libVLC, VideoLAN, licence LGPL 2.1)", color = Px.Muted, fontSize = 11.sp, modifier = Modifier.fillMaxWidth().padding(top = 4.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(title, color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(4.dp, 0.dp, 0.dp, 6.dp))
    Column(Modifier.fillMaxWidth().background(Px.Card, RoundedCornerShape(16.dp))) { content() }
}

@Composable
private fun ModeRow(title: String, desc: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(8.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick)
        Column { Text(title, color = Color.White); Text(desc, color = Px.Muted, fontSize = 12.sp) }
    }
}

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) { Text(title, color = Color.White); Text(desc, color = Px.Muted, fontSize = 12.sp) }
        Switch(checked, onChange, colors = SwitchDefaults.colors(checkedThumbColor = Px.Bg, checkedTrackColor = Px.Accent))
    }
}

/** Enregistrement automatique des photos et vidéos reçues dans la galerie du téléphone. */
@Composable
private fun AutoSaveSettings(settings: Settings, svc: MeshService?) {
    settings.changes.collectAsState().value // lu ici : le choix touché se colore tout de suite
    val ctx = LocalContext.current
    var unlimited by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) settings.autoSave = true else svc?.messenger?.event("Stockage refusé : autorise-le dans les réglages Android de Proximo")
    }
    SwitchRow("Enregistrer automatiquement sur le téléphone", "Les photos et vidéos de tes contacts et de tes groupes vont toutes seules dans la galerie, album « Proximo » (jamais celles de « Tout le monde »). Tes autres applis peuvent alors les voir. Seulement ce qui arrive à partir de maintenant.", settings.autoSave) {
        if (it && fr.proximo.app.core.Saver.needsPermission(ctx)) ask.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) else settings.autoSave = it
    }
    if (settings.autoSave) Column(Modifier.fillMaxWidth().padding(16.dp, 4.dp, 16.dp, 12.dp)) {
        Text("Quoi", color = Color.White, fontSize = 14.sp)
        Choices(listOf(3 to "Photos et vidéos", 1 to "Photos seulement", 2 to "Vidéos seulement"), (if (settings.autoSavePhotos) 1 else 0) + (if (settings.autoSaveVideos) 2 else 0)) { settings.autoSavePhotos = it and 1 != 0; settings.autoSaveVideos = it and 2 != 0 }
        Text("Jusqu'à quelle taille", color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp))
        Choices(listOf(25 to "25 Mo", 100 to "100 Mo", 200 to "200 Mo", -1 to "Sans limite"), settings.autoSaveMb) { if (it < 0 && settings.autoSaveMb >= 0) unlimited = true else settings.autoSaveMb = it }
        if (settings.autoSaveMb < 0) Text("⚠️ Sans limite : même les films sont copiés. Chacun prend alors deux fois sa place (dans Proximo et dans la galerie).", color = Px.Warn, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        else Text("Les plus gros restent dans Proximo : tu peux les enregistrer toi-même.", color = Px.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    }
    if (unlimited) androidx.compose.material3.AlertDialog(
        onDismissRequest = { unlimited = false }, containerColor = Px.Card,
        title = { Text("Ça peut prendre beaucoup de place", color = Color.White) },
        text = { Text("Sans limite, même les films sont copiés dans la galerie. Un film de 2 Go prend alors 4 Go : 2 dans Proximo et 2 dans la galerie. Proximo s'arrête de copier quand il reste moins de 2 Go.\n\nIl reste ${sizeText(fr.proximo.app.core.Saver.free())} sur ce téléphone.", color = Px.Muted) },
        confirmButton = { TextButton(onClick = { unlimited = false; settings.autoSaveMb = -1 }) { Text("Activer quand même") } },
        dismissButton = { TextButton(onClick = { unlimited = false }) { Text("Annuler", color = Px.Muted) } },
    )
}

/** Réglages de la Bibliothèque : place maximale des fichiers reçus et clé du super admin. */
@Composable
private fun LibrarySettings(settings: Settings, svc: MeshService?, importOpen: Boolean, setImport: (Boolean) -> Unit) {
    settings.changes.collectAsState().value // lu ici : le choix touché se colore tout de suite
    val lib = svc?.library
    val used by libState(0L) { it.usedBytes() }
    val isAdmin by libState(false) { it.isAdmin }
    var confirmRemove by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(16.dp, 10.dp)) {
        Text("Place pour les fichiers reçus", color = Color.White)
        Text("Utilisé : ${sizeText(used)} sur ${settings.libraryQuotaGb} Go. Tes propres fichiers partagés ne comptent pas (ils restent où ils sont).", color = Px.Muted, fontSize = 12.sp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(2, 5, 10, 20, 50, 100).forEach { g ->
                val sel = settings.libraryQuotaGb == g
                Text("$g Go", color = if (sel) Px.Bg else Color.White, fontSize = 13.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.background(if (sel) Px.Accent else Px.Card2, RoundedCornerShape(999.dp)).clickable { settings.libraryQuotaGb = g }.padding(12.dp, 7.dp))
            }
        }
    }
    // Fichiers des discussions : récupérés tout seuls jusqu'à cette taille.
    Column(Modifier.fillMaxWidth().padding(16.dp, 10.dp)) {
        Text("Récupérer tout seul les fichiers des discussions", color = Color.White)
        Text("Jusqu'à la taille choisie, seulement ceux de tes contacts et de tes groupes, et s'il reste ensuite 2 Go libres. Les autres attendent que tu appuies sur « Récupérer ».", color = Px.Muted, fontSize = 12.sp)
        Choices(listOf(0 to "Jamais", 25 to "25 Mo", 200 to "200 Mo", -1 to "Toujours"), settings.autoGetMb) { settings.autoGetMb = it }
    }
    Column(Modifier.fillMaxWidth().padding(16.dp, 10.dp)) {
        val carried by libState(0L to 0) { it.carrier.usedBytes() to it.carrier.count() }
        Text("Place prêtée aux fichiers des autres", color = Color.White)
        Text("Chaque téléphone Proximo porte de gros fichiers pour des gens trop loin l'un de l'autre. Ils sont chiffrés : personne ne peut les ouvrir ici. Gardés 8 jours au plus, seulement par le Wi-Fi, avec 30 % de batterie ou branché, et 2 Go restent toujours libres sur ton téléphone.", color = Px.Muted, fontSize = 12.sp)
        Text(if (carried.second == 0) "Rien de porté en ce moment" else "En ce moment : ${carried.second} fichier${if (carried.second > 1) "s" else ""}, ${sizeText(carried.first)}", color = Px.AccentSoft, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        Choices(listOf(5 to "5 Go", 10 to "10 Go", 20 to "20 Go", 50 to "50 Go", 0 to "Sans limite"), settings.carryGb) { settings.carryGb = it }
    }
    // Visible seulement chez le super admin ; les autres n'ont rien à y faire.
    if (isAdmin) Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Super admin : clé installée ✓", color = Px.Ok)
            Text("Ce téléphone peut nommer des modérateurs, masquer des fichiers et bloquer des auteurs pour tout le réseau (Bibliothèque ou Quartier → Modération). Garde ta clé en lieu sûr.", color = Px.Muted, fontSize = 12.sp)
        }
        TextButton(onClick = { confirmRemove = true }) { Text("Retirer", color = Px.Danger) }
    }
    if (importOpen) {
        var text by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
        var bad by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
        val scan = androidx.activity.compose.rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r -> r.contents?.let { text = it.trim(); bad = false } }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { setImport(false) }, containerColor = Px.Card,
            title = { Text("Clé du super admin", color = Color.White) },
            text = {
                Column {
                    Text("Colle ta clé, ou scanne son QR code.", color = Px.Muted, fontSize = 13.sp)
                    androidx.compose.material3.OutlinedTextField(text, { text = it.trim(); bad = false }, label = { Text("PXADMIN1:…") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    if (bad) Text("Ce n'est pas la clé du super admin.", color = Px.Danger, fontSize = 13.sp)
                    TextButton(onClick = { scan.launch(com.journeyapps.barcodescanner.ScanOptions().setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE).setPrompt("Vise le QR code de la clé").setBeepEnabled(false).setOrientationLocked(true)) }) { Text("Scanner le QR code") }
                }
            },
            confirmButton = { TextButton(onClick = { if (lib?.importAdminKey(text) == true) { setImport(false); svc.messenger.event("Clé installée : tu es super admin sur ce téléphone") } else bad = true }) { Text("Installer") } },
            dismissButton = { TextButton(onClick = { setImport(false) }) { Text("Annuler", color = Px.Muted) } },
        )
    }
    if (confirmRemove) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmRemove = false }, containerColor = Px.Card,
        title = { Text("Retirer la clé ?", color = Color.White) },
        text = { Text("Ce téléphone ne pourra plus modérer en super admin. Vérifie que tu as bien une copie de ta clé avant de la retirer.", color = Px.Muted) },
        confirmButton = { TextButton(onClick = { confirmRemove = false; lib?.removeAdminKey() ?: settings.let { it.adminKey = null } }) { Text("Retirer", color = Px.Danger) } },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Annuler", color = Px.Muted) } },
    )
}

/** Une rangée de choix ; celui en cours est coloré. */
@Composable
private fun Choices(list: List<Pair<Int, String>>, now: Int, onPick: (Int) -> Unit) = Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    list.forEach { (v, label) ->
        val sel = v == now
        Text(label, color = if (sel) Px.Bg else Color.White, fontSize = 13.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.background(if (sel) Px.Accent else Px.Card2, RoundedCornerShape(999.dp)).clickable { onPick(v) }.padding(12.dp, 7.dp))
    }
}
