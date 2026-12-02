package club.laindon.mesh.proto

/**
 * Ties the words inside an envelope to whoever wrote them.
 *
 * The signature is on the outside, and an envelope opens for its recipient whoever's name is on it. So a
 * phone carrying a message could take the signature off and put on its own: the recipient would see that
 * phone's owner saying it, and a reply would quote it back to them. The writer's address is therefore
 * inside as well, where nobody carrying it can reach, and has to be the one on the outside.
 *
 * It is written after the text in two characters that show as nothing, which is how 0.13 kept its mail
 * readable by the apps before it. Mail without it is from one of those, or has been tampered with, and is
 * refused. Frozen, like the signing bytes.
 */
object Bound {

    private const val ZERO = '‌'
    private const val ONE = '‍'

    /** So that a message somebody ended with a character or two of these is not taken for one. */
    private const val MARK = "1010011011000101"
    private const val ID_BITS = 128
    private const val LENGTH = 16 + ID_BITS

    fun add(text: String, from: String): String = buildString(text.length + LENGTH) {
        append(text)
        MARK.forEach { append(if (it == '1') ONE else ZERO) }
        from.forEach { c ->
            val v = c.digitToInt(16)
            for (i in 3 downTo 0) append(if (v shr i and 1 == 1) ONE else ZERO)
        }
    }

    /** The text, if [from] wrote it. Null if somebody else did, or it does not say. */
    fun read(inside: String, from: String): String? {
        if (inside.length < LENGTH) return null
        val text = inside.substring(0, inside.length - LENGTH)
        return if (inside.substring(text.length) == add("", from)) text else null
    }
}
