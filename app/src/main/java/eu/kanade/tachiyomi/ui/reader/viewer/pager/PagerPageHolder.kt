package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.LayoutInflater
import androidx.annotation.ColorInt
import androidx.core.view.isVisible
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.databinding.ReaderErrorBinding
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.translate.PageOrder
import eu.kanade.tachiyomi.ui.reader.translate.PageRef // KMK
import eu.kanade.tachiyomi.ui.reader.translate.PageTranslationService
import eu.kanade.tachiyomi.ui.reader.translate.TextStylePreferences
import eu.kanade.tachiyomi.ui.reader.translate.TranslationPreferences
import eu.kanade.tachiyomi.ui.reader.translate.ui.TranslationWindowState
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderProgressIndicator
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.widget.ViewPagerAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import okio.Buffer
import okio.BufferedSource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.decoder.ImageDecoder
import tachiyomi.i18n.MR
import uy.kohesive.injekt.injectLazy
import kotlin.math.max

/**
 * View of the ViewPager that contains a page of a chapter.
 */
@SuppressLint("ViewConstructor")
class PagerPageHolder(
    readerThemedContext: Context,
    val viewer: PagerViewer,
    val page: ReaderPage,
    private var extraPage: ReaderPage? = null,
    // KMK -->
    @ColorInt private val seedColor: Int? = null,
    // KMK <--
) : ReaderPageImageView(readerThemedContext), ViewPagerAdapter.PositionableView {

    /**
     * Item that identifies this view. Needed by the adapter to not recreate views.
     */
    override val item
        get() = page to extraPage

    /**
     * Loading progress bar to indicate the current progress.
     */
    private var progressIndicator: ReaderProgressIndicator? = null // = ReaderProgressIndicator(readerThemedContext)

    /**
     * Error layout to show when the image fails to load.
     */
    private var errorLayout: ReaderErrorBinding? = null

    private val scope = MainScope()

    // KMK -->
    private val translationPreferences: TranslationPreferences by injectLazy()
    private val textStylePreferences: TextStylePreferences by injectLazy()

    /** Re-renders the page when page translation is switched on or off. */
    private var translationToggleJob: Job? = null
    private var translationRetryJob: Job? = null
    private var imageGeneration = 0

    // KMK -->
    // A hand-drawn selection must not discard the page translation already running: it has its own counter, and
    // [manualAppliedFor] is the page generation whose picture already holds the manual bubble.
    private var manualGeneration = 0
    private var manualAppliedFor = -1
    // KMK <--
    private var originalImageBytes: ByteArray? = null
    private var translatedImageBytes: ByteArray? = null
    private var previewConfig: Config? = null
    private var originalPageBackground: android.graphics.drawable.Drawable? = null
    private var translatedPageBackground: android.graphics.drawable.Drawable? = null
    private var originalPreviewJob: Job? = null
    private var selectionJob: Job? = null
    private var selectionWakeJob: Job? = null
    private val translationMutex = Mutex()
    private var translationComplete = false
    private var translationInFlight = false
    // KMK <--

    /**
     * Job for loading the page and processing changes to the page's status.
     */
    private var loadJob: Job? = null

    /**
     * Job for loading the page.
     */
    private var extraLoadJob: Job? = null

    init {
        loadJob = scope.launch { loadPageAndProcessStatus(1) }
        // SY -->
        extraLoadJob = scope.launch { loadPageAndProcessStatus(2) }
        // SY <--
        // KMK -->
        translationToggleJob = scope.launch {
            translationPreferences.reloadSignal(textStylePreferences.changes()).drop(1).collectLatest {
                imageGeneration++
                translationComplete = false
                if (page.status == Page.State.Ready) setImage()
            }
        }
        translationRetryJob = scope.launch {
            TranslationWindowState.retryRequests
                .map { requests ->
                    requests.firstOrNull { it.chapterId == page.chapter.chapter.id && it.pageIndex == page.index }
                }
                // KMK -->
                // A request that leaves the list (replaced, cancelled, reader closed) arrives as null and stops the work.
                .distinctUntilChangedBy { it?.id }
                .collectLatest { pending ->
                    val request = pending ?: return@collectLatest
                    // KMK <--
                    var success = false
                    var completed = false
                    try {
                        val ready = page.statusFlow.first {
                            it == Page.State.Ready || it is Page.State.Error
                        }
                        if (ready == Page.State.Ready) success = setImage(forceRetranslate = true)
                        completed = true
                    } finally {
                        // A recycled holder must not consume the request; a newly bound holder will resume it.
                        if (completed) TranslationWindowState.finishRetry(request.id, success)
                    }
                }
        }
        selectionWakeJob = scope.launch {
            TranslationWindowState.selectionStopRequests.collect {
                if (
                    PageOrder.selectedPage() == (page.chapter.chapter.id to page.index) &&
                    page.status == Page.State.Ready &&
                    translationPreferences.enabled().get() &&
                    !translationComplete &&
                    !translationInFlight
                ) {
                    setImage()
                }
            }
        }
        selectionJob = scope.launch {
            TranslationWindowState.selections.collect { selection ->
                val bytes = originalImageBytes ?: return@collect
                val part = imageFractions(selection.bounds) ?: return@collect
                val shape = imageOutline(selection.outline)
                if (previewConfig?.cropBorders == true) {
                    context.toast("أوقف قص الحواف لاستعمال التحديد")
                    return@collect
                }
                val mark = TranslationWindowState.addPending(selection.bounds, selection.outline)
                // Invalidate any page render already in flight. We immediately restart the normal,
                // cache-aware page pipeline after storing this one manual bubble.
                // KMK: only this page render's own generation is read here; nothing is invalidated.
                val pageGeneration = imageGeneration
                val selectionGeneration = ++manualGeneration
                launch {
                    var failed = false
                    try {
                        val result = PageTranslationService.translateRegion(bytes, part.left, part.top, part.right, part.bottom, shape) {
                            TranslationWindowState.markSucceeded(mark)
                        }
                        val config = previewConfig
                        if (!result.success || config == null) {
                            failed = true
                        } else if (page.status == Page.State.Ready && selectionGeneration == manualGeneration && pageGeneration == imageGeneration) {
                            // Rebuild the page with all prior translated blocks plus the manual override.
                            // Existing OCR/provider results are reused; only an unseen page needs OCR.
                            val rebuiltBytes = PageTranslationService.translateBytes(
                                bytes,
                                forceRetranslate = false,
                                seriesId = page.chapter.chapter.manga_id,
                            ) { PageOrder.rank(page.chapter.chapter.id, page.index) }
                            if (rebuiltBytes == null || selectionGeneration != manualGeneration || pageGeneration != imageGeneration) {
                                failed = true
                            } else {
                                translatedImageBytes = rebuiltBytes
                                manualAppliedFor = pageGeneration // KMK
                                translatedPageBackground = originalPageBackground
                                val showOriginal = TranslationWindowState.showOriginal.value
                                withUIContext {
                                    setImage(Buffer().write(if (showOriginal) bytes else rebuiltBytes), false, config)
                                    pageBackground = if (showOriginal) originalPageBackground else translatedPageBackground
                                    removeErrorLayout()
                                }
                            }
                        }
                    } finally {
                        if (!failed) {
                            // The gold frame stays a moment on the finished bubble.
                            runCatching { delay(1_100) }
                        }
                        if (failed) {
                            TranslationWindowState.markFailed(mark)
                            delay(900)
                        }
                        TranslationWindowState.removePending(mark)
                    }
                }
            }
        }
        originalPreviewJob = scope.launch {
            TranslationWindowState.showOriginal.dropWhile { !it }.collectLatest { showOriginal ->
                val bytes = if (showOriginal) originalImageBytes else translatedImageBytes ?: originalImageBytes
                val config = previewConfig
                if (bytes != null && config != null) {
                    withUIContext {
                        setImage(Buffer().write(bytes), false, config)
                        pageBackground = if (showOriginal) originalPageBackground else translatedPageBackground ?: originalPageBackground
                    }
                }
            }
        }
        // KMK <--
    }

    /**
     * Called when this view is detached from the window. Unsubscribes any active subscription.
     */
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        loadJob?.cancel()
        loadJob = null
        extraLoadJob?.cancel()
        extraLoadJob = null
        // KMK -->
        translationToggleJob?.cancel()
        translationToggleJob = null
        translationRetryJob?.cancel()
        translationRetryJob = null
        originalPreviewJob?.cancel()
        originalPreviewJob = null
        selectionJob?.cancel()
        selectionJob = null
        selectionWakeJob?.cancel()
        selectionWakeJob = null
        originalImageBytes = null
        translatedImageBytes = null
        translationComplete = false
        imageGeneration++
        // KMK <--
    }

    private fun initProgressIndicator() {
        if (progressIndicator == null) {
            progressIndicator = ReaderProgressIndicator(
                context = context,
                // KMK -->
                seedColor = seedColor,
                // KMK <--
            )
            addView(progressIndicator)
        }
    }

    /**
     * Loads the page and processes changes to the page's status.
     *
     * Returns immediately if the page has no PageLoader.
     * Otherwise, this function does not return. It will continue to process status changes until
     * the Job is cancelled.
     */
    private suspend fun loadPageAndProcessStatus(pageIndex: Int) {
        // SY -->
        val page = if (pageIndex == 1) page else extraPage
        page ?: return
        // SY <--
        val loader = page.chapter.pageLoader ?: return
        supervisorScope {
            launchIO {
                loader.loadPage(page)
            }
            page.statusFlow.collectLatest { state ->
                when (state) {
                    Page.State.Queue -> setQueued()
                    Page.State.LoadPage -> setLoading()
                    Page.State.DownloadImage -> {
                        setDownloading()
                        page.progressFlow.collectLatest { value ->
                            progressIndicator?.setProgress(value)
                        }
                    }
                    Page.State.Ready -> setImage()
                    is Page.State.Error -> setError(state.error)
                }
            }
        }
    }

    /**
     * Called when the page is queued.
     */
    private fun setQueued() {
        initProgressIndicator()
        progressIndicator?.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is loading.
     */
    private fun setLoading() {
        initProgressIndicator()
        progressIndicator?.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is downloading.
     */
    private fun setDownloading() {
        initProgressIndicator()
        progressIndicator?.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is ready.
     */
    override fun onPageSelected(forward: Boolean) {
        super.onPageSelected(forward)
        if (page.status == Page.State.Ready && translationPreferences.enabled().get() && !translationComplete) {
            // A page may have been deprioritised and cancelled while it was off-screen.
            // Restart only that page when it becomes visible again; the service reuses completed caches.
            scope.launch { setImage() }
        }
    }

    private suspend fun setImage(forceRetranslate: Boolean = false): Boolean = translationMutex.withLock {
        if (!forceRetranslate && translationComplete && translatedImageBytes != null) return@withLock true
        translationInFlight = true
        try {
            setImageLocked(forceRetranslate)
        } finally {
            translationInFlight = false
        }
    }

    private suspend fun setImageLocked(forceRetranslate: Boolean = false): Boolean {
        translationComplete = false
        // Taken before the image is touched: a retranslate only sends the batches now on screen.
        val visibleArea = if (forceRetranslate && previewConfig?.cropBorders != true) visibleImageFractions() else null
        val generation = ++imageGeneration
        var translationSucceeded = false
        if (extraPage == null) {
            progressIndicator?.setProgress(0)
        } else {
            progressIndicator?.setProgress(95)
        }

        val streamFn = page.stream ?: return false
        val streamFn2 = extraPage?.stream

        return try {
            val source = withIOContext {
                streamFn().buffered(16).use { input ->
                    // SY -->
                    if (extraPage != null) {
                        streamFn2?.invoke()?.buffered(16)
                    } else {
                        null
                    }.use { input2 ->
                        if (viewer.config.dualPageSplit) {
                            process(item.first, Buffer().readFrom(input))
                        } else {
                            mergePages(Buffer().readFrom(input), input2?.let { Buffer().readFrom(it) })
                        }
                    }
                }
            }
            val isAnimated = withIOContext { ImageUtil.isAnimatedAndSupported(source) }
            val sourceBytes = withIOContext { source.peek().readByteArray() }
            val previousTranslation = translatedImageBytes?.takeIf {
                translationPreferences.enabled().get() &&
                    originalImageBytes?.contentEquals(sourceBytes) == true
            }
            val previousTranslatedBackground = translatedPageBackground.takeIf { previousTranslation != null }
            originalImageBytes = sourceBytes
            translatedImageBytes = previousTranslation
            val config = Config(
                zoomDuration = viewer.config.doubleTapAnimDuration,
                minimumScaleType = viewer.config.imageScaleType,
                cropBorders = viewer.config.imageCropBorders,
                zoomStartPosition = viewer.config.imageZoomType,
                landscapeZoom = viewer.config.landscapeZoom,
                // KMK -->
                disableZoomIn = viewer.config.disableZoomIn,
                doubleTapZoom = viewer.config.doubleTapZoom,
                landscapeZoomScaleType = viewer.config.landscapeZoomScaleType,
                // KMK <--
            )
            val originalBackground = if (!isAnimated && viewer.config.automaticBackground) {
                withIOContext { ImageUtil.chooseBackground(context, source.peek()) }
            } else {
                null
            }
            previewConfig = config
            originalPageBackground = originalBackground
            translatedPageBackground = previousTranslatedBackground
            // Render the page immediately; translate it in the background so provider latency
            // cannot block the reader from displaying the original image.
            withUIContext {
                val showOriginal = TranslationWindowState.showOriginal.value
                if (previousTranslation != null && !showOriginal && !isAnimated) {
                    setImage(Buffer().write(previousTranslation), false, config, preserveViewport = true)
                    pageBackground = previousTranslatedBackground
                } else {
                    setImage(source, isAnimated, config)
                    if (!isAnimated) pageBackground = originalBackground
                }
                removeErrorLayout()
            }
            if (!isAnimated && translationPreferences.enabled().get()) {
                // KMK -->
                // The page nearest to the reader is translated first; TranslationLookahead handles the next ones.
                val translatedBytes = PageTranslationService.translateBytes(
                    sourceBytes,
                    forceRetranslate = forceRetranslate,
                    seriesId = page.chapter.chapter.manga_id,
                    visibleArea = visibleArea,
                    pageRef = PageRef(page.chapter.chapter.id ?: -1L, page.index), // KMK
                    onPartialImage = { partialBytes ->
                        if (
                            generation == imageGeneration &&
                            manualAppliedFor != generation && // KMK
                            translationPreferences.enabled().get() &&
                            PageOrder.rank(page.chapter.chapter.id, page.index) == 0
                        ) {
                            // The service has already drawn only the completed batch into its retained page bitmap.
                            // Keep one latest snapshot; replacing this field releases the previous encoded image.
                            translatedImageBytes = partialBytes
                            val partialBackground = translatedPageBackground ?: if (viewer.config.automaticBackground) {
                                withIOContext { ImageUtil.chooseBackground(context, Buffer().write(partialBytes)) }
                            } else {
                                null
                            }
                            translatedPageBackground = partialBackground
                            val showOriginal = TranslationWindowState.showOriginal.value
                            withUIContext {
                                if (
                                    generation == imageGeneration &&
                                    manualAppliedFor != generation && // KMK
                                    translationPreferences.enabled().get() &&
                                    PageOrder.rank(page.chapter.chapter.id, page.index) == 0
                                ) {
                                    setImage(
                                        Buffer().write(if (showOriginal) sourceBytes else partialBytes),
                                        false,
                                        config,
                                        preserveViewport = true,
                                    )
                                    pageBackground = if (showOriginal) originalBackground else partialBackground
                                    removeErrorLayout()
                                }
                            }
                        }
                    },
                ) { PageOrder.rank(page.chapter.chapter.id, page.index) }
                // KMK <--
                // KMK -->
                if (translatedBytes != null && generation == imageGeneration && manualAppliedFor == generation) {
                    // The picture already holds the hand-drawn bubble: this older result would erase it.
                    translationSucceeded = true
                    translationComplete = true
                } else if (translatedBytes != null && generation == imageGeneration && translationPreferences.enabled().get()) {
                    // KMK <--
                    translatedImageBytes = translatedBytes
                    val translatedBackground = if (viewer.config.automaticBackground) {
                        withIOContext { ImageUtil.chooseBackground(context, Buffer().write(translatedBytes)) }
                    } else {
                        null
                    }
                    translatedPageBackground = translatedBackground
                    val showOriginal = TranslationWindowState.showOriginal.value
                    withUIContext {
                        setImage(Buffer().write(if (showOriginal) sourceBytes else translatedBytes), false, config, preserveViewport = true)
                        pageBackground = if (showOriginal) originalBackground else translatedBackground
                        removeErrorLayout()
                    }
                    translationSucceeded = true
                    translationComplete = true
                }
            }
            translationSucceeded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
            withUIContext {
                setError(e)
            }
            false
        }
    }

    private fun process(page: ReaderPage, imageSource: BufferedSource): BufferedSource {
        if (viewer.config.dualPageRotateToFit) {
            return rotateDualPage(imageSource)
        }

        if (!viewer.config.dualPageSplit) {
            return imageSource
        }

        if (page is InsertPage) {
            return splitInHalf(imageSource)
        }

        val isDoublePage = ImageUtil.isWideImage(imageSource)
        if (!isDoublePage) {
            return imageSource
        }

        onPageSplit(page)

        return splitInHalf(imageSource)
    }

    private fun rotateDualPage(imageSource: BufferedSource): BufferedSource {
        val isDoublePage = ImageUtil.isWideImage(imageSource)
        return if (isDoublePage) {
            val rotation = if (viewer.config.dualPageRotateToFitInvert) -90f else 90f
            ImageUtil.rotateImage(imageSource, rotation)
        } else {
            imageSource
        }
    }

    private fun mergePages(imageSource: BufferedSource, imageSource2: BufferedSource?): BufferedSource {
        // Handle adding a center margin to wide images if requested
        if (imageSource2 == null) {
            return handleWideImage(imageSource)
        }

        if (page.fullPage) return imageSource
        if (ImageUtil.isAnimatedAndSupported(imageSource)) {
            page.fullPage = true
            splitDoublePages()
            return imageSource
        } else if (ImageUtil.isAnimatedAndSupported(imageSource2)) {
            page.isolatedPage = true
            extraPage?.fullPage = true
            splitDoublePages()
            return imageSource
        }

        val imageBitmap = decodeImage(imageSource)
        if (imageBitmap == null) {
            imageSource2.close()
            page.fullPage = true
            splitDoublePages()
            logcat(LogPriority.ERROR) { "Cannot combine pages" }
            return imageSource
        }

        scope.launch { progressIndicator?.setProgress(96) }
        if (imageBitmap.height < imageBitmap.width) {
            imageSource2.close()
            page.fullPage = true
            splitDoublePages()
            return imageSource
        }

        val imageBitmap2 = decodeImage(imageSource2)
        if (imageBitmap2 == null) {
            imageSource2.close()
            extraPage?.fullPage = true
            page.isolatedPage = true
            splitDoublePages()
            logcat(LogPriority.ERROR) { "Cannot combine pages" }
            return imageSource
        }

        scope.launch { progressIndicator?.setProgress(97) }
        if (imageBitmap2.height < imageBitmap2.width) {
            imageSource2.close()
            extraPage?.fullPage = true
            page.isolatedPage = true
            splitDoublePages()
            return imageSource
        }

        val isLTR = (viewer !is R2LPagerViewer) xor viewer.config.invertDoublePages
        val centerMargin = calculateCenterMargin(imageBitmap.height, imageBitmap2.height)

        imageSource.close()
        imageSource2.close()

        return ImageUtil.mergeBitmaps(imageBitmap, imageBitmap2, isLTR, centerMargin, viewer.config.pageCanvasColor) {
            updateProgress(it)
        }
    }

    private fun handleWideImage(imageSource: BufferedSource): BufferedSource {
        return if (
            !ImageUtil.isAnimatedAndSupported(imageSource) &&
            ImageUtil.isWideImage(imageSource) &&
            viewer.config.centerMarginType and PagerConfig.CenterMarginType.WIDE_PAGE_CENTER_MARGIN > 0 &&
            !viewer.config.imageCropBorders
        ) {
            ImageUtil.addHorizontalCenterMargin(imageSource, height, context)
        } else {
            imageSource
        }
    }

    private fun decodeImage(imageSource: BufferedSource): Bitmap? {
        return try {
            ImageDecoder.newInstance(imageSource.inputStream())?.decode()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Cannot decode image" }
            null
        }
    }

    private fun calculateCenterMargin(height: Int, height2: Int): Int {
        return if (viewer.config.centerMarginType and PagerConfig.CenterMarginType.DOUBLE_PAGE_CENTER_MARGIN > 0 &&
            !viewer.config.imageCropBorders
        ) {
            96 / (this.height.coerceAtLeast(1) / max(height, height2).coerceAtLeast(1)).coerceAtLeast(1)
        } else {
            0
        }
    }

    private fun updateProgress(progress: Int) {
        scope.launch {
            if (progress == 100) {
                progressIndicator?.hide()
            } else {
                progressIndicator?.setProgress(progress)
            }
        }
    }

    private fun splitDoublePages() {
        scope.launch {
            delay(100)
            viewer.splitDoublePages(page)
            if (extraPage?.fullPage == true || page.fullPage) {
                extraPage = null
            }
        }
    }

    private fun splitInHalf(imageSource: BufferedSource): BufferedSource {
        var side = when {
            viewer is L2RPagerViewer && page is InsertPage -> ImageUtil.Side.RIGHT
            viewer !is L2RPagerViewer && page is InsertPage -> ImageUtil.Side.LEFT
            viewer is L2RPagerViewer && page !is InsertPage -> ImageUtil.Side.LEFT
            viewer !is L2RPagerViewer && page !is InsertPage -> ImageUtil.Side.RIGHT
            else -> error("We should choose a side!")
        }

        if (viewer.config.dualPageInvert) {
            side = when (side) {
                ImageUtil.Side.RIGHT -> ImageUtil.Side.LEFT
                ImageUtil.Side.LEFT -> ImageUtil.Side.RIGHT
            }
        }

        val sideMargin = if ((viewer.config.centerMarginType and PagerConfig.CenterMarginType.DOUBLE_PAGE_CENTER_MARGIN) >
            0 &&
            viewer.config.doublePages &&
            !viewer.config.imageCropBorders
        ) {
            48
        } else {
            0
        }

        return ImageUtil.splitInHalf(imageSource, side, sideMargin)
    }

    private fun onPageSplit(page: ReaderPage) {
        val newPage = InsertPage(page)
        viewer.onPageSplit(page, newPage)
    }

    /**
     * Called when the page has an error.
     */
    private fun setError(error: Throwable?) {
        progressIndicator?.hide()
        showErrorLayout(error)
    }

    override fun onImageLoaded() {
        super.onImageLoaded()
        progressIndicator?.hide()
    }

    /**
     * Called when an image fails to decode.
     */
    override fun onImageLoadError(error: Throwable?) {
        super.onImageLoadError(error)
        setError(error)
    }

    /**
     * Called when an image is zoomed in/out.
     */
    override fun onScaleChanged(newScale: Float) {
        super.onScaleChanged(newScale)
        viewer.activity.hideMenu()
    }

    private fun showErrorLayout(error: Throwable?): ReaderErrorBinding {
        if (errorLayout == null) {
            errorLayout = ReaderErrorBinding.inflate(LayoutInflater.from(context), this, true)
            errorLayout?.actionRetry?.viewer = viewer
            errorLayout?.actionRetry?.setOnClickListener {
                page.chapter.pageLoader?.retryPage(page)
            }
        }

        val imageUrl = page.imageUrl
        errorLayout?.actionOpenInWebView?.isVisible = imageUrl != null
        if (imageUrl != null) {
            if (imageUrl.startsWith("http", true)) {
                errorLayout?.actionOpenInWebView?.viewer = viewer
                errorLayout?.actionOpenInWebView?.setOnClickListener {
                    val sourceId = viewer.activity.viewModel.manga?.source

                    val intent = WebViewActivity.newIntent(context, imageUrl, sourceId)
                    context.startActivity(intent)
                }
            }
        }

        errorLayout?.errorMessage?.text = with(context) { error?.formattedMessage }
            ?: context.stringResource(MR.strings.decode_image_error)

        errorLayout?.root?.isVisible = true
        return errorLayout!!
    }

    /**
     * Removes the decode error layout from the holder, if found.
     */
    private fun removeErrorLayout() {
        errorLayout?.root?.isVisible = false
        errorLayout = null
    }
}
