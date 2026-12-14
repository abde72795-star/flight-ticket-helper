package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.injectLazy

/**
 * Keeps a rolling two-page translation reserve ahead of the reader.
 *
 * Each pair completes OCR, translation and rendering before the next pair starts. Moving the reader or
 * hiding it cancels obsolete lookahead work immediately; visible-page work wins through PageOrder/PriorityGate.
 * Completed page caches remain available for instant back-navigation.
 */
class TranslationLookahead(
    private val scope: CoroutineScope,
    private val preload: suspend (ReaderChapter) -> Unit,
) {
    private data class Request(val page: ReaderPage, val next: ReaderChapter?, val generation: Long)

    private class Target(val chapter: ReaderChapter, val page: ReaderPage, val index: Int)

    private val requests = Channel<Request>(Channel.CONFLATED)
    private val generation = AtomicLong(0L)
    private val requestLock = Any()

    /** False while the reader is out of sight: no background OCR or translation should continue. */
    private val visible = MutableStateFlow(true)
    private val preferences: TranslationPreferences by injectLazy()

    @Volatile
    private var activePass: Job? = null

    @Volatile
    private var latestRequest: Request? = null

    /** Pages that already had their strong reading, as (chapter id, page index). */
    private val readStrongly = ConcurrentHashMap.newKeySet<Pair<Long?, Int>>()

    init {
        scope.launch(Dispatchers.IO) {
            for (request in requests) {
                val pass = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    if (request.generation == generation.get() && visible.value) process(request)
                }
                synchronized(requestLock) {
                    activePass = pass
                    if (request.generation != generation.get() || !visible.value) {
                        pass.cancel(CancellationException("Lookahead request was superseded"))
                    }
                }
                pass.start()
                pass.join()
                synchronized(requestLock) {
                    if (activePass === pass) activePass = null
                }
            }
        }
    }

    /** Pausing cancels active work; resuming starts again from the latest selected page. */
    fun setVisible(value: Boolean) {
        synchronized(requestLock) {
            if (visible.value == value) return
            visible.value = value
            if (!value) {
                generation.incrementAndGet()
                activePass?.cancel(CancellationException("Reader is not visible"))
            } else {
                val last = latestRequest ?: return
                val resumed = last.copy(generation = generation.incrementAndGet())
                latestRequest = resumed
                requests.trySend(resumed)
            }
        }
    }

    fun onPageSelected(page: ReaderPage, next: ReaderChapter?) {
        PageOrder.moveTo(
            page.chapter.chapter.id,
            page.index,
            next?.chapter?.id,
            seriesId = page.chapter.chapter.manga_id,
        )
        synchronized(requestLock) {
            val previous = latestRequest
            val sameSelection = previous != null &&
                previous.page.chapter.chapter.id == page.chapter.chapter.id &&
                previous.page.index == page.index &&
                previous.next?.chapter?.id == next?.chapter?.id
            if (sameSelection) return
            val request = Request(page, next, generation.incrementAndGet())
            latestRequest = request
            activePass?.cancel(CancellationException("Reader moved; reprioritising OCR and translation"))
            if (visible.value) requests.trySend(request)
        }
    }

    private suspend fun process(request: Request) {
        currentCoroutineContext().ensureActive()
        if (!visible.value || request.generation != generation.get()) return
        if (!preferences.enabled().get()) return
        val current = request.page.chapter
        val pages = current.pages ?: return
        val mode = OcrScheduleMode.fromId(preferences.ocrScheduleMode().get())
        // The selected image belongs to the first pair; it is translated by the visible-page pipeline.
        // Read only the other member, then advance through complete (two-image) pairs.
        val aheadPairs = PageOrder.upcomingPairs(request.page.index, pages.size)
            .map { pair -> pair.map { false to it } }
        val next = if (request.next == null) emptyList() else (0 until NEXT_CHAPTER_PAGES).map { true to it }
        val pairs = aheadPairs + next.chunked(PAIR)
        for (pair in pairs) {
            currentCoroutineContext().ensureActive()
            if (!visible.value || request.generation != generation.get()) return
            val loaded = coroutineScope {
                pair.map { (inNext, index) -> async(Dispatchers.IO) {
                    val chapter = if (inNext) request.next else current
                    if (chapter == null) null else load(chapter, index, inNext)?.let { target ->
                        val quick = when (mode) {
                            OcrScheduleMode.HYBRID_LOOKAHEAD -> true
                            OcrScheduleMode.SEQUENTIAL, OcrScheduleMode.FAST_CHAPTER -> index < QUICK_PAGES
                        }
                        target to quick
                    }
                } }.map { it.await() }.filterNotNull()
            }
            val results = coroutineScope {
                loaded.map { (target, quick) -> async(Dispatchers.IO) {
                    val level = if (quick) preferences.scoutLevel().get().coerceIn(QUICK_LEVEL, 1) else ACCURATE_LEVEL
                    val outcome = read(target, level, final = !quick, quick = quick) {
                        PageOrder.rank(target.chapter.chapter.id, target.index)
                    }
                    Triple(target, quick, outcome)
                } }.map { it.await() }
            }
            // A quick pass that found nothing on a page that is not blank is only a scout result: read that
            // page accurately before moving on, so the pair is complete. Blank pages are never read again.
            val misses = results.filter { (target, quick, outcome) ->
                quick && !outcome.blank && outcome.found != true &&
                    (target.chapter.chapter.id to target.index) !in readStrongly
            }.map { it.first }
            if (misses.isNotEmpty()) {
                coroutineScope {
                    misses.map { target -> async(Dispatchers.IO) {
                        val outcome = read(target, ACCURATE_LEVEL, final = true, quick = false) {
                            PageOrder.rank(target.chapter.chapter.id, target.index)
                        }
                        if (outcome.found != null) readStrongly.add(target.chapter.chapter.id to target.index)
                    } }.forEach { it.await() }
                }
            }
        }
    }

    /** Result of reading one page ahead. [found]: text (true), none (false), unknown (null). */
    private class Outcome(val found: Boolean?, val blank: Boolean)

    private suspend fun load(chapter: ReaderChapter, index: Int, inNext: Boolean): Target? {
        return try {
            if (inNext) {
                preload(chapter)
                // preload() can return immediately when the chapter is already Loading. Wait for the same
                // chapter object to finish, rather than silently skipping its first page and losing the reserve.
                if (chapter.state is ReaderChapter.State.Loading) {
                    val state = withTimeoutOrNull(CHAPTER_LOAD_TIMEOUT_MS) {
                        chapter.stateFlow.first {
                            it is ReaderChapter.State.Loaded || it is ReaderChapter.State.Error
                        }
                    }
                    if (state !is ReaderChapter.State.Loaded) return null
                }
                if (chapter.state !is ReaderChapter.State.Loaded) return null
            }
            chapter.pages?.getOrNull(index)?.takeIf { awaitReady(it) }?.let { Target(chapter, it, index) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Could not load an upcoming page" }
            null
        }
    }

    /**
     * Completes one page's full pipeline before the pair advances: OCR, translation, erase and render.
     * This is a child of the active generation, not a detached job, so navigation cancels stale work.
     */
    private suspend fun read(target: Target, level: Int, final: Boolean, quick: Boolean, priority: () -> Int): Outcome {
        val blank = java.util.concurrent.atomic.AtomicBoolean(false)
        var found: Boolean? = null
        return try {
            val bytes = target.page.stream?.invoke()?.use { it.readBytes() } ?: return Outcome(null, false)
            val scan = PageTranslationService.Scan(level, final, quick, onBlank = { blank.set(true) }) { found = it }
            PageTranslationService.pretranslate(bytes, target.chapter.chapter.manga_id, scan, priority)
            Outcome(found, blank.get())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Could not translate an upcoming page" }
            Outcome(found, blank.get())
        }
    }

    private suspend fun awaitReady(page: ReaderPage): Boolean {
        if (page.status == Page.State.Ready) return true
        val loader = page.chapter.pageLoader ?: return false
        return coroutineScope {
            // Online loaders keep this call suspended, so it is cancelled once the page has arrived.
            val loading = launch { loader.loadPage(page) }
            val state = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
            }
            loading.cancel()
            state == Page.State.Ready
        }
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 20_000L
        const val QUICK_PAGES = 2
        const val PAIR = 2
        const val NEXT_CHAPTER_PAGES = 1
        const val CHAPTER_LOAD_TIMEOUT_MS = 45_000L
        const val QUICK_LEVEL = 0
        const val ACCURATE_LEVEL = 2
    }
}
// KMK <--
