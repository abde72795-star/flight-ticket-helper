package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * The only background restoration engine: Shinpo UV, the local colour-propagation inpainter.
 * Saved choices of removed engines (Hayai Nano, OpenCV) resolve to it.
 */
enum class InpaintModel(val id: String, val label: String) {
    ASCENT_UV("shinpo_uv", "Shinpo UV"),
    ;

    companion object {
        @Suppress("UNUSED_PARAMETER")
        fun fromId(id: String) = ASCENT_UV
    }
}
// KMK <--
