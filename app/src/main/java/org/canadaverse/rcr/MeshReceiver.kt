package org.canadaverse.rcr

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.canadaverse.rcr.MeshSession.Radio

internal data class MeshReading(val count: Int, val status: String, val active: Boolean)

internal data class MeshView(val generation: Long = 0, val readings: Map<Radio, MeshReading> = emptyMap()) {
    val active get() = readings.values.any { it.active }
}

object MeshReceiver {
    private val total = MutableStateFlow(0)
    val count: StateFlow<Int> = total.asStateFlow()
    private val display = MutableStateFlow(MeshView())
    internal val view = display.asStateFlow()
    private val links = mutableMapOf<Radio, MeshBle>()

    // Called only by the paired-device dialog's explicit start action.
    internal fun start(context: Context, choices: Map<Radio, BluetoothDevice>, generation: Long) {
        if (display.value.active || generation != display.value.generation || choices.isEmpty()
            || choices.values.toSet().size != choices.size || !meshAllowed(context)) return
        val next = generation + 1
        total.value = 0
        display.value = MeshView(next, choices.mapValues { MeshReading(0, "Connecting", true) })
        choices.forEach { (radio, device) ->
            val connection = MeshBle(context.applicationContext, radio) { n, status, active ->
                val current = display.value
                if (current.generation == next) {
                    if (!active) links.remove(radio)
                    val reading = MeshReading(n, status, active)
                    if (current.readings[radio] != reading) {
                        val updated = current.readings + (radio to reading)
                        total.value = updated.values.sumOf { it.count }
                        display.value = current.copy(readings = updated)
                    }
                }
            }
            links[radio] = connection
            connection.start(device)
        }
    }

    fun stop() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { stop() }
            return
        }
        val current = display.value
        display.value = MeshView(current.generation + 1, current.readings.mapValues { (_, reading) ->
            if (reading.active) reading.copy(status = "Stopped", active = false) else reading
        })
        links.values.forEach { it.stop() }
        links.clear()
        // Only counts and non-identifying status labels survive until the next explicit start.
    }
}
