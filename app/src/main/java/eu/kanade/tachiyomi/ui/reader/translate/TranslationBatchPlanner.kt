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
 * screen quickly, then full ones of at most 700. A text is never cut to fill a batch; only a
 * text longer than a full batch is split, at a sentence or word boundary.
 */
internal object TranslationBatchPlanner {
    // KMK -->
    // The first batch holds up to 400 characters, every later one up to 700. A page with little text still goes out at once.
    // Default sizes; [configure] scales them from the "batch size" slider (the first batch is 4/7 of a full one,
    // at most [MAX_FIRST_BATCH_CHARS]).
    const val MAX_CHARS = 700
    const val MIN_TRANSLATION_SEND_CHARS = 100
    const val MIN_SECOND_BATCH_SEND_CHARS = 400
    const val MAX_FIRST_BATCH_CHARS = 400
    const val MIN_CONFIGURED_CHARS = 300
    const val MAX_CONFIGURED_CHARS = 3500

    @Volatile
    private var fullBatchChars = MAX_CHARS

    /** Sets the size of a full batch in characters; the default 700 gives the usual 400 / 700 / 700. */
    fun configure(maxChars: Int) {
        fullBatchChars = maxChars.coerceIn(MIN_CONFIGURED_CHARS, MAX_CONFIGURED_CHARS)
    }

    fun configuredChars(): Int = fullBatchChars

    /** A batch may pass its limit by this much to finish a text. */
    const val SLACK_CHARS = 0

    /** Safety bound for a page of very many tiny texts. */
    const val MAX_ITEMS = 40

    /** Character limit of the batch with this zero-based number within its page. */
    fun limitFor(batchNumber: Int): Int {
        val full = fullBatchChars
        // Alternate 400 / 700 character tiers; batch 3 restarts at 400.
        return if (batchNumber % 2 == 0) minOf(full * 4 / 7, MAX_FIRST_BATCH_CHARS) else minOf(full, MAX_CHARS)
    }

    /** Most texts in one batch: 40 at the default size, more when batches are larger. */
    private fun maxItems(): Int = max(MAX_ITEMS, fullBatchChars * MAX_ITEMS / MAX_CHARS)

    /** [startBatch] is the number of batches this page has already sent. */
    fun plan(texts: List<String>, startBatch: Int = 0): List<TranslationBatch> {
        val batches = ArrayList<TranslationBatch>()
        var current = ArrayList<TranslationPart>()
        var currentChars = 0
        val nextPartIndex = HashMap<Int, Int>()

        fun flush() {
            if (current.isEmpty()) return
            batches += TranslationBatch(current.toList())
            current = ArrayList()
            currentChars = 0
        }

        texts.forEachIndexed { blockIndex, text ->
            var offset = 0
            while (offset < text.length) {
                if (current.size >= maxItems()) flush() // KMK
                val limit = limitFor(startBatch + batches.size)
                val remainingCapacity = limit - currentChars
                val remainingLength = text.length - offset
                when {
                    remainingLength <= remainingCapacity -> {
                        val partIndex = nextPartIndex[blockIndex] ?: 0
                        current += TranslationPart(blockIndex, partIndex, 0, text.substring(offset))
                        nextPartIndex[blockIndex] = partIndex + 1
                        currentChars += remainingLength
                        offset = text.length
                    }
                    remainingLength <= limit -> flush()
                    current.isNotEmpty() -> flush()
                    else -> {
                        val (piece, nextOffset) = takePrefix(text, offset, limit)
                        if (piece.isNotEmpty()) {
                            val partIndex = nextPartIndex[blockIndex] ?: 0
                            current += TranslationPart(blockIndex, partIndex, 0, piece)
                            nextPartIndex[blockIndex] = partIndex + 1
                            currentChars += piece.length
                        }
                        offset = nextOffset
                        while (offset < text.length && text[offset].isWhitespace()) offset++
                        flush()
                    }
                }
            }
        }
        flush()

        val partCounts = HashMap<Int, Int>()
        batches.forEach { batch ->
            batch.parts.forEach { part ->
                partCounts[part.blockIndex] = (partCounts[part.blockIndex] ?: 0) + 1
            }
        }
        return batches.map { batch ->
            batch.copy(
                parts = batch.parts.map { part ->
                    part.copy(partCount = partCounts.getValue(part.blockIndex))
                },
            )
        }
    }

    fun join(parts: List<String>, target: String): String {
        val separator = if (target.substringBefore('-') in setOf("ja", "zh", "ko")) "" else " "
        return parts.filter(String::isNotBlank).joinToString(separator).trim()
    }

    private fun takePrefix(text: String, start: Int, limit: Int): Pair<String, Int> {
        var end = min(text.length, start + limit)
        if (end < text.length) {
            if (end > start && Character.isHighSurrogate(text[end - 1]) &&
                Character.isLowSurrogate(text[end])
            ) {
                end--
            }
            val preferredFrom = start + max(1, (end - start) * 2 / 3)
            var boundary = -1
            for (index in end - 1 downTo preferredFrom) {
                if (text[index] in SENTENCE_ENDINGS) {
                    boundary = index + 1
                    break
                }
            }
            if (boundary < 0) {
                for (index in end - 1 downTo preferredFrom) {
                    if (text[index].isWhitespace()) {
                        boundary = index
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
        return text.substring(start, end).trimEnd() to end
    }

    private const val SENTENCE_ENDINGS = ".!?؟。！？…؛:"
}
