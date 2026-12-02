package club.laindon.mesh.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The calling half of the BLE link, on a phone or tablet instead of a PC.
 *
 * Everywhere else on Android the dialling is Nearby's job and this device only answers — see
 * [BleGattTransport], and the reason in the architecture notes: the mains-powered end should do
 * the work. But Nearby is Google Play services, and on an Amazon Fire tablet or a de-Googled ROM
 * there is none, so without this such a device can be collected by a PC hub and can reach nothing
 * else. It takes the PC's role instead: scan for the Subspace service and call every device
 * heard. `WindowsBleTransport` is the same transport against a WinRT radio, and the two are worth
 * reading together.
 *
 * Two consequences to remember:
 *
 *  - **It can only call a device that advertises**, which on a phone means one with "Answer a PC
 *    hub" switched on. That is the default, but someone who turns it off is invisible here.
 *  - **Two devices that both call can link twice at once**, once in each direction, because
 *    neither knows who the other is until the signed hello and a BLE address tells nobody
 *    anything. Records dedupe by id, so the cost is a repeated exchange and a copy or two of
 *    `shares`, the same as a dropped link already costs. The cooldown keeps it rare.
 */
class BleCallerTransport(context: Context) : StreamTransport("Bluetooth LE caller") {

    private val app = context.applicationContext
    private val manager = app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = manager?.adapter

    /** Starting and stopping the scan happens here, so nothing races. */
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var running = false
    private var scanning = false
    private var said = ""

    private val cooldown = PeerCooldown()
    private val counter = AtomicInteger()

    /** Device address -> the link being opened or running. */
    private val links = ConcurrentHashMap<String, Link>()

    // ---- starting and stopping -----------------------------------------

