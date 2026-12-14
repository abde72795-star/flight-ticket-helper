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
 * Short bubbles are scheduled first in reading order; oversized bubbles are split at sentence/word
 * boundaries and placed after normal bubbles so one wall of text cannot hold the page hostage.
 * Every source character is retained except whitespace at a split boundary, which is restored as
 * natural spacing when the Arabic parts are joined.
 */
internal object TranslationBatchPlanner {
    const val DEFAULT_ITEMS = 6
    const val MAX_ITEMS = 8
    const val MAX_CHARS = 6_000

    fun plan(
        texts: List<String>,
        maxItems: Int = DEFAULT_ITEMS,
        maxChars: Int = MAX_CHARS,
    ): List<TranslationBatch> {
        if (texts.isEmpty()) return emptyList()
        val itemLimit = maxItems.coerceIn(1, MAX_ITEMS)
        val charLimit = maxChars.coerceAtLeast(64)
        val short = ArrayList<TranslationPart>()
        val long = ArrayList<TranslationPart>()

        texts.forEachIndexed { index, text ->
            val pieces = split(text, charLimit)
            val target = if (pieces.size == 1) short else long
            pieces.forEachIndexed { partIndex, piece ->
                target += TranslationPart(index, partIndex, pieces.size, piece)
            }
        }

        val batches = ArrayList<TranslationBatch>()
        var current = ArrayList<TranslationPart>()
        var currentChars = 0
        for (part in short + long) {
            val length = part.text.length
            if (current.isNotEmpty() && (current.size >= itemLimit || currentChars + length > charLimit)) {
                batches += TranslationBatch(current)
                current = ArrayList()
                currentChars = 0
            }
            current += part
            currentChars += length
        }
        if (current.isNotEmpty()) batches += TranslationBatch(current)
        return batches
    }

    fun join(parts: List<String>, target: String): String {
        val separator = if (target.substringBefore('-') in setOf("ja", "zh", "ko")) "" else " "
        return parts.filter(String::isNotBlank).joinToString(separator).trim()
    }

    private fun split(text: String, limit: Int): List<String> {
        if (text.length <= limit) return listOf(text)
        val result = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = min(text.length, start + limit)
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
