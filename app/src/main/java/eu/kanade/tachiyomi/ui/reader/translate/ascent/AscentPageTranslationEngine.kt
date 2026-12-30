package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.os.SystemClock
import android.util.LruCache
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

/**
 * Page access supplied by the Shinpo Reader. Page ordering and readiness are Reader-owned;
 * cache sizing, grouping, priority, retry and translation scheduling are Ascent-owned.
 */
internal interface AscentReaderPagePort<P : Any> {
    fun pagesOf(page: P): List<P>?
    fun pageId(page: P): String
    fun chapterId(page: P): Long
    fun pageIndex(page: P): Int
    fun isReady(page: P): Boolean
    fun hasStream(page: P): Boolean
    fun readPage(page: P): ByteArray?
    fun pageKey(page: P, image: ByteArray, source: String, target: String): String
    fun isManyScreensTall(image: ByteArray): Boolean
    fun isActive(page: P): Boolean
    fun distance(page: P, onScreen: (() -> FloatArray?)?, part: Float? = null): Int
    fun nearerMayAsk(page: P, onScreen: (() -> FloatArray?)?): Boolean
    fun nextChapterPages(page: P, count: Int): List<P>
    suspend fun loadAhead(page: P)
    suspend fun awaitReady(page: P)
    fun onPagesStale(pageIds: Set<String>?)
    fun isPageCachedQuietly(page: P): Boolean
    fun nextChapterMayArrive(page: P): Boolean
    fun onPageTranslated(page: P, translatedImage: ByteArray, ahead: Boolean)
}

internal interface AscentPageTranslator {
    fun warm(sourceLanguage: String) = Unit

    suspend fun translate(
        image: ByteArray,
        key: String,
        sourceLanguage: String,
    ): ByteArray?

    suspend fun translateStrip(
        keys: List<String>,
        images: List<ByteArray>,
        want: Int,
        coreFrom: Int,
        coreTo: Int,
        sourceLanguage: String,
        targetLanguage: String,
        moreAbove: Boolean,
        moreBelow: Boolean,
        progress: Progress,
        nextKeys: List<String>,
        nextImages: List<ByteArray>,
    ): Map<String, ByteArray>?

    interface Progress {
        fun readingAt(): Float
        fun wanted(part: Float): Boolean
        fun soFar(key: String, image: ByteArray)
    }
}

/**
 * Kotlin PageTranslation lifecycle controller built from the original Ascent source pieces.
 *
 * Implements byte caches, ahead fetch cancellation, chapter/page lifecycle, priority turns,
 * four-page strip dispatch and progressive partial updates. Persistence/file export is left to
 * the Reader adapter because it is not part of the OCR engine.
 */
