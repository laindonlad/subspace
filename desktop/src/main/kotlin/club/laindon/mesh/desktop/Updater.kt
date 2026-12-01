package club.laindon.mesh.desktop

import club.laindon.mesh.update.Updates
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** Fetches a newer version and hands over to [Swap]. Everything it makes is in `update`, beside `lib`. */
internal class Updater(private val arguments: List<String>) {

    /** True if [Swap] is waiting for this process to close. Blocks. [say] is told how it is going. */
    fun run(say: (String) -> Unit): Boolean {
        say("Checking...")
        val offer = Updates.check(Updates.ZIP)
        if (offer == null) {
            say("This is the newest version.")
            return false
        }
        val home = home() ?: throw IOException(
            "Version " + offer.name + " is available, but this copy was not started from the Windows download."
        )
        prepare(offer, home, say)
        ProcessBuilder(
            listOf(
                File(System.getProperty("java.home"), "bin/javaw.exe").path,
                "-cp", File(home, "update/swap.jar").path, Swap::class.java.name,
                ProcessHandle.current().pid().toString(), home.path,
            ) + arguments
        ).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        return true
    }

    /** Where the zip was unpacked, or null when run some other way, such as from Gradle. */
    private fun home(): File? = runCatching {
        val jar = File(Updater::class.java.protectionDomain.codeSource.location.toURI())
        jar.parentFile.parentFile.takeIf { jar.name == "desktop.jar" && File(it, "bin/subspace.bat").isFile }
    }.getOrNull()

    companion object {
        /** Everything up to the point where the running version has to close. */
        fun prepare(offer: Updates.Offer, home: File, say: (String) -> Unit) {
            val work = File(home, "update")
            work.deleteRecursively()
            if (!work.mkdirs()) throw IOException("Cannot write to $home")
            val zip = File(work, Updates.ZIP)
            Updates.download(offer, zip) { say("Downloading " + offer.name + ": " + it + "%") }
            say("Installing " + offer.name + ". Subspace will close and open again.")
            unpack(zip, work)
            zip.delete()
            File(home, "lib/desktop.jar").copyTo(File(work, "swap.jar"))
        }

        /** Nothing may land outside [into], whatever the zip says. */
        fun unpack(zip: File, into: File) {
            val root = into.canonicalFile.toPath()
            ZipFile(zip).use { z ->
                for (entry in z.entries()) {
                    val file = File(into, entry.name).canonicalFile
                    if (!file.toPath().startsWith(root)) throw IOException("The download is not valid.")
                    if (entry.isDirectory) {
                        file.mkdirs()
                    } else {
                        file.parentFile.mkdirs()
                        z.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
                    }
                }
            }
            if (!File(into, "subspace/lib/desktop.jar").isFile || !File(into, "subspace/bin/subspace.bat").isFile) {
                throw IOException("The download is not valid.")
            }
        }
    }
}
