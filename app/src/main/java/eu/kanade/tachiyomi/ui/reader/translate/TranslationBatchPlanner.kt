package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.max
import kotlin.math.min

/** One provider item. Long OCR blocks retain a stable block id while being translated in safe parts. */
internal data class TranslationPart(
    val blockIndex: Int,
    val partIndex: Int,
    val partCount: Int,
    val text: String,
)

internal data class TranslationBatch(val parts: List<TranslationPart>)

/**
 * Bounded page translation planner.
 *
 * Batches follow reading order and are measured in characters: a small first one so something is on
 * screen quickly, a medium second one, then full ones. A text is never cut to fill a batch; only a
 * text longer than a full batch is split, at a sentence or word boundary.
 */
internal object TranslationBatchPlanner {
    // KMK -->
    private val TIER_CHARS = listOf(400, 700, 1_500)
    const val MAX_CHARS = 1_500

    /** A batch may pass its limit by this much to finish a text. */
    const val SLACK_CHARS = 20

    /** Safety bound for a page of very many tiny texts. */
    const val MAX_ITEMS = 40

    /** Character limit of the batch with this zero-based number within its page. */
    fun limitFor(batchNumber: Int): Int = TIER_CHARS[batchNumber.coerceIn(0, TIER_CHARS.lastIndex)]

    /** [startBatch] is the number of batches this page has already sent. */
    fun plan(texts: List<String>, startBatch: Int = 0): List<TranslationBatch> {
        val batches = ArrayList<TranslationBatch>()
        var current = ArrayList<TranslationPart>()
        var currentChars = 0
        texts.forEachIndexed { index, text ->
            val pieces = split(text, MAX_CHARS)
            pieces.forEachIndexed { partIndex, piece ->
                val limit = limitFor(startBatch + batches.size) + SLACK_CHARS
                if (current.isNotEmpty() && (current.size >= MAX_ITEMS || currentChars + piece.length > limit)) {
                    batches += TranslationBatch(current)
                    current = ArrayList()
                    currentChars = 0
                }
                current += TranslationPart(index, partIndex, pieces.size, piece)
                currentChars += piece.length
            }
        }
        if (current.isNotEmpty()) batches += TranslationBatch(current)
        return batches
    }
    // KMK <--

    fun join(parts: List<String>, target: String): String {
        val separator = if (target.substringBefore('-') in setOf("ja", "zh", "ko")) "" else " "
        return parts.filter(String::isNotBlank).joinToString(separator).trim()
    }

    private fun split(text: String, limit: Int): List<String> {
        if (text.length <= limit + SLACK_CHARS) return listOf(text)
        val result = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = if (text.length - start <= limit + SLACK_CHARS) text.length else start + limit
            if (end < text.length) {
                if (end > start && Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) end--
                val preferredFrom = start + max(1, (end - start) * 2 / 3)
                var boundary = -1
                for (i in end - 1 downTo preferredFrom) {
                    if (text[i] in SENTENCE_ENDINGS) {
                        boundary = i + 1
                        break
                    }
                }
                if (boundary < 0) {
                    for (i in end - 1 downTo preferredFrom) {
                        if (text[i].isWhitespace()) {
                            boundary = i
                            break
                        }
                    }
                }
                if (boundary > start) end = boundary
            }
            if (end <= start) {
                end = min(text.length, start + limit)
                if (end < text.length && Character.isHighSurrogate(text[end - 1])) end--
            }
            val part = text.substring(start, end).trim()
            if (part.isNotEmpty()) result += part
            start = end
            while (start < text.length && text[start].isWhitespace()) start++
        }
        return result.ifEmpty { listOf(text.take(limit)) }
    }

    private const val SENTENCE_ENDINGS = ".!?؟。！？…؛:"
}
