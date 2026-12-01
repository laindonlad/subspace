package club.laindon.mesh.desktop

import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.desktop.store.FileSecretStore
import club.laindon.mesh.desktop.store.NodeFiles
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An update must find the identity the last version made. If one of these fails, the change would
 * give everyone a new address, and their old mail would be unreadable: put it back, or write
 * something that moves the old keys across. updateDownloads runs these before it publishes.
 */
class IdentityTest {

    /** Written by the published 0.2 for this test, and never used by anyone. */
    private val from02 = """
        box_pk=rXtBWaGMBK-HFZ2cxi8BJmlA-8TtXWXM5fg6aZxgGX0
        box_sk=yPVvq4gym6AJvbgiaqDGkIulV8UNXsDSo9DGLleNbG0
        sign_pk=GCP8clBzOotBbTxFB0s-CoSR2Ul_qVHNWuxJyvyjBB0
        sign_sk=UOJ9vxFxkrfiRi4AGwFNlDKiyGFPbvgnTHI35IkxnhI
    """.trimIndent()

    @Test
    fun `keys written by an old version still load as the same person`() {
        val file = File(Files.createTempDirectory("subspace-identity").toFile(), "identity.properties")
        file.writeText(from02)
        val me = Identity.load(FileSecretStore(file))
        assertEquals("ce8410d3b53b5a33f370a310b1e838a7", me.mailboxId)
        assertEquals("LDN-ST21", me.shortCode)
        assertEquals(from02, file.readText(), "loading must not rewrite the keys")
    }

    @Test
    fun `an identity survives being closed and opened again`() {
        val files = NodeFiles(Files.createTempDirectory("subspace-identity").toFile())
        val first = Identity.load(FileSecretStore(files.identity))
        val again = Identity.load(FileSecretStore(files.identity))
        assertEquals(first.mailboxId, again.mailboxId)
    }

    /** Outside the program folder, so the zip and the exe share it and neither can replace it. */
    @Test
    fun `the keys are looked for where they have always been`() {
        assertEquals("identity", Identity.STORE_NAME) // the phone's file
        val directory = Files.createTempDirectory("subspace-identity").toFile()
        assertEquals(File(directory, "identity.properties"), NodeFiles(directory).identity)
        val local = System.getenv("LOCALAPPDATA")
        if (!local.isNullOrBlank()) assertEquals(File(local, "Subspace"), NodeFiles.default())
    }
}
