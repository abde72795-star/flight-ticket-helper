package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * When texts read from a page are worth a provider request. Short requests waste context and long ones delay the
 * page, so a batch waits for a minimum of characters and never passes its cap. Every limit here is in characters.
 *
 * Batch 0 holds 100..400, batch 1 holds 400..700, later batches hold 300..700.
 */
internal object BatchRules {
    /** The strict minimum of a translation request made while reading. */
    const val MIN_READING_CHARS = 100

    /** Fewer characters are still sent when they come from at least [SHORT_FLUSH_BUBBLES] bubbles. */
    const val SHORT_FLUSH_CHARS = 70
    const val SHORT_FLUSH_BUBBLES = 4

    /** After this many large pages in a row that never reached the minimum, what is there is translated at once. */
    const val STARVED_PAGES = 3

    private const val SECOND_MIN = 400
    private const val LATER_MIN = 300
    private const val FIRST_CAP = 400
    private const val LATER_CAP = 700

    /** The least characters a batch with this zero-based number waits for. */
    fun minimumFor(batchNumber: Int): Int = when {
        batchNumber <= 0 -> MIN_READING_CHARS
        batchNumber == 1 -> SECOND_MIN
        else -> LATER_MIN
    }

    /** The most characters of a batch with this zero-based number. */
    fun capFor(batchNumber: Int): Int = if (batchNumber <= 0) FIRST_CAP else LATER_CAP

    /**
     * Whether [chars] characters in [bubbles] texts may be sent as batch [batchNumber] of a page.
     *
     * @param pageFinished nothing more will be read from the page, so nothing may stay behind
     * @param starvedPages large pages in a row that ended below the minimum
     */
    fun mayDispatch(
        chars: Int,
        bubbles: Int,
        batchNumber: Int,
        pageFinished: Boolean,
        starvedPages: Int = 0,
    ): Boolean {
        if (chars <= 0 || bubbles <= 0) return false
        if (pageFinished) return true
        if (starvedPages >= STARVED_PAGES) return true
        if (chars >= minimumFor(batchNumber)) return true
        return batchNumber <= 0 && chars >= SHORT_FLUSH_CHARS && bubbles >= SHORT_FLUSH_BUBBLES
    }
}
// KMK <--
