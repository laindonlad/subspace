package club.laindon.mesh.sim

import java.util.Random

/**
 * What people carry.
 *
 * Every radio figure here is an assumption to be replaced by the field test, not a measurement.
 * [tx] and [sens] are in dBm, with the antenna's losses already taken off. [kbs] is the rate a good
 * link gives the app, in kilobytes a second. [off] is the share of the time the maker's battery
 * saving has the app stopped. [discover] is the average seconds to notice someone in range.
 */
enum class Kind(
    val label: String,
    val share: Double,
    val tx: Double,
    val sens: Double,
    val kbs: Double,
    val longRange: Double,
    val wifi: Boolean,
    val off: Double,
    val discover: Double,
    val mesh: Boolean = true,
) {
    FLAGSHIP("Flagship Android", 0.11, 8.0, -96.0, 120.0, 0.75, true, 0.05, 7.0),
    MID("Mid-range Android", 0.20, 5.0, -94.0, 80.0, 0.30, false, 0.12, 9.0),
    BUDGET("Budget Android", 0.10, 2.0, -92.0, 45.0, 0.0, false, 0.25, 12.0),
    OLD("Old Android", 0.05, 1.0, -90.0, 30.0, 0.0, false, 0.10, 14.0),
    NO_PLAY("Android without Play", 0.02, 4.0, -93.0, 60.0, 0.0, false, 0.20, 10.0),
    IPHONE("iPhone", 0.45, 0.0, 0.0, 0.0, 0.0, false, 1.0, 0.0, mesh = false),
    NONE("No smartphone", 0.07, 0.0, 0.0, 0.0, 0.0, false, 1.0, 0.0, mesh = false),
    HUB_PHONE("Hub phone", 0.0, 4.0, -93.0, 80.0, 0.0, false, 0.0, 5.0),
    HUB_PC("Hub PC", 0.0, 8.0, -96.0, 60.0, 0.0, false, 0.0, 4.0);

    companion object {
        fun pick(r: Random): Kind {
            var x = r.nextDouble() * entries.sumOf { it.share }
            for (k in entries) {
                x -= k.share
                if (x < 0) return k
            }
            return MID
        }
    }
}
