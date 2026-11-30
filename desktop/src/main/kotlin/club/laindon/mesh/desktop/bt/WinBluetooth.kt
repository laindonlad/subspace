package club.laindon.mesh.desktop.bt

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.util.UUID

/**
 * Windows Bluetooth, straight from the JVM.
 *
 * The JVM has no Bluetooth API of any kind — JSR-82 was never part of Java SE and the one
 * library that implemented it has been unmaintained since 2008 — so this calls Windows itself
 * through JNA. Two system libraries do everything we need:
 *
 *  - **BluetoothApis.dll** lists the devices this PC is paired with, so a hub discovers the club's
 *    phones from the Windows pairing list rather than running a Bluetooth inquiry. No scanning,
 *    no channel saturation, and the pairing is a deliberate act by a human at the club.
 *  - **ws2_32.dll** opens the actual link. Windows exposes RFCOMM as a Winsock address family
 *    (`AF_BTH`), so once the socket is open it is an ordinary stream and
 *    [club.laindon.mesh.transport.StreamFraming] handles the rest.
 *
 * The one clever thing in here is in [connect]: setting a `serviceClassId` and leaving `port` at
 * zero makes Windows perform the SDP query for us and connect to whichever RFCOMM channel the
 * phone's service record happens to be on. That is what lets the Android side use the stable
 * public `listenUsingInsecureRfcommWithServiceRecord` API, and it saves several hundred lines of
 * `WSALookupServiceBegin` marshalling.
 *
 * **64-bit only.** `SOCKET` is a `UINT_PTR` and is declared below as a Kotlin `Long`, which is
 * right on x64 and wrong on x86. Every machine this will run on — a Windows PC, an N100 mini PC —
 * has a 64-bit JVM, and [available] reports the problem rather than crashing if one does not.
 */
object WinBluetooth {

    // ---- Winsock ---------------------------------------------------------

    private const val AF_BTH = 32
    private const val SOCK_STREAM = 1
    private const val BTHPROTO_RFCOMM = 3
    private const val INVALID_SOCKET = -1L
    private const val SOCKET_ERROR = -1

    private const val SOL_SOCKET = 0xFFFF
    private const val SO_RCVTIMEO = 0x1006
    private const val SO_SNDTIMEO = 0x1005
    private const val SD_BOTH = 2

    /**
     * sizeof(SOCKADDR_BTH): 2 + 8 + 16 + 4, with **no padding**. ws2bth.h wraps the struct in
     * pshpack1.h, so the usual x64 alignment does not apply to it.
     */
    private const val SOCKADDR_BTH_SIZE = 30
    private const val OFF_FAMILY = 0
    private const val OFF_BTADDR = 2
    private const val OFF_SERVICE_GUID = 10
    private const val OFF_PORT = 26

    private interface Ws2 : Library {
        fun WSAStartup(versionRequested: Short, data: Pointer): Int
        fun WSACleanup(): Int
        fun socket(af: Int, type: Int, protocol: Int): Long
        fun connect(socket: Long, address: Pointer, addressLength: Int): Int
        fun send(socket: Long, buffer: ByteArray, length: Int, flags: Int): Int
        fun recv(socket: Long, buffer: ByteArray, length: Int, flags: Int): Int
        fun shutdown(socket: Long, how: Int): Int
        fun closesocket(socket: Long): Int
        fun setsockopt(
            socket: Long, level: Int, option: Int, value: Pointer, valueLength: Int,
        ): Int

        fun WSAGetLastError(): Int
    }

    // ---- the Bluetooth device list ---------------------------------------

    /**
     * BLUETOOTH_DEVICE_SEARCH_PARAMS, 40 bytes on x64. Written at fixed offsets rather than
     * through a JNA `Structure`, because for a struct this shape it is easier to check the
     * numbers against the Windows header than to reason about JNA's alignment rules.
     */
    private const val SEARCH_PARAMS_SIZE = 40
    private const val SP_SIZE = 0
    private const val SP_AUTHENTICATED = 4
    private const val SP_REMEMBERED = 8
    private const val SP_UNKNOWN = 12
    private const val SP_CONNECTED = 16
    private const val SP_ISSUE_INQUIRY = 20
    private const val SP_TIMEOUT_MULTIPLIER = 24
    private const val SP_RADIO_HANDLE = 32

    /** BLUETOOTH_DEVICE_INFO: 560 bytes on x64, and dwSize must say so or the call fails. */
    private const val DEVICE_INFO_SIZE = 560
    private const val DI_SIZE = 0
    private const val DI_ADDRESS = 8
    private const val DI_CLASS_OF_DEVICE = 16
    private const val DI_CONNECTED = 20
    private const val DI_REMEMBERED = 24
    private const val DI_AUTHENTICATED = 28
    private const val DI_NAME = 64
    private const val DI_NAME_CHARS = 248

