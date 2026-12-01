package club.laindon.mesh.art

import club.laindon.mesh.core.Rooms

/**
 * The pictures, as numbers: icons, the logo, the scene behind the status, and the colours of people.
 *
 * Here so that the phone (Compose) and the PC (Swing) draw one set rather than two that drift. Nothing
 * here draws. Paths are SVG path data kept to absolute M, L, C, Q and Z, which is all the PC's parser
 * understands.
 *
 * Drawn rather than shipped as images: no files, no sizes to choose between, and nothing to download.
 */
object Art {

    /** On a 24 by 24 grid. [line] is stroked [STROKE] wide with round ends, [solid] is filled. */
    class Icon(val line: String = "", val solid: String = "")

    const val GRID = 24f
    const val STROKE = 1.8f

    private const val STAR_SHAPE =
        "M12 3.5 L14.6 8.9 L20.5 9.7 L16.2 13.8 L17.3 19.7 L12 16.8 L6.7 19.7 L7.8 13.8 L3.5 9.7 L9.4 8.9 Z"

    val MAIL = Icon(box(3.5f, 5.5f, 17f, 13f, 2.5f) + "M4.5 8 L12 13.5 L19.5 8")
    val PEN = Icon("M4 20 L5 15.5 L16 4.5 Q17 3.5 18 4.5 L19.5 6 Q20.5 7 19.5 8 L8.5 19 Z M14 6.5 L17.5 10")
    val SEND = Icon("M3.5 11.5 L20.5 4 L14.5 20.5 L11 13.5 Z M11 13.5 L20.5 4")
    val BOARD = Icon(
        box(3.5f, 4f, 17f, 12f, 2f) + "M7.5 8.5 L16.5 8.5 M7.5 11.7 L13 11.7 M9 16 L7.5 20.5 M15 16 L16.5 20.5",
    )
    val PERSON = Icon(ring(12f, 8f, 3.8f) + "M4.5 20 C4.5 16 8 14.2 12 14.2 C16 14.2 19.5 16 19.5 20")
    val HUB = Icon(
        "M12 11 L12 20.5 M8.5 20.5 L15.5 20.5 M7.8 13.2 C5.5 10.9 5.5 7.1 7.8 4.8 " +
            "M16.2 4.8 C18.5 7.1 18.5 10.9 16.2 13.2",
        ring(12f, 9f, 2.2f),
    )
    val TICK = Icon("M5 12.5 L10 17.5 L19 7")
    val HOPS = Icon(
        "M6.2 15.2 L10.9 8.7 M13.1 8.7 L17.8 15.2",
        ring(5f, 17f, 2.4f) + ring(12f, 7f, 2.4f) + ring(19f, 17f, 2.4f),
    )
    val WARNING = Icon("M12 4 L21 19.5 L3 19.5 Z M12 10 L12 13.8", ring(12f, 16.7f, 1f))
    val INFO = Icon(ring(12f, 12f, 8.5f) + "M12 11 L12 16.5", ring(12f, 7.8f, 1.2f))
    val SEARCH = Icon(ring(10.5f, 10.5f, 6f) + "M15 15 L20 20")
    val REPLY = Icon("M10 6 L4.5 11 L10 16 M4.5 11 L14 11 C18 11 20 14 20 18")
    val BIN = Icon(
        "M4.5 7 L19.5 7 M9 7 L9 4.5 L15 4.5 L15 7 M6.5 7 L7.5 20 L16.5 20 L17.5 7 " +
            "M10.3 10.5 L10.5 16.5 M13.7 10.5 L13.5 16.5",
    )
    val BLOCK = Icon(ring(12f, 12f, 8f) + "M6.4 6.4 L17.6 17.6")
    val STAR = Icon(STAR_SHAPE)
    val STARRED = Icon(STAR_SHAPE, STAR_SHAPE)
    val PLUS = Icon("M12 5 L12 19 M5 12 L19 12")
    val SCAN = Icon(
        "M4 8.5 L4 4 L8.5 4 M15.5 4 L20 4 L20 8.5 M20 15.5 L20 20 L15.5 20 M8.5 20 L4 20 L4 15.5 M7.5 12 L16.5 12",
    )
    val BACK = Icon("M15 5 L8 12 L15 19")
    val COPY = Icon(box(8.5f, 8.5f, 11f, 11.5f, 2f) + "M15.5 8.5 L15.5 4 L4.5 4 L4.5 15.5 L8.5 15.5")
    val PLAY = Icon("M7.5 5 L18.5 12 L7.5 19 Z")
    val STOP = Icon(box(6.5f, 6.5f, 11f, 11f, 1.5f))
    val LOG = Icon(
        "M8.5 6.5 L20 6.5 M8.5 12 L20 12 M8.5 17.5 L20 17.5",
        ring(4.5f, 6.5f, 1.2f) + ring(4.5f, 12f, 1.2f) + ring(4.5f, 17.5f, 1.2f),
    )
    val BLUETOOTH = Icon("M7 7.5 L17 16.5 L12 21 L12 3 L17 7.5 L7 16.5")
    val WIFI = Icon(
        "M3 10 C8 5 16 5 21 10 M6.2 13.4 C9.5 10.2 14.5 10.2 17.8 13.4 M9.3 16.6 C10.8 15.2 13.2 15.2 14.7 16.6",
        ring(12f, 19.4f, 1.2f),
    )
    val PHONE = Icon(box(6.5f, 3f, 11f, 18f, 2.2f) + "M10.5 18 L13.5 18")
    val DOWNLOAD = Icon("M12 4 L12 15 M7.5 10.5 L12 15 L16.5 10.5 M4.5 19.5 L19.5 19.5")
    val SHARE = Icon(
        "M7.2 10.9 L15.8 6.6 M7.2 13.1 L15.8 17.4",
        ring(5f, 12f, 2.4f) + ring(18f, 5.5f, 2.4f) + ring(18f, 18.5f, 2.4f),
    )
    val HOME = Icon("M4 11.5 L12 4.5 L20 11.5 M6 10 L6 19.5 L18 19.5 L18 10 M10 19.5 L10 14 L14 14 L14 19.5")
    val BATTERY = Icon(box(3f, 8f, 16f, 8.5f, 2f) + "M21.5 11 L21.5 13.5", "M5.5 10.5 L12 10.5 L12 14 L5.5 14 Z")
    val KEY = Icon(ring(8f, 15.5f, 4f) + "M11 12.5 L19.5 4 M16 7.5 L19 10.5")
    val CHAT = Icon(
        "M6 4.5 L18 4.5 Q20.5 4.5 20.5 7 L20.5 14 Q20.5 16.5 18 16.5 L12 16.5 L7.5 20.5 L7.5 16.5 L6 16.5 " +
            "Q3.5 16.5 3.5 14 L3.5 7 Q3.5 4.5 6 4.5 Z",
    )
    val AID = Icon(
        "M9.5 4 L14.5 4 L14.5 9.5 L20 9.5 L20 14.5 L14.5 14.5 L14.5 20 L9.5 20 L9.5 14.5 L4 14.5 L4 9.5 L9.5 9.5 Z",
    )
    val FOOD = Icon("M7 4 L7 20 M4.5 4 L4.5 8 Q4.5 10.5 7 10.5 Q9.5 10.5 9.5 8 L9.5 4 M17 20 L17 4 C14 6 13.6 10 14 13 L17 13")
    val WATER = Icon("M12 3.5 C9 8 6 11 6 14.5 C6 18 8.7 20.5 12 20.5 C15.3 20.5 18 18 18 14.5 C18 11 15 8 12 3.5 Z")
    val POWER = Icon("M13 3 L5.5 13.5 L11.5 13.5 L10.5 21 L18.5 10 L12.5 10 Z")
    val PEOPLE = Icon(
        ring(9f, 8.5f, 3.2f) + "M3 19.5 C3 15.8 5.8 14.2 9 14.2 C12.2 14.2 15 15.8 15 19.5 " +
            "M15.5 5.6 C18.6 6 18.6 11 15.5 11.4 M17.5 14.6 C20 15.2 21 17 21 19.5",
    )
    val TRAVEL = Icon(
        "M4 16.5 L4 12.5 L6.5 7 L17.5 7 L20 12.5 L20 16.5 Z M4 12.5 L20 12.5 M6.5 16.5 L6.5 18.8 M17.5 16.5 L17.5 18.8",
    )
    val HELP = Icon(
        ring(12f, 12f, 8.2f) + ring(12f, 12f, 3.4f) +
            "M6.2 6.2 L9.6 9.6 M14.4 14.4 L17.8 17.8 M17.8 6.2 L14.4 9.6 M9.6 14.4 L6.2 17.8",
    )

