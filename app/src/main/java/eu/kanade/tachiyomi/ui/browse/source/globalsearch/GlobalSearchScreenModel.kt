package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class GlobalSearchScreenModel(
    initialQuery: String = "",
    initialExtensionFilter: String? = null,
) : SearchScreenModel(
    State(
        searchQuery = initialQuery,
        sourceFilter = Injekt.get<SourcePreferences>().globalSearchPinnedState().get(),
    ),
) {

    init {
        extensionFilter = initialExtensionFilter

        // Resolve an empty pinned list before starting the first query. Otherwise the first
        // request can be sent to an empty source set and the UI may briefly show stale results.
        shouldPinnedSourcesHidden()

        if (initialQuery.isNotBlank() || !initialExtensionFilter.isNullOrBlank()) {
            if (extensionFilter != null) {
                // An explicit extension search is independent of the pinned-source preference.
                setSourceFilter(SourceFilter.All)
            }
            search()
        }
    }

    override fun getEnabledSources(): List<Source> {
        return super.getEnabledSources()
            .filter { state.value.sourceFilter != SourceFilter.PinnedOnly || "${it.id}" in pinnedSources }
    }
}
