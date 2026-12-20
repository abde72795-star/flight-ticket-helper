package eu.kanade.presentation.browse.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.theme.kotori.LocalKotoriAccent
import eu.kanade.presentation.theme.kotori.kotoriRim
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.GroupEntry
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.GroupSort
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.LastChapter
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.LastChapterEntry
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.LastChapterTracker
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.SearchGroup
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.SearchGrouping
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.plus
import java.text.DateFormat
import java.util.Date

// KMK -->
@Composable
fun GlobalSearchGroupToolbar(
    grouped: Boolean,
    sort: GroupSort,
    onSortChange: (GroupSort) -> Unit,
    onRefresh: () -> Unit,
    relevantOnly: Boolean,
    onToggleRelevant: () -> Unit,
    failedSources: List<Source>,
    onRetryFailed: () -> Unit,
) {
    val entries by LastChapterTracker.entries.collectAsState()
    val lastUpdated = entries.values.maxOfOrNull { it.fetchedAt }
    Column(modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (grouped) {
                FilterChip(
                    selected = sort == GroupSort.Title,
                    onClick = { onSortChange(GroupSort.Title) },
                    label = { Text(stringResource(KMR.strings.kmk_sort_title)) },
                )
                FilterChip(
                    selected = sort == GroupSort.LatestChapter,
                    onClick = { onSortChange(GroupSort.LatestChapter) },
                    label = { Text(stringResource(KMR.strings.kmk_sort_latest_chapter)) },
                )
                FilterChip(
                    selected = relevantOnly,
                    onClick = onToggleRelevant,
                    label = { Text(stringResource(KMR.strings.kmk_only_relevant)) },
                )
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(KMR.strings.kmk_refresh_chapters),
                    )
                }
            }
        }
        if (failedSources.isNotEmpty()) {
            Row(
                modifier = Modifier.clickable(onClick = onRetryFailed),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        KMR.strings.kmk_failed_sources,
                        failedSources.size,
                        failedSources.joinToString { it.name },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (grouped && lastUpdated != null) {
            Text(
                text = stringResource(
                    KMR.strings.kmk_chapters_updated_at,
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(lastUpdated)),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun GlobalSearchGroupedList(
    groups: List<SearchGroup>,
    sort: GroupSort,
    contentPadding: PaddingValues,
    onClickItem: (Manga) -> Unit,
    onClickFavorite: (Manga) -> Unit,
) {
    val entries by LastChapterTracker.entries.collectAsState()
    val lookup: (GroupEntry) -> LastChapterEntry? = {
        entries[LastChapterTracker.key(it.source.id, it.manga.url)]
    }
    val sorted = SearchGrouping.sort(groups, sort) { lookup(it)?.chapter }

    LazyColumn(
        contentPadding = contentPadding + PaddingValues(vertical = MaterialTheme.padding.small),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(sorted, key = { it.key }) { group ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MaterialTheme.padding.medium),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SearchBubbleCard(
                    colour = LocalKotoriAccent.current.start,
                    tailAtEnd = false,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = group.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(KMR.strings.kmk_sources_count, group.entries.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MangaCover.Book(
                        data = group.cover.asMangaCover(),
                        modifier = Modifier
                            .width(64.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                }
                group.entries.forEachIndexed { index, entry ->
                    val cached = lookup(entry)
                    val colour = bubbleColour(index)
                    // Cards alternate: cover first with the tail at the end, then the mirror image.
                    val coverFirst = index % 2 == 0
                    SearchBubbleCard(
                        colour = colour,
                        tailAtEnd = coverFirst,
                        onClick = { onClickItem(entry.manga) },
                        modifier = Modifier
                            .fillMaxWidth(0.84f)
                            .align(if (coverFirst) Alignment.Start else Alignment.End),
                    ) {
                        val cover: @Composable () -> Unit = {
                            MangaCover.Book(
                                data = entry.manga.asMangaCover(),
                                modifier = Modifier
                                    .width(72.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                            )
                        }
                        if (coverFirst) cover()
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.source.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "(${LocaleHelper.getLocalizedDisplayName(entry.source.lang)})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                            Text(
                                text = chapterChipText(cached),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = colour,
                                maxLines = 1,
                                modifier = Modifier
                                    .padding(vertical = 6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .kotoriRim(RoundedCornerShape(50), colour, 1.dp)
                                    .background(colour.copy(alpha = 0.18f))
                                    .padding(horizontal = 10.dp, vertical = 3.dp),
                            )
                            chapterSubText(cached)?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            Row {
                                IconButton(onClick = { onClickItem(entry.manga) }, modifier = Modifier.size(36.dp)) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { onClickFavorite(entry.manga) },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector = if (entry.manga.favorite) {
                                            Icons.Filled.Favorite
                                        } else {
                                            Icons.Outlined.FavoriteBorder
                                        },
                                        contentDescription = null,
                                        tint = if (entry.manga.favorite) colour else LocalContentColor.current,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                        if (!coverFirst) cover()
                    }
                }
            }
        }
    }
}

/** The label inside the chapter pill: the latest chapter, or why there is none yet. */
@Composable
private fun chapterChipText(entry: LastChapterEntry?): String {
    val chapter: LastChapter? = entry?.chapter
    return when {
        entry == null -> stringResource(KMR.strings.kmk_latest_chapter_loading)
        chapter == null -> stringResource(KMR.strings.kmk_latest_chapter_unknown)
        chapter.number != null -> stringResource(KMR.strings.kmk_latest_chapter, chapter.label)
        else -> chapter.label
    }
}

/** The small line under the pill: how many chapters the source lists, marked when that is out of date. */
@Composable
private fun chapterSubText(entry: LastChapterEntry?): String? {
    val count = entry?.count?.let { stringResource(KMR.strings.kmk_chapter_count, it) } ?: return null
    return if (entry.failed) stringResource(KMR.strings.kmk_latest_chapter_stale, count) else count
}
// KMK <--