    override fun onStart() {
        if (adapter == null || !app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            status("This device has no Bluetooth LE, so it cannot call other phones")
            return
        }
        running = true
        // Not exported: the Bluetooth state broadcast comes from the system, which is exempt.
        ContextCompat.registerReceiver(
            app, radioChanged, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        main.post { startScan() }
    }

    override fun onStop() {
        if (!running) return
        running = false
        main.removeCallbacksAndMessages(null)
        runCatching { app.unregisterReceiver(radioChanged) }
        stopScan()
        links.values.toList().forEach { it.hangUp("transport stopped") }
        Heard.clear(VIA)
        cooldown.clear()
    }

    /** Something has just been written: call whoever is heard next without waiting out a cooldown. */
    override fun wake() = cooldown.clear()

    private val radioChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> {
                    said = ""
                    startScan()
                }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    scanning = false
                    links.values.toList().forEach { it.ended("Bluetooth went off") }
                    say("Bluetooth is off — no other phone can be reached until it is on")
                }
            }
        }
    }

    @SuppressLint("MissingPermission") // checked just below
    private fun startScan() {
        if (!running || scanning) return
        val adapter = this.adapter ?: return
        if (!permitted()) {
            say(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "Waiting for the Bluetooth permission"
                else "Waiting for the location permission, which Android needs to find other phones"
            )
            retry()
            return
        }
        if (!adapter.isEnabled) {
            say("Bluetooth is off — no other phone can be reached until it is on")
            return // radioChanged brings us back
        }
        val scanner = runCatching { adapter.bluetoothLeScanner }.getOrNull()
        if (scanner == null) {
            say("This device cannot scan, so it cannot call other phones")
            retry()
            return
        }
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(BleGattTransport.SERVICE)).build()
        )
        // Low power: about half a second of listening every five. A phone advertises once a
        // second, so it is heard within a window or two, and this radio may be on a battery all
        // day. The filter is what lets the scan keep running with the screen off.
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()
        try {
            scanner.startScan(filters, settings, scanCallback)
            scanning = true
            say("Listening for phones to call, no pairing needed")
        } catch (e: Exception) {
            MeshLog.w(name, "startScan failed", e)
            say("Could not scan, will keep trying: " + e.message)
            retry()
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        scanning = false
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    /**
     * Android allows only five scan starts in thirty seconds and silently ignores the sixth, so
     * every retry here waits well clear of that.
     */
    private fun retry() {
        if (!running) return
        main.removeCallbacks(scanAgain)
        main.postDelayed(scanAgain, RETRY_MS)
    }

    private val scanAgain = Runnable { startScan() }

    private fun permitted(): Boolean {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                android.Manifest.permission.BLUETOOTH_SCAN,
                android.Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            // Before Android 12 a BLE scan counted as finding out where the phone is, so it needs
            // the location permission — and location switched on — to report anything at all.
            listOf(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return needed.all { ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun say(message: String) {
        if (message == said) return
        said = message
        status(message)
    }

    // ---- hearing and calling --------------------------------------------

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            consider(result.device)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { consider(it.device) }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                scanning = false
                if (errorCode == SCAN_FAILED_ALREADY_STARTED) {
                    scanning = true
                    return@post
                }
                say("Could not scan (error $errorCode), will keep trying")
                retry()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun consider(device: BluetoothDevice) {
        if (!running) return
        val address = device.address ?: return
        // Its name is not in a BLE advert; it comes as the first frame once a link is open.
        Heard.heard(address, VIA, fades = true)
        if (links.size >= MAX_LINKS) return
        if (links.containsKey(address) || !cooldown.ready(address)) return
        // Taking the slot before the cooldown is noted, so two sightings in the same instant
        // cannot both start a link to the same device.
        val link = Link(device, counter.incrementAndGet())
        if (links.putIfAbsent(address, link) != null) return
        cooldown.note(address)
        val worker = Thread({ openLink(link) }, "subspace-ble-call-" + link.id)
        worker.isDaemon = true
        worker.start()
    }

    @SuppressLint("MissingPermission")
    private fun openLink(link: Link) {
        val address = link.device.address
        try {
            MeshLog.d(name, "calling $address")
            Heard.state(address, "calling")
            val gatt = link.device.connectGatt(app, false, link.callback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) {
                link.ended("could not open a link")
                return
            }
            link.gatt = gatt
            // Ready means subscribed: until the notifications are on, anything we said would be
            // lost. Everything up to that point happens in the GATT callbacks.
            if (!link.ready.await(OPEN_TIMEOUT_MS, TimeUnit.MILLISECONDS)) link.ended("no answer")
            if (link.reason == null) {
                // The id is per meeting: an address can come back while an old link is closing.
                runLink(
                    "$address#${link.id}", link.input, link.output,
                    onAdvert = { Heard.state(address, "linked", it) },
                ) { link.hangUp("finished") }
            }
        } catch (e: Exception) {
            link.ended(e.message ?: "failed")
        } finally {
            links.remove(address, link)
            link.shutDown()
            MeshLog.d(name, "$address: " + (link.reason ?: "finished"))
            Heard.state(address, link.reason?.takeIf { it != "finished" }?.let { "could not link: $it" } ?: "met")
        }
    }

    // ---- one link --------------------------------------------------------

    private inner class Link(val device: BluetoothDevice, val id: Int) {

        val input = QueueInputStream()
        val ready = CountDownLatch(1)
        private val written = Semaphore(0)

        @Volatile
        var gatt: BluetoothGatt? = null

        @Volatile
        private var mtu = DEFAULT_MTU

        @Volatile
        private var out: BluetoothGattCharacteristic? = null

        /** Why this ended. Null while it has not. */
        @Volatile
        var reason: String? = null
            private set

        /** Each write waits to be acknowledged, so hanging up afterwards loses nothing. */
        val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                val room = (mtu - ATT_HEADER).coerceIn(20, MAX_VALUE)
                var at = offset
                val end = offset + length
                while (at < end) {
                    reason?.let { throw IOException(it) }
                    val next = minOf(at + room, end)
                    if (!send(buffer.copyOfRange(at, next))) throw IOException("the radio refused to send")
                    if (!written.tryAcquire(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        throw IOException("sending timed out")
                    }
                    reason?.let { throw IOException(it) }
                    at = next
                }
            }
        }

        @SuppressLint("MissingPermission") // permitted() is checked before anything is called
        @Suppress("DEPRECATION") // the value-carrying overload is API 33
        private fun send(value: ByteArray): Boolean {
            val gatt = this.gatt ?: return false
            val characteristic = out ?: return false
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeCharacteristic(
                        characteristic, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
                    ) == BluetoothStatusCodes.SUCCESS
                } else {
                    characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    characteristic.value = value
                    gatt.writeCharacteristic(characteristic)
                }
            } catch (e: Exception) {
                MeshLog.d(name, "write failed: " + e.message)
                false
            }
        }

        @Synchronized
        fun ended(why: String) {
            if (reason != null) return
            reason = why
            ready.countDown()
            input.close()
            written.release() // a writer waiting for an acknowledgement that will never come
        }

        /**
         * End the link and drop the radio. Nothing is lost by doing it at once: every write above
         * waits to be acknowledged before it returns, so by the time the sync engine hangs up, the
         * other end has already taken the last of it — which is how the PC hangs up too.
         */
        fun hangUp(why: String) {
            ended(why)
            shutDown()
        }

        @SuppressLint("MissingPermission")
        fun shutDown() {
            val open = gatt ?: return
            gatt = null
            runCatching { open.disconnect() }
            runCatching { open.close() }
        }

        val callback = object : BluetoothGattCallback() {

            @SuppressLint("MissingPermission")
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    // A bigger packet is worth asking for: 23 bytes a notification would make a
                    // 16 KB message hundreds of round trips. Discovery waits for the answer.
                    if (!runCatching { gatt.requestMtu(WANTED_MTU) }.getOrDefault(false)) {
                        discover(gatt)
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    ended(
                        if (status == BluetoothGatt.GATT_SUCCESS) "hung up"
                        else "link failed ($status)"
                    )
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, size: Int, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) mtu = size
                discover(gatt)
            }

            @SuppressLint("MissingPermission")
            private fun discover(gatt: BluetoothGatt) {
                if (!runCatching { gatt.discoverServices() }.getOrDefault(false)) {
                    ended("could not read the service")
                }
            }

            @SuppressLint("MissingPermission")
            @Suppress("DEPRECATION") // the value-carrying overload is API 33
            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                val service = gatt.getService(BleGattTransport.SERVICE)
                val write = service?.getCharacteristic(BleGattTransport.TO_PHONE)
                val notify = service?.getCharacteristic(BleGattTransport.FROM_PHONE)
                val subscribe = notify?.getDescriptor(SUBSCRIBE)
                if (write == null || notify == null || subscribe == null) {
                    // Something else was advertising our UUID, or the link broke mid-discovery.
                    ended("not a Subspace device after all")
                    return
                }
                out = write
                // Both halves: the local flag that lets notifications through, and the descriptor
                // the other end reads to know someone is listening. The link is open once the
                // descriptor write comes back, in onDescriptorWrite below.
                val on = try {
                    if (!gatt.setCharacteristicNotification(notify, true)) {
                        false
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(
                            subscribe, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE,
                        ) == BluetoothStatusCodes.SUCCESS
                    } else {
                        subscribe.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        gatt.writeDescriptor(subscribe)
                    }
                } catch (e: Exception) {
                    MeshLog.d(name, "subscribing failed: " + e.message)
                    false
                }
                if (!on) ended("could not subscribe")
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int,
            ) {
                if (descriptor.uuid != SUBSCRIBE) return
                if (status == BluetoothGatt.GATT_SUCCESS) ready.countDown() else ended("could not subscribe")
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int,
            ) {
                if (characteristic.uuid != BleGattTransport.TO_PHONE) return
                if (status != BluetoothGatt.GATT_SUCCESS) ended("the other end refused what we sent")
                written.release()
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray,
            ) = arrived(characteristic, value)

            @Deprecated("Replaced in API 33 by the overload that carries the value")
            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
            ) = arrived(characteristic, characteristic.value ?: ByteArray(0))

            private fun arrived(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
                if (characteristic.uuid != BleGattTransport.FROM_PHONE) return
                if (!input.offer(value)) hangUp("it sent too much at once")
            }
        }
    }

    private companion object {
        const val VIA = "Bluetooth LE"

        /** The standard "tell me when this changes" descriptor. */
        val SUBSCRIBE: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Each link is a thread and a radio slot, and a phone is not a hub. */
        const val MAX_LINKS = 2

        const val DEFAULT_MTU = 23
        const val WANTED_MTU = 517
        const val ATT_HEADER = 3
        const val MAX_VALUE = 512

        const val OPEN_TIMEOUT_MS = 40_000L
        const val WRITE_TIMEOUT_MS = 30_000L
        const val RETRY_MS = 15_000L
    }
}
