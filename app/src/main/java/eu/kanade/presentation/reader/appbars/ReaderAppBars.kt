package eu.kanade.presentation.reader.appbars

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import kotlinx.coroutines.delay
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.Translate
import eu.kanade.tachiyomi.ui.reader.translate.TranslationEngine
import eu.kanade.tachiyomi.ui.reader.translate.OcrEngineMode
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.reader.components.ChapterNavigator
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.translate.PageTranslationService
import eu.kanade.tachiyomi.ui.reader.translate.TranslationPreferences
import eu.kanade.tachiyomi.ui.reader.translate.ui.TranslationWindowState
import eu.kanade.tachiyomi.ui.reader.viewer.pager.R2LPagerViewer
import kotlinx.collections.immutable.ImmutableSet
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

private val readerBarsSlideAnimationSpec = tween<IntOffset>(200)
private val readerBarsFadeAnimationSpec = tween<Float>(150)

// SY -->
enum class NavBarType {
    VerticalRight,
    VerticalLeft,
    Bottom,
}
// SY <--

@Composable
fun ReaderAppBars(
    visible: Boolean,

    mangaTitle: String?,
    chapterTitle: String?,
    navigateUp: () -> Unit,
    onClickTopAppBar: () -> Unit,
    bookmarked: Boolean,
    onToggleBookmarked: () -> Unit,
    onOpenInWebView: (() -> Unit)?,
    onOpenInBrowser: (() -> Unit)?,
    onShare: (() -> Unit)?,

    viewer: Viewer?,
    onNextChapter: () -> Unit,
    enabledNext: Boolean,
    onPreviousChapter: () -> Unit,
    enabledPrevious: Boolean,
    currentPage: Int,
    totalPages: Int,
    onPageIndexChange: (Int) -> Unit,

    readingMode: ReadingMode,
    onClickReadingMode: () -> Unit,
    orientation: ReaderOrientation,
    onClickOrientation: () -> Unit,
    cropEnabled: Boolean,
    onClickCropBorder: () -> Unit,
    onClickSettings: () -> Unit,
    // SY -->
    isExhToolsVisible: Boolean,
    onSetExhUtilsVisibility: (Boolean) -> Unit,
    isAutoScroll: Boolean,
    isAutoScrollEnabled: Boolean,
    onToggleAutoscroll: (Boolean) -> Unit,
    autoScrollFrequency: String,
    onSetAutoScrollFrequency: (String) -> Unit,
    onClickAutoScrollHelp: () -> Unit,
    onClickRetryAll: () -> Unit,
    onClickRetryAllHelp: () -> Unit,
    onClickBoostPage: () -> Unit,
    onClickBoostPageHelp: () -> Unit,
    navBarType: NavBarType,
    currentPageText: String,
    enabledButtons: ImmutableSet<String>,
    currentReadingMode: ReadingMode,
    dualPageSplitEnabled: Boolean,
    doublePages: Boolean,
    onClickChapterList: () -> Unit,
    onClickPageLayout: () -> Unit,
    onClickShiftPage: () -> Unit,
    // SY <--
) {
    val isRtl = viewer is R2LPagerViewer
    val backgroundColor = MaterialTheme.colorScheme
        .surfaceColorAtElevation(3.dp)
        .copy(alpha = if (isSystemInDarkTheme()) 0.9f else 0.95f)
    // KMK -->
    // Keeps the chapter navigator and ExhUtils clear of side system navigation buttons and display cutouts
    // (e.g. in landscape)
    val navigatorInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
    // KMK <--

    Box(modifier = Modifier.fillMaxSize()) {
      Column(modifier = Modifier.fillMaxHeight()) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(initialOffsetY = { -it }, animationSpec = readerBarsSlideAnimationSpec) +
                fadeIn(animationSpec = readerBarsFadeAnimationSpec),
            exit = slideOutVertically(targetOffsetY = { -it }, animationSpec = readerBarsSlideAnimationSpec) +
                fadeOut(animationSpec = readerBarsFadeAnimationSpec),
        ) {
            // SY -->
            Column {
                // SY <--
                ReaderTopBar(
                    modifier = Modifier
                        .background(backgroundColor)
                        .clickable(onClick = onClickTopAppBar),
                    mangaTitle = mangaTitle,
                    chapterTitle = chapterTitle,
                    navigateUp = navigateUp,
                    bookmarked = bookmarked,
                    onToggleBookmarked = onToggleBookmarked,
                    // SY -->
                    onOpenInWebView = null, // onOpenInWebView,
                    onOpenInBrowser = null, // onOpenInBrowser,
                    onShare = null, // onShare,
                    // SY <--
                )
                // SY -->
                ExhUtils(
                    isVisible = isExhToolsVisible,
                    onSetExhUtilsVisibility = onSetExhUtilsVisibility,
                    backgroundColor = backgroundColor,
                    isAutoScroll = isAutoScroll,
                    isAutoScrollEnabled = isAutoScrollEnabled,
                    onToggleAutoscroll = onToggleAutoscroll,
                    autoScrollFrequency = autoScrollFrequency,
                    onSetAutoScrollFrequency = onSetAutoScrollFrequency,
                    onClickAutoScrollHelp = onClickAutoScrollHelp,
                    onClickRetryAll = onClickRetryAll,
                    onClickRetryAllHelp = onClickRetryAllHelp,
                    onClickBoostPage = onClickBoostPage,
                    onClickBoostPageHelp = onClickBoostPageHelp,
                    // KMK -->
                    windowInsets = navigatorInsets.only(WindowInsetsSides.Horizontal),
                    // KMK <--
                )
            }
            // SY <--
        }

        // KMK -->
        when (navBarType) {
            NavBarType.VerticalLeft -> {
                AnimatedVisibility(
                    visible = visible,
                    enter = slideInHorizontally(
                        initialOffsetX = { -it },
                        animationSpec = readerBarsSlideAnimationSpec,
                    ) +
                        fadeIn(animationSpec = readerBarsFadeAnimationSpec),
                    exit = slideOutHorizontally(
                        targetOffsetX = { -it },
                        animationSpec = readerBarsSlideAnimationSpec,
                    ) +
                        fadeOut(animationSpec = readerBarsFadeAnimationSpec),
                    modifier = Modifier
                        .weight(1f)
                        .align(Alignment.Start),
                ) {
                    ChapterNavigator(
                        isRtl = isRtl,
                        onNextChapter = onNextChapter,
                        enabledNext = enabledNext,
                        onPreviousChapter = onPreviousChapter,
                        enabledPrevious = enabledPrevious,
                        currentPage = currentPage,
                        totalPages = totalPages,
                        onPageIndexChange = onPageIndexChange,
                        // SY -->
                        isVerticalSlider = true,
                        currentPageText = currentPageText,
                        // SY <--
                        modifier = Modifier.windowInsetsPadding(navigatorInsets.only(WindowInsetsSides.Start)),
                    )
                }
            }

            NavBarType.VerticalRight -> {
                AnimatedVisibility(
                    visible = visible,
                    enter = slideInHorizontally(
                        initialOffsetX = { it },
                        animationSpec = readerBarsSlideAnimationSpec,
                    ) +
                        fadeIn(animationSpec = readerBarsFadeAnimationSpec),
                    exit = slideOutHorizontally(
                        targetOffsetX = { it },
                        animationSpec = readerBarsSlideAnimationSpec,
                    ) +
                        fadeOut(animationSpec = readerBarsFadeAnimationSpec),
                    modifier = Modifier
                        .weight(1f)
                        .align(Alignment.End),
                ) {
                    ChapterNavigator(
                        isRtl = isRtl,
                        onNextChapter = onNextChapter,
                        enabledNext = enabledNext,
                        onPreviousChapter = onPreviousChapter,
                        enabledPrevious = enabledPrevious,
                        currentPage = currentPage,
                        totalPages = totalPages,
                        onPageIndexChange = onPageIndexChange,
                        // SY -->
                        isVerticalSlider = true,
                        currentPageText = currentPageText,
                        // SY <--
                        modifier = Modifier.windowInsetsPadding(navigatorInsets.only(WindowInsetsSides.End)),
                    )
                }
            }
            // KMK <--
            else -> Spacer(modifier = Modifier.weight(1f))
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(initialOffsetY = { it }, animationSpec = readerBarsSlideAnimationSpec) +
                fadeIn(animationSpec = readerBarsFadeAnimationSpec),
            exit = slideOutVertically(targetOffsetY = { it }, animationSpec = readerBarsSlideAnimationSpec) +
                fadeOut(animationSpec = readerBarsFadeAnimationSpec),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                // SY -->
                if (navBarType == NavBarType.Bottom) {
                    // SY <--
                    ChapterNavigator(
                        isRtl = isRtl,
                        onNextChapter = onNextChapter,
                        enabledNext = enabledNext,
                        onPreviousChapter = onPreviousChapter,
                        enabledPrevious = enabledPrevious,
                        currentPage = currentPage,
                        totalPages = totalPages,
                        onPageIndexChange = onPageIndexChange,
                        // SY -->
                        isVerticalSlider = false,
                        currentPageText = currentPageText,
                        // SY <--
                        // KMK -->
                        modifier = Modifier.windowInsetsPadding(navigatorInsets.only(WindowInsetsSides.Horizontal)),
                        // KMK <--
                    )
                }
                ReaderBottomBar(
                    modifier = Modifier
                        .fillMaxWidth()
                        // KMK: no solid band behind the tools, the bar draws its own glass
                        .padding(horizontal = MaterialTheme.padding.small)
                        .windowInsetsPadding(WindowInsets.navigationBars),
                    readingMode = readingMode,
                    onClickReadingMode = onClickReadingMode,
                    orientation = orientation,
                    onClickOrientation = onClickOrientation,
                    cropEnabled = cropEnabled,
                    onClickCropBorder = onClickCropBorder,
                    onClickSettings = onClickSettings,
                    // SY -->
                    enabledButtons = enabledButtons,
                    currentReadingMode = currentReadingMode,
                    dualPageSplitEnabled = dualPageSplitEnabled,
                    doublePages = doublePages,
                    onClickChapterList = onClickChapterList,
                    onClickWebView = onOpenInWebView,
                    onClickBrowser = onOpenInBrowser,
                    onClickShare = onShare,
                    onClickPageLayout = onClickPageLayout,
                    onClickShiftPage = onClickShiftPage,
                    // SY <--
                )
            }
        }
      }

      // KMK -->
      // Free selection is stacked directly above Translate on the same right-hand edge.
      val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
      val atTop = navBarType != NavBarType.Bottom
      val rightAlignment = when {
          atTop -> if (rtl) Alignment.TopStart else Alignment.TopEnd
          else -> if (rtl) Alignment.BottomStart else Alignment.BottomEnd
      }
      val edgePadding = if (atTop) {
          androidx.compose.foundation.layout.PaddingValues(start = 8.dp, end = 8.dp, top = 42.dp)
      } else {
          androidx.compose.foundation.layout.PaddingValues(start = 10.dp, end = 10.dp, bottom = 116.dp)
      }
      AnimatedVisibility(
          visible = visible,
          enter = fadeIn(animationSpec = readerBarsFadeAnimationSpec),
          exit = fadeOut(animationSpec = readerBarsFadeAnimationSpec),
          modifier = Modifier.align(rightAlignment).padding(edgePadding),
      ) {
          Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(3.dp),
          ) {
              FreeSelectButton()
              Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(3.dp),
              ) {
                  TranslationFloatingButton()
                  TranslationRetryButton(currentPage)
              }
          }
      }
      // KMK <--
    }
}


