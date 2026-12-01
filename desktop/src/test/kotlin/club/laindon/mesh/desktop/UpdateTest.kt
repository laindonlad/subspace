package club.laindon.mesh.desktop

import club.laindon.mesh.update.Updates
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class UpdateTest {
    private val dir: File = Files.createTempDirectory("subspace-update").toFile()
    private val served = HashMap<String, ByteArray>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val body = served[x.requestURI.path.drop(1)]
            x.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
            body?.let { b -> x.responseBody.use { it.write(b) } }
            x.close()
        }
        start()
    }
    private val base = "http://127.0.0.1:" + server.address.port + "/"
    private val some = ByteArray(200_000) { it.toByte() }

    @AfterTest
    fun close() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun publish(version: Int, file: ByteArray = some) {
        val hash = MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) }
        served["version.json"] = ("{\"version\":$version,\"name\":\"next\",\"files\":{\"" + Updates.ZIP +
            "\":{\"sha256\":\"$hash\",\"size\":${file.size}}}}").toByteArray()
        served[Updates.ZIP] = file
    }

    @Test
    fun `only a higher version is offered`() {
        publish(5)
        assertNull(Updates.check(Updates.ZIP, base, 5))
        assertNull(Updates.check(Updates.ZIP, base, 6))
        assertNotNull(Updates.check(Updates.ZIP, base, 4))
    }

    @Test
    fun `nothing published, or nonsense, is an error and not an update`() {
        assertFailsWith<IOException> { Updates.check(Updates.ZIP, base, 1) }
        served["version.json"] = "<html>".toByteArray()
        assertFailsWith<IOException> { Updates.check(Updates.ZIP, base, 1) }
    }

    @Test
    fun `a download that does not match is thrown away`() {
        publish(2)
        val offer = Updates.check(Updates.ZIP, base, 1)!!
        val to = File(dir, "got")
        Updates.download(offer, to) {}
        assertContentEquals(some, to.readBytes())
        to.delete()
        listOf(some.copyOf().also { it[9] = 99 }, some.copyOf(1000), some + 1).forEach {
            served[Updates.ZIP] = it
            assertFailsWith<IOException> { Updates.download(offer, to) {} }
            assertFalse(to.exists())
        }
    }

    private fun put(path: String, text: String) = File(dir, path).apply { parentFile.mkdirs() }.writeText(text)
    private fun read(path: String) = File(dir, path).readText()

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, text) ->
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `an update replaces lib and bin and keeps the old ones`() {
        put("lib/desktop.jar", "old")
        put("lib/gone.jar", "old")
        put("bin/subspace.bat", "old")
        publish(2, zip("subspace/lib/desktop.jar" to "new", "subspace/bin/subspace.bat" to "new"))
        Updater.prepare(Updates.check(Updates.ZIP, base, 1)!!, dir) {}
        assertEquals("old", read("update/swap.jar"))
        Swap.swap(dir.toPath(), 1)
        assertEquals("new", read("lib/desktop.jar"))
        assertEquals("new", read("bin/subspace.bat"))
        assertFalse(File(dir, "lib/gone.jar").exists())
        assertEquals("old", read("update/lib.old/desktop.jar"))
    }

    @Test
    fun `a swap that fails puts the old version back`() {
        put("lib/desktop.jar", "old")
        put("bin/subspace.bat", "old")
        put("update/subspace/lib/desktop.jar", "new") // and no bin
        assertFailsWith<IOException> { Swap.swap(dir.toPath(), 1) }
        assertEquals("old", read("lib/desktop.jar"))
        assertEquals("old", read("bin/subspace.bat"))
    }

    @Test
    fun `a zip cannot write outside its folder`() {
        val bad = File(dir, "bad.zip")
        bad.writeBytes(zip("../escaped.txt" to "x"))
        assertFailsWith<IOException> { Updater.unpack(bad, File(dir, "in").apply { mkdirs() }) }
        assertFalse(File(dir, "escaped.txt").exists())
    }
}
