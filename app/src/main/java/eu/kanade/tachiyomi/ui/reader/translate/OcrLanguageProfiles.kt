package eu.kanade.tachiyomi.ui.reader.translate

/**
 * Language-specific recognition heads used by the selected Paddle detector.
 *
 * This is recogniser routing only: it does not switch the user's manually selected OCR engine.
 * PP-OCRv6 Manga remains a separately selected Japanese/Chinese manga profile.
 */
internal object OcrLanguageProfiles {
    private const val PREFIX = "PaddlePaddle/"

    private val latinLanguages = setOf(
        "fr", "es", "de", "it", "pt", "nl", "pl", "tr", "id", "vi", "ro", "cs", "sv", "hu", "ms", "fi", "da", "no",
    )

    /** Returns the language-specific PP-OCRv5 recogniser, or the selected profile's default head. */
    fun recognitionRepository(language: String, mobileV5: Boolean): String = when (language.lowercase().substringBefore('-')) {
        "ko" -> PREFIX + "korean_PP-OCRv5_mobile_rec_onnx"
        // The published Arabic-family recogniser covers Arabic, Persian and Urdu.
        "ar", "fa", "ur" -> PREFIX + "arabic_PP-OCRv5_mobile_rec_onnx"
        "ru", "uk", "bg" -> PREFIX + "cyrillic_PP-OCRv5_mobile_rec_onnx"
        "el" -> PREFIX + "el_PP-OCRv5_mobile_rec_onnx"
        "th" -> PREFIX + "th_PP-OCRv5_mobile_rec_onnx"
        "hi" -> PREFIX + "devanagari_PP-OCRv5_mobile_rec_onnx"
        "ta" -> PREFIX + "ta_PP-OCRv5_mobile_rec_onnx"
        "te" -> PREFIX + "te_PP-OCRv5_mobile_rec_onnx"
        in latinLanguages -> PREFIX + "latin_PP-OCRv5_mobile_rec_onnx"
        else -> if (mobileV5) PaddleOcrMath.V5_DEFAULT_REC_REPO else PaddleOcrMath.DEFAULT_REC_REPO
    }

    /** Human-readable audit label; useful in diagnostics without exposing model download internals. */
    fun profileLabel(language: String): String = when (language.lowercase().substringBefore('-')) {
        "ar", "fa", "ur" -> "Arabic-family recogniser (PP-OCRv5)"
        "ko" -> "Korean recogniser (PP-OCRv5)"
        "ru", "uk", "bg" -> "Cyrillic recogniser (PP-OCRv5)"
        "el" -> "Greek recogniser (PP-OCRv5)"
        "th" -> "Thai recogniser (PP-OCRv5)"
        "hi" -> "Devanagari recogniser (PP-OCRv5)"
        "ta" -> "Tamil recogniser (PP-OCRv5)"
        "te" -> "Telugu recogniser (PP-OCRv5)"
        in latinLanguages -> "Latin recogniser (PP-OCRv5)"
        "ja", "zh" -> "Default recogniser; choose PP-OCRv6 Manga for manga-specialised CJK"
        else -> "Default multilingual recogniser"
    }
}
