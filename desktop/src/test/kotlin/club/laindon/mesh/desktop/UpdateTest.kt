package club.laindon.mesh.desktop

import club.laindon.mesh.Version
import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.update.Updates
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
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
import kotlin.test.assertTrue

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

    private fun hash(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun listing(version: Int, file: ByteArray) = "{\"version\":$version,\"name\":\"next\",\"files\":{\"" +
        Updates.ZIP + "\":{\"sha256\":\"${hash(file)}\",\"size\":${file.size}}}}"

    /** As updateDownloads writes it: in the open, and signed. */
    private fun publish(version: Int, file: ByteArray = some, key: Key = ours) {
        val text = listing(version, file)
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(key.secret)
            update("subspace-update/1\n".toByteArray())
            update(text.toByteArray())
            sign()
        }
        served["version.json"] = JSONObject(text).put("signed", CryptoBox.b64(text.toByteArray()))
            .put("certificate", CryptoBox.b64(key.certificate)).put("signature", CryptoBox.b64(signature))
            .toString().toByteArray()
        served[Updates.ZIP] = file
    }

    private fun check(current: Int) = Updates.check(Updates.ZIP, base, current, hash(ours.certificate))

    private class Key(val secret: PrivateKey, val certificate: ByteArray)

    private companion object {
        val ours by lazy { newKey() }
        val theirs by lazy { newKey() }

        /** The JDK can make a certificate only with keytool. */
        fun newKey(): Key {
            val store = File(Files.createTempDirectory("subspace-key").toFile(), "k")
            val made = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-keystore", store.path,
                "-storepass", "testing", "-alias", "k", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=test",
            ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor()
            assertEquals(0, made, "keytool failed")
            val keys = KeyStore.getInstance(store, "testing".toCharArray())
            store.delete()
            return Key(keys.getKey("k", "testing".toCharArray()) as PrivateKey, keys.getCertificate("k").encoded)
        }
    }

    @Test
    fun `only what our key signed is believed`() {
        fun refused(why: String) {
            val e = assertFailsWith<IOException>(why) { check(1) }
            assertTrue("not signed" in e.message!!, why)
        }
        fun change(how: (JSONObject) -> Unit) {
            served["version.json"] = JSONObject(String(served.getValue("version.json"))).also(how).toString().toByteArray()
        }
        publish(2)
        assertNotNull(check(1))

        served["version.json"] = listing(2, some).toByteArray()
        refused("no signature, as everything was up to 0.11")
        publish(2, key = theirs)
        refused("somebody else's key")
        publish(2, key = theirs)
        change { it.put("certificate", CryptoBox.b64(ours.certificate)) }
        refused("our certificate with somebody else's signature")
        publish(2)
        change { it.put("signed", CryptoBox.b64(listing(2, some + 1).toByteArray())) }
        refused("another file under our signature")
        listOf("signed", "certificate", "signature").forEach { field ->
            publish(2)
            change { it.remove(field) }
            refused("no $field")
            publish(2)
            change { it.put(field, "!") }
            refused("nonsense for $field")
            publish(2)
            change { it.put(field, "AAAA") }
            refused("too little of $field")
        }

        // Nothing outside the signature counts, so an old one cannot be made to look new.
        publish(2)
        change { it.put("version", 99) }
        assertNull(check(2))
        publish(2)
        change { it.getJSONObject("files").getJSONObject(Updates.ZIP).put("sha256", hash(some + 1)) }
        assertEquals(hash(some), check(1)!!.sha256)
    }

    @Test
    fun `this build believes the key the app is signed with`() {
        assertEquals("59152a65a5114adf2a386365a12ab6062585dc7dd4becd055219a5a3b0ab7be1", Version.SIGNER)
    }

    @Test
    fun `only a higher version is offered`() {
        publish(5)
        assertNull(check(5))
        assertNull(check(6))
        assertNotNull(check(4))
    }

    @Test
    fun `nothing published, or nonsense, is an error and not an update`() {
        assertFailsWith<IOException> { check(1) }
        served["version.json"] = "<html>".toByteArray()
        assertFailsWith<IOException> { check(1) }
    }

    @Test
    fun `a download that does not match is thrown away`() {
        publish(2)
        val offer = check(1)!!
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
        Updater.prepare(check(1)!!, dir) {}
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
