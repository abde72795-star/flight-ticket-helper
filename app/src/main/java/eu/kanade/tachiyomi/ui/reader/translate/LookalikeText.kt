package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * Digits and letters that OCR swaps in all-caps lettering ("SO" read as "50", "I" as "1", "10" as "1O"). The
 * word is decided by its neighbours, never by the token alone: a number stays a number unless the words around
 * it read as English only with the letters back ("50 SHE'S FINE" is "SO SHE'S FINE", "50 PEOPLE" is not).
 */
internal object LookalikeText {
    private val TOKEN = Regex("[A-Za-z0-9]+")
    private val WORD = Regex("[A-Za-z]+")

    private val DIGIT_AS_LETTER = mapOf('0' to 'O', '1' to 'I', '5' to 'S', '7' to 'T', '8' to 'B', '6' to 'G', '2' to 'Z')
    private val LETTER_AS_DIGIT = mapOf('O' to '0', 'I' to '1', 'l' to '1', 'S' to '5', 'B' to '8', 'Z' to '2', 'G' to '6')

    private val AFTER_SO = setOf(
        "I", "YOU", "HE", "SHE", "WE", "THEY", "IT", "THAT", "THIS", "THERE", "HERE", "WHAT", "WHY", "HOW",
        "MUCH", "GOOD", "GLAD", "SORRY", "SURE", "WELL", "FAR", "LONG", "LITTLE", "BAD", "HARD", "CLOSE",
        "BIG", "LATE", "EARLY", "FAST", "SOON", "TELL", "DON", "LET", "NOW", "THEN", "ARE", "IS",
    )
    private val AFTER_IS = setOf(
        "THE", "A", "AN", "NOT", "THIS", "THAT", "IT", "HE", "SHE", "THERE", "HERE", "ALL", "YOUR", "MY",
        "HIS", "HER", "ONLY", "JUST", "TOO", "SO", "NO", "TRUE", "REALLY",
    )
    private val AFTER_I = setOf(
        "AM", "M", "LL", "VE", "D", "WILL", "THINK", "CAN", "DON", "DIDN", "WON", "COULDN", "WANT", "KNOW",
        "HAVE", "HAD", "WAS", "WOULD", "SHOULD", "GUESS", "MEAN", "JUST", "NEED", "LOVE", "HATE", "DID", "DO",
        "NEVER", "ALWAYS", "SEE", "FEEL", "LIKE", "GOT", "MISS", "HOPE", "BELIEVE", "REALLY", "CAN'T", "SWEAR",
    )
    private val UNITS = setOf(
        "YEARS", "YEAR", "DAYS", "DAY", "HOURS", "HOUR", "MINUTES", "MINUTE", "SECONDS", "SECOND", "MONTHS",
        "MONTH", "WEEKS", "WEEK", "TIMES", "PERCENT", "PEOPLE", "POINTS", "POINT", "COINS", "GOLD", "WON", "YEN",
        "DOLLARS", "FLOORS", "LEVEL", "LV", "CHAPTER", "EPISODE", "KG", "KM", "CM", "MM", "ML",
    )

    /** A word that introduces a number ("CHAPTER 15"). */
    private val MARKERS = setOf("CHAPTER", "EPISODE", "NO", "VOL", "PART", "PAGE", "NUMBER", "LEVEL", "LV", "RANK", "FLOOR", "ROOM")

    private val CANDIDATES: Map<String, Set<String>> = mapOf("SO" to AFTER_SO, "IS" to AFTER_IS, "I" to AFTER_I)

    fun fix(text: String): String {
        if (text.none(Char::isDigit)) return text
        val builder = StringBuilder()
        var last = 0
        for (match in TOKEN.findAll(text)) {
            val replacement = replacement(text, match) ?: continue
            builder.append(text, last, match.range.first).append(replacement)
            last = match.range.last + 1
        }
        if (last == 0) return text
        return builder.append(text, last, text.length).toString()
    }

    private fun replacement(text: String, match: MatchResult): String? {
        val token = match.value
        val digits = token.count(Char::isDigit)
        if (digits == 0 || token.length > 4) return null
        // Lower-case letters beside digits are a name or a code, never lettering that was misread.
        if (token.any { it.isLowerCase() && it != 'l' }) return null
        val numeric = numericContext(text, match)
        if (digits < token.length) {
            // A mixture is a number whose zeros, ones or fives came out as letters, when digits dominate.
            val letters = token.filterNot(Char::isDigit)
            if (!numeric && (digits < 2 || !token[0].isDigit())) return null
            if (letters.any { it !in LETTER_AS_DIGIT }) return null
            return token.map { LETTER_AS_DIGIT[it] ?: it }.joinToString("")
        }
        if (numeric || token.length > 2) return null
        if (token.any { it !in DIGIT_AS_LETTER }) return null
        val letters = token.map { DIGIT_AS_LETTER.getValue(it) }.joinToString("")
        val followers = CANDIDATES[letters] ?: return null
        val next = nextWord(text, match.range.last + 1) ?: return null
        return letters.takeIf { next in followers }
    }

    private fun nextWord(text: String, from: Int): String? =
        WORD.find(text, from)?.takeIf { text.substring(from, it.range.first).all { c -> !c.isLetterOrDigit() } }
            ?.value?.uppercase()

    private fun numericContext(text: String, match: MatchResult): Boolean {
        val start = match.range.first
        val end = match.range.last + 1
        if (start > 0 && text[start - 1] in "$#+€£¥") return true
        if (end < text.length && text[end] in "%") return true
        val before = text.substring(0, start).trimEnd().takeLastWhile { it.isLetterOrDigit() }
        if (before.any(Char::isDigit) || before.uppercase() in MARKERS) return true
        val after = text.substring(end).trimStart().takeWhile { it.isLetterOrDigit() }
        if (after.any(Char::isDigit)) return true
        return nextWord(text, end) in UNITS
    }
}
// KMK <--
