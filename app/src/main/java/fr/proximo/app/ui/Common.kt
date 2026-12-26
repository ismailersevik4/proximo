package fr.proximo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.proximo.app.core.Db
import fr.proximo.app.mesh.MeshService
import fr.proximo.app.mesh.Peer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

fun initials(name: String?): String {
    val n = (name ?: "?").trim()
    if (n.isEmpty()) return "?"
    val parts = n.split(" ").filter { it.isNotBlank() }
    return if (parts.size >= 2) (parts[0].take(1) + parts[1].take(1)).uppercase() else n.take(2).uppercase()
}

fun timeStr(t: Long): String {
    val now = Calendar.getInstance(); val c = Calendar.getInstance().apply { timeInMillis = t }
    val sameDay = now.get(Calendar.YEAR) == c.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)
    if (sameDay) return SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date(t))
    now.add(Calendar.DAY_OF_YEAR, -1)
    val yesterday = now.get(Calendar.YEAR) == c.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)
    if (yesterday) return "Hier"
    return SimpleDateFormat("d MMM", Locale.FRANCE).format(Date(t))
}

/** Heure seule aujourd'hui, sinon « 8 nov. 22:46 ». */
fun stamp(t: Long): String {
    val now = Calendar.getInstance(); val c = Calendar.getInstance().apply { timeInMillis = t }
    val sameDay = now.get(Calendar.YEAR) == c.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)
    return if (sameDay) SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date(t)) else SimpleDateFormat("d MMM HH:mm", Locale.FRANCE).format(Date(t))
}
fun fullStamp(t: Long): String = SimpleDateFormat("EEEE d MMMM yyyy 'à' HH:mm:ss", Locale.FRANCE).format(Date(t)).replaceFirstChar { it.uppercase() }

fun dayLabel(t: Long): String {
    val now = Calendar.getInstance(); val c = Calendar.getInstance().apply { timeInMillis = t }
    if (now.get(Calendar.YEAR) == c.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)) return "Aujourd'hui"
    now.add(Calendar.DAY_OF_YEAR, -1)
    if (now.get(Calendar.YEAR) == c.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)) return "Hier"
    return SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(Date(t)).replaceFirstChar { it.uppercase() }
}

@Composable
fun Avatar(name: String?, size: Dp = 48.dp, online: Boolean? = null, square: Boolean = false, color: Color = Px.Avatar, id: String? = null) {
    val ctx = LocalContext.current
    val tick by Db.get(ctx).changes.collectAsState()
    val photo = remember(id, tick) { id?.let { fr.proximo.app.core.Avatars.fileIfExists(ctx, it) } }
    val shape = if (square) RoundedCornerShape(size / 4) else CircleShape
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(size).background(color, shape).then(if (online == true) Modifier.border(2.dp, Px.Accent, shape) else Modifier).clip(shape),
            contentAlignment = Alignment.Center,
        ) {
            if (photo != null) coil.compose.AsyncImage(
                model = coil.request.ImageRequest.Builder(ctx).data(photo).memoryCacheKey(photo.absolutePath + photo.lastModified()).diskCachePolicy(coil.request.CachePolicy.DISABLED).build(),
                contentDescription = name, modifier = Modifier.size(size), contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
            else Text(initials(name), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value / 3).sp)
        }
        if (online != null) Box(
            Modifier.align(Alignment.BottomEnd).size(size / 4).background(Px.Bg, CircleShape).border(2.dp, Px.Bg, CircleShape).background(if (online) Px.Accent else Px.Muted, CircleShape)
        )
    }
}

/** Observe la base : relance `load` à chaque changement. */
@Composable
fun <T> dbState(initial: T, load: suspend (Db) -> T): State<T> {
    val ctx = LocalContext.current
    val db = Db.get(ctx)
    val tick by db.changes.collectAsState()
    return produceState(initial, tick) { value = withContext(Dispatchers.IO) { load(db) } }
}

/** Réseaux par lesquels ce voisin est vu : « Bluetooth + Wi-Fi direct + Wi-Fi commun ». */
fun networksOf(p: Peer): String = listOfNotNull(if (p.ble) "Bluetooth" else null, if (p.wifi) "Wi-Fi direct" else null, if (p.lan) "Wi-Fi commun" else null).joinToString(" + ")

/** Bluetooth éteint : on le dit clairement, avec un bouton (Android demande une confirmation, une appli ne peut pas l'allumer seule). */
@Composable
fun BluetoothBanner(modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun off(): Boolean = try { (ctx.getSystemService(android.content.Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter?.isEnabled == false } catch (e: Exception) { false }
    val isOff by androidx.compose.runtime.produceState(off()) { while (true) { value = off(); kotlinx.coroutines.delay(1500) } }
    if (!isOff) return
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {}
    androidx.compose.foundation.layout.Row(
        modifier.fillMaxWidth().background(Px.Warn.copy(alpha = 0.18f), androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).padding(14.dp, 6.dp, 6.dp, 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val p2p = fr.proximo.app.mesh.MeshService.instance?.p2p
        // Relu avec le même passage régulier que l'état du Bluetooth.
        val known by androidx.compose.runtime.produceState(0) { while (true) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { p2p?.rdvContacts() ?: 0 }; kotlinx.coroutines.delay(5000) } }
        val text = if (known == 0) "Bluetooth éteint : beaucoup de téléphones ne peuvent pas te voir, ni recevoir tes demandes de contact."
            else "Bluetooth éteint : tes contacts déjà rencontrés se retrouvent par le Wi-Fi, c'est plus long. Les nouvelles personnes ne te voient pas." + (p2p?.aroundProblem()?.let { " Pour les trouver plus vite, $it." } ?: "")
        Text(text, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
        androidx.compose.material3.TextButton(onClick = {
            try { ask.launch(android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            catch (e: Exception) { try { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Exception) {} }
        }) { Text("Activer", color = Px.Accent, fontWeight = FontWeight.Bold) }
    }
}

@Composable
fun serviceState(): State<MeshService?> = MeshService.running.collectAsState()

@Composable
fun peersState(): State<List<Peer>> {
    val svc by serviceState()
    val flow = svc?.core?.peers
    return if (flow != null) flow.collectAsState() else produceState(emptyList(), svc) { value = emptyList() }
}
