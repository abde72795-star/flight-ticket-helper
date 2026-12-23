package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.max

// KMK -->
/** Which texts of a half-read page are final enough to be translated at once. */
internal object ProgressiveReading {
    private const val MIN_MARGIN = 96
    private const val MIN_CLEAN_MARGIN = 12
    private const val MIN_BAND = 400
    private const val MIN_RUN = 6
    private const val MAX_CUTS = 2
    private const val UNIFORM_SPREAD = 40

    /**
     * A text ending above this row cannot gain lines from the part not read yet, which starts at [readDownTo].
     * The margin is two typical lines, so the last lines read never start a bubble that is still growing.
     * A [cleanCut] crosses no lettering, so one line is margin enough.
     */
    fun settledAbove(readDownTo: Int, lineSizes: List<Int>, cleanCut: Boolean = false): Int {
        val typical = lineSizes.sorted().getOrNull(lineSizes.size / 2) ?: 0
        return readDownTo - if (cleanCut) max(MIN_CLEAN_MARGIN, typical) else max(MIN_MARGIN, typical * 2)
    }

    /** True when a row of pixels holds one flat tone between [from] and [until]: no lettering crosses it. */
    fun uniform(row: IntArray, from: Int, until: Int): Boolean {
        var low = 255
        var high = 0
        for (x in from until until step 2) {
            val pixel = row[x]
            val luma = ((pixel shr 16 and 255) * 299 + (pixel shr 8 and 255) * 587 + (pixel and 255) * 114) / 1000
            if (luma < low) low = luma
            if (luma > high) high = luma
            if (high - low > UNIFORM_SPREAD) return false
        }
        return true
    }

    /** Rows where a page can be cut into bands without cutting text: inside runs of [clear] rows, top first. */
    fun cutRows(clear: BooleanArray): List<Int> {
        val cuts = ArrayList<Int>(MAX_CUTS)
        var last = 0
        var start = -1
        for (y in 0..clear.size) {
            if (y < clear.size && clear[y]) {
                if (start < 0) start = y
                continue
            }
            if (start >= 0 && y - start >= MIN_RUN && cuts.size < MAX_CUTS) {
                val low = max(start + MIN_RUN / 2, last + MIN_BAND)
                val high = minOf(y - MIN_RUN / 2, clear.size - MIN_BAND)
                if (low <= high) {
                    last = ((start + y) / 2).coerceIn(low, high)
                    cuts.add(last)
                }
            }
            start = -1
        }
        return cuts
    }

    fun minimumFor(batchNumber: Int): Int = if (batchNumber % 2 == 0) {
        TranslationBatchPlanner.MIN_TRANSLATION_SEND_CHARS
    } else {
        TranslationBatchPlanner.MIN_SECOND_BATCH_SEND_CHARS
    }

    /** Partial batches wait for meaningful context; the final page may flush any remainder. */
    fun readyCount(
        texts: List<String>,
        batchNumber: Int,
        flushPartial: Boolean = false,
        forceFinal: Boolean = false,
    ): Int {
        if (texts.isEmpty()) return 0
        val batches = TranslationBatchPlanner.plan(texts, batchNumber)
        val first = batches.firstOrNull() ?: return 0
        val chars = first.parts.sumOf { it.text.length }
        val full = chars >= TranslationBatchPlanner.limitFor(batchNumber) || batches.size > 1
        val partial = flushPartial && chars >= minimumFor(batchNumber)
        return if (full || partial || forceFinal) first.parts.maxOf { it.blockIndex } + 1 else 0
    }
}
// KMK <--
