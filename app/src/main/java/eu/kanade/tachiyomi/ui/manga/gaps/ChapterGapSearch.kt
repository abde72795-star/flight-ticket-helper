package eu.kanade.tachiyomi.ui.manga.gaps

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.TitleNormalizer
import eu.kanade.tachiyomi.ui.browse.source.trust.SourceTrust
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
/**
 * Looks for the same title in the other trusted, enabled sources and returns their chapter lists.
 * A source only counts when it has a title identical to [title] after normalisation, so a similar but
 * different work never fills a gap.
 */
object ChapterGapSearch {

    private const val MAX_SOURCES = 12
    private const val MAX_PARALLEL = 3

    suspend fun search(title: String, ownSourceId: Long): Map<String, List<GapChapter>> = coroutineScope {
        val sourceManager = Injekt.get<SourceManager>()
        val preferences = Injekt.get<SourcePreferences>()
        val languages = preferences.enabledLanguages().get()
        val disabled = preferences.disabledSources().get()
        val untrusted = preferences.untrustedSources().get()
        val wanted = TitleNormalizer.normalize(title)
        val limiter = Semaphore(MAX_PARALLEL)

        sourceManager.getVisibleSources()
            .filterIsInstance<CatalogueSource>()
            .filter { it.id != ownSourceId && it.lang in languages && "${it.id}" !in disabled }
            .filter { SourceTrust.isTrusted(it.id, untrusted) }
            .take(MAX_SOURCES)
            .map { source ->
                async {
                    limiter.withPermit {
                        try {
                            val match = source.getSearchManga(1, title, source.getFilterList()).mangas
                                .firstOrNull { TitleNormalizer.normalize(it.title) == wanted }
                                ?: return@withPermit null
                            val chapters = source.getMangaUpdate(match, emptyList(), false, true).chapters
                                .map { GapChapter(it.chapter_number.toDouble(), it.name, source.name) }
                            source.name to chapters
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            null
                        }
                    }
                }
            }
            .awaitAll()
            .filterNotNull()
            .filter { it.second.isNotEmpty() }
            .toMap()
    }
}
// KMK <--
