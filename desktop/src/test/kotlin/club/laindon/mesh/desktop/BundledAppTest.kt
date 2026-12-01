package club.laindon.mesh.desktop

import club.laindon.mesh.Version
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The copy of the Android app this build carries, if it carries one. A build made with no APK to
 * hand has none, which is not a failure, so there is nothing to check in that case.
 *
 * What is worth checking is that the length matches the bytes: the web page promises the length to
 * the browser, and a wrong one truncates the download into an APK Android will not install.
 */
class BundledAppTest {

    @Test
    fun `the carried app is as long as it says it is`() {
        val app = BundledApp.download ?: return
        assertEquals(Version.NAME, app.version)
        assertTrue(app.size > 1_000_000, "an APK under a megabyte is not a real one")

        var counted = 0L
        app.open().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                counted += read
            }
        }
        assertEquals(app.size, counted)

        // A fresh stream each time, or the second person to ask gets nothing.
        assertEquals(0x50, app.open().use { it.read() }, "an APK is a zip, so it starts with PK")
    }
}
