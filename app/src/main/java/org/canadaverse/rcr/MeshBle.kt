package org.canadaverse.rcr

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.UUID
import org.canadaverse.rcr.MeshSession.Radio
import org.canadaverse.rcr.MeshSession.State

internal fun meshAllowed(context: Context): Boolean {
    val permission = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT
                     else Manifest.permission.BLUETOOTH
    return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}

private class MeshProfile(service: String, write: String, notify: String, read: String? = null) {
    val serviceId: UUID = UUID.fromString(service)
    val writeId: UUID = UUID.fromString(write)
    val notifyId: UUID = UUID.fromString(notify)
    val readId: UUID? = read?.let { UUID.fromString(it) }
}

private val meshCore = MeshProfile(
    "6e400001-b5a3-f393-e0a9-e50e24dcca9e",
    "6e400002-b5a3-f393-e0a9-e50e24dcca9e",
    "6e400003-b5a3-f393-e0a9-e50e24dcca9e"
)
private val meshtastic = MeshProfile(
    "6ba1b218-15a8-461f-9fa8-5dcae273eafd",
    "f75c76d2-129e-4dad-a1dd-7866124401e7",
    "ed9da18c-a800-4f66-a670-aa7547e34453",
    "2c55e69e-4993-11ed-b878-0242ac120002"
)
private val clientConfig = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

