package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.app.Application
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Repairs the letters OCR confuses in the all-caps lettering of scanlation notes and comics
 * (S read as G or B, O as D, Y as H, C as L or E, L as U, ...). A word is changed only when it is
 * not an English word and swapping its look-alike letters turns it into one, so names and correct
 * words are never touched. Without the bundled word list nothing changes.
 */
internal object LatinOcrFixer {

    const val ASSET = "ocrfix/en_words.txt"

    /** What each misread character may really be, most likely first. */
    private val LOOKALIKES: Map<Char, String> = mapOf(
        'G' to "S",
        'B' to "SY",
        'D' to "O",
        'H' to "Y",
        'U' to "LY",
        'L' to "C",
        'E' to "C",
        '9' to "SG",
        '5' to "S",
        '0' to "O",
        '1' to "IL",
        '4' to "A",
        '/' to "I",
    )

    /**
     * Frequency lists are full of two-letter abbreviations (sd, dd, td) that are really misread words;
     * only these real two-letter words count.
     */
    private val TWO_LETTER = setOf(
        "of", "to", "in", "it", "is", "be", "as", "at", "so", "we", "he", "by", "or", "on", "do", "if",
        "me", "my", "up", "an", "go", "no", "us", "am", "oh", "ok", "hi", "ah", "eh", "uh", "ha", "ya",
    )

    private const val MAX_CHANGES = 3
    private const val MAX_CANDIDATES = 512

    private val words: Set<String> by lazy {
        runCatching {
            Injekt.get<Application>().assets.open(ASSET).bufferedReader().useLines { lines ->
                lines.map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() && it.all(Char::isLetter) && (it.length > 2 || it in TWO_LETTER) }
                    .toHashSet()
            }
        }.getOrDefault(emptySet())
    }

    /** Fixes [text] when its source language is English; any other text is returned unchanged. */
    fun fix(text: String, sourceLanguage: String): String {
        if (!sourceLanguage.startsWith("en") && sourceLanguage != "auto") return text
        val dictionary = words
        if (dictionary.isEmpty()) return text
        // Only text that is already mostly English is repaired, so other Latin languages are left alone.
        val longWords = WORD.findAll(text).map { it.value.lowercase() }.filter { it.length >= 3 }.toList()
        if (longWords.isEmpty() || longWords.count { isWord(it, dictionary) } < longWords.size * ENGLISH_SHARE) return text
        return fixWith(text, dictionary)
    }

    internal fun fixWith(text: String, dictionary: Set<String>): String =
        TOKEN.replace(text) { match -> fixToken(match.value, dictionary) }

    private val TOKEN = Regex("[A-Za-z0-9/]+")
    private val WORD = Regex("[A-Za-z]+")
    private const val ENGLISH_SHARE = 0.4f

    internal fun fixToken(token: String, dictionary: Set<String>): String {
        if (token.length < 2 || token.none(Char::isLetter)) return token
        // Only lettering in capitals is repaired; mixed-case words are names, links or handles.
        if (token.any(Char::isLowerCase)) return token
        if (token.all { it.isDigit() || it == '/' }) return token
        if (isWord(token.lowercase(), dictionary) && token.none { it.isDigit() || it == '/' }) return token
        val places = token.indices.filter { LOOKALIKES.containsKey(token[it]) }
        if (places.isEmpty()) return token
        val chars = token.toCharArray()
        // Fewest changes win: one look-alike swapped, then two, then three.
        for (limit in 1..MAX_CHANGES) {
            searchLimited(chars, places, dictionary, limit)?.let { return it }
        }
        return token
    }

    /** Every way of changing exactly [limit] look-alike places; the first English word found. */
    private fun searchLimited(chars: CharArray, places: List<Int>, dictionary: Set<String>, limit: Int): String? {
        var tried = 0
        fun go(from: Int, left: Int): String? {
            if (tried >= MAX_CANDIDATES) return null
            if (left == 0) {
                tried++
                val candidate = String(chars)
                return candidate.takeIf { it.all(Char::isLetter) && isWord(it.lowercase(), dictionary) }
            }
            for (k in from until places.size) {
                val position = places[k]
                val original = chars[position]
                for (replacement in LOOKALIKES.getValue(original)) {
                    chars[position] = replacement
                    val found = go(k + 1, left - 1)
                    chars[position] = original
                    if (found != null) return found
                }
            }
            return null
        }
        return go(0, limit)
    }

    /** An English word, also in its plural, past, -ing or -ly form. */
    internal fun isWord(word: String, dictionary: Set<String>): Boolean {
        if (word in dictionary) return true
        if (word.length < 4) return false
        fun has(stem: String) = stem.length >= 2 && stem in dictionary
        return when {
            word.endsWith("ies") && has(word.dropLast(3) + "y") -> true
            word.endsWith("es") && has(word.dropLast(2)) -> true
            word.endsWith("s") && !word.endsWith("ss") && has(word.dropLast(1)) -> true
            word.endsWith("ied") && has(word.dropLast(3) + "y") -> true
            word.endsWith("ed") && (has(word.dropLast(2)) || has(word.dropLast(1))) -> true
            word.endsWith("ing") && (has(word.dropLast(3)) || has(word.dropLast(3) + "e")) -> true
            word.endsWith("ly") && has(word.dropLast(2)) -> true
            else -> false
        }
    }
}
// KMK <--
