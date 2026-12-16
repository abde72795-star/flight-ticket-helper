package eu.kanade.tachiyomi.ui.reader.translate

/** Unicode script classification, separate from paragraph reading direction. */
enum class Script { LATIN, JAPANESE, KOREAN, CHINESE, ARABIC, OTHER }

object ScriptDetector {
    fun detect(text: String): Script {
        var latin = 0
        var kana = 0
        var hangul = 0
        var han = 0
        var arabic = 0
        var other = 0
        text.codePoints().forEach { cp ->
            when {
                cp in 0x41..0x5A || cp in 0x61..0x7A || cp in 0xC0..0x24F -> latin++
                cp in 0x3040..0x30FF || cp in 0x31F0..0x31FF || cp in 0xFF66..0xFF9F -> kana++
                cp in 0xAC00..0xD7AF || cp in 0x1100..0x11FF || cp in 0x3130..0x318F -> hangul++
                cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF -> han++
                isArabicCodePoint(cp) -> arabic++
                Character.isLetter(cp) -> other++
            }
        }
        val total = latin + kana + hangul + han + arabic + other
        if (total == 0) return Script.OTHER
        return when {
            kana > 0 && kana + han >= total / 2 -> Script.JAPANESE
            // KMK -->
            hangul > 0 && hangul >= total / 3 && hangul >= han -> Script.KOREAN
            arabic > 0 && arabic >= total / 3 && arabic >= latin -> Script.ARABIC
            // KMK <--
            han >= total / 2 -> Script.CHINESE
            latin >= total / 2 -> Script.LATIN
            else -> Script.OTHER
        }
    }

    fun isRightToLeft(text: String): Boolean {
        for (codePoint in text.codePoints().toArray()) {
            when (Character.getDirectionality(codePoint)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
                -> return true
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
            }
        }
        return false
    }

    fun isCjk(text: String): Boolean = detect(text) in setOf(Script.JAPANESE, Script.CHINESE)

    /**
     * Coarse script hint for the bundled ML Kit recognisers. Paddle's more detailed
     * per-language model routing lives in [OcrLanguageProfiles].
     */
    fun forLanguage(languageTag: String): Script {
        val parts = languageTag.trim().lowercase(java.util.Locale.ROOT).replace('_', '-')
            .split('-').filter(String::isNotBlank)
        val language = parts.firstOrNull().orEmpty()
        val explicitScript = parts.firstOrNull { it.length == 4 && it.all { ch -> ch.isLetter() } }
        when (explicitScript) {
            "arab" -> return Script.ARABIC
            "latn" -> return Script.LATIN
            // ML Kit in this app has no Cyrillic recogniser; PP-OCR handles it separately.
            "cyrl" -> return Script.OTHER
        }
        return when (language) {
            "ja", "jpn", "japan" -> Script.JAPANESE
            "ko", "kor", "korean" -> Script.KOREAN
            "zh", "cmn", "yue", "ch", "chinese" -> Script.CHINESE
            "ar", "ara", "fa", "fas", "per", "ur", "urd", "ps", "pus", "sd", "snd", "ug", "uig", "ku", "bal" -> Script.ARABIC
            "en", "eng", "fr", "fra", "de", "deu", "es", "spa", "pt", "por", "it", "ita", "tr", "tur",
            "id", "ind", "vi", "vie", "nl", "nld", "pl", "pol", "ro", "ron", "sv", "swe", "da", "dan",
            "no", "nor", "fi", "fin", "cs", "ces", "sk", "sl", "hr", "bos", "uz", "az", "af", "ca",
            "bs", "cy", "et", "eu", "ga", "gl", "hu", "is", "lt", "lv", "mi", "ms", "mt", "oc",
            "pi", "rm", "sq", "sw", "tl",
            -> Script.LATIN
            else -> Script.OTHER
        }
    }

    fun isArabicCodePoint(codePoint: Int): Boolean =
        codePoint in 0x0600..0x06FF || codePoint in 0x0750..0x077F ||
            codePoint in 0x0870..0x089F || codePoint in 0x08A0..0x08FF ||
            codePoint in 0xFB50..0xFDFF || codePoint in 0xFE70..0xFEFF ||
            codePoint in 0x10EC0..0x10EFF
}
