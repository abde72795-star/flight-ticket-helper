package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * Repairs common letter/digit confusions only when a look-alike sits between digits.
 * Words, mixed-case names, URLs, handles and ordinary Latin sentences are left untouched.
 */
internal object LookAlikeDigits {
    private val TOKEN = Regex("[A-Z0-9|]+")

    private val REPLACEMENTS = mapOf(
        'O' to '0',
        'Q' to '0',
        'D' to '0',
        'I' to '1',
        'L' to '1',
        '|' to '1',
        'S' to '5',
        'B' to '8',
        'Z' to '2',
        'G' to '6',
    )

    fun fix(text: String): String = TOKEN.replace(text) { match ->
        fixToken(match.value)
    }

    internal fun fixToken(token: String): String {
        if (token.length < 3 || token.any(Char::isLowerCase)) return token
        val digits = token.count(Char::isDigit)
        if (digits < 2 || token.any { !it.isDigit() && it !in REPLACEMENTS }) return token
        val letters = token.indices.filter { !token[it].isDigit() }
        // Every look-alike must sit between two digits; a leading/trailing letter is likely a name or code.
        if (letters.any { index ->
                index == 0 || index == token.lastIndex ||
                    !token[index - 1].isDigit() || !token[index + 1].isDigit()
            }
        ) return token
        val changeAt = letters
        if (changeAt.isEmpty()) return token
        return buildString(token.length) {
            token.forEachIndexed { index, char ->
                append(if (index in changeAt) REPLACEMENTS.getValue(char) else char)
            }
        }
    }
}
// KMK <--
