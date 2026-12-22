package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.content.res.Resources
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.annotation.ColorInt
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updateMargins
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.databinding.ReaderErrorBinding
import eu.kanade.tachiyomi.source.model.Page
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
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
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
import tachiyomi.i18n.MR
import uy.kohesive.injekt.injectLazy

/**
 * Holder of the webtoon reader for a single page of a chapter.
 *
 * @param frame the root view for this holder.
 * @param viewer the webtoon viewer.
 * @constructor creates a new webtoon holder.
 */
class WebtoonPageHolder(
    private val frame: ReaderPageImageView,
    viewer: WebtoonViewer,
    // KMK -->
    @ColorInt private val seedColor: Int? = null,
    // KMK <--
) : WebtoonBaseHolder(frame, viewer) {

    /**
     * Loading progress bar to indicate the current progress.
     */
    private val progressIndicator = createProgressIndicator()

    /**
     * Progress bar container. Needed to keep a minimum height size of the holder, otherwise the
     * adapter would create more views to fill the screen, which is not wanted.
     */
    private lateinit var progressContainer: ViewGroup

    /**
     * Error layout to show when the image fails to load.
     */
    private var errorLayout: ReaderErrorBinding? = null

    /**
     * Getter to retrieve the height of the recycler view.
     */
    private val parentHeight
        get() = viewer.recycler.height

    /**
     * Page of a chapter.
     */
    private var page: ReaderPage? = null

    private val scope = MainScope()

    /**
     * Job for loading the page.
     */
    private var loadJob: Job? = null

    // KMK -->
    private val translationPreferences: TranslationPreferences by injectLazy()
    private val textStylePreferences: TextStylePreferences by injectLazy()

    /** Re-renders the page when page translation is switched on or off. */
    private var translationToggleJob: Job? = null
    private var translationRetryJob: Job? = null
    private var visibleRetryJob: Job? = null
    private var selectionWakeJob: Job? = null
    private var imageGeneration = 0

    // KMK -->
    // A hand-drawn selection must not discard the page translation already running (see the pager holder).
    private var manualGeneration = 0
    private var manualAppliedFor = -1
    // KMK <--
    private var originalImageBytes: ByteArray? = null
    private var translatedImageBytes: ByteArray? = null
    private var previewConfig: ReaderPageImageView.Config? = null
    private var originalPreviewJob: Job? = null
    private var selectionJob: Job? = null
    private val translationMutex = Mutex()
    private var translationComplete = false
    private var translationInFlight = false
    // KMK <--

    init {
        refreshLayoutParams()

        frame.onImageLoaded = { onImageDecoded() }
        frame.onImageLoadError = { error -> setError(error) }
        frame.onScaleChanged = { viewer.activity.hideMenu() }
    }

    /**
     * Binds the given [page] with this view holder, subscribing to its state.
     */
    fun bind(page: ReaderPage) {
        this.page = page
        translationComplete = false
        imageGeneration++
        loadJob?.cancel()
        loadJob = scope.launch { loadPageAndProcessStatus() }
        // KMK -->
        translationToggleJob?.cancel()
        translationToggleJob = scope.launch {
            translationPreferences.reloadSignal(textStylePreferences.changes()).drop(1).collectLatest {
                imageGeneration++
                if (page.status == Page.State.Ready) setImage()
            }
        }
        translationRetryJob?.cancel()
        translationRetryJob = scope.launch {
            TranslationWindowState.retryRequests
                .map { requests ->
                    val current = this@WebtoonPageHolder.page
                    current?.let { selected ->
                        requests.firstOrNull {
                            it.chapterId == selected.chapter?.chapter?.id && it.pageIndex == selected.index
                        }
                    }
                }
                // KMK -->
                // A request that leaves the list (replaced, cancelled, reader closed) arrives as null and stops the work.
                .distinctUntilChangedBy { it?.id }
                .collectLatest { pending ->
                    val request = pending ?: return@collectLatest
                    // KMK <--
                    val current = this@WebtoonPageHolder.page ?: return@collectLatest
                    var success = false
                    var completed = false
                    try {
                        val ready = current.statusFlow.first {
                            it == Page.State.Ready || it is Page.State.Error
                        }
                        if (ready == Page.State.Ready) success = setImage(forceRetranslate = true)
                        completed = true
                    } finally {
                        // Cancellation during rebind keeps the request queued for the replacement holder.
                        if (completed) TranslationWindowState.finishRetry(request.id, success)
                    }
                }
        }
        selectionWakeJob?.cancel()
        selectionWakeJob = scope.launch {
            TranslationWindowState.selectionStopRequests.collect {
                val current = this@WebtoonPageHolder.page ?: return@collect
                if (
                    current.status == Page.State.Ready &&
                    frame.visibleImageFractions() != null &&
                    translationPreferences.enabled().get() &&
                    !translationComplete &&
                    !translationInFlight
                ) {
                    setImage()
                }
            }
        }
        visibleRetryJob?.cancel()
        visibleRetryJob = scope.launch {
            TranslationWindowState.visibleRetryRequests.collect { request ->
                val current = this@WebtoonPageHolder.page ?: return@collect
                val currentChapterId = current.chapter.chapter.id ?: return@collect
                if (
                    currentChapterId != request.chapterId ||
                    current.index == request.pageIndex ||
                    !translationPreferences.enabled().get()
                ) {
                    return@collect
                }
                val visibleBounds = android.graphics.Rect()
                if (!frame.getGlobalVisibleRect(visibleBounds) || visibleBounds.isEmpty) return@collect
                if (!TranslationWindowState.beginVisibleRetry(request.id, currentChapterId, current.index)) {
                    return@collect
                }
                var success = false
                try {
                    val ready = current.statusFlow.first {
                        it == Page.State.Ready || it is Page.State.Error
                    }
                    if (ready == Page.State.Ready && frame.visibleImageFractions() != null) {
                        success = setImage(forceRetranslate = true)
                    }
                } finally {
                    TranslationWindowState.finishVisibleRetry(
                        request.id,
                        currentChapterId,
                        current.index,
                        success,
                    )
                }
            }
        }
        selectionJob?.cancel()
        selectionJob = scope.launch {
            TranslationWindowState.selections.collect { selection ->
                val bytes = originalImageBytes ?: return@collect
                val part = frame.imageFractions(selection.bounds) ?: return@collect
                val shape = frame.imageOutline(selection.outline)
                // Cropped borders shift the shown image against the file, so the circle cannot be placed.
                if (previewConfig?.cropBorders == true) {
                    frame.context.toast("أوقف قص الحواف لاستعمال التحديد")
                    return@collect
                }
                // The glow over the circle shows the work; a failure turns it red and it fades, with no words.
                val mark = TranslationWindowState.addPending(selection.bounds, selection.outline)
                // KMK: only this page render's own generation is read here; nothing is invalidated.
                val pageGeneration = imageGeneration
                val selectionGeneration = ++manualGeneration
                // Keep the normal page translation running after the single-bubble correction.
                launch {
                    var failed = false
                    try {
                        val result = PageTranslationService.translateRegion(bytes, part.left, part.top, part.right, part.bottom, shape) {
                            TranslationWindowState.markSucceeded(mark)
                        }
                        val config = previewConfig
                        val selectedPage = this@WebtoonPageHolder.page
                        if (!result.success || config == null) {
                            failed = true
                        } else if (selectedPage?.status == Page.State.Ready && selectionGeneration == manualGeneration && pageGeneration == imageGeneration) {
                            // This is a non-forced pass: translated OCR blocks are reused from cache.
                            // The page is only newly scanned when it has no stored OCR/translation data yet.
                            val rebuiltBytes = PageTranslationService.translateBytes(
                                bytes,
                                forceRetranslate = false,
                                seriesId = selectedPage.chapter?.chapter?.manga_id,
                            ) { PageOrder.rank(selectedPage.chapter?.chapter?.id, selectedPage.index) }
                            if (rebuiltBytes == null || selectionGeneration != manualGeneration || pageGeneration != imageGeneration) {
                                failed = true
                            } else {
                                translatedImageBytes = rebuiltBytes
                                manualAppliedFor = pageGeneration // KMK
                                val showOriginal = TranslationWindowState.showOriginal.value
                                withUIContext {
                                    frame.setImage(Buffer().write(if (showOriginal) bytes else rebuiltBytes), false, config)
                                    removeErrorLayout()
                                }
                            }
                        }
                    } finally {
                        if (!failed) {
                            // The gold frame stays a moment on the finished bubble.
                            runCatching { kotlinx.coroutines.delay(1_100) }
                        }
                        if (failed) {
                            TranslationWindowState.markFailed(mark)
                            kotlinx.coroutines.delay(900)
                        }
                        TranslationWindowState.removePending(mark)
                    }
                }
            }
        }
        originalPreviewJob?.cancel()
        originalPreviewJob = scope.launch {
            TranslationWindowState.showOriginal.dropWhile { !it }.collectLatest { showOriginal ->
                val bytes = if (showOriginal) originalImageBytes else translatedImageBytes ?: originalImageBytes
                val config = previewConfig
                if (bytes != null && config != null) {
                    withUIContext {
                        frame.setImage(Buffer().write(bytes), false, config)
                    }
                }
            }
        }
        // KMK <--
        refreshLayoutParams()
    }

    private fun refreshLayoutParams() {
        frame.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            if (!viewer.isContinuous) {
                bottomMargin = 15.dpToPx
            }

            val margin = Resources.getSystem().displayMetrics.widthPixels * (viewer.config.sidePadding / 100f)
            marginEnd = margin.toInt()
            marginStart = margin.toInt()
        }
    }

    /**
     * Called when the view is recycled and added to the view pool.
     */
    override fun recycle() {
        loadJob?.cancel()
        loadJob = null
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
        visibleRetryJob?.cancel()
        visibleRetryJob = null
        originalImageBytes = null
        translatedImageBytes = null
        translationComplete = false
        // KMK <--

        removeErrorLayout()
        frame.recycle()
        progressIndicator.setProgress(0)
        progressContainer.isVisible = true
    }

    /**
     * Loads the page and processes changes to the page's status.
     *
     * Returns immediately if there is no page or the page has no PageLoader.
     * Otherwise, this function does not return. It will continue to process status changes until
     * the Job is cancelled.
     */
    private suspend fun loadPageAndProcessStatus() {
        val page = page ?: return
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
                            progressIndicator.setProgress(value)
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
        progressContainer.isVisible = true
        progressIndicator.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is loading.
     */
    private fun setLoading() {
        progressContainer.isVisible = true
        progressIndicator.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is downloading
     */
    private fun setDownloading() {
        progressContainer.isVisible = true
        progressIndicator.show()
        removeErrorLayout()
    }

    // Restart this exact page when it becomes dominant after background cancellation.
    fun resumeTranslationIfNeeded(chapterId: Long?, pageIndex: Int) {
        val current = page ?: return
        if (
            current.chapter.chapter.id == chapterId &&
            current.index == pageIndex &&
            current.status == Page.State.Ready &&
            translationPreferences.enabled().get() &&
            !translationComplete
        ) {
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
        val generation = ++imageGeneration
        val currentPage = page ?: return false
        // Taken before the image is touched: a retranslate only sends the batches now on screen.
        val wholeStripShown = previewConfig?.cropBorders != true
        val visibleArea = if (forceRetranslate && wholeStripShown) frame.visibleImageFractions() else null
        var translationSucceeded = false
        progressIndicator.setProgress(0)

        val streamFn = currentPage.stream ?: return false

        return try {
            val (source, isAnimated) = withIOContext {
                val image = streamFn().use { process(Buffer().readFrom(it)) }
                image to ImageUtil.isAnimatedAndSupported(image)
            }
            val sourceBytes = withIOContext { source.peek().readByteArray() }
            // KMK: while the same page is drawn again, its old translation stays on screen.
            val previous = translatedImageBytes?.takeIf {
                translationPreferences.enabled().get() && originalImageBytes?.contentEquals(sourceBytes) == true
            }
            originalImageBytes = sourceBytes
            translatedImageBytes = previous
            val config = ReaderPageImageView.Config(
                zoomDuration = viewer.config.doubleTapAnimDuration,
                minimumScaleType = SubsamplingScaleImageView.SCALE_TYPE_FIT_WIDTH,
                cropBorders =
                (viewer.config.imageCropBorders && viewer.isContinuous) ||
                    (viewer.config.continuousCropBorders && !viewer.isContinuous),
            )
            previewConfig = config
            // Always reveal the original page first. A slow or unavailable AI provider must
            // never leave the reader on a black/loading page.
            withUIContext {
                if (previous == null) frame.setImage(source, isAnimated, config)
                removeErrorLayout()
            }
            if (!isAnimated && translationPreferences.enabled().get()) {
                // KMK -->
                // The page nearest to the reader is translated first; TranslationLookahead handles the next ones.
                val translated = PageTranslationService.translateBytes(
                    sourceBytes,
                    forceRetranslate = forceRetranslate,
                    seriesId = currentPage.chapter.chapter.manga_id,
                    visibleArea = visibleArea,
                    pageRef = PageRef(currentPage.chapter.chapter.id ?: -1L, currentPage.index), // KMK
                    // KMK: a tall page is read from where the reader is looking and follows them as they scroll.
                    focus = { withUIContext { frame.visibleImageFractions() } },
                    onPartialImage = { partialBytes ->
                        if (
                            generation == imageGeneration &&
                            manualAppliedFor != generation && // KMK
                            translationPreferences.enabled().get() &&
                            PageOrder.rank(currentPage.chapter.chapter.id, currentPage.index) == 0
                        ) {
                            // Keep only the latest cumulative image snapshot; the service draws just the new batch.
                            translatedImageBytes = partialBytes
                            val visibleBytes = if (TranslationWindowState.showOriginal.value) sourceBytes else partialBytes
                            withUIContext {
                                if (
                                    generation == imageGeneration &&
                                    manualAppliedFor != generation && // KMK
                                    translationPreferences.enabled().get() &&
                                    PageOrder.rank(currentPage.chapter.chapter.id, currentPage.index) == 0
                                ) {
                                    frame.setImage(Buffer().write(visibleBytes), false, config, preserveViewport = true)
                                    removeErrorLayout()
                                }
                            }
                        }
                    },
                ) { PageOrder.rank(currentPage.chapter.chapter.id, currentPage.index) }
                // Nothing to show for the new settings: back to the original rather than a stale result.
                // A failed retranslate keeps the translation already on screen.
                if (translated == null && previous != null && !forceRetranslate && generation == imageGeneration) {
                    translatedImageBytes = null
                    withUIContext { frame.setImage(Buffer().write(sourceBytes), false, config, preserveViewport = true) }
                }
                // KMK <--
                // KMK -->
                if (translated != null && generation == imageGeneration && manualAppliedFor == generation) {
                    // The picture already holds the hand-drawn bubble: this older result would erase it.
                    translationSucceeded = true
                    translationComplete = true
                } else if (translated != null && generation == imageGeneration && translationPreferences.enabled().get()) {
                    // KMK <--
                    translatedImageBytes = translated
                    val visibleBytes = if (TranslationWindowState.showOriginal.value) sourceBytes else translated
                    withUIContext {
                        frame.setImage(Buffer().write(visibleBytes), false, config, preserveViewport = true)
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

    private fun process(imageSource: BufferedSource): BufferedSource {
        if (viewer.config.dualPageRotateToFit) {
            return rotateDualPage(imageSource)
        }

        if (viewer.config.dualPageSplit) {
            val isDoublePage = ImageUtil.isWideImage(imageSource)
            if (isDoublePage) {
                val upperSide = if (viewer.config.dualPageInvert) ImageUtil.Side.LEFT else ImageUtil.Side.RIGHT
                return ImageUtil.splitAndMerge(imageSource, upperSide)
            }
        }

        return imageSource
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

    /**
     * Called when the page has an error.
     */
    private fun setError(error: Throwable?) {
        progressContainer.isVisible = false
        initErrorLayout(error)
    }

    /**
     * Called when the image is decoded and going to be displayed.
     */
    private fun onImageDecoded() {
        progressContainer.isVisible = false
        removeErrorLayout()
    }

    /**
     * Creates a new progress bar.
     */
    private fun createProgressIndicator(): ReaderProgressIndicator {
        progressContainer = FrameLayout(context)
        frame.addView(progressContainer, MATCH_PARENT, parentHeight)

        val progress = ReaderProgressIndicator(
            context,
            // KMK -->
            seedColor = seedColor,
            // KMK <--
        ).apply {
            updateLayoutParams<FrameLayout.LayoutParams> {
                updateMargins(top = parentHeight / 4)
            }
        }
        progressContainer.addView(progress)
        return progress
    }

    /**
     * Initializes a button to retry pages.
     */
    private fun initErrorLayout(error: Throwable?): ReaderErrorBinding {
        if (errorLayout == null) {
            errorLayout = ReaderErrorBinding.inflate(LayoutInflater.from(context), frame, true)
            errorLayout?.root?.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, (parentHeight * 0.8).toInt())
            errorLayout?.actionRetry?.setOnClickListener {
                page?.let { it.chapter.pageLoader?.retryPage(it) }
            }
        }

        val imageUrl = page?.imageUrl
        errorLayout?.actionOpenInWebView?.isVisible = imageUrl != null
        if (imageUrl != null) {
            if (imageUrl.startsWith("http", true)) {
                errorLayout?.actionOpenInWebView?.setOnClickListener {
                    val sourceId = viewer.activity.viewModel.manga?.source

                    val intent = WebViewActivity.newIntent(context, imageUrl, sourceId)
                    context.startActivity(intent)
                }
            }
        }

        errorLayout?.errorMessage?.text = with(context) { error?.formattedMessage }
            ?: context.stringResource(MR.strings.decode_image_error)

        return errorLayout!!
    }

    /**
     * Removes the decode error layout from the holder, if found.
     */
    private fun removeErrorLayout() {
        errorLayout?.let {
            frame.removeView(it.root)
            errorLayout = null
        }
    }
}
