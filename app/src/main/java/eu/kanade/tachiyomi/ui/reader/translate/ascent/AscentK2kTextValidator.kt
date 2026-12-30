package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Exact k2k.a(String) quick-recognition text gate from the source DEX.
 *
 * This intentionally does not use k2k's static token regex fields: the original a(String)
 * method performs a character-by-character script-range and adjacent letter/digit check.
 */
internal object AscentK2kTextValidator {

    fun isValid(text: String): Boolean {
        if (text.isBlank()) return false

        var previous = ' '
        for (current in text) {
            val code = current.code
            // Source condition: reject U+0250..U+1FFF and U+2070 onward, but
            // allow the general-punctuation/symbol block U+2000..U+206F.
            if (
                code >= MIN_REJECTED_SCRIPT_CODE &&
                (code < FIRST_ALLOWED_SYMBOL_CODE || code >= FIRST_REJECTED_POST_SYMBOL_CODE)
            ) {
                return false
            }

            if (Character.isDigit(current) && Character.isLetter(previous)) return false
            if (Character.isLetter(current) && Character.isDigit(previous)) return false

            previous = current
        }
        return true
    }

    private const val MIN_REJECTED_SCRIPT_CODE = 0x0250
    private const val FIRST_ALLOWED_SYMBOL_CODE = 0x2000
    private const val FIRST_REJECTED_POST_SYMBOL_CODE = 0x2070
}
