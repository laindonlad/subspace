package club.laindon.mesh.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import club.laindon.mesh.util.MeshLog
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * How a PC hub finds this phone with no pairing: the phone broadcasts the Subspace service UUID
 * over Bluetooth Low Energy, and the PC connects to it when it hears one.
 *
 * As with [BluetoothSppTransport], the phone only answers. It never scans and never dials, which
 * keeps the work on the mains-powered end and means there is no tiebreak over who called whom.
 *
 * The service has two characteristics, one per direction. Bytes written to or notified from them
 * are simply the stream: GATT keeps them in order and loses none, so [StreamFraming] on top works
 * exactly as it does over a socket. A link begins when the PC subscribes to [FROM_PHONE], and not
 * before, because until then anything we said would go nowhere.
 *
 * Nothing here is encrypted at the Bluetooth level, for the same reason the RFCOMM socket is not:
 * asking for it would bring back the pairing prompt, and mail is sealed and signed already.
 */
class BleGattTransport(context: Context) : StreamTransport("Bluetooth LE") {

    private val app = context.applicationContext
    private val manager = app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = manager?.adapter

    /** Everything that starts or stops the radio happens here, so nothing races. */
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var running = false

    @Volatile
    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var said = ""

    /** Device address -> the live link, and the packet size agreed for it. */
    private val links = ConcurrentHashMap<String, Link>()
    private val mtus = ConcurrentHashMap<String, Int>()
    private val counter = AtomicInteger()

    private inner class Link(val device: BluetoothDevice, val peerId: String) {
        val input = QueueInputStream()
        private val sent = Semaphore(0)

        @Volatile
        private var status = BluetoothGatt.GATT_SUCCESS

        @Volatile
        private var closed = false

        fun onSent(result: Int) {
            status = result
            sent.release()
        }

        /** One notification at a time: Android drops a second before the first is confirmed sent. */
        val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                val room = ((mtus[device.address] ?: DEFAULT_MTU) - ATT_HEADER).coerceIn(20, MAX_VALUE)
                var at = offset
                val end = offset + length
                while (at < end) {
                    if (closed) throw IOException("link closed")
                    val next = minOf(at + room, end)
                    if (!notify(device, buffer.copyOfRange(at, next))) {
                        throw IOException("the phone refused to send")
                    }
                    if (!sent.tryAcquire(SEND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        throw IOException("sending timed out")
                    }
                    if (closed || status != BluetoothGatt.GATT_SUCCESS) throw IOException("link closed")
                    at = next
                }
            }
        }

