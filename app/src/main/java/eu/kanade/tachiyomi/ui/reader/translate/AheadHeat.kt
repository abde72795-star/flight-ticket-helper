package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * How far ahead pages may be read for the heat the phone reports. Reading ahead works the processor while nobody
 * is waiting for the result, so it is what gives way first; the page on screen is translated whatever the heat.
 */
internal object AheadHeat {
    // The values of PowerManager.THERMAL_STATUS_*.
    private const val MODERATE = 2
    private const val SEVERE = 3

    const val WARM_PAGES = 2

    fun pages(thermalStatus: Int): Int = when {
        thermalStatus >= SEVERE -> 0
        thermalStatus >= MODERATE -> WARM_PAGES
        else -> Int.MAX_VALUE
    }
}
// KMK <--
