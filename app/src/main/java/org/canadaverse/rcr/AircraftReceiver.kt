package org.canadaverse.rcr

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Process-local receiver. Only a user-initiated, successful driver result can start I/O. */
object AircraftReceiver {
    internal enum class Phase { IDLE, PERMISSION, CONNECTING, RECEIVING, STOPPING }
    internal data class Status(
        val phase: Phase = Phase.IDLE,
        val message: String = "USB RTL-SDR",
        val reports: Long = 0,
        val rows: Int = 0,
        val warning: Boolean = false,
        val wdgEligible: Boolean = false
    )

    private class Session(val id: Long, val port: Int) {
        @Volatile var stopped = false
        var socket: Socket? = null
    }

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val random = SecureRandom()
    private val total = MutableStateFlow(0)
    private val state = MutableStateFlow(Status())
    private var active: Session? = null
    private var retained: List<AircraftReport> = emptyList()

    val count: StateFlow<Int> = total.asStateFlow()
    val awaitingDriver: Boolean get() = state.value.phase == Phase.PERMISSION
    internal val status = state.asStateFlow()

    @Synchronized
    internal fun request(): Pair<Long, Intent>? {
        if (active != null) return null
        val session = Session(random.nextLong(), 49152 + random.nextInt(16384))
        val uri = Uri.parse("iqsrc://-a 127.0.0.1 -p ${session.port} -s ${AircraftIq.SAMPLE_RATE} -f ${AircraftIq.FREQUENCY}")
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .setClassName("marto.rtl_tcp_andro", "com.sdrtouch.rtlsdr.DeviceOpenActivity")
        active = session
        state.value = state.value.copy(phase = Phase.PERMISSION, message = "Waiting for USB approval", warning = false)
        return session.id to intent
    }

    @Synchronized
    internal fun driverResult(id: Long, approved: Boolean, error: String = "USB unavailable or access cancelled") {
        val session = active ?: return
        if (id != session.id || !awaitingDriver) return
        if (!approved) {
            active = null
            state.value = state.value.copy(phase = Phase.IDLE, message = error, warning = true)
            return
        }
        state.value = state.value.copy(phase = Phase.CONNECTING, message = "Connecting to driver")
        io.launch { receive(session) }
    }

    @Synchronized
    internal fun cancelRequest(id: Long) {
        if (active?.id == id && awaitingDriver) stop()
    }

    @Synchronized
    fun stop() {
        val session = active ?: return
        if (session.stopped) return
        session.stopped = true
        if (awaitingDriver) {
            active = null
            state.value = state.value.copy(phase = Phase.IDLE, message = "Stopped")
            return
        }
        state.value = state.value.copy(phase = Phase.STOPPING, message = "Stopping")
        // Coroutine cancellation alone cannot interrupt a blocking socket read.
        session.socket?.let { socket ->
            io.launch {
                try { socket.close() } catch (_: IOException) { /* also closed by use */ }
            }
        }
    }

    @Synchronized
    internal fun rows(): List<AircraftReport> = retained

    private fun receive(session: Session) {
        var result = "Driver disconnected"
        var started = false
        val live = AircraftLive(
            { if (session.stopped) null else RadioTrip.windowStart() },
            { window, report -> if (!session.stopped) RadioTrip.aircraft(window, report) }
        )
        val decoder = AircraftDecoder(live)
        try {
            Socket(Proxy.NO_PROXY).use { socket ->
                synchronized(this) {
                    if (session.stopped) return
                    session.socket = socket
                }
                val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
                socket.connect(InetSocketAddress(loopback, session.port), 2000)
                socket.soTimeout = 4000
                var nextUpdate = 0L
                var wdgEligible = false
                AircraftIq(decoder).receive(
                    socket.getInputStream(), { session.stopped },
                    SystemClock::elapsedRealtime, System::currentTimeMillis
                ) publish@{ now ->
                    if (!started || now >= nextUpdate || total.value != decoder.count()) {
                        if (!started || now >= nextUpdate) {
                            wdgEligible = live.eligible(System.currentTimeMillis())
                            nextUpdate = now + 500L
                        }
                        synchronized(this) {
                            if (session.stopped) return@publish
                            if (!started) retained = emptyList()
                            started = true
                            total.value = decoder.count()
                            state.value = Status(Phase.RECEIVING, "Receiving", decoder.reports(), wdgEligible = wdgEligible)
                        }
                    }
                }
            }
        } catch (_: ProtocolException) {
            result = "Invalid RTL-SDR stream"
        } catch (_: SocketTimeoutException) {
            result = "Driver timed out"
        } catch (_: IOException) {
            result = if (started) "Driver disconnected" else "No stream from driver"
        } catch (_: SecurityException) {
            result = "Local driver connection blocked"
        } finally {
            synchronized(this) {
                session.socket = null
                if (started) {
                    retained = decoder.snapshot()
                    total.value = decoder.count()
                }
                active = null
                state.value = Status(
                    message = if (session.stopped) "Stopped" else result,
                    reports = if (started) decoder.reports() else state.value.reports,
                    rows = retained.size,
                    warning = !session.stopped
                )
            }
        }
    }
}