// KMK -->
/**
 * Free-selection shortcut: keeps the original Gesture glyph and tap behaviour, changing only its housing to a square.
 * The drawn region uses purple/gold/red neon states while the selected bubble is processed.
 */
@Composable
private fun ScannerSweep(tint: Color) {
    val progress by rememberInfiniteTransition(label = "glassScanner").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 920, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "glassScannerPosition",
    )
    Canvas(Modifier.fillMaxSize()) {
        val corner = CornerRadius(8.dp.toPx())
        // A soft full-surface tint keeps the whole glass tile illuminated.
        drawRoundRect(
            color = tint.copy(alpha = 0.16f),
            cornerRadius = corner,
        )
        // A broad, full-height light field sweeps left-to-right; it is not a thin progress line.
        val beamWidth = size.width * 0.82f
        val beamLeft = -beamWidth + (size.width + beamWidth) * progress
        val beam = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                tint.copy(alpha = 0.12f),
                tint.copy(alpha = 0.52f),
                tint.copy(alpha = 0.22f),
                Color.Transparent,
            ),
            startX = beamLeft,
            endX = beamLeft + beamWidth,
        )
        drawRoundRect(
            brush = beam,
            topLeft = Offset(beamLeft, 0f),
            size = Size(beamWidth, size.height),
            cornerRadius = corner,
        )
    }
}