    // ---- the logo: a message made of hops ---------------------------------
    // The launcher icons in app/src/main/res are hand copies of these three paths.

    /** The bubble, on the same grid. */
    const val MARK_BUBBLE =
        "M6 2.5 L18 2.5 Q22 2.5 22 6.5 L22 13.5 Q22 17.5 18 17.5 L13 17.5 L8 22 L8 17.5 L6 17.5 " +
            "Q2 17.5 2 13.5 L2 6.5 Q2 2.5 6 2.5 Z"

    /** Cut into it: three nodes and the two hops between them. */
    const val MARK_LINE = "M7 7.4 L12 12.8 L17 7.4"
    const val MARK_LINE_WIDTH = 1.5f
    val MARK_NODES = ring(7f, 7.2f, 1.9f) + ring(17f, 7.2f, 1.9f) + ring(12f, 13f, 1.9f)

    // ---- the scene behind the status --------------------------------------

    /**
     * x is a share of the mesh's width and y of the scene's height. The first is this device, and the
     * rest light as peers link.
     */
    class Node(val x: Float, val y: Float)

    val NODES = listOf(
        Node(.47f, .40f),
        Node(.24f, .22f), Node(.71f, .20f), Node(.78f, .54f), Node(.20f, .58f), Node(.94f, .36f),
        Node(.02f, .36f), Node(.53f, .10f), Node(.98f, .64f), Node(.04f, .12f),
    )

