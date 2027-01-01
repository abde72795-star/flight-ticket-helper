package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.roundToInt

/**
 * Ascent's rules (myf) for readings that are not words to translate: drawn sounds, scraps, furigana
 * and doubtful lettering on the art. What they reject is left as drawn. Each rule returns its reason.
 */
internal object AscentTextFilter {

    /**
     * @param cjkPage the page is in Chinese, Japanese or Korean.
     * @param doubtArt PP-OCR read the page at a level below "PP plus ML Kit" or "PP full".
     */
    data class Page(val cjkPage: Boolean, val doubtArt: Boolean)

    /** The typical lettering size of a page; 0 when there are too few texts to tell (myf.c). */
    fun typicalSize(sizes: List<Int>): Int = if (sizes.size < MIN_TEXTS_FOR_SIZE) 0 else sizes.sorted()[sizes.size / 2]

    /** [size] is the height of one line (width of one column); [typical] comes from [typicalSize] (myf.d). */
    fun reason(text: String, size: Int, typical: Int, cjkPage: Boolean): String? {
        if (text.isBlank()) return null
        val letters = text.filter(Char::isLetter)
        if (letters.isEmpty()) return "no letters"
        if (cjkPage && letters.all(::isLatin) && latinWords(text) <= 1) {
            return "one Latin word on a page in Chinese, Japanese or Korean"
        }
        if (letters.length <= 3 && letters.all(::isKana) && turnsToKatakana(letters)) {
            return "kana that turn from hiragana to katakana"
        }
        if (size <= 0 || typical <= 0) return null
        if (
            size >= LARGE * typical &&
            text.none { it in EXCLAMATIONS || it in DOTS } &&
            letters.all { it in KATAKANA || it == LONG_MARK } &&
            letters.count { it !in SMALL_KATAKANA && it != LONG_MARK } in 2..3
        ) {
            return "a sound in large katakana"
        }
        if (size >= typical * SMALL) return null
        if (text.count(Char::isLetterOrDigit) <= 2) return "a scrap in small type"
        if (letters.length in 3..8 && letters.all { it in HIRAGANA }) return "a reading set beside a word, by itself"
        return null
    }

    /**
     * A word or two lettered on the drawing that PP-OCR was not sure of (myf.b).
     * Large lettering is kept: three times the typical size, or an eighth of the page width.
     */
    fun weakOnArt(text: String, confidence: Float, size: Int, typical: Int, pageWidth: Int): String? {
        if (confidence >= SURE_ON_ART) return null
        if (typical > 0 && size >= typical * 3) return null
        if (pageWidth > 0 && size * 8 >= pageWidth) return null
        var latin = 0
        var ideographsAndKana = 0
        var otherWords = 0
        var inWord = false
        text.forEach { char ->
            if (char in 'a'..'z' || char in 'A'..'Z') latin++
            val unspaced = isHan(char) || isKana(char)
            if (unspaced) ideographsAndKana++
            if (!char.isLetterOrDigit() || unspaced) {
                inWord = false
            } else {
                if (!inWord) otherWords++
                inWord = true
            }
        }
        val words = ideographsAndKana / 2 + otherWords
        return if (words < 3 || latin >= 2) "a word or two on the drawing read unsurely by PP-OCR" else null
    }

    /** Why the block of these lines is not to be translated, or null. [onArt] is asked only when it matters. */
    fun reason(block: TextBlock, page: Page, typical: Int, pageWidth: Int, onArt: () -> Boolean): String? {
        val size = size(block)
        reason(block.text, size, typical, page.cjkPage)?.let { return it }
        if (!page.doubtArt) return null
        val doubt = weakOnArt(block.text, block.confidence ?: 1f, size, typical, pageWidth) ?: return null
        return doubt.takeIf { onArt() }
    }

    /** The thickness of the lines of a block, as Ascent measures lettering. */
    fun size(block: TextBlock): Int = block.lineBoxes()
        .map { minOf(it.right - it.left, it.bottom - it.top) }
        .average()
        .roundToInt()
        .coerceAtLeast(1)

    /** A short sound such as "おご" or "…ネ" mixes the two kana by design; any other such turn is a misreading. */
    private fun turnsToKatakana(letters: String): Boolean {
        val openedByParticle = letters.length >= 2 && letters[0] in "おご"
        if (openedByParticle && letters.drop(1).all { it in KATAKANA || it == LONG_MARK }) return false
        if (letters.last() in "ネヨゾ" && letters.dropLast(1).all { it in HIRAGANA }) return false
        var hiraganaSeen = false
        for (char in letters) {
            if (char in HIRAGANA) {
                hiraganaSeen = true
            } else if (hiraganaSeen && char in KATAKANA && char !in SMALL_KATAKANA) {
                return true
            }
        }
        return false
    }

    private fun latinWords(text: String): Int {
        var words = 0
        var inWord = false
        text.forEach { char ->
            val latin = isLatin(char)
            if (latin && !inWord) words++
            inWord = latin
        }
        return words
    }

    private fun isLatin(char: Char) =
        char in 'A'..'Z' || char in 'a'..'z' || (char in '\u00C0'..'\u024F' && char != '×' && char != '÷')

    private fun isHan(char: Char) =
        char in '\u4E00'..'\u9FFF' || char in '\u3400'..'\u4DBF' || char in '\uF900'..'\uFAFF'

    private fun isKana(char: Char) = char in '\u3040'..'\u30FF'

    private val HIRAGANA = '\u3041'..'\u309F'
    private val KATAKANA = '\u30A1'..'\u30FA'
    private const val SMALL_KATAKANA = "ァィゥェォッャュョヮヵヶ"
    private const val LONG_MARK = 'ー'
    private const val EXCLAMATIONS = "!?！？"
    private const val DOTS = ".…‥。・·"
    private const val LARGE = 1.8f
    private const val SMALL = 0.6f
    private const val SURE_ON_ART = 0.8f
    private const val MIN_TEXTS_FOR_SIZE = 6
}