@Composable
private fun GlassToolHousing(
    tint: Color,
    scanning: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier = Modifier.size(32.dp)
            .shadow(8.dp, shape)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.22f),
                        Color.White.copy(alpha = 0.10f),
                        Color.Black.copy(alpha = 0.13f),
                    ),
                ),
            )
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.58f),
                        tint.copy(alpha = 0.72f),
                        Color.White.copy(alpha = 0.16f),
                    ),
                ),
                shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (scanning) ScannerSweep(tint)
        Box(
            modifier = Modifier.fillMaxSize()
                .background(Color.White.copy(alpha = 0.035f)),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

@Composable
private fun FreeSelectButton() {
    val preferences = remember { Injekt.get<TranslationPreferences>() }
    val enabled by preferences.enabled().collectAsState()
    val selecting by TranslationWindowState.selecting.collectAsState()
    val pending by TranslationWindowState.pending.collectAsState()
    val busy = selecting || pending.any { !it.failed }
    val tint = when {
        busy -> Color(0xFFFFC83D)
        else -> MaterialTheme.colorScheme.primary
    }
    Box(
        modifier = Modifier.size(42.dp).pointerInput(enabled, busy) {
            detectTapGestures(
                onTap = {
                    if (enabled) {
                        if (busy) {
                            // A second tap stops free selection (and drops its pending marks) until it is tapped again.
                            TranslationWindowState.selecting.value = false
                            TranslationWindowState.pending.value = emptyList()
                        } else {
                            TranslationWindowState.selecting.value = true
                        }
                    }
                },
            )
        },
        contentAlignment = Alignment.Center,
    ) {
        GlassToolHousing(tint.copy(alpha = if (busy) 0.95f else 0.72f)) {
            Icon(
                Icons.Outlined.Gesture,
                contentDescription = "تحديد حر: ترجم فقاعة",
                tint = if (enabled) tint else tint.copy(alpha = 0.4f),
                modifier = Modifier.size(17.dp),
            )
        }
    }
}
// KMK <--

@Composable
private fun TranslationRetryButton(currentPage: Int) {
    val preferences = remember { Injekt.get<TranslationPreferences>() }
    val selectedEngine by preferences.engine().collectAsState()
    val retrying by TranslationWindowState.retrying.collectAsState()
    val retryCompleted by TranslationWindowState.retryCompleted.collectAsState()
    val status by PageTranslationService.status.collectAsState()
    val lookaheadInProgress by PageTranslationService.lookaheadInProgress.collectAsState()
    var menuExpanded by remember { mutableStateOf(false) }
    val successVisible = retryCompleted
    val scanning = !successVisible && (retrying || status is PageTranslationService.Status.Working || lookaheadInProgress > 0)
    val tint = when {
        scanning -> Color(0xFFB88AFF)
        successVisible -> Color(0xFF35D07F)
        else -> Color.White
    }
    LaunchedEffect(retryCompleted) {
        if (retryCompleted) {
            delay(1_000)
            TranslationWindowState.clearRetryCompleted()
        }
    }
    val engines = listOf(
        TranslationEngine.ONLINE.id to "Google Translate",
        TranslationEngine.YANDEX.id to "Yandex Translate",
        TranslationEngine.MICROSOFT.id to "Microsoft Translator",
        TranslationEngine.DEEPL_WEB.id to "DeepL Web",
        TranslationEngine.CAIYUN.id to "Caiyun Web",
        TranslationEngine.REVERSO.id to "Reverso",
        TranslationEngine.MYMEMORY.id to "MyMemory",
        TranslationEngine.AI.id to "الذكاء الاصطناعي",
    )
    Box {
        Box(
            modifier = Modifier.size(42.dp).pointerInput(currentPage) {
                detectTapGestures(
                    onTap = { TranslationWindowState.requestRetry((currentPage - 1).coerceAtLeast(0)) },
                    onLongPress = { menuExpanded = true },
                )
            },
            contentAlignment = Alignment.Center,
        ) {
            GlassToolHousing(tint = tint, scanning = scanning) {
                if (successVisible) {
                    Text("✓", color = tint, fontSize = 21.sp)
                } else {
                    Icon(
                        Icons.Outlined.Refresh,
                        contentDescription = if (scanning) "إعادة ترجمة الصفحة قيد الفحص" else "إعادة ترجمة الصفحة الحالية",
                        tint = Color.White,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            engines.forEach { (id, name) ->
                DropdownMenuItem(
                    text = { Text(if (id == selectedEngine) "✓ $name" else name) },
                    onClick = {
                        preferences.engine().set(id)
                        menuExpanded = false
                        TranslationWindowState.requestRetry((currentPage - 1).coerceAtLeast(0))
                    },
                )
            }
        }
    }
}

@Composable
private fun TranslationFloatingButton() {
    val preferences = remember { Injekt.get<TranslationPreferences>() }
    val translationEnabled by preferences.enabled().collectAsState()
    val status by PageTranslationService.status.collectAsState()
    val retrying by TranslationWindowState.retrying.collectAsState()
    val lookaheadInProgress by PageTranslationService.lookaheadInProgress.collectAsState()
    val ocrEngine by preferences.ocrEngine().collectAsState()
    var ocrMenuExpanded by remember { mutableStateOf(false) }
    val ocrEngines = listOf(
        OcrEngineMode.PADDLE.id to "PP-OCRv6 · محلي",
        OcrEngineMode.PADDLE_MANGA_V6.id to "PP-OCRv6 Manga · محلي",
        OcrEngineMode.PADDLE_V5.id to "PP-OCRv5 · محلي",
        OcrEngineMode.NCNN.id to "Paddle NCNN · محلي",
        OcrEngineMode.MLKIT.id to "Google ML Kit · محلي",
    )
    val working = translationEnabled &&
        (status is PageTranslationService.Status.Working || retrying || lookaheadInProgress > 0)
    val completed = translationEnabled && status is PageTranslationService.Status.Done && lookaheadInProgress == 0
    val failed = status is PageTranslationService.Status.Failed
    val failureMessage = (status as? PageTranslationService.Status.Failed)?.message.orEmpty()
    val compactFailure = when {
        failureMessage.contains("لا يوجد نص", ignoreCase = true) ||
            failureMessage.contains("No text found", ignoreCase = true) -> "لا يوجد نص"
        failureMessage.contains("OCR", ignoreCase = true) -> "تعذّر OCR"
        else -> "فشلت الترجمة"
    }
    val tint = when {
        !translationEnabled -> Color(0xFFFF4D5A)
        working -> Color(0xFFB88AFF)
        completed -> Color(0xFF35D07F)
        failed -> Color(0xFFFF667A)
        else -> Color.White
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Box(
                modifier = Modifier.size(42.dp).pointerInput(ocrEngine) {
                    detectTapGestures(
                        onTap = { TranslationWindowState.expanded.value = true },
                        onLongPress = { ocrMenuExpanded = true },
                    )
                },
                contentAlignment = Alignment.Center,
            ) {
            GlassToolHousing(
                tint = if (working) Color(0xFFB88AFF) else tint.copy(alpha = 0.78f),
                scanning = working,
            ) {
                Icon(
                    Icons.Outlined.Translate,
                    contentDescription = when {
                        !translationEnabled -> "Translation stopped"
                        completed -> "Translation complete"
                        working -> "يفحص الصفحة ويترجم"
                        else -> "افتح الإعدادات، أو اضغط مطولاً لعرض النص الأصلي"
                    },
                    tint = if (working) Color.White else tint,
                    modifier = Modifier.size(17.dp),
                )
            }
            DropdownMenu(
                expanded = ocrMenuExpanded,
                onDismissRequest = { ocrMenuExpanded = false },
            ) {
                ocrEngines.forEach { (id, name) ->
                    DropdownMenuItem(
                        text = { Text(if (id == ocrEngine) "✓ $name" else name) },
                        onClick = {
                            preferences.ocrEngine().set(id)
                            ocrMenuExpanded = false
                        },
                    )
                }
            }
        }
        }
        if (failed) {
            Text(
                compactFailure,
                color = Color.White,
                fontSize = 9.sp,
                maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(6.dp))
                    .background(Color(0xD92B1720))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}
