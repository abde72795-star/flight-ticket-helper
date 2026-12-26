package eu.kanade.tachiyomi.ui.reader.ascent

/**
 * Kotlin port of Ascent AheadFetches.smali.
 *
 * This object contains the same small selection functions used by
 * PageTranslation to decide which ahead-page jobs should be asked for,
 * considered ready, or released.
 */
internal object AscentAheadFetches {

    /**
     * Returns pageIndex + 1 only when the current page is valid and the
     * caller says there is a following page to fetch.
     */
    fun below(
        pageIndex: Int,
        pageCount: Int,
        hasFollowingPage: Boolean,
    ): Int? {
        if (!hasFollowingPage || pageIndex < 0) return null

        val next = pageIndex + 1
        return next.takeIf { it < pageCount }
    }

    /**
     * Ahead-fetch keys may contain a fragment suffix. Ascent compares the
     * page identity before '#', not the full fetch key.
     */
    fun pageOf(key: String): String =
        key.substringBefore('#')

    /**
     * Counts the contiguous ready prefix [0, count).
     * Stops on the first not-ready index.
     */
    fun readyRun(
        count: Int,
        isReady: (Int) -> Boolean,
    ): Int {
        var ready = 0
        while (ready < count && isReady(ready)) {
            ready++
        }
        return ready
    }

    /**
     * Exact toAsk logic:
     * from the current index to the end, include an index only if:
     * 1) its translated/ready predicate is false, and
     * 2) its page key's already-fetched predicate is false.
     */
    fun toAsk(
        keys: List<String>,
        firstIndex: Int,
        isReady: (Int) -> Boolean,
        alreadyFetched: (String) -> Boolean,
    ): List<Int> {
        if (firstIndex < 0 || firstIndex >= keys.size) return emptyList()

        val result = ArrayList<Int>()
        for (index in firstIndex until keys.size) {
            if (!isReady(index) && !alreadyFetched(keys[index])) {
                result += index
            }
        }
        return result
    }

    /**
     * Exact toLetGo logic:
     * preserve a fetched key only while its page identity (the substring
     * before '#') remains in the supplied keep collection.
     */
    fun toLetGo(
        fetchedKeys: Collection<String>,
        keptPageKeys: Collection<String>,
    ): List<String> {
        // Kotlin cannot runtime-check Set<String>'s erased type argument.
        // Ascent reuses an incoming Set or builds a HashSet for other collections.
        val kept: Set<String> =
            if (keptPageKeys is Set<*>) {
                @Suppress("UNCHECKED_CAST")
                keptPageKeys as Set<String>
            } else {
                keptPageKeys.toHashSet()
            }

        return fetchedKeys.filter { fetched ->
            pageOf(fetched) !in kept
        }
    }
}
