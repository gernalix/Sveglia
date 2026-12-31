package io.github.gernalix.sveglia

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class KnownBand(val name: String, val address: String, val connected: Boolean) {
    val label: String get() = name + " · …" + address.takeLast(5) + if (connected) " · connessa" else " · associata"
}

internal fun bandChoices(items: List<KnownBand>): List<KnownBand> = items.asSequence()
    .filter { it.name.contains("band", ignoreCase = true) && it.name.none { c -> c.isISOControl() } }
    .filter { it.address.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")) }
    .filter { it.address.replace(":", "") !in setOf("02" + "0".repeat(10), "0".repeat(12)) }
    .sortedByDescending { it.connected }.distinctBy { it.address }.take(12).toList()

/** Solo dispositivi già noti ad Android. Non chiedere una scansione né creare un legame. */
@SuppressLint("MissingPermission")
private fun knownBands(context: Context): List<KnownBand> {
    if (Build.VERSION.SDK_INT >= 31 && !context.permitted(Manifest.permission.BLUETOOTH_CONNECT)) return emptyList()
    val manager = context.getSystemService(BluetoothManager::class.java) ?: return emptyList()
    val active = runCatching { manager.getConnectedDevices(BluetoothProfile.GATT) }.getOrNull().orEmpty()
    val saved = runCatching { manager.adapter?.bondedDevices }.getOrNull().orEmpty()
    return bandChoices((active + saved).distinct().mapNotNull { item ->
        runCatching { KnownBand(item.name.orEmpty().take(50), item.address, item in active) }.getOrNull()
    })
}

@Composable
internal fun BandPicker(select: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var choices by remember { mutableStateOf<List<KnownBand>?>(null) }
    var denied by remember { mutableStateOf(false) }
    fun find() {
        denied = false
        scope.launch { choices = withContext(Dispatchers.IO) { knownBands(context) } }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) find() else denied = true
    }
    OutlinedButton(onClick = {
        if (Build.VERSION.SDK_INT >= 31 && !context.permitted(Manifest.permission.BLUETOOTH_CONNECT))
            permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        else find()
    }) { Text("Scegli una Band già collegata") }
    choices?.forEach { band ->
        TextButton(onClick = { select(band.address); choices = null }) { Text(band.label) }
    }
    if (denied || choices?.isEmpty() == true)
        Text("Nessuna Band visibile ad Android. Puoi usare l’indirizzo indicato da Gadgetbridge.", style = type.bodyMedium)
}