internal class AscentPageTranslationEngine<P : Any>(
    private val reader: AscentReaderPagePort<P>,
    private val translator: AscentPageTranslator,
    private val aheadTier: () -> Int,
    private val phoneTier: () -> Int,
    private val viewerShowsFiles: () -> Boolean,
    private val viewerStitches: () -> Boolean = { false },
    private val translationEnabled: () -> Boolean = { true },
    private val onScreen: () -> FloatArray? = { null },
    private val retryClock: () -> Long = { SystemClock.uptimeMillis() },
) : Closeable {

    enum class Run {
        READ,
        NOT_READ,
        DROPPED,
        STALE,
        GAVE_WAY,
    }

    private val turns = AscentTurns()
    private val retries = AscentRetryAllowance()
    private val pipelineMutex = Mutex()
    private val aheadAsked = AtomicBoolean(false)
    private val aheadWaits = java.util.concurrent.atomic.AtomicInteger(0)
    private val aheadTried = ConcurrentHashMap.newKeySet<String>()
    private val aheadLeftOpen = ConcurrentHashMap.newKeySet<String>()
    private val nextProgress = AtomicReference(0f)
    private val aheadExecutor = Executors.newSingleThreadExecutor()
    private val aheadDispatcher = aheadExecutor.asCoroutineDispatcher()
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetching = ConcurrentHashMap<String, Job>()
    private val retryJobLock = Any()
    private var retryJob: Job? = null
    private var retryGeneration = 0L
    private val imageLock = Any()
    private val partialLock = Any()
    private val showing = AtomicReference<Pair<Long, Int>?>(null)

    @Volatile
    private var currentSourceLanguage = ""

    @Volatile
    private var currentTargetLanguage = ""

    private var imageCache = byteCache(mainCacheBytes())
    private var partialCache = byteCache(partialCacheBytes())

    fun setLanguages(sourceLanguage: String, targetLanguage: String) {
        currentSourceLanguage = sourceLanguage
        currentTargetLanguage = targetLanguage
    }

    fun onChapterOpened(sourceLanguage: String) {
        currentSourceLanguage = sourceLanguage
        dropRetry()
        aheadTried.clear()
        aheadLeftOpen.clear()
        stopFetching()
        fitCachesToPhone()
        if (translationEnabled()) {
            translator.warm(sourceLanguage)
        }
    }

    fun onPageShown(page: P) {
        lastShownPage = page
        showing.set(reader.chapterId(page) to reader.pageIndex(page))
        aheadWaits.set(8)
        lookAhead()
    }

    fun onSettingsChanged() {
        dropRetry()
        aheadTried.clear()
        aheadLeftOpen.clear()
        reader.onPagesStale(null)
    }

    fun onReaderClosed() {
        lastShownPage = null
        showing.set(null)
        aheadWaits.set(0)
    }

    fun lookAhead() {
        if (!viewerShowsFiles() || !aheadAsked.compareAndSet(false, true)) return
        aheadExecutor.execute {
            workerScope.launch(aheadDispatcher) {
                // Reset before translateAhead so a new request can queue behind this one on the ahead thread.
                aheadAsked.set(false)
                translateAhead()
            }
        }
    }

    suspend fun translateCurrent(
        page: P,
        sourceLanguage: String = currentSourceLanguage,
        targetLanguage: String = currentTargetLanguage,
    ): ByteArray? = translateInTurn(
        page = page,
        sourceLanguage = sourceLanguage,
        targetLanguage = targetLanguage,
        ahead = false,
    )

    fun cached(page: P, image: ByteArray): ByteArray? {
        val key = reader.pageKey(page, image, currentSourceLanguage, currentTargetLanguage)
        synchronized(imageLock) { imageCache.get(key) }?.let { return it }
        synchronized(partialLock) { partialCache.get(key) }?.let { return it }
        return null
    }

    fun clearCache() {
        synchronized(imageLock) { imageCache.evictAll() }
        synchronized(partialLock) { partialCache.evictAll() }
    }

    fun resetRetryBudget() {
        synchronized(retryJobLock) {
            retries.restart()
        }
    }

    fun retryComing(page: P): Boolean = synchronized(retryJobLock) {
        retries.worthWaiting(reader.pageId(page))
    }

    fun isUnsettled(page: P): Boolean = synchronized(retryJobLock) {
        retries.isUnsettled(reader.pageId(page))
    }

    fun askedAfresh(page: P) {
        synchronized(retryJobLock) {
            retries.afresh(reader.pageId(page))
        }
    }

    private fun dropRetry() {
        synchronized(retryJobLock) {
            retryGeneration++
            retryJob?.cancel()
            retryJob = null
            retries.clear()
        }
    }

    private fun retryIn(delayMs: Long?, generation: Long) {
        if (delayMs == null) return
        synchronized(retryJobLock) {
            if (generation != retryGeneration) return
            retryJob?.cancel()
            val job = workerScope.launch(start = CoroutineStart.LAZY) {
                delay(delayMs)
                val outcome = synchronized(retryJobLock) {
                    if (generation != retryGeneration) return@launch
                    if (retryJob !== coroutineContext[Job]) return@launch
                    val now = retryClock()
                    val due = retries.due(now)
                    val next = retries.next(now)
                    retryJob = null
                    due to next
                }
                retryIn(outcome.second, generation)
                if (outcome.first.isNotEmpty()) reader.onPagesStale(outcome.first)
            }
            retryJob = job
            job.start()
        }
    }

    private fun answered() {
        synchronized(retryJobLock) {
            retryIn(retries.answered(retryClock()), retryGeneration)
        }
    }

    private fun unsettled(page: P, ahead: Boolean) {
        if (ahead) return
        synchronized(retryJobLock) {
            retryIn(retries.failed(reader.pageId(page), retryClock()), retryGeneration)
        }
    }

    private fun settled(page: P, ahead: Boolean) {
        val id = reader.pageId(page)
        val becameSettled = synchronized(retryJobLock) { retries.settled(id) }
        if (becameSettled && !ahead) reader.onPagesStale(setOf(id))
    }

    fun stopFetching(keepPageIds: Set<String> = emptySet()) {
        val cancelKeys = fetching.keys.filter { it !in keepPageIds }
        cancelKeys.forEach { key ->
            fetching.remove(key)?.cancel()
        }
    }

    private suspend fun translateAhead() {
        if (!translationEnabled()) return

        val showingAtStart = showing.get() ?: return
        val shownPage = lastShownPage ?: return
        if (reader.chapterId(shownPage) != showingAtStart.first) return

        val currentPages = reader.pagesOf(shownPage) ?: return
        val currentIndex = currentPages.indexOfFirst { it === shownPage }
        if (currentIndex < 0) return

        val pageCount = aheadPages()
        val firstAhead = currentIndex + 1
        val lastAhead = minOf(currentPages.lastIndex, currentIndex + pageCount)
        val upcoming = ArrayList<P>(pageCount + nextChapterPages())

        if (firstAhead <= lastAhead) {
            upcoming.addAll(currentPages.subList(firstAhead, lastAhead + 1))
        }

        // Ascent appends up to NEXT_CHAPTER_PAGES when the current window reaches the
        // chapter boundary. It does not fill the remaining current-chapter quota.
        var waitForNextChapter = false
        if (currentIndex + pageCount >= currentPages.lastIndex) {
            val nextPages = reader.nextChapterPages(shownPage, nextChapterPages())
            upcoming.addAll(nextPages)
            waitForNextChapter = nextPages.isEmpty() && reader.nextChapterMayArrive(shownPage)
        }

        val belowPage = if (viewerStitches()) upcoming.lastOrNull()?.let(::belowOf) else null
        val fetchWindow = if (belowPage != null && upcoming.none { it === belowPage }) {
            ArrayList<P>(upcoming.size + 1).apply {
                addAll(upcoming)
                add(belowPage)
            }
        } else {
            upcoming
        }

        // Match letGoOfFetchesBut(): keep only pending downloads inside the current
        // ahead window, including the optional stitch continuation page.
        stopFetching(fetchWindow.mapTo(HashSet(), reader::pageId))

        for ((index, page) in upcoming.withIndex()) {
            if (showing.get() != showingAtStart) return

            val id = reader.pageId(page)
            if (id in aheadTried || isUnsettled(page) || reader.isPageCachedQuietly(page)) {
                continue
            }

            val bytes = reader.readPage(page)
            if (bytes == null) {
                fetchAhead(fetchWindow, index)
                watchArrival(page)
                continue
            }

            if (cached(page, bytes) != null) continue

            val below = if (viewerStitches()) belowOf(page) else null
            val belowHasNoStream = below != null && !reader.hasStream(below)
            if (belowHasNoStream) {
                if (below === belowPage) {
                    fetchAhead(fetchWindow, fetchWindow.lastIndex)
                    watchArrival(below)
                    continue
                }
                if (id in aheadLeftOpen) continue
            }

            val translated = translateInTurn(
                page = page,
                sourceLanguage = currentSourceLanguage,
                targetLanguage = currentTargetLanguage,
                ahead = true,
            )

            if (translated != null) {
                aheadLeftOpen.remove(id)
                continue
            }

            // The source only marks the attempt when the page is still in the same
            // reader session. A page waiting for its stitch continuation is tracked
            // separately so it can be retried when that continuation arrives.
            if (showing.get() != showingAtStart) return
            if (belowHasNoStream) {
                aheadLeftOpen.add(id)
            } else {
                aheadTried.add(id)
            }
        }

        if (waitForNextChapter && showing.get() == showingAtStart) {
            val remainingWaits = aheadWaits.getAndUpdate { value -> if (value > 0) value - 1 else 0 }
            if (remainingWaits > 0) {
                workerScope.launch {
                    delay(AHEAD_WAIT_MS)
                    lookAhead()
                }
            }
        }

    }

    private fun belowOf(page: P): P? {
        val pages = reader.pagesOf(page) ?: return null
        val nextIndex = reader.pageIndex(page) + 1
        val candidate = pages.getOrNull(nextIndex) ?: return null
        return candidate.takeIf { reader.pageIndex(it) == nextIndex }
    }

    @Volatile
    private var lastShownPage: P? = null


    private fun fetchAhead(pages: List<P>, firstMissing: Int) {
        val ids = pages.map(reader::pageId)
        val keep = ids.toSet()
        val noLongerNeeded = AscentAheadFetches.toLetGo(fetching.keys, keep)
        noLongerNeeded.forEach { key ->
            fetching.remove(key)?.cancel()
        }
        if (firstMissing !in pages.indices) return

        val toAsk = AscentAheadFetches.toAsk(
            keys = ids,
            firstUnreadyIndex = firstMissing,
            isComplete = { index ->
                reader.isReady(pages[index]) && reader.hasStream(pages[index])
            },
            isFetching = { key -> fetching[key]?.isActive == true },
        )

        for (index in toAsk) {
            val page = pages[index]
            val key = ids[index]
            val job = workerScope.launch(start = CoroutineStart.LAZY) {
                try {
                    reader.loadAhead(page)
                    reader.awaitReady(page)
                    lookAhead()
                } finally {
                    coroutineContext[Job]?.let { currentJob -> fetching.remove(key, currentJob) }
                }
            }
            fetching.put(key, job)?.cancel()
            job.start()
        }
    }

    private fun watchArrival(page: P) {
        val key = reader.pageId(page)
        if (fetching[key]?.isActive == true) return

        val job = workerScope.launch(start = CoroutineStart.LAZY) {
            try {
                reader.awaitReady(page)
                lookAhead()
            } finally {
                coroutineContext[Job]?.let { currentJob -> fetching.remove(key, currentJob) }
            }
        }
        fetching.put(key, job)?.cancel()
        job.start()
    }

    private suspend fun translateInTurn(
        page: P,
        sourceLanguage: String,
        targetLanguage: String,
        ahead: Boolean,
    ): ByteArray? {
        if (!reader.isActive(page)) return null
        val bytes = reader.readPage(page) ?: return null
        val key = reader.pageKey(page, bytes, sourceLanguage, targetLanguage)
        synchronized(imageLock) { imageCache.get(key) }?.let { return it }

        val plan = createStripPlan(page, bytes, sourceLanguage, targetLanguage)
        return pipelineMutex.withLock {
            // The source PageTranslation.withPipeline() serializes both ordinary and strip
            // translations. Recheck after waiting so an obsolete request cannot publish.
            if (!isRequestCurrent(page, sourceLanguage, targetLanguage)) {
                return@withLock null
            }

            synchronized(imageLock) { imageCache.get(key) }?.let { return@withLock it }

            if (plan == null) {
                val translatedBytes = translator.translate(bytes, key, sourceLanguage)
                if (!isRequestCurrent(page, sourceLanguage, targetLanguage)) {
                    return@withLock null
                }
                if (translatedBytes == null) {
                    unsettled(page, ahead)
                    return@withLock null
                }

                // Ascent treats an empty translator result as the "no text" sentinel:
                // keep/cache the original page instead of caching zero bytes as an image.
                val translated = translatedBytes.takeIf { it.isNotEmpty() } ?: bytes
                synchronized(imageLock) { imageCache.put(key, translated) }
                reader.onPageTranslated(page, translated, ahead)
                settled(page, ahead)
                answered()
                return@withLock translated
            }

            val entered = withContext(Dispatchers.Default) {
                turns.enter(
                    far = { reader.distance(page, onScreen, nextProgress.get()) },
                    isActive = { isRequestCurrent(page, sourceLanguage, targetLanguage) },
                    nearerMayAsk = { reader.nearerMayAsk(page, onScreen) },
                )
            }
            if (!entered) return@withLock null

            try {
                val progress = createProgress(page, ahead, reader.distance(page, onScreen, null))
                val result = translator.translateStrip(
                    keys = plan.keys,
                    images = plan.images,
                    want = plan.want,
                    coreFrom = plan.coreFrom,
                    coreTo = plan.coreTo,
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    moreAbove = plan.moreAbove,
                    moreBelow = plan.moreBelow,
                    progress = progress,
                    nextKeys = plan.nextKeys,
                    nextImages = plan.nextImages,
                )

                if (!isRequestCurrent(page, sourceLanguage, targetLanguage)) {
                    return@withLock null
                }
                if (progress.gaveWay()) return@withLock null
                if (result.isNullOrEmpty()) {
                    unsettled(page, ahead)
                    return@withLock null
                }

                val translatedByKey = LinkedHashMap<String, ByteArray>()
                plan.keys.forEachIndexed { index, itemKey ->
                    val translated = result[itemKey] ?: return@forEachIndexed
                    translatedByKey[itemKey] = if (translated.isEmpty()) {
                        plan.images[index]
                    } else {
                        translated
                    }
                }

                var anyTranslated = false
                plan.pages.forEachIndexed { index, itemPage ->
                    val itemKey = plan.keys[index]
                    val translated = translatedByKey[itemKey] ?: return@forEachIndexed
                    synchronized(imageLock) { imageCache.put(itemKey, translated) }
                    synchronized(partialLock) { partialCache.remove(itemKey) }
                    val itemAhead = ahead && itemPage != page
                    reader.onPageTranslated(itemPage, translated, itemAhead)
                    settled(itemPage, itemAhead)
                    anyTranslated = true
                }

                val translated = translatedByKey[key]
                if (translated == null) unsettled(page, ahead)
                if (anyTranslated) answered()
                translated
            } finally {
                turns.leave()
            }
        }
    }

    private fun isRequestCurrent(
        page: P,
        sourceLanguage: String,
        targetLanguage: String,
    ): Boolean =
        reader.isActive(page) &&
            sourceLanguage == currentSourceLanguage &&
            targetLanguage == currentTargetLanguage

    private fun createStripPlan(
        page: P,
        image: ByteArray,
        sourceLanguage: String,
        targetLanguage: String,
    ): AscentStripPlanner.Plan<P>? {
        val pages = reader.pagesOf(page) ?: return null
        return AscentStripPlanner.plan(
            pages = pages,
            currentPage = page,
            currentImage = image,
            keyOf = { itemPage, itemImage ->
                reader.pageKey(itemPage, itemImage, sourceLanguage, targetLanguage)
            },
            readPage = { itemPage ->
                reader.readPage(itemPage)
            },
            isManyScreensTall = reader::isManyScreensTall,
        )
    }

    private fun createProgress(
        page: P,
        ahead: Boolean,
        far: Int,
    ): AscentStripProgress = AscentStripProgress(
        ahead = ahead,
        onScreen = onScreen,
        isActive = { reader.isActive(page) },
        next = nextProgress,
        howFar = { reader.distance(page, onScreen, nextProgress.get()) },
        turns = turns,
        pageId = { reader.pageId(page) },
        storePartial = { key, image ->
            synchronized(partialLock) { partialCache.put(key, image) }
        },
        onPageStale = { pageId -> reader.onPagesStale(setOf(pageId)) },
    )

    private fun fitCachesToPhone() {
        val multiplier = 1 shl phoneTier().coerceIn(0, 2)
        synchronized(imageLock) {
            imageCache.resize(PAGE_CACHE_BYTES * multiplier)
        }
        synchronized(partialLock) {
            partialCache.resize(PARTIAL_CACHE_BYTES * multiplier)
        }
    }

    private fun aheadPages(): Int = aheadTier() * 2 + BASE_AHEAD_PAGES

    private fun nextChapterPages(): Int = aheadTier() + BASE_NEXT_CHAPTER_PAGES

    private fun mainCacheBytes(): Int =
        (PAGE_CACHE_BYTES * (1 shl phoneTier().coerceIn(0, 2))).toInt()

    private fun partialCacheBytes(): Int =
        (PARTIAL_CACHE_BYTES * (1 shl phoneTier().coerceIn(0, 2))).toInt()

    private fun byteCache(maximumBytes: Int): LruCache<String, ByteArray> =
        object : LruCache<String, ByteArray>(maximumBytes) {
            override fun sizeOf(key: String, value: ByteArray): Int = value.size
        }

    override fun close() {
        onReaderClosed()
        stopFetching()
        dropRetry()
        synchronized(imageLock) { imageCache.evictAll() }
        synchronized(partialLock) { partialCache.evictAll() }
        workerScope.cancel()
        aheadDispatcher.close()
        aheadExecutor.shutdownNow()
    }

    companion object {
        const val PAGE_CACHE_BYTES = 16_777_216
        const val PARTIAL_CACHE_BYTES = 12_582_912
        const val BASE_AHEAD_PAGES = 8
        const val BASE_NEXT_CHAPTER_PAGES = 4
        const val AHEAD_WAIT_MS = 2_500L
    }
}