// Permission is checked before connecting and on each callback. All callbacks run
// on this link's main-looper handler, including on API 28. Only one request at a time.
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
internal class MeshBle(
    private val context: Context,
    radio: Radio,
    private val report: (Int, String, Boolean) -> Unit
) : BluetoothGattCallback() {
    private enum class Step { CONNECT, MTU, DISCOVER, SUBSCRIBE, HELLO, IDLE, READ, CLOSED }
    private val handler = Handler(Looper.getMainLooper())
    private val profile = if (radio == Radio.MESHCORE) meshCore else meshtastic
    private val session = MeshSession(radio, object : MeshSession.Observer {
        override fun windowStart(): Long? = RadioTrip.windowStart()

        override fun mesh(window: Long, network: String, id: String, role: String,
                          lat: Double, lon: Double, heard: Long) {
            RadioTrip.mesh(window, network, id, role, lat, lon, heard)
        }
    })
    private var step = Step.CONNECT
    private var link: BluetoothGatt? = null
    private lateinit var control: BluetoothGattCharacteristic
    private lateinit var updates: BluetoothGattCharacteristic
    private var mailbox: BluetoothGattCharacteristic? = null
    private var readAgain = false
    private var setupReads = 0
    private val setupTimeout = Runnable { finish("Setup timed out") }
    private val readTimeout = Runnable { finish("Read timed out") }

    fun start(device: BluetoothDevice) {
        guarded {
            if (device.bondState != BluetoothDevice.BOND_BONDED) {
                finish("Not paired")
                return@guarded
            }
            handler.postDelayed(setupTimeout, 40_000L)
            link = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, handler)
            if (link == null) finish("Connection failed")
        }
    }

    fun stop() = finish("Stopped")

    private fun finish(reason: String) {
        if (step == Step.CLOSED) return
        step = Step.CLOSED
        handler.removeCallbacksAndMessages(null)
        session.stop()
        val old = link
        link = null
        // A bond can disappear or permission can be revoked during disconnect.
        runCatching { old?.disconnect() }
        runCatching { old?.close() }
        report(session.count(), reason, false)
    }

    private inline fun guarded(action: () -> Unit) {
        try {
            if (meshAllowed(context)) action() else finish("Bluetooth permission required")
        } catch (_: SecurityException) {
            finish("Bluetooth permission required")
        } catch (_: IllegalStateException) {
            finish("Bluetooth unavailable")
        } catch (_: IllegalArgumentException) {
            finish("Incompatible radio")
        }
    }

    private inline fun event(gatt: BluetoothGatt, status: Int, action: () -> Unit) {
        if (link !== gatt || step == Step.CLOSED) return
        if (status != BluetoothGatt.GATT_SUCCESS) finish("Bluetooth error") else guarded(action)
    }

    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) =
        event(gatt, status) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) finish("Disconnected")
            else if (newState == BluetoothProfile.STATE_CONNECTED && step == Step.CONNECT) {
                step = Step.MTU
                if (!gatt.requestMtu(512)) finish("MTU unavailable")
            }
        }

    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) = event(gatt, status) {
        if (mtu < 151) return@event finish("MTU too small")
        if (step != Step.MTU) return@event
        step = Step.DISCOVER
        if (!gatt.discoverServices()) finish("Discovery failed")
    }

    override fun onServiceChanged(gatt: BluetoothGatt) = event(gatt, BluetoothGatt.GATT_SUCCESS) {
        finish("Radio service changed")
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = event(gatt, status) {
        if (step != Step.DISCOVER) return@event
        val service = gatt.getService(profile.serviceId) ?: return@event finish("Wrong radio service")
        control = service.getCharacteristic(profile.writeId) ?: return@event finish("Missing control")
        updates = service.getCharacteristic(profile.notifyId) ?: return@event finish("Missing updates")
        profile.readId?.let {
            val input = service.getCharacteristic(it) ?: return@event finish("Missing mailbox")
            if (input.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0)
                return@event finish("Mailbox unavailable")
            mailbox = input
        }
        val descriptor = updates.getDescriptor(clientConfig) ?: return@event finish("No notifications")
        if (updates.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 ||
            !gatt.setCharacteristicNotification(updates, true)) return@event finish("Notifications unavailable")
        step = Step.SUBSCRIBE
        val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeDescriptor(descriptor, enable) == BluetoothStatusCodes.SUCCESS
        } else {
            descriptor.setValue(enable) && gatt.writeDescriptor(descriptor)
        }
        if (!ok) finish("Subscription failed")
    }

    override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) =
        event(gatt, status) {
            if (step != Step.SUBSCRIBE || descriptor.uuid != clientConfig ||
                descriptor.characteristic !== updates) return@event
            if (gatt.device.bondState != BluetoothDevice.BOND_BONDED) return@event finish("Not paired")
            val mode = when {
                control.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 ->
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                control.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 ->
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                else -> return@event finish("Handshake unavailable")
            }
            step = Step.HELLO
            val hello = session.handshake()
            val ok = if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(control, hello, mode) == BluetoothStatusCodes.SUCCESS
            } else {
                control.writeType = mode
                control.setValue(hello) && gatt.writeCharacteristic(control)
            }
            if (!ok) finish("Handshake failed")
        }

    override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                                       status: Int) = event(gatt, status) {
        if (step != Step.HELLO || characteristic !== control) return@event
        step = Step.IDLE
        if (mailbox != null) read(gatt) else publish()
    }

    private fun publish() {
        when (session.state()) {
            State.LISTENING -> {
                handler.removeCallbacks(setupTimeout)
                report(session.count(), "Listening", true)
            }
            State.FULL -> finish("Count limit reached")
            State.UNSUPPORTED -> finish(if (mailbox == null) "Unsupported companion" else "Check default channel or firmware")
            else -> Unit
        }
    }

    override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                                         value: ByteArray) = changed(gatt, characteristic, value)

    override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        if (Build.VERSION.SDK_INT < 33) changed(gatt, characteristic, characteristic.value)
    }

    private fun changed(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray?) =
        event(gatt, BluetoothGatt.GATT_SUCCESS) {
            if (step !in Step.HELLO..Step.READ || characteristic !== updates) return@event
            if (mailbox == null) {
                // SELF_INFO can beat the Android write callback.
                session.receive(value, System.currentTimeMillis() / 1000)
                if (step == Step.IDLE) publish()
            } else if (step == Step.IDLE) {
                read(gatt)
            } else if (step == Step.READ) {
                readAgain = true // a FromNum notification raced the last empty read
            }
        }

    private fun read(gatt: BluetoothGatt) {
        val input = mailbox ?: return
        if (session.state() != State.LISTENING && ++setupReads > 256) {
            finish("Startup queue too large")
            return
        }
        step = Step.READ
        readAgain = false
        handler.postDelayed(readTimeout, 12_000L)
        if (!gatt.readCharacteristic(input)) finish("Read failed")
    }

    override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                                      value: ByteArray, status: Int) = received(gatt, characteristic, value, status)

    override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
        if (Build.VERSION.SDK_INT < 33) received(gatt, characteristic, characteristic.value, status)
    }

    private fun received(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                         value: ByteArray?, status: Int) = event(gatt, status) {
        if (step != Step.READ || characteristic !== mailbox) return@event
        handler.removeCallbacks(readTimeout)
        if (value == null) return@event finish("Empty read error")
        step = Step.IDLE
        session.receive(value, System.currentTimeMillis() / 1000)
        publish()
        if (step != Step.IDLE) return@event
        if (value.isNotEmpty() || readAgain) {
            read(gatt)
        } else if (session.state() == State.STARTING) {
            // Some radios take a moment to prepare their first config response.
            handler.postDelayed({
                event(gatt, BluetoothGatt.GATT_SUCCESS) {
                    if (step == Step.IDLE && session.state() == State.STARTING) read(gatt)
                }
            }, 250L)
        }
    }
}
