package eu.kanade.tachiyomi.ui.reader.translate

import java.util.Locale

/**
 * PP-OCR recogniser routing by BCP-47 language and script.
 *
 * The family lists follow PaddleOCR's published PP-OCRv5 multilingual model table.
 * Script subtags take precedence for languages that are written in more than one script.
 * This selects a recognition head inside the chosen Paddle engine; it does not switch
 * the user's manually selected engine.
 */
internal object OcrLanguageProfiles {
    private const val PREFIX = "PaddlePaddle/"

    private val latinLanguages = setOf(
        "af", "az", "bs", "ca", "cs", "cy", "da", "de", "es", "et", "eu", "fi", "fr", "ga", "gl",
        "hr", "hu", "id", "is", "it", "ku", "la", "lb", "lt", "lv", "mi", "ms", "mt", "nl",
        "no", "oc", "pi", "pl", "pt", "qu", "rm", "ro", "rs_latin", "sk", "sl", "sq", "sv",
        "sw", "tl", "tr", "uz", "vi",
    )

    private val eastSlavicLanguages = setOf("ru", "uk", "be")

    private val cyrillicLanguages = setOf(
        "rs_cyrillic", "bg", "mn", "ab", "ady", "kbd", "av", "dar", "inh", "ce", "lki", "lez",
        "tab", "kk", "ky", "tg", "mk", "tt", "cv", "ba", "mhr", "mo", "udm", "kv", "os", "bua",
        "xal", "tyv", "sah", "kaa",
    )

    private val arabicLanguages = setOf("ar", "fa", "ug", "ur", "ps", "ku", "sd", "bal")

    private val devanagariLanguages = setOf(
        "hi", "mr", "ne", "bh", "mai", "ang", "bho", "mah", "sck", "new", "gom", "sa", "bgc",
    )

    private data class LanguageTag(val language: String, val script: String?, val legacyCode: String)

    private fun parse(tag: String): LanguageTag {
        val original = tag.trim().lowercase(Locale.ROOT)
        val normalized = original.replace('_', '-')
        val parts = normalized.split('-').filter(String::isNotBlank)
        val language = parts.firstOrNull().orEmpty()
        val script = parts.firstOrNull { it.length == 4 && it.all(Char::isLetter) }
        val legacy = when {
            original == "rs_latin" || normalized == "rs-latin" -> "rs_latin"
            original == "rs_cyrillic" || normalized == "rs-cyrillic" -> "rs_cyrillic"
            else -> language
        }
        return LanguageTag(language, script, legacy)
    }

    fun recognitionRepository(language: String, mobileV5: Boolean): String {
        val tag = parse(language)
        val code = tag.language
        val family = when (tag.script) {
            "arab" -> "arabic"
            "latn" -> "latin"
            "cyrl" -> if (code in eastSlavicLanguages) "eslav" else "cyrillic"
            else -> null
        }

        val model = when {
            code == "ko" || code == "korean" -> "korean"
            family != null -> family
            tag.legacyCode == "rs_latin" -> "latin"
            tag.legacyCode == "rs_cyrillic" -> "cyrillic"
            code in eastSlavicLanguages -> "eslav"
            code in arabicLanguages -> "arabic"
            code in cyrillicLanguages -> "cyrillic"
            code in latinLanguages -> "latin"
            code in devanagariLanguages -> "devanagari"
            code == "th" -> "th"
            code == "el" -> "el"
            code == "ta" -> "ta"
            code == "te" -> "te"
            code == "en" && mobileV5 -> "en"
            else -> null
        }

        return when (model) {
            "korean" -> PREFIX + "korean_PP-OCRv5_mobile_rec_onnx"
            "arabic" -> PREFIX + "arabic_PP-OCRv5_mobile_rec_onnx"
            "eslav" -> PREFIX + "eslav_PP-OCRv5_mobile_rec_onnx"
            "cyrillic" -> PREFIX + "cyrillic_PP-OCRv5_mobile_rec_onnx"
            "latin" -> PREFIX + "latin_PP-OCRv5_mobile_rec_onnx"
            "devanagari" -> PREFIX + "devanagari_PP-OCRv5_mobile_rec_onnx"
            "th" -> PREFIX + "th_PP-OCRv5_mobile_rec_onnx"
            "el" -> PREFIX + "el_PP-OCRv5_mobile_rec_onnx"
            "ta" -> PREFIX + "ta_PP-OCRv5_mobile_rec_onnx"
            "te" -> PREFIX + "te_PP-OCRv5_mobile_rec_onnx"
            "en" -> PREFIX + "en_PP-OCRv5_mobile_rec_onnx"
            else -> if (mobileV5) PaddleOcrMath.V5_DEFAULT_REC_REPO else PaddleOcrMath.DEFAULT_REC_REPO
        }
    }

