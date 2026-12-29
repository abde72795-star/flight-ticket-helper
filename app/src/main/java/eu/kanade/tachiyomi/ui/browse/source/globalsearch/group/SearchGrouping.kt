package eu.kanade.tachiyomi.ui.browse.source.globalsearch.group

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import tachiyomi.domain.manga.model.Manga

// KMK -->
data class GroupEntry(val source: Source, val manga: Manga)

data class SearchGroup(
    val key: String,
    val title: String,
    val entries: List<GroupEntry>,
) {
    val cover: Manga get() = entries.first().manga
}

enum class GroupSort { Title, LatestChapter }

object SearchGrouping {

    /** Groups results whose normalized titles are identical. Source names stay on every entry. */
    fun group(items: Map<Source, SearchItemResult>, query: String? = null): List<SearchGroup> {
        val groups = LinkedHashMap<String, MutableList<GroupEntry>>()
        val titles = HashMap<String, String>()
        for ((source, result) in items) {
            if (result !is SearchItemResult.Success) continue
            for (manga in filterRelevant(result.result, query)) {
                val sourceTitle = manga.ogTitle.ifBlank { manga.title }
                val key = TitleNormalizer.normalize(sourceTitle).ifEmpty { sourceTitle }
                groups.getOrPut(key) { mutableListOf() }.add(GroupEntry(source, manga))
                titles.putIfAbsent(key, manga.title)
            }
        }
        return groups.map { (key, entries) -> SearchGroup(key, titles.getValue(key), entries) }
    }

    /**
     * Remove unrelated items returned by sources that implement broad or imperfect search.
     * Accept small title variations, but require a meaningful overlap with the requested title.
     */
    fun filterRelevant(mangas: List<Manga>, query: String?): List<Manga> {
        val tokens = query?.let(::searchTokens).orEmpty()
        return if (tokens.isEmpty()) {
            mangas
        } else {
            // Search against the source title as well as a user's custom library title.
            mangas.filter { manga ->
                isRelevant(tokens, manga.ogTitle) || isRelevant(tokens, manga.title)
            }
        }
    }

    /**
     * Query matching is tolerant of small title variations across extensions:
     * "Maxed Out Leveling" matches "Leveling Beyond the Max", while unrelated results
     * still need a clear majority of the query's meaningful words.
     */
    fun isRelevant(queryTokens: List<String>, title: String): Boolean {
        val query = queryTokens.map(::normalizeSearchWord).filter { it != "s" }.distinct()
        if (query.isEmpty()) return true

        val titleWords = searchTokens(title).toSet()
        val matched = query.count { it in titleWords }
        val required = when (query.size) {
            1 -> 1
            2 -> 2
            else -> maxOf(2, kotlin.math.ceil(query.size * 0.6).toInt())
        }
        val longestTokens = query.filter { it.length == query.maxOf(String::length) }
        val hasDistinctiveAnchor = query.size < 3 || longestTokens.any { it in titleWords }
        return matched >= required && hasDistinctiveAnchor
    }

    private fun searchTokens(value: String): List<String> {
        val tokens = TitleNormalizer.normalize(value)
            .split(' ')
            .filter { it.isNotEmpty() }
            .map(::normalizeSearchWord)
        // TitleNormalizer separates apostrophe possessives ("Goblin's" -> "goblin s").
        // Ignore only that standalone possessive marker; keep meaningful one-letter titles.
        return tokens.filterIndexed { index, token ->
            token != "s" || index == 0 || index == tokens.lastIndex
        }.distinct()
    }

    /** Normalize simple English past-tense endings without conflating broader word stems. */
    private fun normalizeSearchWord(word: String): String {
        return if (word.length > 4 && word.endsWith("ed")) word.dropLast(2) else word
    }

    fun bestChapter(group: SearchGroup, lookup: (GroupEntry) -> LastChapter?): Float? {
        return group.entries.mapNotNull { lookup(it)?.number }.maxOrNull()
    }

    fun sort(
        groups: List<SearchGroup>,
        sort: GroupSort,
        lookup: (GroupEntry) -> LastChapter?,
    ): List<SearchGroup> {
        return when (sort) {
            GroupSort.Title -> groups.sortedBy { it.title.lowercase() }
            GroupSort.LatestChapter -> groups.sortedWith(
                compareByDescending<SearchGroup> { bestChapter(it, lookup) ?: Float.NEGATIVE_INFINITY }
                    .thenBy { it.title.lowercase() },
            )
        }
    }
}
// KMK <--
