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
        '1' to "ILT", // KMK
        '4' to "A",
        '/' to "I",
        '8' to "B", // KMK
        '6' to "G", // KMK
        '2' to "Z", // KMK
        '7' to "T", // KMK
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
                    .toCollection(LinkedHashSet()) // most frequent first, the order of the list
            }
        }.getOrDefault(emptySet())
    }

    /**
     * Fixes [text] when it is English lettering. The chosen source language is not trusted for this:
     * a reader set to Chinese still meets English scanlator notes, which must be repaired too.
     */
    @Suppress("UNUSED_PARAMETER")
    fun fix(text: String, sourceLanguage: String): String {
        if (ScriptDetector.detect(text) != Script.LATIN) return text
        val dictionary = words
        if (dictionary.isEmpty()) return text
        // Only text that is already mostly English is repaired, so other Latin languages are left alone.
        val longWords = WORD.findAll(text).map { it.value.lowercase() }.filter { it.length >= 3 }.toList()
        if (longWords.isEmpty() || longWords.count { isWord(it, dictionary) } < longWords.size * ENGLISH_SHARE) return text
        return fixWith(text, dictionary)
    }

    // KMK -->
    internal fun fixWith(text: String, dictionary: Set<String>): String =
        TOKEN.replace(LookalikeText.fix(capitaliseStrays(dropStrayAccents(text, dictionary)))) { match ->
            fixToken(match.value, dictionary)
        }
    // KMK <--

    // KMK -->
    private val CAPS_WORD = Regex("[A-Z\\u00C0-\\u00DD]{3,}")
    private val MARKS = Regex("\\p{Mn}+")
    private val LETTERS = Regex("[A-Za-z]{3,}")

    /** "YOu" among capitals is "YOU": a word of two or more capitals ending in one small letter, in capitals text. */
    internal fun capitaliseStrays(text: String): String {
        val letters = text.filter { it in 'A'..'Z' || it in 'a'..'z' }
        if (letters.length < 6 || letters.count { it.isUpperCase() } < letters.length * CAPS_TEXT_SHARE) return text
        return LETTERS.replace(text) { match ->
            val word = match.value
            val small = word.count { it.isLowerCase() }
            if (small == 1 && word.length - small >= 2 && word.last().isLowerCase()) word.uppercase() else word
        }
    }

    private const val CAPS_TEXT_SHARE = 0.75f

    /** "DÓNE" in English lettering is "DONE": a capital word with one accent whose plain form is an English word. */
    internal fun dropStrayAccents(text: String, dictionary: Set<String>): String =
        CAPS_WORD.replace(text) { match ->
            val word = match.value
            val decomposed = java.text.Normalizer.normalize(word, java.text.Normalizer.Form.NFD)
            val plain = decomposed.replace(MARKS, "")
            val accents = word.count { it.code > 0x7F }
            if (accents == 1 && plain.all { it in 'A'..'Z' } && isWord(plain.lowercase(), dictionary)) plain else word
        }
    // KMK <--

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

    /**
     * Every way of changing exactly [limit] look-alike places; of the English words found, the most
     * common one (PAB is PAY, not PAS).
     */
    private fun searchLimited(chars: CharArray, places: List<Int>, dictionary: Set<String>, limit: Int): String? {
        val ranks = ranksOf(dictionary)
        var tried = 0
        var best: String? = null
        var bestRank = Int.MAX_VALUE
        fun go(from: Int, left: Int) {
            if (tried >= MAX_CANDIDATES) return
            if (left == 0) {
                tried++
                val candidate = String(chars)
                if (!candidate.all(Char::isLetter)) return
                val rank = rankOf(candidate.lowercase(), ranks) ?: return
                if (rank < bestRank) {
                    best = candidate
                    bestRank = rank
                }
                return
            }
            for (k in from until places.size) {
                val position = places[k]
                val original = chars[position]
                for (replacement in LOOKALIKES.getValue(original)) {
                    chars[position] = replacement
                    go(k + 1, left - 1)
                    chars[position] = original
                }
            }
        }
        go(0, limit)
        return best
    }

    @Volatile
    private var rankCache: Pair<Set<String>, Map<String, Int>>? = null

    /** Place of each word in [dictionary], whose order is most frequent first. */
    private fun ranksOf(dictionary: Set<String>): Map<String, Int> {
        rankCache?.takeIf { it.first === dictionary }?.let { return it.second }
        val ranks = HashMap<String, Int>(dictionary.size * 2)
        dictionary.forEachIndexed { index, word -> ranks[word] = index }
        rankCache = dictionary to ranks
        return ranks
    }

    /** How common [word] is (lower is more common), through its stem for plural, past, -ing or -ly forms. */
    private fun rankOf(word: String, ranks: Map<String, Int>): Int? {
        ranks[word]?.let { return it }
        if (word.length < 4) return null
        fun stem(value: String) = value.takeIf { it.length >= 2 }?.let { ranks[it] }
        return when {
            word.endsWith("ies") -> stem(word.dropLast(3) + "y")
            word.endsWith("ied") -> stem(word.dropLast(3) + "y")
            else -> null
        } ?: when {
            word.endsWith("es") -> stem(word.dropLast(2))
            else -> null
        } ?: when {
            word.endsWith("s") && !word.endsWith("ss") -> stem(word.dropLast(1))
            word.endsWith("ed") -> stem(word.dropLast(2)) ?: stem(word.dropLast(1))
            word.endsWith("ing") -> stem(word.dropLast(3)) ?: stem(word.dropLast(3) + "e")
            word.endsWith("ly") -> stem(word.dropLast(2))
            else -> null
        }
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
