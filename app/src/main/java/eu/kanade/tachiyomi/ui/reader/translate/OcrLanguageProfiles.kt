package eu.kanade.tachiyomi.ui.reader.translate

import java.util.Locale

/**
 * PP-OCRv5 mobile recogniser registry based on PaddleOCR's published language/model matrix.
 *
 * Checkmate proves that Ascent chooses recognisers by script and language, but the extracted
 * repository does not contain Ascent's private a9i script-to-model table. This registry therefore
 * uses the public, versioned PP-OCRv5 model catalogue and validates explicit script variants.
 */
internal object OcrLanguageProfiles {
    private const val PREFIX = "PaddlePaddle/"

    private val latinLanguages = setOf(
        "af", "az", "bs", "ca", "cs", "cy", "da", "de", "et", "eu", "fi", "fr", "ga", "gl",
        "hr", "hu", "id", "is", "it", "ku", "la", "lb", "lt", "lv", "mi", "ms", "mt", "nl",
        "no", "oc", "pi", "pl", "pt", "qu", "rm", "ro", "sk", "sl", "sq", "sv", "sw", "tl",
        "tr", "uz", "vi",
    )
    private val eastSlavicLanguages = setOf("ru", "uk", "be")
    private val cyrillicLanguages = setOf(
        "bg", "mn", "ab", "ady", "kbd", "av", "dar", "inh", "ce", "lki", "lez", "tab", "kk",
        "ky", "tg", "mk", "tt", "cv", "ba", "mhr", "mo", "udm", "kv", "os", "bua", "xal",
        "tyv", "sah", "kaa",
    )
    private val arabicLanguages = setOf("ar", "fa", "ug", "ur", "ps", "ku", "sd", "bal")
    private val devanagariLanguages = setOf(
        "hi", "mr", "ne", "bh", "mai", "ang", "bho", "mah", "sck", "new", "gom", "sa", "bgc",
    )

