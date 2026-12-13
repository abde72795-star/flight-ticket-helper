package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * The supported background restoration backends.
 * Hayai Inpaint Nano is the neural model built into the APK; OpenCV is the local fallback.
 */
enum class InpaintModel(val id: String, val label: String) {
    HAYAI_NANO("hayai_nano", "Hayai Nano"),
    OPENCV("opencv", "OpenCV");

    /** The next available backend in the two-engine cycle. */
    fun next(step: Int): InpaintModel = entries[(ordinal + step).mod(entries.size)]

    companion object {
        /** LaMa was removed: every older model selection moves to Hayai Nano. */
        fun fromId(id: String) = when (id) {
            "lama", "manga_lama", "hayai", "mat", "aot_gan", "ascent" -> HAYAI_NANO
            else -> entries.firstOrNull { it.id == id } ?: OPENCV
        }
    }
}
// KMK <--
