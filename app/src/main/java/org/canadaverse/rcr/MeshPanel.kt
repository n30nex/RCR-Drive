package org.canadaverse.rcr

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.canadaverse.rcr.MeshSession.Radio

private val Radio.title get() = if (this == Radio.MESHCORE) "MeshCore" else "Meshtastic"
private class MeshChoice(val device: BluetoothDevice, val label: String)

@SuppressLint("MissingPermission")
private fun pairedRadios(context: Context): List<MeshChoice>? {
    if (!meshAllowed(context)) return null
    return try {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        if (!adapter.isEnabled) return null
        adapter.bondedDevices.asSequence()
            .filter { it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC && it.bondState == BluetoothDevice.BOND_BONDED }
            .take(64)
            .mapNotNull { device ->
                val name = device.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                MeshChoice(device, name.take(64))
            }
            .toList().sortedBy { it.label }
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalStateException) {
        null
    }
}

@Composable
fun MeshPanel() {
    val context = LocalContext.current
    val view by MeshReceiver.view.collectAsStateWithLifecycle()
    val total by MeshReceiver.count.collectAsStateWithLifecycle()
    val generation = view.generation
    var picker by remember(generation) { mutableStateOf<List<MeshChoice>?>(null) }
    var notice by remember(generation) { mutableStateOf<String?>(null) }
    var requested by remember { mutableStateOf<Long?>(null) }

    fun choose() {
        val paired = pairedRadios(context)
        notice = when {
            paired == null -> "Bluetooth unavailable"
            paired.isEmpty() -> "No paired BLE devices"
            else -> null
        }
        picker = paired?.takeIf { it.isNotEmpty() }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (requested == MeshReceiver.view.value.generation) {
            if (granted) choose() else notice = "Nearby devices permission denied"
        }
        requested = null
    }
    val summary = view.readings.entries.joinToString("\n") { (radio, reading) ->
        "${radio.title}: ${reading.status} (${reading.count})"
    }
    val detail = notice ?: summary.ifEmpty { "MeshCore or Meshtastic" }
    val title = if (view.readings.isEmpty()) "Mesh receivers" else "Public nodes: $total"
    if (view.active) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Item(R.drawable.ic_bluetooth, title, detail, Lime) }
            Tool(R.drawable.ic_square, "Stop mesh receivers", Danger, Tile, 48) { MeshReceiver.stop() }
        }
    } else {
        Item(R.drawable.ic_bluetooth, title, detail, Cyan) {
            if (Build.VERSION.SDK_INT >= 31 && !meshAllowed(context)) {
                requested = generation
                permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
            } else choose()
        }
    }

    picker?.let { paired ->
        MeshPicker(paired, dismiss = { picker = null }) { choices ->
            picker = null
            if (meshAllowed(context)) MeshReceiver.start(context, choices, generation)
            else notice = "Nearby devices permission required"
        }
    }
}

@Composable
private fun MeshPicker(
    paired: List<MeshChoice>,
    dismiss: () -> Unit,
    start: (Map<Radio, BluetoothDevice>) -> Unit
) {
    var protocol by remember { mutableStateOf(Radio.MESHCORE) }
    var selection by remember { mutableStateOf(emptyMap<Radio, MeshChoice>()) }
    Dialog(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().background(Panel, Curve).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("Paired radios", 18, White, true, Modifier.weight(1f))
                Tool(R.drawable.ic_x, "Close", Muted, size = 48, onTap = dismiss)
            }
            Segments(Radio.values().map { it.title to 0 }, protocol.ordinal) { protocol = Radio.values()[it] }
            Txt("Local counts. Public positions go to WDG only on opted-in GPS drives.", 13, Muted, lines = 4)
            if (protocol == Radio.MESHTASTIC || Radio.MESHTASTIC in selection) {
                Txt("Meshtastic uses the shared inbox. Queued messages may be consumed.", 13, Warning, lines = 4)
            }
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 270.dp)) {
                items(paired) { choice ->
                    val owner = selection.entries.firstOrNull { it.value === choice }?.key
                    val ambiguous = paired.count { it.label == choice.label } > 1
                    if (ambiguous) {
                        Item(R.drawable.ic_circlealert, choice.label, "Duplicate Bluetooth name", Warning)
                    } else {
                        Item(if (owner == null) R.drawable.ic_radio else R.drawable.ic_circlecheck,
                            choice.label, owner?.title.orEmpty(), if (owner == null) Muted else Lime) {
                            selection = if (owner == protocol) selection - protocol
                            else selection.filterValues { it !== choice } + (protocol to choice)
                        }
                    }
                }
            }
            Action("Start listening", R.drawable.ic_bluetooth, Modifier.fillMaxWidth(), true,
                enabled = selection.isNotEmpty()) { start(selection.mapValues { it.value.device }) }
        }
    }
}
