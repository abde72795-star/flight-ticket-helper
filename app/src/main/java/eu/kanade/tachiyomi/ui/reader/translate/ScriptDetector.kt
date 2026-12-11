package eu.kanade.tachiyomi.ui.reader.translate

/** Unicode script classification, separate from paragraph reading direction. */
enum class Script {
    LATIN, JAPANESE, KOREAN, CHINESE, ARABIC, CYRILLIC, GREEK, THAI, DEVANAGARI, TAMIL, TELUGU, HEBREW, OTHER,
}

object ScriptDetector {
    fun detect(text: String): Script {
        var latin = 0
        var kana = 0
        var hangul = 0
        var han = 0
        var arabic = 0
        var cyrillic = 0
        var greek = 0
        var thai = 0
        var devanagari = 0
        var tamil = 0
        var telugu = 0
        var hebrew = 0
        var other = 0
        text.codePoints().forEach { cp ->
            when {
                isLatinCodePoint(cp) -> latin++
                cp in 0x3040..0x30FF || cp in 0x31F0..0x31FF || cp in 0xFF66..0xFF9F -> kana++
                cp in 0xAC00..0xD7AF || cp in 0x1100..0x11FF || cp in 0x3130..0x318F -> hangul++
                cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0x20000..0x2FA1F -> han++
                isArabicCodePoint(cp) -> arabic++
                isCyrillicCodePoint(cp) -> cyrillic++
                cp in 0x0370..0x03FF || cp in 0x1F00..0x1FFF -> greek++
                cp in 0x0E00..0x0E7F -> thai++
                cp in 0x0900..0x097F || cp in 0xA8E0..0xA8FF -> devanagari++
                cp in 0x0B80..0x0BFF -> tamil++
                cp in 0x0C00..0x0C7F -> telugu++
                cp in 0x0590..0x05FF || cp in 0xFB1D..0xFB4F -> hebrew++
                Character.isLetter(cp) -> other++
            }
        }
        val counts = listOf(latin, kana, hangul, han, arabic, cyrillic, greek, thai, devanagari, tamil, telugu, hebrew, other)
        val total = counts.sum()
        if (total == 0) return Script.OTHER
        return when {
            kana > 0 && kana + han >= total / 2 -> Script.JAPANESE
            hangul > 0 && hangul >= total / 3 && hangul >= han -> Script.KOREAN
            arabic > 0 && arabic >= total / 3 && arabic >= latin -> Script.ARABIC
            cyrillic > 0 && cyrillic >= total / 3 -> Script.CYRILLIC
            greek > 0 && greek >= total / 3 -> Script.GREEK
            thai > 0 && thai >= total / 3 -> Script.THAI
            devanagari > 0 && devanagari >= total / 3 -> Script.DEVANAGARI
            tamil > 0 && tamil >= total / 3 -> Script.TAMIL
            telugu > 0 && telugu >= total / 3 -> Script.TELUGU
            hebrew > 0 && hebrew >= total / 3 -> Script.HEBREW
            han >= total / 2 -> Script.CHINESE
            latin >= total / 2 -> Script.LATIN
            else -> Script.OTHER
        }
    }

    fun isRightToLeft(text: String): Boolean {
        for (codePoint in text.codePoints().toArray()) {
            when (Character.getDirectionality(codePoint)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
            }
        }
        return false
    }

    fun isCjk(text: String): Boolean = detect(text) in setOf(Script.JAPANESE, Script.CHINESE)

    /** Resolve the OCR script from a BCP-47 language tag; explicit script subtags win. */
    fun forLanguage(languageTag: String): Script {
        val normalized = languageTag.trim().lowercase().replace('_', '-')
        if (normalized in setOf("rs-latin", "rs-latn", "sr-latn")) return Script.LATIN
        if (normalized in setOf("rs-cyrillic", "rs-cyrl", "sr-cyrl", "sr")) return Script.CYRILLIC
        val parts = normalized.split('-').filter { it.isNotBlank() }
        val language = parts.firstOrNull().orEmpty()
        when (parts.firstOrNull { it.length == 4 }) {
            "arab" -> return Script.ARABIC
            "latn" -> return Script.LATIN
            "cyrl" -> return Script.CYRILLIC
            "grek" -> return Script.GREEK
            "deva" -> return Script.DEVANAGARI
            "thai" -> return Script.THAI
            "taml" -> return Script.TAMIL
            "telu" -> return Script.TELUGU
            "hebr" -> return Script.HEBREW
            "hani" -> return Script.CHINESE
            "jpan" -> return Script.JAPANESE
            "kore" -> return Script.KOREAN
        }
        return when (language) {
            "ja" -> Script.JAPANESE
            "ko" -> Script.KOREAN
            "zh" -> Script.CHINESE
            "ar", "fa", "ur", "ps", "ug", "sd", "bal", "ku" -> Script.ARABIC
            "ru", "uk", "be", "bg", "mk", "sr", "kk", "ky", "tg", "mn", "ba", "tt", "cv" -> Script.CYRILLIC
            "el" -> Script.GREEK
            "th" -> Script.THAI
            "hi", "mr", "ne", "bh", "mai", "bho", "sa" -> Script.DEVANAGARI
            "ta" -> Script.TAMIL
            "te" -> Script.TELUGU
            "he", "yi" -> Script.HEBREW
            "auto" -> Script.OTHER
            else -> Script.OTHER
        }
    }

    fun isMlKitCompatible(languageTag: String): Boolean = when (forLanguage(languageTag)) {
        Script.LATIN, Script.JAPANESE, Script.KOREAN, Script.CHINESE, Script.OTHER -> true
        else -> false
    }

    fun isLatinCodePoint(codePoint: Int): Boolean =
        codePoint in 0x41..0x5A || codePoint in 0x61..0x7A ||
            codePoint in 0x00C0..0x024F || codePoint in 0x1E00..0x1EFF

    fun isCyrillicCodePoint(codePoint: Int): Boolean =
        codePoint in 0x0400..0x052F || codePoint in 0x1C80..0x1C8F ||
            codePoint in 0x2DE0..0x2DFF || codePoint in 0xA640..0xA69F

    fun isArabicCodePoint(codePoint: Int): Boolean =
        codePoint in 0x0600..0x06FF || codePoint in 0x0750..0x077F ||
            codePoint in 0x08A0..0x08FF || codePoint in 0xFB50..0xFDFF || codePoint in 0xFE70..0xFEFF
}
