package eu.kanade.tachiyomi.ui.reader.translate

/**
 * Language-to-recogniser routing for the selected Paddle detector.
 * This selects a recognition head only; it never changes the user's manually selected OCR engine.
 * PP-OCRv6 Manga remains a separately selected Japanese/Chinese manga profile.
 */
internal object OcrLanguageProfiles {
    private const val PREFIX = "PaddlePaddle/"

    private val latinLanguages = setOf(
        "af", "az", "bs", "ca", "cs", "cy", "da", "de", "et", "eu", "fi", "fr", "ga", "gl",
        "hr", "hu", "id", "is", "it", "la", "lb", "lt", "lv", "mi", "ms", "mt", "nl", "no",
        "oc", "pl", "pt", "qu", "rm", "ro", "rs_latin", "sk", "sl", "sq", "sv", "sw",
        "tl", "tr", "uz", "vi",
    )
    private val cyrillicLanguages = setOf(
        "bg", "mn", "ab", "ady", "kbd", "av", "dar", "inh", "ce", "lki", "lez", "tab", "kk",
        "ky", "tg", "mk", "tt", "cv", "ba", "mhr", "mo", "udm", "kv", "os", "bua", "xal",
        "tyv", "sah", "kaa", "sr",
    )
    private val arabicLanguages = setOf("ar", "fa", "ug", "ur", "ps", "ku", "sd", "bal")
    private val devanagariLanguages = setOf("hi", "mr", "ne", "bh", "mai", "ang", "bho", "mah", "sck", "new", "gom", "sa", "bgc")

    fun recognitionRepository(language: String, mobileV5: Boolean): String {
        // Preserve the BCP-47 script subtag: a language name alone is not enough for
        // multilingual languages such as Kurdish, Serbian, Azerbaijani and Uzbek.
        val normalized = language.trim().lowercase().replace('_', '-')
        // Preserve the historical internal alias while accepting standard BCP-47 tags.
        val legacyLatinSerbian = normalized == "rs-latin" || normalized == "rs-latn"
        val subtags = normalized.split('-').filter { it.isNotBlank() }
        val rawCode = subtags.firstOrNull().orEmpty()
        val code = if (legacyLatinSerbian) "sr" else rawCode
        val script = if (legacyLatinSerbian) "latn" else subtags.firstOrNull { it.length == 4 }
        val forcedFamily = when (script) {
            "arab" -> "arabic"
            "latn" -> "latin"
            "cyrl" -> "cyrillic"
            "grek" -> "greek"
            "thai" -> "thai"
            "deva" -> "devanagari"
            "taml" -> "tamil"
            "telu" -> "telugu"
            else -> null
        }
        return when {
            forcedFamily == "arabic" -> PREFIX + "arabic_PP-OCRv5_mobile_rec_onnx"
            forcedFamily == "latin" -> PREFIX + "latin_PP-OCRv5_mobile_rec_onnx"
            forcedFamily == "cyrillic" && code in setOf("ru", "uk", "be") ->
                PREFIX + "eslav_PP-OCRv5_mobile_rec_onnx"
            forcedFamily == "cyrillic" -> PREFIX + "cyrillic_PP-OCRv5_mobile_rec_onnx"
            forcedFamily == "greek" -> PREFIX + "el_PP-OCRv5_mobile_rec_onnx"
            forcedFamily == "thai" -> PREFIX + "th_PP-OCRv5_mobile_rec_onnx"
            forcedFamily == "devanagari" -> PREFIX + "devanagari_PP-OCRv5_mobile_rec_onnx"
            forcedFamily == "tamil" -> PREFIX + "ta_PP-OCRv5_mobile_rec_onnx"
            forcedFamily == "telugu" -> PREFIX + "te_PP-OCRv5_mobile_rec_onnx"
            code == "ko" -> PREFIX + "korean_PP-OCRv5_mobile_rec_onnx"
            code in arabicLanguages -> PREFIX + "arabic_PP-OCRv5_mobile_rec_onnx"
            code == "ru" || code == "uk" || code == "be" -> PREFIX + "eslav_PP-OCRv5_mobile_rec_onnx"
            code in cyrillicLanguages -> PREFIX + "cyrillic_PP-OCRv5_mobile_rec_onnx"
            code == "el" -> PREFIX + "el_PP-OCRv5_mobile_rec_onnx"
            code == "th" -> PREFIX + "th_PP-OCRv5_mobile_rec_onnx"
            code in devanagariLanguages -> PREFIX + "devanagari_PP-OCRv5_mobile_rec_onnx"
            code == "ta" -> PREFIX + "ta_PP-OCRv5_mobile_rec_onnx"
            code == "te" -> PREFIX + "te_PP-OCRv5_mobile_rec_onnx"
            code in latinLanguages -> PREFIX + "latin_PP-OCRv5_mobile_rec_onnx"
            code == "en" && mobileV5 -> PREFIX + "en_PP-OCRv5_mobile_rec_onnx"
            else -> if (mobileV5) PaddleOcrMath.V5_DEFAULT_REC_REPO else PaddleOcrMath.DEFAULT_REC_REPO
        }
    }

    fun profileLabel(language: String, mobileV5: Boolean = false): String = when (recognitionRepository(language, mobileV5)) {
        PREFIX + "arabic_PP-OCRv5_mobile_rec_onnx" -> "Arabic-script recogniser"
        PREFIX + "eslav_PP-OCRv5_mobile_rec_onnx" -> "East-Slavic recogniser"
        PREFIX + "cyrillic_PP-OCRv5_mobile_rec_onnx" -> "Cyrillic-script recogniser"
        PREFIX + "korean_PP-OCRv5_mobile_rec_onnx" -> "Korean recogniser"
        PREFIX + "latin_PP-OCRv5_mobile_rec_onnx" -> "Latin-script recogniser"
        PREFIX + "en_PP-OCRv5_mobile_rec_onnx" -> "English recogniser"
        PREFIX + "devanagari_PP-OCRv5_mobile_rec_onnx" -> "Devanagari recogniser"
        PREFIX + "th_PP-OCRv5_mobile_rec_onnx" -> "Thai recogniser"
        PREFIX + "el_PP-OCRv5_mobile_rec_onnx" -> "Greek recogniser"
        PREFIX + "ta_PP-OCRv5_mobile_rec_onnx" -> "Tamil recogniser"
        PREFIX + "te_PP-OCRv5_mobile_rec_onnx" -> "Telugu recogniser"
        else -> if (language == "ja" || language == "zh") {
            "Default recogniser; choose PP-OCRv6 Manga for manga-specialised CJK"
        } else "Default multilingual recogniser"
    }
}
