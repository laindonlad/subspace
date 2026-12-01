package club.laindon.mesh.crypto

/**
 * Where this device keeps its secret keys. Android backs it with app-private SharedPreferences,
 * the desktop node with a file in the user profile.
 *
 * It is deliberately the narrowest thing [Identity] needs, because the keys are the one piece of
 * state that cannot be regenerated: lose them and the mailbox ID changes, which means a new
 * address and a new trip in person to re-register.
 *
 * Both encrypt what they keep: Android with the Keystore, Windows with DPAPI. Neither may answer null for
 * a key it has and cannot read, because null means a new device.
 */
interface SecretStore {
    fun get(key: String): String?

    /** Written as one unit: a half-saved keypair would be worse than none. */
    fun putAll(values: Map<String, String>)
}