    /** Pairs of indices into [NODES]. The first five are this device's own links, in the order they light. */
    val LINKS = listOf(
        0 to 1, 0 to 2, 0 to 3, 0 to 4, 0 to 5,
        1 to 6, 4 to 6, 1 to 7, 2 to 7, 2 to 5, 3 to 8, 5 to 8, 6 to 9, 1 to 9, 3 to 5,
    )
    const val OWN_LINKS = 5

    /**
     * The mesh keeps to the right, clear of the words on a narrow phone, and is never so wide for its
     * height that a big window flattens it. The margin is a share of the height.
     */
    const val MESH_SHARE = .33f
    const val MESH_ASPECT = 2.1f
    const val MESH_MARGIN = .08f

    /** Rooftops, repeated along the bottom: x and height, both as a share of the scene's height. */
    val ROOFS = listOf(
        0f to .08f, .06f to .08f, .06f to .13f, .20f to .22f, .34f to .13f, .34f to .10f, .46f to .10f,
        .46f to .19f, .50f to .19f, .50f to .26f, .55f to .26f, .55f to .19f, .78f to .19f, .78f to .11f,
        .92f to .20f, 1.06f to .11f, 1.06f to .14f, 1.20f to .22f, 1.34f to .14f, 1.34f to .08f, 1.50f to .08f,
    )
    const val ROOFS_WIDTH = 1.5f

    // ---- colours, as 0xRRGGBB ---------------------------------------------

