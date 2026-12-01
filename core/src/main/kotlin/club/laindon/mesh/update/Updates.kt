package club.laindon.mesh.update

import club.laindon.mesh.Version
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
import java.security.MessageDigest

/**
 * Finding and fetching a newer version. The only thing here that uses the internet, and only when
 * somebody presses the button: nothing checks by itself.
 *
 * The hash catches a broken or half-published download. It comes from the same place as the file, so
 * it does not prove who built it. On Android the APK's signature does that.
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

    class Offer(val name: String, val url: String, val sha256: String, val size: Long)

    /** Null when this is already the newest. Blocks. */
    fun check(file: String, base: String = BASE, current: Int = Version.CODE): Offer? {
        val text = open(base + "version.json") { input ->
            val out = ByteArrayOutputStream()
            input.pump(MAX_MANIFEST) { buffer, n -> out.write(buffer, 0, n) }
            String(out.toByteArray(), Charsets.UTF_8)
        }
        try {
            val json = JSONObject(text)
            if (json.getInt("version") <= current) return null
            val entry = json.getJSONObject("files").getJSONObject(file)
            val size = entry.getLong("size")
            if (size !in 1..MAX_FILE) throw IOException("The update information on GitHub is wrong.")
            return Offer(json.getString("name"), base + file, entry.getString("sha256"), size)
        } catch (e: JSONException) {
            throw IOException("The update information on GitHub could not be read.", e)
        }
    }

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
