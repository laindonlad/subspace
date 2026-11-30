package club.laindon.mesh.crypto

/**
 * Where this device keeps its secret keys. Android backs it with app-private SharedPreferences,
 * the desktop node with a file in the user profile.
 *
 * It is deliberately the narrowest thing [Identity] needs, because the keys are the one piece of
 * state that cannot be regenerated: lose them and the mailbox ID changes, which means a new
 * address and a new trip to the club to re-register.
 *
 * TODO (carried over from the Android version, and it applies to both platforms now): this is
 * plaintext at rest. Android should use the Keystore; Windows should use DPAPI via
 * CryptProtectData, which is a per-user key the file alone cannot be read without.
 */
interface SecretStore {
    fun get(key: String): String?

    /** Written as one unit: a half-saved keypair would be worse than none. */
    fun putAll(values: Map<String, String>)
}
