package eu.kanade.tachiyomi.ui.reader.translate.ascent

import eu.kanade.tachiyomi.ui.reader.translate.TextBlock

/**
 * Maps application BCP-47 language tags and observed script evidence onto Ascent's actual a9i
 * language enum. AUTO is resolved only when the page or ML Kit results provide script evidence.
 */
internal object AscentOcrLanguageResolver {

    private val latinLanguages = setOf(
        "af", "az", "bs", "ca", "cs", "cy", "da", "de", "en", "es", "et", "eu", "fi", "fr",
        "ga", "gl", "hr", "hu", "id", "is", "it", "la", "lt", "lv", "mi", "ms", "mt", "nl",
        "no", "oc", "pl", "pt", "ro", "sk", "sl", "sq", "sv", "sw", "tl", "tr", "uz", "vi",
    )

    fun resolve(
        language: String,
        evidence: List<TextBlock> = emptyList(),
    ): AscentOcrModelRegistry.Language? {
        val normalized = language.trim().replace('_', '-')
        val parts = normalized.split('-').filter(String::isNotBlank)
        val code = parts.firstOrNull()?.lowercase().orEmpty()
        val script = parts.firstOrNull { it.length == 4 }?.lowercase()

        val fromScript = when (script) {
            "latn" -> AscentOcrModelRegistry.Language.LATIN
            "hans", "hant", "hani" -> AscentOcrModelRegistry.Language.CHINESE
            "jpan" -> AscentOcrModelRegistry.Language.JAPANESE
            "kore" -> AscentOcrModelRegistry.Language.KOREAN
            "cyrl" -> AscentOcrModelRegistry.Language.CYRILLIC
            "grek" -> AscentOcrModelRegistry.Language.GREEK
            "arab" -> AscentOcrModelRegistry.Language.ARABIC
            "deva" -> AscentOcrModelRegistry.Language.DEVANAGARI
            "thai" -> AscentOcrModelRegistry.Language.THAI
            "taml" -> AscentOcrModelRegistry.Language.TAMIL
            "telu" -> AscentOcrModelRegistry.Language.TELUGU
            else -> null
        }
        if (fromScript != null) return fromScript

        val fromLanguage = when (code) {
            "ja", "jpn" -> AscentOcrModelRegistry.Language.JAPANESE
            "zh", "cmn", "yue", "ch" -> AscentOcrModelRegistry.Language.CHINESE
            "ko", "kor" -> AscentOcrModelRegistry.Language.KOREAN
            "ru", "uk", "be", "bg", "mk", "mn", "kk", "ky", "tg", "tt", "ba", "cv" ->
                AscentOcrModelRegistry.Language.CYRILLIC
            "el", "ell", "gre" -> AscentOcrModelRegistry.Language.GREEK
            "ar", "ara", "fa", "ur", "ps", "ug", "sd", "bal" ->
                AscentOcrModelRegistry.Language.ARABIC
            "hi", "hin", "mr", "ne", "sa" -> AscentOcrModelRegistry.Language.DEVANAGARI
            "th", "tha" -> AscentOcrModelRegistry.Language.THAI
            "ta", "tam" -> AscentOcrModelRegistry.Language.TAMIL
            "te", "tel" -> AscentOcrModelRegistry.Language.TELUGU
            in latinLanguages -> AscentOcrModelRegistry.Language.LATIN
            else -> null
        }
        if (fromLanguage != null) return fromLanguage
        return resolveEvidence(evidence)
    }

    private fun resolveEvidence(blocks: List<TextBlock>): AscentOcrModelRegistry.Language? {
        val counts = HashMap<Character.UnicodeScript, Int>()
        blocks.asSequence().flatMap { it.text.asSequence() }.forEach { character ->
            if (character.isLetter()) {
                val script = Character.UnicodeScript.of(character.code)
                counts[script] = (counts[script] ?: 0) + 1
            }
        }
        fun count(script: Character.UnicodeScript) = counts[script] ?: 0

        return when {
            count(Character.UnicodeScript.HIRAGANA) + count(Character.UnicodeScript.KATAKANA) > 0 ->
                AscentOcrModelRegistry.Language.JAPANESE
            count(Character.UnicodeScript.HANGUL) > 0 -> AscentOcrModelRegistry.Language.KOREAN
            count(Character.UnicodeScript.HAN) > 0 -> AscentOcrModelRegistry.Language.CHINESE
            count(Character.UnicodeScript.CYRILLIC) > 0 -> AscentOcrModelRegistry.Language.CYRILLIC
            count(Character.UnicodeScript.GREEK) > 0 -> AscentOcrModelRegistry.Language.GREEK
            count(Character.UnicodeScript.ARABIC) > 0 -> AscentOcrModelRegistry.Language.ARABIC
            count(Character.UnicodeScript.DEVANAGARI) > 0 -> AscentOcrModelRegistry.Language.DEVANAGARI
            count(Character.UnicodeScript.THAI) > 0 -> AscentOcrModelRegistry.Language.THAI
            count(Character.UnicodeScript.TAMIL) > 0 -> AscentOcrModelRegistry.Language.TAMIL
            count(Character.UnicodeScript.TELUGU) > 0 -> AscentOcrModelRegistry.Language.TELUGU
            count(Character.UnicodeScript.LATIN) > 0 -> AscentOcrModelRegistry.Language.LATIN
            else -> null
        }
    }
}
