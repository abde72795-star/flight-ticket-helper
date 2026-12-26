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

        // KMK -->
        val codePoints = withoutUnits(translated).codePoints().toArray()
        // KMK <--
        val arabic = codePoints.count { ScriptDetector.isArabicCodePoint(it) }
        val nonArabicLetters = codePoints.count { cp ->
            Character.isLetter(cp) && !ScriptDetector.isArabicCodePoint(cp)
        }
        if (isRefusal(original, translated)) return Verdict(false, 0, "provider refusal, not a translation")
        if (isPhoneticEcho(original, translated)) return Verdict(false, 0, "sounds spelled out, not translated")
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
        if (nonArabicLetters > 0) return Verdict(false, score, NON_ARABIC_REMAIN)
        if (letters > 0 && arabic * 100 / letters < 60) return Verdict(false, score, "insufficient Arabic-script text")
        return Verdict(true, score, "Arabic translation")
    }

    /**
     * A translation the gate rejects only for a few Latin letters left in it (a name, "IT") is still far better on the
     * page than the untouched English beside it: Arabic must be most of its letters. Used only after the retry.
     */
    fun usable(original: String, translated: String, target: String, source: String = TranslationLanguages.AUTO): Boolean {
        val verdict = inspect(original, translated, target, source)
        if (verdict.accepted) return true
        if (target.substringBefore('-') != "ar" || verdict.reason != NON_ARABIC_REMAIN) return false
        val letters = withoutUnits(translated).codePoints().toArray().filter { Character.isLetter(it) }
        val arabic = letters.count { ScriptDetector.isArabicCodePoint(it) }
        return letters.isNotEmpty() && arabic * 100 / letters.size >= USABLE_ARABIC_SHARE
    }

    // KMK -->
    /** Whether a second request is worth its time: not for a usable translation with one stray letter ("H.13"). */
    fun worthRetry(original: String, translated: String, target: String, source: String = TranslationLanguages.AUTO): Boolean {
        if (inspect(original, translated, target, source).accepted) return false
        if (!usable(original, translated, target, source)) return true
        val stray = withoutUnits(translated).codePoints().toArray()
            .count { Character.isLetter(it) && !ScriptDetector.isArabicCodePoint(it) }
        return stray > 1
    }
    // KMK <--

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

    /** An assistant's refusal in place of a translation. A character who apologises is not one. */
    private fun isRefusal(original: String, translated: String): Boolean =
        REFUSAL.containsMatchIn(translated) && !SOURCE_REFUSES.containsMatchIn(original)

    /**
     * Chinese returned as how it sounds: mostly syllables no Arabic sentence is made of, or one word said
     * three times over when the source repeats nothing.
     */
    private fun isPhoneticEcho(original: String, translated: String): Boolean {
        val han = original.filter { it.code in 0x3400..0x9FFF }
        if (han.length < 2) return false
        val words = translated.split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        if (words.size >= 3 && words.windowed(3).any { it.distinct().size == 1 } &&
            han.toList().windowed(2).none { it[0] == it[1] }
        ) {
            return true
        }
        return words.size >= 4 && words.count { it in PINYIN_SYLLABLES } * 100 / words.size >= 60
    }

    private val REFUSAL = Regex(
        "(لا أستطيع|لا يمكنني|لن أتمكن من) (مساعدتك|المساعدة|تلبية|تنفيذ|الاستجابة)[^.]{0,20}(هذا|ذلك|الطلب)" +
            "|(كنموذج|بصفتي نموذج|بصفتي مساعد)[^.]{0,20}(لغوي|ذكاء)" +
            "|i('m| am) sorry, (but )?i (can('|no)t|am unable)|as an ai( language)? model",
        RegexOption.IGNORE_CASE,
    )
    private val SOURCE_REFUSES = Regex("(?i)\\b(sorry|can'?t|cannot|help|afraid)\\b|抱歉|对不起|無法|无法|ごめん|すみません|미안|죄송")
    private val PINYIN_SYLLABLES = setOf(
        "تشي", "تشين", "تشن", "تشا", "تشو", "تشانغ", "تشانغو", "تشينغ", "تشونغ", "شيا", "شيانغ", "شينغ",
        "جيا", "جيان", "جيانغ", "جينغ", "يانغ", "وانغ", "لينغ", "فينغ", "فنغ", "هوانغ", "تيان", "ديان",
    )

    // KMK -->
    /** Amounts and units ("10p", "20 G", "x2") are not words: their letters never count as untranslated text. */
    internal fun withoutUnits(value: String): String = UNIT_TOKEN.replace(value, " ")

    private val UNIT_TOKEN = Regex("""(?<![\p{L}\p{N}])(?:\d+(?:[.,]\d+)?\s?[A-Za-z]{1,2}|[xX×]\d+)(?![\p{L}\p{N}])""")
    // KMK <--

    private fun normalize(value: String): String = value
        .lowercase(java.util.Locale.ROOT)
        .filterNot { it.isWhitespace() || it.isLetterOrDigit().not() }

    private const val NON_ARABIC_REMAIN = "non-Arabic letters remain; names and sound effects must be Arabic-script"
    private const val USABLE_ARABIC_SHARE = 75
}
