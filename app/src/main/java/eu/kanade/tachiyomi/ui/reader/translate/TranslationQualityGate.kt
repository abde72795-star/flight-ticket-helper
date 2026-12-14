package eu.kanade.tachiyomi.ui.reader.translate

/** Validates translation output before it is allowed to cover the original lettering. */
internal object TranslationQualityGate {
    data class Verdict(val accepted: Boolean, val score: Int, val reason: String)

    fun inspect(original: String, translated: String, target: String, source: String = TranslationLanguages.AUTO): Verdict {
        if (translated.isBlank()) return Verdict(false, 0, "empty")
        if (source.substringBefore('-') == target.substringBefore('-')) {
            return Verdict(true, 100, "source and target are the same language")
        }
        if (target.substringBefore('-') == "ar" && source == TranslationLanguages.AUTO) {
            val sourceCodePoints = original.codePoints().toArray()
            val sourceArabic = sourceCodePoints.count { ScriptDetector.isArabicCodePoint(it) }
            val sourceLetters = sourceCodePoints.count { Character.isLetter(it) }
            if (sourceLetters > 0 && sourceArabic * 100 / sourceLetters >= 65 &&
                normalize(original) == normalize(translated)
            ) {
                return Verdict(true, 100, "source already uses the target Arabic script")
            }
        }
        if (target.substringBefore('-') != "ar") {
            val same = normalize(original) == normalize(translated)
            return if (same && original.any(Char::isLetter)) {
                Verdict(false, 0, "unchanged source text")
            } else {
                Verdict(true, 100, "non-Arabic target")
            }
        }

        val codePoints = translated.codePoints().toArray()
        val arabic = codePoints.count { ScriptDetector.isArabicCodePoint(it) }
        val nonArabicLetters = codePoints.count { cp ->
            Character.isLetter(cp) && !ScriptDetector.isArabicCodePoint(cp)
        }
        val same = normalize(original) == normalize(translated)
        val letters = codePoints.count { cp -> Character.isLetter(cp) }
        val score = when {
            letters == 0 -> 0
            arabic == 0 -> 5
            nonArabicLetters > 0 -> (arabic * 100 / maxOf(1, letters)) - 30
            else -> arabic * 100 / maxOf(1, letters)
        }
        if (same && original.any(Char::isLetter)) return Verdict(false, score, "unchanged source text")
        if (original.any(Char::isLetter) && arabic == 0) return Verdict(false, score, "missing Arabic script")
        if (nonArabicLetters > 0) return Verdict(false, score, "non-Arabic letters remain; names and sound effects must be Arabic-script")
        if (letters > 0 && arabic * 100 / letters < 60) return Verdict(false, score, "insufficient Arabic-script text")
        return Verdict(true, score, "Arabic translation")
    }

    fun choose(original: String, first: String, retry: String, target: String, source: String = TranslationLanguages.AUTO): String {
        val a = inspect(original, first, target, source)
        val b = inspect(original, retry, target, source)
        return when {
            b.accepted -> retry
            a.accepted -> first
            b.score > a.score -> retry
            else -> first
        }
    }

    private fun normalize(value: String): String = value
        .lowercase(java.util.Locale.ROOT)
        .filterNot { it.isWhitespace() || it.isLetterOrDigit().not() }
}
