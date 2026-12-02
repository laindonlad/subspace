package club.laindon.mesh.update

import club.laindon.mesh.Version
import club.laindon.mesh.crypto.CryptoBox
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory

/**
 * Finding and fetching a newer version. The only thing in the apps that uses the internet: when somebody
 * presses the button, and on a phone also when a peer's hello has said that a newer build exists
 * (`AutoUpdate`, which can be turned off). Nothing checks on a timer.
 *
 * `version.json` carries a signed copy of itself, made with the key the Android app is signed with, and
 * only that copy is believed. So whoever has the GitHub account but not the key can publish nothing that
 * installs. It signs the hash and size of each file, which is what ties the files to it.
 */
object Updates {

    const val APK = "subspace-android.apk"
    const val ZIP = "subspace-windows.zip"

    /** What Android wants an APK called, whether it is being installed, served or sent on. */
    const val APK_MIME = "application/vnd.android.package-archive"

    const val BASE = "https://raw.githubusercontent.com/laindonlad/subspace-downloads/main/"

    /** For people rather than the app: the same link as in the downloads README. */
    const val APK_LINK = "https://github.com/laindonlad/subspace-downloads/raw/main/$APK"

    private const val TIMEOUT_MS = 20_000
    private const val MAX_MANIFEST = 64L * 1024
    private const val MAX_FILE = 200L * 1024 * 1024

    class Offer(val name: String, val url: String, val sha256: String, val size: Long, val version: Int)

    /** Null when this is already the newest. Blocks. */
    fun check(
        file: String, base: String = BASE, current: Int = Version.CODE, signer: String = Version.SIGNER,
    ): Offer? {
        val text = open(base + "version.json") { input ->
            val out = ByteArrayOutputStream()
            input.pump(MAX_MANIFEST) { buffer, n -> out.write(buffer, 0, n) }
            String(out.toByteArray(), Charsets.UTF_8)
        }
        try {
            val json = JSONObject(signed(JSONObject(text), signer))
            val version = json.getInt("version")
            if (version <= current) return null
            val entry = json.getJSONObject("files").getJSONObject(file)
            val size = entry.getLong("size")
            if (size !in 1..MAX_FILE) throw IOException("The update information on GitHub is wrong.")
            return Offer(json.getString("name"), base + file, entry.getString("sha256"), size, version)
        } catch (e: JSONException) {
            throw IOException("The update information on GitHub could not be read.", e)
        }
    }

    /** The text that was signed, if [signer] signed it: the SHA-256 of a certificate, in hex. */
    private fun signed(json: JSONObject, signer: String): String {
        try {
            val text = CryptoBox.unb64(json.getString("signed"))
            val certificate = CryptoBox.unb64(json.getString("certificate"))
            if (CryptoBox.hex(CryptoBox.sha256(certificate)) == signer.lowercase()) {
                val key = CertificateFactory.getInstance("X.509").generateCertificate(certificate.inputStream()).publicKey
                val check = Signature.getInstance("SHA256withRSA")
                check.initVerify(key)
                check.update(SIGNED_AS.toByteArray())
                check.update(text)
                if (check.verify(CryptoBox.unb64(json.getString("signature")))) return String(text, Charsets.UTF_8)
            }
        } catch (e: JSONException) {
            // Not signed at all.
        } catch (e: IllegalArgumentException) {
            // Not base64.
        } catch (e: GeneralSecurityException) {
            // Not a certificate, or not a signature.
        }
        throw IOException("The update on GitHub is not signed by the people who make Subspace, so it was not used.")
    }

    /** In front of what is signed, so that this can never be taken for a signature on something else. */
    private const val SIGNED_AS = "subspace-update/1\n"

    /** [to] exists afterwards only if the whole file came and matched. Blocks. [progress] is a percentage. */
    fun download(offer: Offer, to: File, progress: (Int) -> Unit) {
        val part = File(to.path + ".part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var shown = -1
            open(offer.url) { input ->
                part.outputStream().use { out ->
                    input.pump(offer.size) { buffer, n ->
                        total += n
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                        val percent = (total * 100 / offer.size).toInt()
                        if (percent != shown) progress(percent)
                        shown = percent
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (total != offer.size || !hash.equals(offer.sha256, ignoreCase = true)) {
                throw IOException("The download did not match. Try again in a few minutes.")
            }
            to.delete()
            if (!part.renameTo(to)) throw IOException("The download could not be saved.")
        } finally {
            part.delete()
        }
    }

    /** What went wrong, for the person who pressed the button. */
    fun reason(e: Throwable): String = when (e) {
        is UnknownHostException, is ConnectException, is NoRouteToHostException ->
            "Could not reach GitHub. Checking for updates needs the internet."
        is SocketTimeoutException -> "GitHub took too long to answer."
        else -> e.message ?: "The update failed."
    }

    private fun InputStream.pump(limit: Long, take: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = read(buffer)
            if (n < 0) return
            total += n
            if (total > limit) throw IOException("The download did not match. Try again in a few minutes.")
            take(buffer, n)
        }
    }

    private fun <T> open(url: String, read: (InputStream) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.useCaches = false
        try {
            when (val code = connection.responseCode) {
                200 -> return connection.inputStream.use(read)
                404 -> throw IOException("No published version was found on GitHub.")
                else -> throw IOException("GitHub answered with error $code.")
            }
        } finally {
            connection.disconnect()
        }
    }
}
