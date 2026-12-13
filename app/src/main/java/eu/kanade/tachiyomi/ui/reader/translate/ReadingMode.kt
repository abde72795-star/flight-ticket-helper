package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * How the reading level reads a page: the engine chain each level uses, as Ascent does.
 * [sure] is the confidence at which the quick recogniser's reading is kept instead of reading the line
 * again with the full recogniser (above 1.0 means never keep it).
 */
internal enum class ReadingMode(val sure: Float) {
    /** ML Kit alone. */
    ML_KIT(0.85f),

    /** PP-OCR's quick recogniser, the full one only where it is unsure. */
    PP_TINY(0.85f),

    /** ML Kit first, then PP-OCR for what ML Kit doubted or missed. */
    ML_PLUS_PP(0.97f),

    /** PP-OCR with a stricter quick-reading gate. */
    PP_FAST(0.97f),

    /** PP-OCR with the full recogniser on every line. */
    PP_FULL(2.0f),
    ;

    companion object {
        /**
         * Fastest: ML Kit. Balanced: ML Kit then PP-OCR for Japanese and Korean (and while the language is
         * still unknown), PP-OCR's quick recogniser for the rest. Careful: PP-OCR with the stricter gate.
         */
        fun forLevel(level: Int, language: String): ReadingMode = when (level.coerceIn(0, 2)) {
            0 -> ML_KIT
            1 -> {
                val code = language.substringBefore('-').substringBefore('_').lowercase()
                if (code == "ja" || code == "ko" || code == TranslationLanguages.AUTO) ML_PLUS_PP else PP_TINY
            }
            else -> PP_FAST
        }
    }
}
// KMK <--