    /**
     * Resolve AUTO to a Latin-script recogniser when at least two observed letters are overwhelmingly Latin.
     * This affects missed-region/second-look recognition, never the user's translation language.
     */
    fun recognitionLanguage(language: String, blocks: List<TextBlock>): String {
        if (language != TranslationLanguages.AUTO || prefersManga(language, blocks)) return language
        var letters = 0
        var latin = 0
        for (block in blocks) {
            for (char in block.text) {
                if (!char.isLetter()) continue
                letters++
                if (Character.UnicodeScript.of(char.code) == Character.UnicodeScript.LATIN) latin++
            }
        }
        return if (latin >= 2 && letters > 0 && latin * 100 >= letters * 85) "und-Latn" else language
    }

    /** Whether an automatic or explicit page is sufficiently Latin to use the V5 Latin reader. */
    fun prefersLatin(language: String, blocks: List<TextBlock>): Boolean {
        if (language != TranslationLanguages.AUTO) {
            val tag = parse(language)
            return tag.script == "latn" || tag.legacyCode == "rs_latin" ||
                tag.language == "en" || tag.language in latinLanguages
        }
        return recognitionLanguage(language, blocks) == "und-Latn"
    }

    /** Prefer the manga-trained FP32 recogniser for explicit or observed Japanese/Chinese pages. */
    fun prefersManga(language: String, blocks: List<TextBlock> = emptyList()): Boolean {
        val code = parse(language).language
        val explicitCjk = code in setOf("ja", "jpn", "japan", "zh", "cmn", "yue", "ch", "chinese")
        val detectedCjk = blocks.any {
            ScriptDetector.detect(it.text) in setOf(Script.JAPANESE, Script.CHINESE)
        }
        return explicitCjk || detectedCjk
    }

    // KMK -->
    /**
     * Whether the manga recogniser reads a page. On Chinese it answers with Japanese forms and is very sure
     * of them, so it serves Japanese only: the chosen language, or on automatic a page with enough kana.
     */
    fun usesMangaModel(language: String, blocks: List<TextBlock> = emptyList()): Boolean {
        val code = parse(language).language
        if (code == "ja" || code == "jpn" || code == "japan") return true
        if (code in setOf("zh", "cmn", "yue", "ch", "chinese")) return false
        var kana = 0
        var han = 0
        for (block in blocks) {
            for (char in block.text) {
                if (!Character.isLetter(char)) continue
                if (char.code in 0x3040..0x30FF) kana++
                if (char.code in 0x3400..0x9FFF) han++
            }
        }
        return kana > 0 && kana * 4 >= kana + han
    }
    // KMK <--

    fun profileLabel(language: String, mobileV5: Boolean = false): String {
        val repository = recognitionRepository(language, mobileV5)
        return when {
            repository.contains("arabic_") -> "Arabic-script recogniser"
            repository.contains("eslav_") -> "East-Slavic recogniser"
            repository.contains("cyrillic_") -> "Cyrillic recogniser"
            repository.contains("korean_") -> "Korean recogniser"
            repository.contains("latin_") -> "Latin-script recogniser"
            repository.contains("devanagari_") -> "Devanagari recogniser"
            repository.contains("th_PP-") -> "Thai recogniser"
            repository.contains("el_PP-") -> "Greek recogniser"
            repository.contains("ta_PP-") -> "Tamil recogniser"
            repository.contains("te_PP-") -> "Telugu recogniser"
            repository.contains("en_PP-") -> "English recogniser"
            else -> if (parse(language).language in setOf("ja", "zh")) {
                "CJK default recogniser; Manga profile is preferred for Japanese/Chinese comics"
            } else {
                "Default multilingual recogniser"
            }
        }
    }
}
