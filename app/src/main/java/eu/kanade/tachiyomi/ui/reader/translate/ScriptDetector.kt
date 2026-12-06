package eu.kanade.tachiyomi.ui.reader.translate

/** Unicode script classification, separate from paragraph reading direction. */
enum class Script { LATIN, JAPANESE, KOREAN, CHINESE, ARABIC, OTHER }

object ScriptDetector {
    fun detect(text: String): Script {
        var latin = 0; var kana = 0; var hangul = 0; var han = 0; var arabic = 0; var other = 0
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
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
            }
        }
        return false
    }

    fun isCjk(text: String): Boolean = detect(text) in setOf(Script.JAPANESE, Script.CHINESE)

    fun forLanguage(code: String): Script = when (code) {
        "ja" -> Script.JAPANESE
        "ko" -> Script.KOREAN
        "zh" -> Script.CHINESE
        "ar", "fa", "ur", "ps", "he", "yi", "sd", "ug" -> Script.ARABIC
        else -> Script.LATIN
    }

    fun isArabicCodePoint(codePoint: Int): Boolean =
        codePoint in 0x0600..0x06FF || codePoint in 0x0750..0x077F ||
            codePoint in 0x08A0..0x08FF || codePoint in 0xFB50..0xFDFF || codePoint in 0xFE70..0xFEFF
}
