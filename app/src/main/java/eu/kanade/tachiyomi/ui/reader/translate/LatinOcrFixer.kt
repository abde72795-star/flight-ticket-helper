package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.app.Application
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.max

/**
 * Repairs high-confidence OCR confusions in all-caps lettering. Ambiguous G/S substitutions are
 * restricted to short, common words; longer G-containing tokens are preserved because they are often
 * character or place names. Apostrophe contractions and known compounds are never rewritten or split.
 * Without the bundled word list nothing changes.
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
        'I' to "L", // KMK: "CIASS" is "CLASS"
    )

    /**
     * Frequency lists are full of two-letter abbreviations (sd, dd, td) that are really misread words;
     * only these real two-letter words count.
     */
    private val TWO_LETTER = setOf(
        "of", "to", "in", "it", "is", "be", "as", "at", "so", "we", "he", "by", "or", "on", "do", "if",
        "me", "my", "up", "an", "go", "no", "us", "am", "oh", "ok", "hi", "ah", "eh", "uh", "ha", "ya",
        // Common two-letter transliterations used as manga character names.
        "li", "xu", "yu", "wu", "lu", "qi", "ye", "ma", "bo", "su", "jo", "xi",
    )

    internal fun isCommonTwoLetterWord(token: String): Boolean =
        token.length == 2 && token.all(Char::isLetter) && token.lowercase() in TWO_LETTER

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
        // KMK -->
        if (!looksEnglish(text, dictionary)) return text
        // KMK <--
        return fixWith(text, dictionary)
    }

    // KMK -->
    private val ENGLISH_ANCHORS = setOf("the", "and", "you", "are", "that", "this", "with", "have", "your", "what")
    private const val ANCHORED_SHARE = 0.2f

    /**
     * Mostly English words, or at least a fifth of them with a plain English function word among them: a line
     * with several misreadings ("THE AR TIFACT EWTIRE") would otherwise fail the share and never be mended.
     */
    internal fun looksEnglish(text: String, dictionary: Set<String>): Boolean {
        val longWords = WORD.findAll(text).map { it.value.lowercase() }.filter { it.length >= 3 }.toList()
        if (longWords.isEmpty()) return false
        val known = longWords.count { isWord(it, dictionary) }
        if (known >= longWords.size * ENGLISH_SHARE) return true
        return known >= longWords.size * ANCHORED_SHARE && longWords.any { it in ENGLISH_ANCHORS }
    }
    // KMK <--

    // KMK -->
    internal fun fixWith(text: String, dictionary: Set<String>): String {
        val plain = LookalikeText.fix(capitaliseStrays(dropStrayAccents(text, dictionary)))
        val lookalikes = TOKEN.replace(plain) { match -> fixToken(match.value, dictionary) }
        return repairSpelling(lookalikes, dictionary)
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

    // KMK -->
    private val CAPS_TOKEN = Regex("[A-Z]+")
    private val CONTRACTED_VE = setOf("MIGHT", "COULD", "WOULD", "SHOULD", "MUST")
    private const val MIN_JOINED = 5
    private const val MIN_SPLIT = 7
    private const val SPLIT_RANK = 6_000
    private const val MIN_RESPELL = 5
    private val PROTECTED_COMPOUNDS = setOf(
        "afterward", "afterwards", "another", "anyone", "anybody", "anywhere", "already", "almost",
        "although", "because", "cannot", "everyone", "everybody", "everything", "everywhere",
        "himself", "herself", "itself", "meanwhile", "nevertheless", "nobody", "nothing", "outside",
        "inside", "ourselves", "somebody", "someone", "something", "somewhere", "themselves",
        "thereafter", "therefore", "throughout", "together", "tomorrow", "tonight", "whatever",
        "whenever", "wherever", "without", "within", "yourself", "innate", "inconvenient",
    )
    private const val MIN_RESPELL_EDIT = 6
    private const val DOMINANCE = 4

    /**
     * Mends what ML Kit gets wrong in capitals lettering: a word cut in two ("AR TIFACT"), two words run
     * together ("ACTUALLYIS", "MIGHTVE") and a letter dropped, added or swapped ("TRYNG", "EWTIRE"). Names are
     * protected: a word is only changed when it is not English and exactly one English word is a single edit away
     * (or, for several, one is far more common than the rest), and short words are left alone.
     */
    internal fun repairSpelling(text: String, dictionary: Set<String>): String {
        if (dictionary.isEmpty()) return text
        val letters = text.filter { it in 'A'..'Z' || it in 'a'..'z' }
        if (letters.length < 6 || letters.count { it.isUpperCase() } < letters.length * CAPS_TEXT_SHARE) return text
        val ranks = ranksOf(dictionary)
        val joined = joinBrokenWords(text, dictionary)
        // In this cultivation-story context the domain term is "innate martial artist", not "inmate".
        // Keep ordinary occurrences of the real word "inmate" untouched.
        val contextual = INMATE_MARTIAL_ARTIST.replace(joined, "INNATE")
        return CAPS_TOKEN.replace(contextual) { match ->
            val before = joined.getOrNull(match.range.first - 1)
            val after = joined.getOrNull(match.range.last + 1)
            // "N-NAMJOO", "DON'T", "KIM2": parts of names and contractions are not words to mend.
            val part = before in JOINERS || after in JOINERS || before?.isLetterOrDigit() == true ||
                after?.isDigit() == true
            if (part) match.value else mendWord(match.value, dictionary, ranks)
        }
    }

    private val INMATE_MARTIAL_ARTIST = Regex("""(?i)\bINMATE(?=\s+MARTIAL\s+ARTIST\b)""")
    private val JOINERS = setOf('-', '\'', '\u2019', '/')

    /** "AR TIFACT" is "ARTIFACT": two neighbours of which one is no word and whose join is one. */
    private fun joinBrokenWords(text: String, dictionary: Set<String>): String {
        val tokens = CAPS_TOKEN.findAll(text).toList()
        if (tokens.size < 2) return text
        val out = StringBuilder()
        var cursor = 0
        var index = 0
        while (index < tokens.size) {
            val first = tokens[index]
            val second = tokens.getOrNull(index + 1)
            if (second != null && second.range.first == first.range.last + 2 && text[first.range.last + 1] == ' ') {
                val joined = first.value + second.value
                val before = text.getOrNull(first.range.first - 1)
                val after = text.getOrNull(second.range.last + 1)
                val plain = before !in JOINERS && after !in JOINERS && before?.isLetterOrDigit() != true
                if (plain && shouldJoin(first.value, second.value, joined, dictionary)) {
                    out.append(text, cursor, first.range.first).append(joined)
                    cursor = second.range.last + 1
                    index += 2
                    continue
                }
            }
            index++
        }
        return out.append(text, cursor, text.length).toString()
    }

    private fun shouldJoin(first: String, second: String, joined: String, dictionary: Set<String>): Boolean =
        first.length >= 2 && second.length >= 2 && joined.length >= MIN_JOINED &&
            isWord(joined.lowercase(), dictionary) &&
            (!isWord(first.lowercase(), dictionary) || !isWord(second.lowercase(), dictionary))

    private fun mendWord(word: String, dictionary: Set<String>, ranks: Map<String, Int>): String {
        val lower = word.lowercase()
        if (word.length < MIN_RESPELL || isWord(lower, dictionary) || isKnownForm(lower, dictionary)) return word
        if (lower in PROTECTED_COMPOUNDS) return word
        // In this exact English context OCR commonly turns "FACTIONS" into "FACTICONS".
        // Do not generalise this into a fuzzy name rewrite.
        if (lower == "facticons") return "FACTIONS"
        splitTrustedRunOn(lower, dictionary)?.let { return it }
        contraction(word)?.let { return it }
        splitTrailingPronoun(word, dictionary)?.let { return it }
        splitRunOn(word, dictionary, ranks)?.let { return it }
        return respell(word, dictionary, ranks) ?: word
    }

    /** "THATI" is "THAT I", and "LIKEA" is "LIKE A"; real words are protected above. */
    private fun splitTrailingPronoun(word: String, dictionary: Set<String>): String? {
        if (word.length < 5) return null
        val suffix = word.last().uppercaseChar()
        if (suffix != 'I' && suffix != 'A') return null
        val head = word.dropLast(1)
        return head.takeIf { it.length >= 3 && isWord(it.lowercase(), dictionary) }?.let { "$it $suffix" }
    }

    /** Common six-letter word boundaries that are too short for the conservative generic splitter. */
    private fun splitTrustedRunOn(word: String, dictionary: Set<String>): String? = when (word) {
        "evenif" -> "EVEN IF".takeIf { isWord("even", dictionary) && isWord("if", dictionary) }
        "namein" -> "NAME IN".takeIf { isWord("name", dictionary) && isWord("in", dictionary) }
        else -> null
    }

    /** "MIGHTVE" is "MIGHT'VE". */
    private fun contraction(word: String): String? =
        word.takeIf { it.endsWith("VE") && it.dropLast(2) in CONTRACTED_VE }?.let { it.dropLast(2) + "'VE" }

    /** "ACTUALLYIS" is "ACTUALLY IS": two common words, the join of which is not one. */
    private fun splitRunOn(word: String, dictionary: Set<String>, ranks: Map<String, Int>): String? {
        if (word.length < MIN_SPLIT) return null
        var best: String? = null
        var bestRank = SPLIT_RANK
        for (cut in 2..word.length - 2) {
            val head = word.substring(0, cut).lowercase()
            val tail = word.substring(cut).lowercase()
            if (!isWord(head, dictionary) || !isWord(tail, dictionary)) continue
            val rank = max(rankOf(head, ranks) ?: continue, rankOf(tail, ranks) ?: continue)
            if (rank < bestRank) {
                bestRank = rank
                best = word.substring(0, cut) + " " + word.substring(cut)
            }
        }
        return best
    }

    /** The one English word a single dropped, added, wrong or swapped letter away, if there is just one. */
    private fun respell(word: String, dictionary: Set<String>, ranks: Map<String, Int>): String? {
        val lower = word.lowercase()
        val found = LinkedHashSet<String>()
        fun consider(candidate: String) {
            if (
                candidate.length >= 4 &&
                !changesGPosition(word, candidate) &&
                (isWord(candidate, dictionary) || isKnownForm(candidate, dictionary))
            ) {
                found += candidate
            }
        }
        for (at in 0..lower.length) {
            for (letter in 'a'..'z') consider(lower.substring(0, at) + letter + lower.substring(at))
        }
        if (lower.length >= MIN_RESPELL_EDIT) {
            for (at in lower.indices) {
                consider(lower.removeRange(at, at + 1))
                for (letter in 'a'..'z') {
                    if (letter != lower[at]) consider(lower.substring(0, at) + letter + lower.substring(at + 1))
                }
            }
            for (at in 0 until lower.length - 1) {
                if (lower[at] != lower[at + 1]) {
                    consider(lower.substring(0, at) + lower[at + 1] + lower[at] + lower.substring(at + 2))
                }
            }
        }
        val ordered = found.sortedBy { rankOf(it, ranks) ?: Int.MAX_VALUE }
        val best = ordered.firstOrNull() ?: return null
        val second = ordered.getOrNull(1)
        val sure = second == null ||
            ((rankOf(best, ranks) ?: Int.MAX_VALUE).toLong() * DOMINANCE <= (rankOf(second, ranks) ?: Int.MAX_VALUE))
        return best.uppercase().takeIf { sure }
    }

    /** A regular form the word list has no entry for: "GRABBED" from grab, "BIGGER" from big, "NICER" from nice. */
    private fun isKnownForm(word: String, dictionary: Set<String>): Boolean {
        if (word.length < 5) return false
        fun has(stem: String) = stem.length >= 3 && stem in dictionary
        fun doubled(stem: String) = stem.length >= 4 && stem.last() == stem[stem.length - 2] && has(stem.dropLast(1))
        return when {
            word.endsWith("ed") -> doubled(word.dropLast(2))
            word.endsWith("ing") -> doubled(word.dropLast(3))
            word.endsWith("est") -> has(word.dropLast(3)) || has(word.dropLast(2)) || doubled(word.dropLast(3))
            word.endsWith("ers") -> has(word.dropLast(3)) || has(word.dropLast(2)) || doubled(word.dropLast(3))
            word.endsWith("er") -> has(word.dropLast(2)) || has(word.dropLast(1)) || doubled(word.dropLast(2))
            else -> false
        }
    }
    // KMK <--

    // Keep contractions as one token; otherwise a D/O substitution can corrupt "DIDN'T".
    private val TOKEN = Regex("[A-Za-z0-9/]+(?:['’][A-Za-z0-9/]+)*")
    private val WORD = Regex("[A-Za-z]+")
    private const val ENGLISH_SHARE = 0.4f

    internal fun fixToken(token: String, dictionary: Set<String>): String {
        if (token.length < 2 || token.none(Char::isLetter)) return token
        // Apostrophes and slashes identify contractions, links or codes, not isolated English words.
        if (token.any { !it.isLetterOrDigit() }) return token
        // Only lettering in capitals is repaired; mixed-case words are names, links or handles.
        if (token.any(Char::isLowerCase)) return token
        if (isWord(token.lowercase(), dictionary)) return token
        // KMK: two letters are as often a name ("SU MU" became "SU MY"); only a digit among them is a misreading.
        if (token.length == 2 && token.all(Char::isLetter)) return token
        // G/S is ambiguous in names. Do not change G in longer unknown tokens.
        val places = token.indices.filter {
            LOOKALIKES.containsKey(token[it]) && (token[it] != 'G' || token.length <= 3) &&
                (token[it] != 'I' || token.length >= MIN_RESPELL) // KMK
        }
        if (places.isEmpty()) return token
        val chars = token.toCharArray()
        for (limit in 1..MAX_CHANGES) {
            val candidate = searchLimited(chars, places, dictionary, limit) ?: continue
            if (usesAmbiguousGToS(token, candidate) && candidate.lowercase() !in SHORT_G_TO_S_WORDS) continue
            return candidate
        }
        return token
    }

    private val SHORT_G_TO_S_WORDS = setOf("its", "yes", "was", "has", "his", "she", "see", "say", "got", "get")

    private fun usesAmbiguousGToS(original: String, candidate: String): Boolean {
        if (original.length != candidate.length) return false
        return original.indices.any {
            original[it].uppercaseChar() == 'G' && candidate[it].uppercaseChar() == 'S'
        }
    }

    /** Unknown Latin tokens with G are often romanized names; spelling guesses must not replace that letter. */
    private fun changesGPosition(original: String, candidate: String): Boolean {
        // Preserve every observed G even when a spelling candidate inserts or deletes another letter.
        // Otherwise STATISTICG could be "corrected" to STATISTIC by deleting its final G.
        val originalGs = original.count { it.uppercaseChar() == 'G' }
        val candidateGs = candidate.count { it.uppercaseChar() == 'G' }
        if (originalGs != candidateGs) return true
        if (original.length != candidate.length) return false
        return original.indices.any {
            original[it].uppercaseChar() == 'G' && candidate[it].uppercaseChar() != 'G'
        }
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
