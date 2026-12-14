package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.max

// KMK -->
/** Which texts of a half-read page are final enough to be translated at once. */
internal object ProgressiveReading {
    private const val MIN_MARGIN = 96

    /**
     * A text ending above this row cannot gain lines from the part not read yet, which starts at [readDownTo].
     * The margin is two typical lines, so the last lines read never start a bubble that is still growing.
     */
    fun settledAbove(readDownTo: Int, lineSizes: List<Int>): Int {
        val typical = lineSizes.sorted().getOrNull(lineSizes.size / 2) ?: 0
        return readDownTo - max(MIN_MARGIN, typical * 2)
    }

    /** Leading texts that already fill batch [batchNumber]; 0 while there is not yet enough text. */
    fun readyCount(texts: List<String>, batchNumber: Int): Int {
        if (texts.isEmpty()) return 0
        val batches = TranslationBatchPlanner.plan(texts, batchNumber)
        if (batches.size > 1) return batches.first().parts.maxOf { it.blockIndex } + 1
        return if (texts.sumOf { it.length } >= TranslationBatchPlanner.limitFor(batchNumber)) texts.size else 0
    }
}
// KMK <--
