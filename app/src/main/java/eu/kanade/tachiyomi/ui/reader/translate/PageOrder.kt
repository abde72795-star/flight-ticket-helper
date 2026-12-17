package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/** Where the reader is, and which pages deserve to be translated first. Lower rank goes first. */
internal object PageOrder {
    const val AHEAD = 5
    /** Visible holder plus one nearby page; farther visible-holder jobs are cancelled. */
    const val VISIBLE_WINDOW = 1
    private const val QUICK_PAGE_COUNT = 2

    private data class Position(val chapterId: Long?, val index: Int, val nextChapterId: Long?)

    @Volatile
    private var position = Position(null, 0, null)

    /** The page filling most of a continuous reader, when it differs from the selected one. */
    @Volatile
    private var focus: Pair<Long?, Int>? = null

    // KMK -->
    /** Called whenever the page in front of the reader may have changed, so the toolbar follows that page. */
    @Volatile
    var listener: (() -> Unit)? = null
    // KMK <--

    fun focus(chapterId: Long?, index: Int) {
        focus = chapterId?.let { it to index }
        listener?.invoke() // KMK
    }

    fun moveTo(chapterId: Long?, index: Int, nextChapterId: Long?) {
        position = Position(chapterId, index, nextChapterId)
        listener?.invoke() // KMK
    }

    /** Stable target for a user action: chapter ID plus zero-based page index. */
    fun selectedPage(): Pair<Long, Int>? =
        position.chapterId?.let { chapterId -> chapterId to position.index }

    /** Zero-based index of the page the reader is on, or null before a page is selected. */
    fun selectedIndex(): Int? = selectedPage()?.second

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
