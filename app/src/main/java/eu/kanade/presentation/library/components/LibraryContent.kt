package eu.kanade.presentation.library.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import eu.kanade.core.preference.PreferenceMutableState
import eu.kanade.presentation.theme.kotori.MangaAccent
import eu.kanade.presentation.theme.kotori.kotoriAccentGlow
import eu.kanade.tachiyomi.ui.library.LibraryItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.presentation.core.components.material.PullRefresh
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

@Composable
fun LibraryContent(
    categories: List<Category>,
    // KMK -->
    activeCategoryIndex: Int,
    // KMK <--
    searchQuery: String?,
    selection: Set<Long>,
    contentPadding: PaddingValues,
    currentPage: Int,
    hasActiveFilters: Boolean,
    showPageTabs: Boolean,
    onChangeCurrentPage: (Int) -> Unit,
    onClickManga: (Long) -> Unit,
    onContinueReadingClicked: ((LibraryManga) -> Unit)?,
    onToggleSelection: (Category, LibraryManga) -> Unit,
    onToggleRangeSelection: (Category, LibraryManga) -> Unit,
    onRefresh: () -> Boolean,
    onGlobalSearchClicked: () -> Unit,
    getItemCountForCategory: (Category) -> Int?,
    getDisplayMode: (Int) -> PreferenceMutableState<LibraryDisplayMode>,
    getColumnsForOrientation: (Boolean) -> PreferenceMutableState<Int>,
    getItemsForCategory: (Category) -> List<LibraryItem>,
) {
    val pagerState = rememberPagerState(currentPage) { categories.size }
    val pageIndex = pagerState.currentPage.coerceIn(0, (categories.size - 1).coerceAtLeast(0))
    val currentStyle = categories.getOrNull(pageIndex)?.let { categoryStyle(it, pageIndex) }
        ?: CategoryStyle(MangaAccent, Icons.Filled.CollectionsBookmark)

    // KMK -->
    // The colour follows the swipe: halfway between two pages it is halfway between their colours.
    // Sixteen steps per page: smooth to the eye, without re-theming the whole library on every frame.
    val blendStep by remember(pagerState) {
        derivedStateOf { ((pagerState.currentPage + pagerState.currentPageOffsetFraction) * BLEND_STEPS).roundToInt() }
    }
    val position = blendStep / BLEND_STEPS
    val lastIndex = (categories.size - 1).coerceAtLeast(0)
    val fromIndex = floor(position).toInt().coerceIn(0, lastIndex)
    val toIndex = (fromIndex + 1).coerceAtMost(lastIndex)
    val blendedStyle = if (categories.isEmpty()) {
        currentStyle
    } else {
        CategoryStyle(
            accent = blendAccent(
                categoryStyle(categories[fromIndex], fromIndex).accent,
                categoryStyle(categories[toIndex], toIndex).accent,
                (position - fromIndex).coerceIn(0f, 1f),
            ),
            icon = currentStyle.icon,
        )
    }
    // KMK <--
    KotoriCategoryTheme(blendedStyle, animate = false) {
        Column(
            modifier = Modifier.kotoriAccentGlow().padding(
                top = contentPadding.calculateTopPadding(),
                start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
                end = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
            ),
        ) {
            val scope = rememberCoroutineScope()
            var isRefreshing by remember(pagerState.currentPage) { mutableStateOf(false) }

            if (showPageTabs && categories.isNotEmpty() && (categories.size > 1 || !categories.first().isSystemCategory)) {
                LaunchedEffect(categories) {
                    // KMK -->
                    val targetPage = when {
                        categories.isEmpty() -> 0
                        activeCategoryIndex != pagerState.currentPage -> activeCategoryIndex.coerceAtMost(categories.size - 1)
                        pagerState.currentPage >= categories.size -> categories.size - 1
                        else -> pagerState.currentPage
                    }
                    if (targetPage != pagerState.currentPage) {
                        pagerState.scrollToPage(targetPage)
                    }
                    // KMK <--
                }
                LibraryTabs(
                    categories = categories,
                    pagerState = pagerState,
                    getItemCountForCategory = getItemCountForCategory,
                    onTabItemClick = { target ->
                        scope.launch {
                            // KMK -->
                            // Far tabs: jump next to the target and slide only the last page, so nothing blank
                            // flies past and the colour blends over one step.
                            val current = pagerState.currentPage
                            if (abs(target - current) > 1) {
                                pagerState.scrollToPage(if (target > current) target - 1 else target + 1)
                            }
                            pagerState.animateScrollToPage(
                                target,
                                animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
                            )
                            // KMK <--
                        }
                    },
                )
            }

            PullRefresh(
                refreshing = isRefreshing,
                enabled = selection.isEmpty(),
                onRefresh = {
                    val started = onRefresh()
                    if (!started) return@PullRefresh
                    scope.launch {
                        // Fake refresh status but hide it after a second as it's a long running task
                        isRefreshing = true
                        delay(1.seconds)
                        isRefreshing = false
                    }
                },
            ) {
                LibraryPager(
                    state = pagerState,
                    contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
                    hasActiveFilters = hasActiveFilters,
                    selection = selection,
                    searchQuery = searchQuery,
                    onGlobalSearchClicked = onGlobalSearchClicked,
                    getCategoryForPage = { page -> categories[page] },
                    getDisplayMode = getDisplayMode,
                    getColumnsForOrientation = getColumnsForOrientation,
                    getItemsForCategory = getItemsForCategory,
                    onClickManga = { category, manga ->
                        if (selection.isNotEmpty()) {
                            onToggleSelection(category, manga)
                        } else {
                            onClickManga(manga.manga.id)
                        }
                    },
                    onLongClickManga = onToggleRangeSelection,
                    onClickContinueReading = onContinueReadingClicked,
                )
            }

            LaunchedEffect(pagerState.currentPage) {
                onChangeCurrentPage(pagerState.currentPage)
            }
        }
    }
}

// KMK -->
private const val BLEND_STEPS = 16f
// KMK <--
