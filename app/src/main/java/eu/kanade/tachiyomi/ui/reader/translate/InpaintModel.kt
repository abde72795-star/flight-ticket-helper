package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * The supported background restoration backends.
 * Shinpo UV is the local Ascent colour-propagation inpainter; Hayai Nano is the bundled neural model;
 * OpenCV remains the final compatibility fallback.
 */
enum class InpaintModel(val id: String, val label: String) {
    HAYAI_NANO("hayai_nano", "Hayai Nano"),
    ASCENT_UV("shinpo_uv", "Shinpo UV · Ascent"),
    OPENCV("opencv", "OpenCV"),
    ;

    /** The next available backend in the background restoration cycle. */
    fun next(step: Int): InpaintModel = entries[(ordinal + step).mod(entries.size)]

    companion object {
        fun fromId(id: String) = when (id) {
            "lama", "manga_lama", "hayai", "mat", "aot_gan" -> HAYAI_NANO
            "ascent", "ascent_uv", "shinpo_uv" -> ASCENT_UV
            else -> entries.firstOrNull { it.id == id } ?: OPENCV
        }
    }
}
// KMK <--