    const val SKY_TOP = 0x0A2A3A
    const val SKY_LOW = 0x14604A
    const val SKY_TOP_OFF = 0x161E24
    const val SKY_LOW_OFF = 0x26323A
    const val TOWN = 0x0A1318
    const val MINT = 0x7FE0B0
    const val TEAL = 0x3CC6D8
    const val SNOW = 0xF2FFF8
    const val AMBER = 0xFFC46B
    const val INK = 0x07140D

    /** Light enough for [INK] on top of any of them, on a dark screen or a light one. */
    private val PEOPLE_COLOURS = intArrayOf(
        0x7FE0B0, 0x6FD3E3, 0x9DB8FF, 0xC9A6FF, 0xFFA8C5, 0xFFB38A, 0xFFD36E, 0xB9DD72,
    )

    /**
     * Only to tell people apart in a list. Eight colours and the first letters of a name anyone can
     * choose prove nothing about who it is, which is why the trust mark is separate.
     */
    fun colourOf(mailboxId: String): Int =
        PEOPLE_COLOURS[Math.floorMod(mailboxId.hashCode(), PEOPLE_COLOURS.size)]

    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")

    /** One or two letters for a disc, or "?" for a name with none in it. */
    fun initials(name: String): String {
        val words = name.split(NOT_WORD).filter { it.isNotEmpty() }
        return when (words.size) {
            0 -> "?"
            1 -> first(words[0])
            else -> first(words[0]) + first(words.last())
        }
    }

    // By code point: a letter can be two chars, and half of one is not a letter.
    private fun first(word: String): String =
        String(Character.toChars(Character.toTitleCase(word.codePointAt(0))))

    /** A guess from the room's name. Whole words, or "aid" would be found in "said". */
    fun roomIcon(room: String): Icon {
        val key = Rooms.key(room)
        if (key == Rooms.key(Rooms.GENERAL)) return BOARD
        val words = key.split(NOT_WORD).toSet()
        return ROOM_WORDS.firstOrNull { (_, known) -> known.any { it in words } }?.first ?: CHAT
    }

    private val ROOM_WORDS = listOf(
        AID to setOf("aid", "medical", "medicine", "medicines", "doctor", "nurse", "health", "pharmacy"),
        WATER to setOf("water", "drink", "drinks"),
        FOOD to setOf("food", "meals", "meal", "kitchen", "cooking", "supplies"),
        POWER to setOf("power", "electric", "electricity", "charging", "generator", "solar", "light", "heating"),
        TRAVEL to setOf("transport", "travel", "lifts", "roads", "road", "traffic", "bus"),
        HOME to setOf("shelter", "housing", "home", "homes", "beds", "warm"),
        HELP to setOf("help", "needs", "need", "urgent", "emergency", "safety", "sos"),
        PEOPLE to setOf("people", "roll", "rollcall", "family", "missing", "neighbours", "volunteers", "children"),
    )

    // ---- shapes -----------------------------------------------------------

    private fun ring(x: Float, y: Float, r: Float): String {
        val k = r * .5523f
        return "M${x - r} $y C${x - r} ${y - k} ${x - k} ${y - r} $x ${y - r} " +
            "C${x + k} ${y - r} ${x + r} ${y - k} ${x + r} $y " +
            "C${x + r} ${y + k} ${x + k} ${y + r} $x ${y + r} " +
            "C${x - k} ${y + r} ${x - r} ${y + k} ${x - r} $y Z "
    }

    private fun box(x: Float, y: Float, w: Float, h: Float, r: Float): String {
        val a = x + w
        val b = y + h
        return "M${x + r} $y L${a - r} $y Q$a $y $a ${y + r} L$a ${b - r} Q$a $b ${a - r} $b " +
            "L${x + r} $b Q$x $b $x ${b - r} L$x ${y + r} Q$x $y ${x + r} $y Z "
    }
}
