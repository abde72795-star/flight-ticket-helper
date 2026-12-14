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


internal enum class ReadingEngineRoute {
    ML_KIT, ML_PLUS_PP, PP_V6_QUICK, PP_MANGA_V6, PP_V5_VERTICAL, PP_V6_SMALL,
}

/** Route each level to a recogniser that supports the language's script and text orientation. */
internal fun ReadingMode.engineRoute(language: String): ReadingEngineRoute {
    val code = language.substringBefore('-').substringBefore('_').lowercase()
    return when {
        this == ReadingMode.ML_KIT -> ReadingEngineRoute.ML_KIT
        this == ReadingMode.ML_PLUS_PP -> ReadingEngineRoute.ML_PLUS_PP
        code == TranslationLanguages.AUTO -> ReadingEngineRoute.ML_PLUS_PP
        OcrLanguageProfiles.prefersManga(language) -> ReadingEngineRoute.PP_MANGA_V6
        code == "ko" || code == "kor" || code == "korean" -> ReadingEngineRoute.PP_V5_VERTICAL
        this == ReadingMode.PP_FULL -> ReadingEngineRoute.PP_V6_SMALL
        else -> ReadingEngineRoute.PP_V6_QUICK
    }
}
// KMK <--
