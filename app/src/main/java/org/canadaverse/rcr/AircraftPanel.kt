package org.canadaverse.rcr

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.canadaverse.rcr.AircraftReceiver.Phase

@Composable
fun AircraftPanel() {
    val status by AircraftReceiver.status.collectAsStateWithLifecycle()
    val count by AircraftReceiver.count.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var request by remember { mutableStateOf<Pair<Long, Intent>?>(null) }
    var export by remember { mutableStateOf<List<AircraftReport>?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val idle = status.phase == Phase.IDLE

    // A fresh result registration per tap prevents late USB approvals reviving a stopped run.
    DisposableEffect(Unit) {
        onDispose { request?.let { AircraftReceiver.cancelRequest(it.first) } }
    }
    val pending = request
    if (pending != null && status.phase == Phase.PERMISSION) key(pending.first) {
        val driver = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
            AircraftReceiver.driverResult(pending.first, result.resultCode == Activity.RESULT_OK)
            request = null
        }
        LaunchedEffect(pending.first) {
            if (AircraftReceiver.awaitingDriver) {
                try {
                    driver.launch(pending.second)
                } catch (_: ActivityNotFoundException) {
                    AircraftReceiver.driverResult(pending.first, false, "Install the RTL-SDR driver")
                } catch (_: SecurityException) {
                    AircraftReceiver.driverResult(pending.first, false, "Driver launch blocked")
                }
            }
        }
    }

    val save = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        val rows = export
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null || rows == null) {
            export = null
        } else {
            note = "Saving SBS-1"
            scope.launch {
                note = withContext(Dispatchers.IO) { saveAircraft(resolver, uri, rows) }
                export = null
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        val tint = when {
            status.warning -> Warning
            status.phase == Phase.RECEIVING -> Lime
            else -> Cyan
        }
        val details = listOfNotNull(
            status.message, "$count aircraft", "${status.reports} reports",
            if (status.phase == Phase.RECEIVING) {
                if (status.wdgEligible) "WDG positions enabled" else "Local only"
            } else null,
            if (idle && status.rows.toLong() < status.reports) "Last ${status.rows} saved in memory" else null
        )
        Item(R.drawable.ic_radiotower, "ADS-B / 1090 MHz", details.joinToString("  /  "), tint)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (idle) {
                Action("Start ADS-B", R.drawable.ic_play, Modifier.weight(1f), enabled = export == null) {
                    if (export == null) AircraftReceiver.request()?.let {
                        note = null
                        request = it
                    }
                }
                if (status.rows > 0) {
                    Action("Save SBS-1", R.drawable.ic_database, Modifier.weight(1f), enabled = export == null) {
                        if (export != null || AircraftReceiver.status.value.phase != Phase.IDLE) return@Action
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "text/csv"
                            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                            putExtra(Intent.EXTRA_TITLE, "RCR-ADS-B-${System.currentTimeMillis()}.csv")
                        }
                        note = null
                        export = AircraftReceiver.rows()
                        try {
                            save.launch(intent)
                        } catch (_: ActivityNotFoundException) {
                            export = null
                            note = "Local file picker unavailable"
                        } catch (_: SecurityException) {
                            export = null
                            note = "Local file picker blocked"
                        }
                    }
                }
            } else {
                Action("Stop ADS-B", R.drawable.ic_square, Modifier.weight(1f), enabled = status.phase != Phase.STOPPING) {
                    AircraftReceiver.stop()
                }
            }
        }
        note?.let { V(6); Txt(it, 13, Muted, lines = 2) }
        V()
    }
}

private fun saveAircraft(resolver: ContentResolver, uri: Uri, rows: List<AircraftReport>): String {
    // EXTRA_LOCAL_ONLY is a picker hint. Never send observations to third-party providers.
    if (uri.scheme != ContentResolver.SCHEME_CONTENT ||
        (uri.authority != "com.android.externalstorage.documents" &&
            uri.authority != "com.android.providers.downloads.documents")) {
        return "Choose local device storage or Downloads"
    }
    return try {
        val output = resolver.openOutputStream(uri, "wt") ?: return "Could not open the local file"
        output.bufferedWriter(Charsets.US_ASCII).use { writer ->
            for (row in rows) row.writeSbs(writer)
        }
        "Saved ${rows.size} reports locally"
    } catch (_: IOException) {
        "Local save failed"
    } catch (_: SecurityException) {
        "Local file access denied"
    } catch (_: IllegalArgumentException) {
        "Unsupported local destination"
    }
}
