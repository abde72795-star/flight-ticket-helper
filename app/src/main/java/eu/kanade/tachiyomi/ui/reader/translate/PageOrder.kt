package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/** Where the reader is, and which pages deserve to be translated first. Lower rank goes first. */
internal object PageOrder {
    const val AHEAD = 5
    private const val QUICK_PAGE_COUNT = 2

    private data class Position(val chapterId: Long?, val index: Int, val nextChapterId: Long?, val seriesId: Long?)

    @Volatile
    private var position = Position(null, 0, null, null)

    /** The page filling most of a continuous reader, when it differs from the selected one. */
    @Volatile
    private var focus: Pair<Long?, Int>? = null

    fun focus(chapterId: Long?, index: Int) {
        focus = chapterId?.let { it to index }
    }

    fun moveTo(chapterId: Long?, index: Int, nextChapterId: Long?, seriesId: Long? = null) {
        position = Position(chapterId, index, nextChapterId, seriesId)
    }

    /** Zero-based index of the page the reader is on, or null before a page is selected. */
    fun selectedIndex(): Int? = position.takeIf { it.chapterId != null }?.index

    /** Stable manga/site identity for the script-vote cache. */
    fun selectedSeriesId(): Long? = position.seriesId

    fun selectedChapterId(): Long? = position.chapterId

    /**
     * Remaining pages grouped into chapter pairs that include the selected page.
     * The selected page itself is not queued again: it is being handled by the visible reader pipeline.
     */
    fun upcomingPairs(index: Int, pageCount: Int, pairSize: Int = 2): List<List<Int>> {
        require(pairSize > 0) { "pairSize must be positive" }
        if (pageCount <= 0) return emptyList()
        val selected = index.coerceIn(-1, pageCount - 1)
        val firstPair = if (selected < 0) 0 else selected - selected % pairSize
        return (firstPair until pageCount step pairSize)
            .map { start -> (start until minOf(start + pairSize, pageCount)).filter { it > selected } }
            .filter { it.isNotEmpty() }
    }

    /** The first two pages of a chapter use the lightweight OCR pass. */
    fun isQuickPage(): Boolean {
        val selected = position
        return selected.chapterId != null && selected.index in 0 until QUICK_PAGE_COUNT
    }

    fun rank(chapterId: Long?, index: Int): Int {
        val selected = position
        val now = focus?.let { selected.copy(chapterId = it.first, index = it.second) } ?: selected
        if (now.chapterId == null) return 0
        return when (chapterId) {
            now.chapterId -> {
                val distance = index - now.index
                when {
                    distance in 0..AHEAD -> distance
                    distance == -1 -> AHEAD + 1
                    distance > AHEAD -> 100 + distance
                    else -> 1000 - distance
                }
            }
            now.nextChapterId -> AHEAD + 2 + index
            else -> 5000
        }
    }

    /** The next [limit] pages as (belongs to next chapter, page index). */
    fun upcoming(index: Int, pageCount: Int, limit: Int = AHEAD): List<Pair<Boolean, Int>> {
        val here = (index + 1 until minOf(pageCount, index + 1 + limit)).map { false to it }
        return here + (0 until limit - here.size).map { true to it }
    }
}
// KMK <--
