package fr.proximo.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.core.Settings
import fr.proximo.app.library.ServerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** Serveur de quartier : la Bibliothèque de ce téléphone visible dans le navigateur de tous ceux qui sont sur son Wi-Fi. */
@Composable
fun ServerScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val settings = remember { Settings.get(ctx) }
    val tick by settings.changes.collectAsState()
    val svc by serviceState()
    val stateFlow = svc?.server?.state ?: remember { MutableStateFlow(ServerState()) }
    val st by stateFlow.collectAsState()
    val on = remember(tick) { settings.serverMode }
    val autoFetch = remember(tick) { settings.serverAutoFetch }
    // L'adresse à donner (QR code, aide CoMaps) : jamais celle du Wi-Fi direct, que les autres téléphones ne peuvent pas joindre.
    val url = st.addresses.firstOrNull { it.first != fr.proximo.app.library.QuarterServer.P2P_LABEL }?.let { "http://${it.second}:${st.port}" }

    Column(Modifier.fillMaxSize().background(Px.Bg)) {
        ScreenHeader("Serveur de quartier", onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("Ce téléphone montre la Bibliothèque, les Pages, le Quartier et les cartes comme un site web à tous ceux qui sont connectés à son Wi-Fi, même sans Proximo et même sur iPhone : films et musique en lecture directe, revues, livres, téléchargements.",
                color = Px.Muted, fontSize = 13.sp)
            Spacer(Modifier.height(12.dp))
            Card {
                Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Ce téléphone sert de serveur", color = Color.White, fontWeight = FontWeight.Bold)
                        Text(if (on) "Allumé" else "Éteint", color = if (on) Px.Ok else Px.Muted, fontSize = 12.sp)
                    }
                    Switch(on, { settings.serverMode = it }, enabled = svc != null, colors = SwitchDefaults.colors(checkedThumbColor = Px.Bg, checkedTrackColor = Px.Accent))
                }
                if (svc == null) Text("Le réseau Proximo ne tourne pas : démarre-le d'abord.", color = Px.Warn, fontSize = 12.sp, modifier = Modifier.padding(16.dp, 0.dp, 16.dp, 10.dp))
            }
            if (on) {
                Spacer(Modifier.height(14.dp))
                Section2("1. Le Wi-Fi du quartier")
                Card {
                    Column(Modifier.padding(16.dp, 10.dp)) {
                        val hs = st.hotspot
                        if (hs == null) {
                            Text("Ce téléphone peut créer son propre Wi-Fi. Android choisit le nom et le mot de passe.", color = Px.Muted, fontSize = 13.sp)
                            TextButton(onClick = { svc?.server?.startHotspot() }) { Text("Créer le Wi-Fi du quartier") }
                            if (st.hotspotError == null) Text("Pas obligatoire : si ce téléphone est déjà sur un Wi-Fi (box, Raspberry), le serveur marche pour tous ceux qui sont sur ce Wi-Fi.", color = Px.Muted, fontSize = 12.sp)
                            st.hotspotError?.let { err ->
                                // Ce n'est pas une panne : beaucoup de téléphones ne créent pas de Wi-Fi quand le leur est déjà pris.
                                Column(Modifier.fillMaxWidth().background(Px.Card2, RoundedCornerShape(12.dp)).padding(12.dp)) {
                                    Text("Android n'a pas voulu créer ce Wi-Fi", color = Px.Warn, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text("Ce n'est pas une panne. $err.", color = Px.Muted, fontSize = 12.sp)
                                    if (st.addresses.isNotEmpty()) Text("✓ Ton serveur marche quand même : ceux qui sont sur le même Wi-Fi que toi utilisent l'adresse de la partie 2.", color = Px.Ok, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                                    Text("Sans box ni autre Wi-Fi :", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                                    Text("1. Ouvre les réglages Android → « Point d'accès » (ou « Partage de connexion ») et allume-le.\n2. Les autres se connectent à ce Wi-Fi.\n3. Reviens ici : la partie 2 affiche l'adresse à leur donner.", color = Color.White, fontSize = 13.sp)
                                    TextButton(onClick = { openSafely(ctx, android.content.Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Ouvrir les réglages réseau") }
                                }
                            }
                        } else {
                            Text("Wi-Fi : ${hs.first}", color = Color.White, fontWeight = FontWeight.Bold)
                            Text("Mot de passe : ${hs.second}", color = Color.White)
                            val wifiQr by produceState<android.graphics.Bitmap?>(null, hs) { value = withContext(Dispatchers.Default) { qrBitmap("WIFI:T:WPA;S:${qrEsc(hs.first)};P:${qrEsc(hs.second)};;") } }
                            QrBox(wifiQr, "Scanne avec l'appareil photo pour se connecter au Wi-Fi")
                            Text("Pendant ce temps, le Wi-Fi direct de Proximo peut être en pause sur certains téléphones (le Bluetooth continue).", color = Px.Muted, fontSize = 12.sp)
                            TextButton(onClick = { svc?.server?.stopHotspot() }) { Text("Arrêter le Wi-Fi", color = Px.Danger) }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Section2("2. L'adresse à ouvrir dans le navigateur")
                Card {
                    Column(Modifier.padding(16.dp, 10.dp)) {
                        if (st.addresses.isEmpty()) Text("Pas encore de réseau : crée le Wi-Fi du quartier ou connecte ce téléphone à un Wi-Fi.", color = Px.Warn, fontSize = 13.sp)
                        st.addresses.forEach { (label, ip) -> val p2p = label == fr.proximo.app.library.QuarterServer.P2P_LABEL; Text("$label : http://$ip:${st.port}", color = if (p2p) Px.Muted else Color.White, fontSize = if (p2p) 12.sp else 15.sp, modifier = Modifier.padding(vertical = 2.dp)) }
                        if (url != null) {
                            val urlQr by produceState<android.graphics.Bitmap?>(null, url) { value = withContext(Dispatchers.Default) { qrBitmap(url) } }
                            QrBox(urlQr, "Scanne pour ouvrir la page du quartier")
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Section2("3. Ce qui est proposé")
                Card {
                    Column(Modifier.padding(16.dp, 10.dp)) {
                        Text("${st.files} fichier(s) sur la page", color = Color.White, fontWeight = FontWeight.Bold)
                        Text("Seuls les fichiers partagés avec « Tout le monde » et entièrement sur ce téléphone apparaissent. Les fichiers masqués par la modération n'apparaissent jamais.", color = Px.Muted, fontSize = 12.sp)
                    }
                    Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Récupérer tout seul les fichiers des voisins", color = Color.White)
                            Text("Le serveur récupère ce que les voisins partagent avec tout le monde (les plus petits d'abord), dans la place réservée de la Bibliothèque (${settings.libraryQuotaGb} Go, réglable dans Réglages).", color = Px.Muted, fontSize = 12.sp)
                        }
                        Switch(autoFetch, { settings.serverAutoFetch = it }, colors = SwitchDefaults.colors(checkedThumbColor = Px.Bg, checkedTrackColor = Px.Accent))
                    }
                }
                Spacer(Modifier.height(14.dp))
                Section2("4. Cartes avec les rues (appli CoMaps)")
                svc?.server?.let { s -> MapsSection(s.maps, url) { s.fetchCoMaps() } }
                Spacer(Modifier.height(10.dp))
                Text("Conseil : laisse le serveur branché sur une prise ou une batterie. Pour beaucoup de films et plus de place, un Raspberry Pi fait le même travail (programme dans le dossier « raspberry » de Proximo).", color = Px.Muted, fontSize = 12.sp)
            }
        }
    }
}

private fun qrEsc(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Px.Card, RoundedCornerShape(16.dp))) { content() }
}

@Composable
private fun Section2(t: String) { Text(t, color = Px.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(4.dp, 0.dp, 0.dp, 6.dp)) }

@Composable
private fun QrBox(bmp: android.graphics.Bitmap?, label: String) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).background(Color.White, RoundedCornerShape(14.dp)).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        bmp?.let { Image(it.asImageBitmap(), label, Modifier.size(190.dp)) } ?: Spacer(Modifier.size(190.dp))
        Text(label, color = Color(0xFF334155), fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}
