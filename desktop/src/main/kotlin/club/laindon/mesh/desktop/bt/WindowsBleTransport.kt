package club.laindon.mesh.desktop.bt

import club.laindon.mesh.transport.PeerCooldown
import club.laindon.mesh.transport.QueueInputStream
import club.laindon.mesh.transport.StreamTransport
import club.laindon.mesh.util.MeshLog
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The PC half of the link that needs no pairing: listen for phones broadcasting the Subspace
 * service and call each one. The phone's half is `BleGattTransport`.
 *
 * Nothing polls. A phone in range is heard about once a second, and each time it is heard it is
 * called if it is not already linked and its sixty seconds are up.
 *
 * A phone's BLE address is random and changes every quarter of an hour or so, which is why one
 * phone can appear twice in [nearby] for a while, and why nothing here is keyed on an address for
 * longer than a meeting. Who it really is comes from the signed hello, as always.
 */
class WindowsBleTransport(
    private val directory: File,
) : StreamTransport("Bluetooth LE"), BleHelper.Events {

    /** One phone, for the Node screen. */
    data class Nearby(val title: String, val signal: String, val outcome: String)

    private class Sighting(
        val address: Long,
        val dbm: Int,
        val heardAt: Long,
        val outcome: String,
    )

    private val cooldown = PeerCooldown()
    private val counter = AtomicInteger()
    private val links = ConcurrentHashMap<Int, Link>()
    private val sightings = ConcurrentHashMap<Long, Sighting>()

    @Volatile
    private var running = false

    @Volatile
    private var helper: BleHelper? = null

    /** What the radio is doing, in words. */
    @Volatile
    var state: String = "starting"
        private set

    val nearby: List<Nearby>
        get() {
            val now = System.currentTimeMillis()
            return sightings.values
                .filter { now - it.heardAt < FORGET_MS }
                .sortedByDescending { it.dbm }
                .map { Nearby("Phone " + mac(it.address).takeLast(5), it.dbm.toString() + " dBm", it.outcome) }
        }

    // ---- StreamTransport -------------------------------------------------

    override fun onStart() {
        val problem = BleHelper.available()
        if (problem != null) {
            report("unavailable: $problem")
            return
        }
        running = true
        val thread = Thread({ helperLoop() }, "subspace-ble-helper")
        thread.isDaemon = true
        thread.start()
    }

    override fun onStop() {
        running = false
        helper?.stop()
        cooldown.clear()
        sightings.clear()
    }

    override fun wake() = cooldown.clear()

    private fun helperLoop() {
        while (running) {
            try {
                val started = BleHelper(directory, this)
                helper = started
                if (!running) return
                started.run()
                if (running) report("the Bluetooth LE helper stopped; starting it again")
            } catch (e: Exception) {
                if (!running) return
                MeshLog.w(name, "helper failed", e)
                // Smart App Control and some antivirus refuse a program nobody has signed.
                report("the Bluetooth LE helper would not run: " + e.message)
            } finally {
                helper?.stop()
                links.values.forEach { it.ended("the Bluetooth LE helper stopped") }
            }
            if (running) Thread.sleep(RESTART_MS)
        }
    }

    // ---- from the helper, all on its one thread --------------------------

    override fun onStatus(message: String) = report(message)

    override fun onFound(address: Long, addressType: Int, dbm: Int) {
        val now = System.currentTimeMillis()
        if (sightings.size > MAX_SIGHTINGS) sightings.values.removeIf { now - it.heardAt > FORGET_MS }
        val known = sightings[address]
        // Anyone can broadcast under as many addresses as they like. Enough is enough.
        if (known == null && sightings.size > MAX_SIGHTINGS * 2) return
        sightings[address] = Sighting(address, dbm, now, known?.outcome ?: "heard, not called yet")

        val peer = mac(address)
        if (!running || links.size >= MAX_LINKS) return
        if (links.values.any { it.address == address } || !cooldown.ready(peer)) return
        cooldown.note(peer)
        call(address, addressType)
    }

    override fun onConnected(link: Int) {
        links[link]?.opened?.countDown()
    }

    override fun onData(link: Int, bytes: ByteArray) {
        val to = links[link] ?: return
        if (!to.input.offer(bytes)) to.hangUp("it sent too much at once")
    }

    override fun onWritten(link: Int) {
        links[link]?.written?.release()
    }

    override fun onClosed(link: Int, reason: String) {
        links[link]?.ended(reason)
    }

    // ---- one link ---------------------------------------------------------

    private fun call(address: Long, addressType: Int) {
        val via = helper ?: return
        val link = Link(via, counter.incrementAndGet(), address)
        links[link.id] = link
        val worker = Thread({
            try {
                note(address, "calling")
                via.open(link.id, address, addressType)
                if (!link.opened.await(OPEN_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    link.hangUp("no answer")
                }
                if (link.reason == null) {
                    note(address, "linked")
                    // The id is per meeting: an address can come back while an old link is closing.
                    runLink(mac(address) + "#" + link.id, link.input, link.output) { link.hangUp("finished") }
                }
            } catch (e: Exception) {
                link.hangUp(e.message ?: "failed")
            } finally {
                links.remove(link.id)
                note(address, link.reason ?: "finished")
                MeshLog.d(name, mac(address) + ": " + link.reason)
            }
        }, "subspace-ble-" + link.id)
        worker.isDaemon = true
        worker.start()
    }

    private class Link(val via: BleHelper, val id: Int, val address: Long) {
        val input = QueueInputStream()
        val opened = CountDownLatch(1)
        val written = Semaphore(0)

        /** Why this ended. Null while it has not. */
        @Volatile
        var reason: String? = null
            private set

        /** Each write waits for the phone to acknowledge it, so hanging up loses nothing. */
        val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                var at = offset
                val end = offset + length
                while (at < end) {
                    reason?.let { throw IOException(it) }
                    val next = minOf(at + WRITE_BYTES, end)
                    via.write(id, buffer.copyOfRange(at, next))
                    if (!written.tryAcquire(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        throw IOException("sending timed out")
                    }
                    at = next
                }
                reason?.let { throw IOException(it) }
            }
        }

        @Synchronized
        fun ended(why: String) {
            if (reason != null) return
            reason = why
            opened.countDown()
            input.close()
            written.release()
        }

        fun hangUp(why: String) {
            ended(why)
            via.close(id)
        }
    }

    // ---- saying so --------------------------------------------------------

    private fun report(message: String) {
        if (message == state) return
        state = message
        status(message)
    }

    private fun note(address: Long, outcome: String) {
        sightings.computeIfPresent(address) { _, s -> Sighting(s.address, s.dbm, s.heardAt, outcome) }
    }

    private fun mac(address: Long): String =
        (5 downTo 0).joinToString(":") { String.format("%02X", (address shr (it * 8)) and 0xFF) }

    private companion object {
        /** More at once than this and adapters start dropping the ones they have. */
        const val MAX_LINKS = 3

        const val MAX_SIGHTINGS = 64
        const val FORGET_MS = 5 * 60_000L
        const val OPEN_TIMEOUT_MS = 40_000L
        const val WRITE_TIMEOUT_MS = 30_000L
        const val WRITE_BYTES = 4_096
        const val RESTART_MS = 10_000L
    }
}