        fun close(hangUp: Boolean) {
            if (closed) return
            closed = true
            links.remove(device.address, this)
            input.close()
            sent.release() // a writer waiting on a confirmation that will never come
            // Not at once: "done" is the last thing said, and cutting the radio could lose it. The
            // PC normally hangs up first, on hearing it.
            if (hangUp) main.postDelayed({ cancel(device) }, LINGER_MS)
        }
    }

    // ---- starting and stopping -----------------------------------------

    private val radioChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> bringUp()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    tearDown()
                    say("Bluetooth is off — a PC hub cannot find this phone until it is on")
                }
            }
        }
    }

    override fun onStart() {
        if (adapter == null || !app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            status("This phone has no Bluetooth LE, so a PC hub has to be paired to reach it")
            return
        }
        running = true
        // Not exported: the Bluetooth state broadcast comes from the system, which is exempt.
        ContextCompat.registerReceiver(
            app, radioChanged, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        main.post { bringUp() }
    }

    override fun onStop() {
        if (!running) return
        running = false
        main.removeCallbacksAndMessages(null)
        runCatching { app.unregisterReceiver(radioChanged) }
        tearDown()
    }

    /** Safe to call again at any time: it does nothing when already up. */
    @SuppressLint("MissingPermission") // checked just below
    private fun bringUp() {
        if (!running || server != null) return
        val adapter = this.adapter ?: return
        if (!permitted()) {
            say("Waiting for the Bluetooth permission")
            retry()
            return
        }
        if (!adapter.isEnabled) {
            say("Bluetooth is off — a PC hub cannot find this phone until it is on")
            return // radioChanged brings us back
        }
        try {
            val opened = manager?.openGattServer(app, serverCallback)
            if (opened == null) {
                say("Could not open the Bluetooth LE service")
                retry()
                return
            }
            server = opened
            if (!opened.addService(service())) fail("Could not add the Bluetooth LE service")
            // Advertising starts from onServiceAdded: a PC that connects sooner finds nothing.
        } catch (e: Exception) {
            MeshLog.w(TAG, "bringing up BLE failed", e)
            fail("Bluetooth LE failed: " + e.message)
        }
    }

    private fun service(): BluetoothGattService {
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                TO_PHONE,
                BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE,
            )
        )
        val out = BluetoothGattCharacteristic(
            FROM_PHONE,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        out.addDescriptor(
            BluetoothGattDescriptor(
                SUBSCRIBE,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            )
        )
        service.addCharacteristic(out)
        return service
    }

    @SuppressLint("MissingPermission")
    private fun advertise() {
        if (!running || server == null) return
        val leAdvertiser = runCatching { adapter?.bluetoothLeAdvertiser }.getOrNull()
        if (leAdvertiser == null) {
            say("This phone cannot broadcast, so a PC hub has to be paired to reach it")
            return
        }
        advertiser = leAdvertiser
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER) // about one a second
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)   // range is the scarce thing
            .setConnectable(true)
            .setTimeout(0)
            .build()
        // No name: it would not fit beside a 128-bit UUID, and it is nobody's business anyway.
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE))
            .build()
        try {
            leAdvertiser.startAdvertising(settings, data, advertiseCallback)
        } catch (e: Exception) {
            fail("Could not broadcast: " + e.message)
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            main.post { if (running) say("Broadcasting to PC hubs, no pairing needed") }
        }

        override fun onStartFailure(errorCode: Int) {
            main.post {
                when (errorCode) {
                    ADVERTISE_FAILED_ALREADY_STARTED -> Unit
                    ADVERTISE_FAILED_FEATURE_UNSUPPORTED ->
                        say("This phone cannot broadcast, so a PC hub has to be paired to reach it")
                    ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ->
                        fail("Could not broadcast: other apps are using every Bluetooth slot")
                    else -> fail("Could not broadcast (error $errorCode)")
                }
            }
        }
    }

    private fun fail(message: String) {
        say(message)
        tearDown()
        retry()
    }

    private fun retry() {
        if (!running) return
        main.removeCallbacks(bringUpAgain)
        main.postDelayed(bringUpAgain, RETRY_MS)
    }

    private val bringUpAgain = Runnable { bringUp() }

    @SuppressLint("MissingPermission")
    private fun tearDown() {
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
        advertiser = null
        links.values.toList().forEach { it.close(hangUp = false) }
        mtus.clear()
        runCatching { server?.close() }
        server = null
    }

    private fun permitted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return listOf(
            android.Manifest.permission.BLUETOOTH_ADVERTISE,
            android.Manifest.permission.BLUETOOTH_CONNECT,
        ).all { ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun say(message: String) {
        if (message == said) return
        said = message
        status(message)
    }

    // ---- talking to a PC ------------------------------------------------

    private val serverCallback = object : BluetoothGattServerCallback() {

        override fun onServiceAdded(result: Int, service: BluetoothGattService) {
            main.post {
                if (result == BluetoothGatt.GATT_SUCCESS) advertise()
                else fail("Could not add the Bluetooth LE service ($result)")
            }
        }

        // This also reports every other BLE connection on the phone, Nearby's and a watch's
        // included. Only a device that subscribes is ours.
        override fun onConnectionStateChange(device: BluetoothDevice, result: Int, newState: Int) {
            if (newState != BluetoothProfile.STATE_DISCONNECTED) return
            mtus.remove(device.address)
            links[device.address]?.close(hangUp = false)
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            mtus[device.address] = mtu
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            val on = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            val off = value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
            val known = descriptor.uuid == SUBSCRIBE && (on || off) && !preparedWrite
            val accepted = known && (off || links.size < MAX_LINKS || links.containsKey(device.address))
            if (responseNeeded) {
                reply(device, requestId, if (accepted) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, value)
            }
            if (!accepted) return
            links[device.address]?.close(hangUp = false) // a PC that came back before we noticed it go
            if (on) open(device)
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor,
        ) {
            val value = if (links.containsKey(device.address)) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            }
            reply(device, requestId, BluetoothGatt.GATT_SUCCESS, value)
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            val link = links[device.address]
            // The PC never sends more than fits in one packet, so a prepared write is not from it.
            val taken = link != null && characteristic.uuid == TO_PHONE && !preparedWrite &&
                link.input.offer(value)
            if (responseNeeded) {
                reply(device, requestId, if (taken) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, null)
            }
            if (!taken) link?.close(hangUp = true)
        }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
            reply(device, requestId, BluetoothGatt.GATT_FAILURE, null)
        }

        override fun onNotificationSent(device: BluetoothDevice, result: Int) {
            links[device.address]?.onSent(result)
        }
    }

    private fun open(device: BluetoothDevice) {
        val peerId = device.address + "#" + counter.incrementAndGet()
        val link = Link(device, peerId)
        links[device.address] = link
        MeshLog.i(TAG, "PC connected: $peerId")
        val worker = Thread({
            // Whoever called: a PC hub, or a phone with no Play services. Shown until it fades.
            val key = "answered " + device.address
            runLink(
                peerId, link.input, link.output,
                onAdvert = { Heard.heard(key, "Bluetooth LE", it, "linked", fades = true) },
            ) { link.close(hangUp = true) }
            Heard.state(key, "met")
        }, "subspace-ble-$peerId")
        worker.isDaemon = true
        worker.start()
    }

    @SuppressLint("MissingPermission")
    private fun reply(device: BluetoothDevice, requestId: Int, result: Int, value: ByteArray?) {
        runCatching { server?.sendResponse(device, requestId, result, 0, value) }
    }

    @SuppressLint("MissingPermission")
    private fun cancel(device: BluetoothDevice) {
        if (links.containsKey(device.address)) return // it has already called back
        runCatching { server?.cancelConnection(device) }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION") // the value-carrying overload is API 33
    private fun notify(device: BluetoothDevice, value: ByteArray): Boolean = synchronized(notifyLock) {
        val server = this.server ?: return false
        val characteristic = server.getService(SERVICE)?.getCharacteristic(FROM_PHONE) ?: return false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                server.notifyCharacteristicChanged(device, characteristic, false, value) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                characteristic.value = value
                server.notifyCharacteristicChanged(device, characteristic, false)
            }
        } catch (e: Exception) {
            MeshLog.d(TAG, "notify failed: " + e.message)
            false
        }
    }

    private val notifyLock = Any()

    companion object {
        private const val TAG = "BleGatt"

        /** The same three as `SubspaceBle.cs` on the PC. Change one end and they never meet. */
        val SERVICE: UUID = UUID.fromString("7a3f0b53-5c41-4e8d-9b6a-1d2e3f4a5b6c")
        val TO_PHONE: UUID = UUID.fromString("7a3f0b54-5c41-4e8d-9b6a-1d2e3f4a5b6c")
        val FROM_PHONE: UUID = UUID.fromString("7a3f0b55-5c41-4e8d-9b6a-1d2e3f4a5b6c")

        /** The standard "tell me when this changes" descriptor. */
        private val SUBSCRIBE: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val DEFAULT_MTU = 23
        private const val ATT_HEADER = 3
        private const val MAX_VALUE = 512

        /** Every link is a thread, and anyone in range can ask for one. */
        private const val MAX_LINKS = 4

        private const val SEND_TIMEOUT_MS = 20_000L
        private const val LINGER_MS = 2_000L
        private const val RETRY_MS = 15_000L
    }
}