    private interface BluetoothApis : Library {
        fun BluetoothFindFirstDevice(params: Pointer, deviceInfo: Pointer): Pointer?
        fun BluetoothFindNextDevice(find: Pointer, deviceInfo: Pointer): Boolean
        fun BluetoothFindDeviceClose(find: Pointer): Boolean
    }

    // ---- loading ---------------------------------------------------------

    private var startupFailure: String? = null

    private val ws2: Ws2? by lazy {
        try {
            val library = Native.load("ws2_32", Ws2::class.java)
            // MAKEWORD(2, 2). Winsock refuses everything until this has been called once.
            val data = Memory(512L).also { it.clear() }
            val result = library.WSAStartup(0x0202.toShort(), data)
            if (result != 0) {
                startupFailure = "WSAStartup failed with " + result
                null
            } else {
                library
            }
        } catch (e: Throwable) {
            startupFailure = "could not load ws2_32: " + e.message
            null
        }
    }

    private val bluetooth: BluetoothApis? by lazy {
        try {
            // Not bthprops.cpl, where the documentation puts these: JNA appends ".dll" to a name
            // that does not end in it, and then looks for bthprops.cpl.dll.
            Native.load("BluetoothApis", BluetoothApis::class.java)
        } catch (e: Throwable) {
            startupFailure = "could not load BluetoothApis: " + e.message
            null
        }
    }

    /** @return null when Bluetooth is usable, or a sentence saying what is wrong when it is not. */
    fun available(): String? {
        if (!System.getProperty("os.name", "").startsWith("Windows")) {
            return "this Bluetooth transport is Windows only (" +
                System.getProperty("os.name") + " needs a BlueZ implementation)"
        }
        if (Native.POINTER_SIZE != 8) {
            return "needs a 64-bit JVM; this one is 32-bit"
        }
        if (ws2 == null || bluetooth == null) {
            return startupFailure ?: "Windows Bluetooth libraries would not load"
        }
        return null
    }

    // ---- paired devices --------------------------------------------------

    /**
     * A device Windows is paired with.
     *
     * @param address the 48-bit Bluetooth address in the low six bytes, as Windows stores it.
     * @param classOfDevice the Bluetooth class-of-device word; [isPhoneOrComputer] reads the
     *        major device class out of it so a hub does not spend its life dialling headphones.
     */
    data class PairedDevice(
        val address: Long,
        val name: String,
        val classOfDevice: Int,
        val connected: Boolean,
    ) {
        /** The usual colon-separated form, most significant byte first, as Windows displays it. */
        val mac: String
            get() = (5 downTo 0)
                .map { (address shr (it * 8)) and 0xFF }
                .joinToString(":") { String.format("%02X", it) }

        /**
         * Major device class 0x01 is a computer, 0x02 a phone. Anything else paired to a club hub
         * — headsets, keyboards, a car stereo — has no Subspace service and dialling it is a
         * wasted few seconds every cycle.
         */
        val isPhoneOrComputer: Boolean
            get() = ((classOfDevice shr 8) and 0x1F).let { it == 0x01 || it == 0x02 }

        override fun toString(): String =
            mac + "  " + name.ifBlank { "(unnamed)" } +
                (if (connected) "  [connected]" else "") +
                (if (isPhoneOrComputer) "" else "  [not a phone or computer]")
    }

    fun pairedDevices(): List<PairedDevice> {
        val api = bluetooth ?: return emptyList()

        val params = Memory(SEARCH_PARAMS_SIZE.toLong()).also { it.clear() }
        params.setInt(SP_SIZE.toLong(), SEARCH_PARAMS_SIZE)
        params.setInt(SP_AUTHENTICATED.toLong(), 1)  // paired
        params.setInt(SP_REMEMBERED.toLong(), 1)     // previously paired
        params.setInt(SP_UNKNOWN.toLong(), 0)        // no inquiry results
        params.setInt(SP_CONNECTED.toLong(), 1)
        params.setInt(SP_ISSUE_INQUIRY.toLong(), 0)  // do not scan: see the class comment
        params.setByte(SP_TIMEOUT_MULTIPLIER.toLong(), 0)
        params.setPointer(SP_RADIO_HANDLE.toLong(), null) // all radios

        val info = Memory(DEVICE_INFO_SIZE.toLong()).also { it.clear() }
        info.setInt(DI_SIZE.toLong(), DEVICE_INFO_SIZE)

        val found = ArrayList<PairedDevice>()
        val handle = api.BluetoothFindFirstDevice(params, info) ?: return emptyList()
        try {
            do {
                found += PairedDevice(
                    address = info.getLong(DI_ADDRESS.toLong()) and 0xFFFFFFFFFFFFL,
                    name = info.getWideString(DI_NAME.toLong()).take(DI_NAME_CHARS).trim(),
                    classOfDevice = info.getInt(DI_CLASS_OF_DEVICE.toLong()),
                    connected = info.getInt(DI_CONNECTED.toLong()) != 0,
                )
                info.clear()
                info.setInt(DI_SIZE.toLong(), DEVICE_INFO_SIZE)
            } while (api.BluetoothFindNextDevice(handle, info))
        } finally {
            api.BluetoothFindDeviceClose(handle)
        }
        return found
    }

