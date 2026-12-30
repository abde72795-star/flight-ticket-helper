package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Faithful port of the page-window and context-building portion of Ascent PageTranslation.strip().
 *
 * The key function and page-byte reader are injected so this planner remains independent of
 * Shinpo's ReaderPage model and can preserve Ascent's page identity and cache key contract.
 */
internal object AscentStripPlanner {

    data class Plan<P : Any>(
        val pages: List<P>,
        val keys: List<String>,
        val images: List<ByteArray>,
        val want: Int,
        val coreFrom: Int,
        val coreTo: Int,
        val moreAbove: Boolean,
        val moreBelow: Boolean,
        val nextKeys: List<String>,
        val nextImages: List<ByteArray>,
        val coreStart: Int,
        val coreEnd: Int,
        val contextStart: Int,
        val firstReady: Int,
        val readyEnd: Int,
    )

    /**
     * Returns null for Ascent's NOT_READ cases. [pages] must be in chapter order.
     * The current page is matched by reference identity, as in the original implementation.
     */
    fun <P : Any> plan(
        pages: List<P>,
        currentPage: P,
        currentImage: ByteArray,
        keyOf: (page: P, image: ByteArray) -> String,
        readPage: (P) -> ByteArray?,
        isManyScreensTall: (ByteArray) -> Boolean,
    ): Plan<P>? {
        if (pages.size < 2) return null

        val currentIndex = pages.indexOfFirst { it === currentPage }
        if (currentIndex < 0) return null

        val coreStart = (currentIndex / CORE_PAGE_COUNT) * CORE_PAGE_COUNT
        val coreEnd = minOf(pages.size, coreStart + CORE_PAGE_COUNT)
        val contextStart = maxOf(0, coreStart - CONTEXT_PAGE_COUNT)
        var contextEnd = minOf(pages.size, coreEnd + CONTEXT_PAGE_COUNT)

        val contextPages = pages.subList(contextStart, contextEnd)
        val contextImages = arrayOfNulls<ByteArray>(contextPages.size)
        val currentOffset = currentIndex - contextStart
        contextImages[currentOffset] = currentImage

        contextPages.forEachIndexed { offset, page ->
            if (offset != currentOffset) {
                contextImages[offset] = readPage(page)
            }
        }

        var firstReady = currentOffset
        while (firstReady > 0 && contextImages[firstReady - 1] != null) {
            firstReady--
        }

        var readyEnd = currentOffset + 1
        while (readyEnd < contextImages.size && contextImages[readyEnd] != null) {
            readyEnd++
        }

        if (readyEnd - firstReady < MINIMUM_GROUP_IMAGES && !isManyScreensTall(currentImage)) {
            return null
        }

        val selectedPages = contextPages.subList(firstReady, readyEnd)
        val images = selectedPages.indices.map { index ->
            requireNotNull(contextImages[firstReady + index])
        }
        val keys = selectedPages.indices.map { index ->
            keyOf(selectedPages[index], images[index])
        }

        val nextKeys = ArrayList<String>(FOLLOW_UP_PAGE_COUNT)
        val nextImages = ArrayList<ByteArray>(FOLLOW_UP_PAGE_COUNT)
        if (readyEnd == contextImages.size) {
            val followUpEnd = minOf(pages.size, contextEnd + FOLLOW_UP_PAGE_COUNT)
            while (contextEnd < followUpEnd) {
                val page = pages[contextEnd]
                val image = readPage(page) ?: break
                nextKeys += keyOf(page, image)
                nextImages += image
                contextEnd++
            }
        }

        val localCoreStart = coreStart - contextStart
        val localCoreEnd = coreEnd - contextStart
        val want = currentIndex - contextStart - firstReady
        val coreFrom = maxOf(localCoreStart, firstReady) - firstReady
        val coreTo = minOf(localCoreEnd, readyEnd) - firstReady

        return Plan(
            pages = selectedPages,
            keys = keys,
            images = images,
            want = want,
            coreFrom = coreFrom,
            coreTo = coreTo,
            moreAbove = contextStart + firstReady > 0,
            moreBelow = contextStart + readyEnd < pages.size,
            nextKeys = nextKeys,
            nextImages = nextImages,
            coreStart = coreStart,
            coreEnd = coreEnd,
            contextStart = contextStart,
            firstReady = firstReady,
            readyEnd = readyEnd,
        )
    }

    private const val CORE_PAGE_COUNT = 4
    private const val CONTEXT_PAGE_COUNT = 1
    private const val FOLLOW_UP_PAGE_COUNT = 8
    private const val MINIMUM_GROUP_IMAGES = 2
}
