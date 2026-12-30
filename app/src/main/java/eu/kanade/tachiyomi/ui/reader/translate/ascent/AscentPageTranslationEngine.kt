package eu.kanade.tachiyomi.ui.reader.translate.ascent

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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    fun onPageStale(pageId: String)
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
    private val onScreen: () -> FloatArray? = { null },
) : Closeable {

    enum class Run {
        READ,
        NOT_READ,
        DROPPED,
        STALE,
        GAVE_WAY,
    }

    private val turns = AscentTurns()
    private val retries = AscentPageRetries()
    private val pipelineMutex = Mutex()
    private val aheadAsked = AtomicBoolean(false)
    private val nextProgress = AtomicReference(0f)
    private val aheadExecutor = Executors.newSingleThreadExecutor()
    private val aheadDispatcher = aheadExecutor.asCoroutineDispatcher()
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetching = ConcurrentHashMap<String, Job>()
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
        fitCachesToPhone()
        translator.warm(sourceLanguage)
    }

    fun onPageShown(page: P) {
        lastShownPage = page
        showing.set(reader.chapterId(page) to reader.pageIndex(page))
        lookAhead()
    }

    fun onSettingsChanged() {
        fitCachesToPhone()
        lookAhead()
    }

    fun onReaderClosed() {
        stopFetching()
        lastShownPage = null
        showing.set(null)
        aheadAsked.set(false)
        synchronized(imageLock) { imageCache.evictAll() }
        synchronized(partialLock) { partialCache.evictAll() }
    }

    fun lookAhead() {
        if (!viewerShowsFiles() || !aheadAsked.compareAndSet(false, true)) return
        aheadExecutor.execute {
            workerScope.launch(aheadDispatcher) {
                try {
                    translateAhead()
                } finally {
                    aheadAsked.set(false)
                }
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

    fun resetRetryBudget(pageIndex: Int) {
        retries.reset(pageIndex)
    }

    fun retryComing(pageIndex: Int): Long? = retries.waitBeforeRetry(pageIndex)

    fun retryAllowed(pageIndex: Int): Boolean = retries.take(pageIndex)

    fun markFailed(pageIndex: Int, permanent: Boolean = false) {
        if (permanent) retries.failedForGood(pageIndex) else retries.failed(pageIndex)
    }

    fun stopFetching(keepPageIds: Set<String> = emptySet()) {
        val cancelKeys = fetching.keys.filter { it !in keepPageIds }
        cancelKeys.forEach { key ->
            fetching.remove(key)?.cancel()
        }
    }

    private suspend fun translateAhead() {
        val showingPage = showing.get() ?: return
        val currentPages = findVisibleChapterPages(showingPage) ?: return
        val pageCount = aheadPages()
        val nextPages = currentPages.drop(showingPage.second + 1).take(pageCount)
        val remaining = (pageCount - nextPages.size).coerceAtLeast(0)
        val upcoming = if (remaining > 0 && nextPages.size < pageCount) {
            nextPages + reader.nextChapterPages(
                currentPages.getOrNull(showingPage.second) ?: return,
                minOf(remaining, nextChapterPages()),
            )
        } else {
            nextPages
        }

        fetchAhead(upcoming, firstMissing(upcoming))
        for (page in upcoming) {
            if (!reader.isReady(page) || !reader.hasStream(page)) {
                watchArrival(page)
                continue
            }
            translateInTurn(
                page = page,
                sourceLanguage = currentSourceLanguage,
                targetLanguage = currentTargetLanguage,
                ahead = true,
            )
        }
    }

    private fun findVisibleChapterPages(showingPage: Pair<Long, Int>): List<P>? {
        val page = lastShownPage ?: return null
        if (reader.chapterId(page) != showingPage.first) return null
        val pages = reader.pagesOf(page) ?: return null
        if (showingPage.second !in pages.indices) return null
        return pages
    }

    @Volatile
    private var lastShownPage: P? = null

    private fun firstMissing(pages: List<P>): Int =
        pages.indexOfFirst { !reader.isReady(it) || !reader.hasStream(it) }
            .takeIf { it >= 0 } ?: pages.size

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
        if (plan == null) {
            val translated = translator.translate(bytes, key, sourceLanguage) ?: return null
            synchronized(imageLock) { imageCache.put(key, translated) }
            reader.onPageTranslated(page, translated, ahead)
            retries.loaded(reader.pageIndex(page))
            return translated
        }

        return pipelineMutex.withLock {
            val entered = withContext(Dispatchers.Default) {
                turns.enter(
                    far = { reader.distance(page, onScreen, nextProgress.get()) },
                    isActive = { reader.isActive(page) },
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

                if (!reader.isActive(page) ||
                    sourceLanguage != currentSourceLanguage ||
                    targetLanguage != currentTargetLanguage
                ) {
                    return@withLock null
                }
                if (progress.gaveWay()) return@withLock null
                if (result.isNullOrEmpty()) return@withLock null

                val translatedByKey = LinkedHashMap<String, ByteArray>()
                plan.keys.forEachIndexed { index, itemKey ->
                    val translated = result[itemKey] ?: return@forEachIndexed
                    translatedByKey[itemKey] = if (translated.isEmpty()) {
                        plan.images[index]
                    } else {
                        translated
                    }
                }

                plan.pages.forEachIndexed { index, itemPage ->
                    val itemKey = plan.keys[index]
                    val translated = translatedByKey[itemKey] ?: return@forEachIndexed
                    synchronized(imageLock) { imageCache.put(itemKey, translated) }
                    synchronized(partialLock) { partialCache.remove(itemKey) }
                    reader.onPageTranslated(itemPage, translated, ahead && itemPage != page)
                }

                val translated = translatedByKey[key]
                if (translated != null) retries.loaded(reader.pageIndex(page))
                translated
            } finally {
                turns.leave()
            }
        }
    }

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
        howFar = { far },
        turns = turns,
        pageId = { reader.pageId(page) },
        storePartial = { key, image ->
            synchronized(partialLock) { partialCache.put(key, image) }
        },
        onPageStale = reader::onPageStale,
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
        workerScope.cancel()
        aheadDispatcher.close()
        aheadExecutor.shutdownNow()
    }

    companion object {
        const val PAGE_CACHE_BYTES = 16_777_216
        const val PARTIAL_CACHE_BYTES = 12_582_912
        const val BASE_AHEAD_PAGES = 8
        const val BASE_NEXT_CHAPTER_PAGES = 4
    }
}