    // ---- connecting ------------------------------------------------------

    /** An open RFCOMM link. Close it and the underlying socket goes with it. */
    class Rfcomm(private val socket: Long) {

        private val api = ws2!!

        fun send(buffer: ByteArray, length: Int): Int = api.send(socket, buffer, length, 0)

        fun receive(buffer: ByteArray, length: Int): Int = api.recv(socket, buffer, length, 0)

        fun lastError(): Int = api.WSAGetLastError()

        fun close() {
            api.shutdown(socket, SD_BOTH)
            api.closesocket(socket)
        }
    }

    /**
     * Open an RFCOMM link to a paired device offering [serviceUuid].
     *
     * @param readTimeoutMs how long a read may block before the link is considered dead. The sync
     *        exchange gives up on a session after 90 seconds, so this wants to be a little more.
     * @throws java.io.IOException with the Winsock error spelled out, because "10108" on its own
     *         has sent people hunting for a radio fault that was really a phone with the app shut.
     */
    fun connect(address: Long, serviceUuid: UUID, readTimeoutMs: Int): Rfcomm {
        val api = ws2 ?: throw java.io.IOException("Winsock is not available")

        val socket = api.socket(AF_BTH, SOCK_STREAM, BTHPROTO_RFCOMM)
        if (socket == INVALID_SOCKET) {
            throw java.io.IOException("could not open a Bluetooth socket: " + describe(api.WSAGetLastError()))
        }

        try {
            val timeout = Memory(4L).also { it.setInt(0L, readTimeoutMs) }
            api.setsockopt(socket, SOL_SOCKET, SO_RCVTIMEO, timeout, 4)
            api.setsockopt(socket, SOL_SOCKET, SO_SNDTIMEO, timeout, 4)

            val target = Memory(SOCKADDR_BTH_SIZE.toLong()).also { it.clear() }
            target.setShort(OFF_FAMILY.toLong(), AF_BTH.toShort())
            target.setLong(OFF_BTADDR.toLong(), address)
            writeGuid(target, OFF_SERVICE_GUID.toLong(), serviceUuid)
            // Port 0 with a service class set: Windows runs the SDP query and finds the channel.
            target.setInt(OFF_PORT.toLong(), 0)

            if (api.connect(socket, target, SOCKADDR_BTH_SIZE) == SOCKET_ERROR) {
                throw java.io.IOException(describe(api.WSAGetLastError()))
            }
            return Rfcomm(socket)
        } catch (e: Throwable) {
            api.closesocket(socket)
            throw e
        }
    }

    /**
     * A Windows GUID is not a byte-ordered UUID: the first three fields are little-endian
     * integers and the last eight bytes are not. Getting this wrong produces a service UUID that
     * looks right in a debugger and matches nothing over the air.
     */
    private fun writeGuid(memory: Memory, offset: Long, uuid: UUID) {
        val high = uuid.mostSignificantBits
        val low = uuid.leastSignificantBits
        memory.setInt(offset, (high shr 32).toInt())                 // Data1, LE
        memory.setShort(offset + 4, (high shr 16).toShort())         // Data2, LE
        memory.setShort(offset + 6, high.toShort())                  // Data3, LE
        for (i in 0 until 8) {                                        // Data4, big-endian bytes
            memory.setByte(offset + 8 + i, (low shr ((7 - i) * 8)).toByte())
        }
    }

    /** The Winsock errors that actually turn up here, in words. */
    fun describe(code: Int): String = when (code) {
        10013 -> "permission denied (10013) — is another process holding the radio?"
        10048 -> "address already in use (10048)"
        10050 -> "the Bluetooth radio is down (10050) — switch Bluetooth on"
        10051 -> "no route to the device (10051)"
        10060 -> "timed out (10060) — out of range, or the phone is asleep"
        10064 -> "device is down (10064) — switched off or Bluetooth disabled"
        10108 -> "service not found (10108) — paired, but not running the Subspace app"
        11001 -> "device not found (11001)"
        else -> "Winsock error " + code
    }
}