    /** Model-supported identifiers plus useful ISO/BCP-47 aliases for the app's selector. */
    val supportedLanguageCodes: List<String> = listOf(
        "auto", "ch", "en", "fr", "de", "japan", "ko", "korean", "chinese_cht",
        "af", "it", "es", "bs", "pt", "cs", "cy", "da", "et", "ga", "hr", "hu",
        "rs_latin", "id", "oc", "is", "lt", "mi", "ms", "nl", "no", "pl", "sk",
        "sl", "sq", "sv", "sw", "tl", "tr", "uz", "la", "ru", "be", "uk", "th",
        "el", "az", "ku", "lv", "mt", "pi", "ro", "vi", "fi", "eu", "gl", "lb",
        "rm", "ca", "qu", "te", "sr", "rs_cyrillic", "bg", "mn", "ab", "ady", "kbd",
        "av", "dar", "inh", "ce", "lki", "lez", "tab", "kk", "ky", "tg", "mk",
        "tt", "cv", "ba", "mhr", "mo", "udm", "kv", "os", "bua", "xal", "tyv",
        "sah", "kaa", "ar", "fa", "ug", "ur", "ps", "sd", "bal", "hi", "mr",
        "ne", "bh", "mai", "ang", "bho", "mah", "sck", "new", "gom", "sa", "bgc",
        "ta",
    ))

    private data class Tag(val code: String, val script: String?)

    private fun parse(language: String): Tag {
        val normalized = language.trim().lowercase(Locale.ROOT).replace('_', '-')
        return when (normalized) {
            "rs-latin", "rs-latn" -> Tag("rs_latin", "latn")
            "rs-cyrillic", "rs-cyrl" -> Tag("rs_cyrillic", "cyrl")
            "sr-latn" -> Tag("sr", "latn")
            "sr-cyrl", "sr" -> Tag("sr", "cyrl")
            "japan" -> Tag("ja", null)
            "korean" -> Tag("ko", null)
            "ch" -> Tag("zh", null)
            "chinese-cht" -> Tag("zh", null)
            else -> {
                val parts = normalized.split('-').filter { it.isNotBlank() }
                Tag(parts.firstOrNull().orEmpty(), parts.firstOrNull { it.length == 4 })
            }
        }
    }

    fun isSupportedLanguage(language: String): Boolean {
        val tag = parse(language)
        if (tag.code == "auto") return true
        if (tag.script != null) {
            return when (tag.script) {
                "arab" -> tag.code in arabicLanguages
                "latn" -> tag.code in latinLanguages || tag.code in setOf("sr", "rs_latin")
                "cyrl" -> tag.code in cyrillicLanguages || tag.code in eastSlavicLanguages ||
                    tag.code in setOf("sr", "rs_cyrillic")
                "grek" -> tag.code == "el"
                "thai" -> tag.code == "th"
                "deva" -> tag.code in devanagariLanguages
                "taml" -> tag.code == "ta"
                "telu" -> tag.code == "te"
                "hani" -> tag.code == "zh"
                "jpan" -> tag.code == "ja"
                "kore" -> tag.code == "ko"
                else -> false
            }
        }
        return tag.code in supportedLanguageCodes
    }

    /**
     * Returns the recognition head for a supported language/script tag.
     * Unsupported explicit script combinations deliberately use the engine's default head;
     * Auto checks [isSupportedLanguage] first and asks for a language selection when necessary.
     */
    fun recognitionRepository(language: String, mobileV5: Boolean): String {
        val tag = parse(language)
        val code = tag.code
        val script = tag.script
        val family = when (script) {
            "arab" -> if (code in arabicLanguages) "arabic" else null
            "latn" -> if (code in latinLanguages || code in setOf("sr", "rs_latin")) "latin" else null
            "cyrl" -> when {
                code in eastSlavicLanguages -> "eslav"
                code in cyrillicLanguages || code in setOf("sr", "rs_cyrillic") -> "cyrillic"
                else -> null
            }
            "grek" -> if (code == "el") "greek" else null
            "thai" -> if (code == "th") "thai" else null
            "deva" -> if (code in devanagariLanguages) "devanagari" else null
            "taml" -> if (code == "ta") "tamil" else null
            "telu" -> if (code == "te") "telugu" else null
            "kore" -> if (code == "ko") "korean" else null
            else -> null
        }
        if (script != null && family == null && !isSupportedLanguage(language)) {
            return if (mobileV5) PaddleOcrMath.V5_DEFAULT_REC_REPO else PaddleOcrMath.DEFAULT_REC_REPO
        }
        return when {
            family == "arabic" || code in arabicLanguages -> PREFIX + "arabic_PP-OCRv5_mobile_rec_onnx"
            family == "latin" || code in latinLanguages || code == "rs_latin" ->
                PREFIX + "latin_PP-OCRv5_mobile_rec_onnx"
            family == "eslav" || code in eastSlavicLanguages ->
                PREFIX + "eslav_PP-OCRv5_mobile_rec_onnx"
            family == "cyrillic" || code in cyrillicLanguages || code == "rs_cyrillic" ->
                PREFIX + "cyrillic_PP-OCRv5_mobile_rec_onnx"
            family == "greek" || code == "el" -> PREFIX + "el_PP-OCRv5_mobile_rec_onnx"
            family == "thai" || code == "th" -> PREFIX + "th_PP-OCRv5_mobile_rec_onnx"
            family == "devanagari" || code in devanagariLanguages ->
                PREFIX + "devanagari_PP-OCRv5_mobile_rec_onnx"
            family == "tamil" || code == "ta" -> PREFIX + "ta_PP-OCRv5_mobile_rec_onnx"
            family == "telugu" || code == "te" -> PREFIX + "te_PP-OCRv5_mobile_rec_onnx"
            family == "korean" || code == "ko" -> PREFIX + "korean_PP-OCRv5_mobile_rec_onnx"
            code == "en" && mobileV5 -> PREFIX + "en_PP-OCRv5_mobile_rec_onnx"
            else -> if (mobileV5) PaddleOcrMath.V5_DEFAULT_REC_REPO else PaddleOcrMath.DEFAULT_REC_REPO
        }
    }

    /** Representative supported tag for an ML Kit-detected script on an Auto page. */
    fun languageForScript(script: Script): String? = when (script) {
        Script.LATIN -> "fr"
        Script.JAPANESE -> "ja"
        Script.KOREAN -> "ko"
        Script.CHINESE -> "zh"
        Script.ARABIC -> "ar"
        Script.CYRILLIC -> "rs_cyrillic"
        Script.GREEK -> "el"
        Script.THAI -> "th"
        Script.DEVANAGARI -> "hi"
        Script.TAMIL -> "ta"
        Script.TELUGU -> "te"
        Script.HEBREW, Script.OTHER -> null
    }

    fun displayName(language: String, locale: Locale = Locale.getDefault()): String {
        val tag = parse(language)
        return when (tag.code) {
            "auto" -> "Auto"
            "rs_latin" -> "Serbian (Latin)"
            "rs_cyrillic" -> "Serbian (Cyrillic)"
            "ja" -> Locale.JAPANESE.getDisplayLanguage(locale)
            "ko" -> Locale.KOREAN.getDisplayLanguage(locale)
            "zh" -> Locale.CHINESE.getDisplayLanguage(locale)
            else -> {
                val display = Locale.forLanguageTag(tag.code).getDisplayName(locale)
                if (display.isBlank() || display == tag.code) tag.code else display
            }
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
        else -> "Default multilingual recogniser"
    }
}
