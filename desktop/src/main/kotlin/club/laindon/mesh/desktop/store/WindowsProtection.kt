package club.laindon.mesh.desktop.store

import com.sun.jna.platform.win32.Crypt32Util
import java.util.Base64

/**
 * DPAPI: Windows encrypts with a key that belongs to the user account, so that the file is no use copied
 * to another PC or read from the disk by somebody else. Anything running as this user can still ask.
 */
internal object WindowsProtection : FileSecretStore.Protection {

    override fun protect(text: String): String =
        Base64.getEncoder().encodeToString(Crypt32Util.cryptProtectData(text.toByteArray()))

    override fun unprotect(text: String): String =
        String(Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(text)))

    /** Null where it does not work, and the keys are then kept as they always were. */
    fun available(): FileSecretStore.Protection? = runCatching {
        takeIf { System.getProperty("os.name").startsWith("Windows") && unprotect(protect("x")) == "x" }
    }.getOrNull()
}
