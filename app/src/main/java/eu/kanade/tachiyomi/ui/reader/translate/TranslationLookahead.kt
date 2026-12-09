package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.injectLazy

/**
 * Keeps the next pages that contain text translated, looking past silent pages and into the next chapter.
 * Scheduling is selectable: sequential first-two-page quick OCR, or hybrid accurate-visible /
 * quick-lookahead OCR with accurate recovery for pages the quick pass marks empty.
 */
class TranslationLookahead(
    private val scope: CoroutineScope,
    private val preload: suspend (ReaderChapter) -> Unit,
) {
    private data class Request(val page: ReaderPage, val next: ReaderChapter?)

    private class Target(val chapter: ReaderChapter, val page: ReaderPage, val index: Int)

    private val requests = Channel<Request>(Channel.CONFLATED)
    private val preferences: TranslationPreferences by injectLazy()

    /** Pages that already had their strong reading, as (chapter id, page index). */
    private val readStrongly = HashSet<Pair<Long?, Int>>()

    @Volatile
    private var latest: Request? = null

    init {
        scope.launch(Dispatchers.IO) {
            for (request in requests) process(request)
        }
    }

    fun onPageSelected(page: ReaderPage, next: ReaderChapter?) {
        PageOrder.moveTo(page.chapter.chapter.id, page.index, next?.chapter?.id)
        val request = Request(page, next)
        latest = request
        requests.trySend(request)
    }

    private suspend fun process(request: Request) {
        if (!preferences.enabled().get() || preferences.ocrDiagnostics().get()) return
        val current = request.page.chapter
        val pages = current.pages ?: return
        val mode = OcrScheduleMode.fromId(preferences.ocrScheduleMode().get())
        val chapterSweep = mode == OcrScheduleMode.FAST_CHAPTER
        // The sweep scans a wider window, but remains bounded so a long webtoon cannot
        // monopolise OCR/render queues. Subsequent page selections continue the sweep.
        val limit = if (chapterSweep) MAX_CHAPTER_SCAN else MAX_SCAN
        val wanted = preferences.textPagesAhead().get().coerceIn(1, 5)
        var withText = 0
        val quickMisses = ArrayList<Target>()
        for ((inNext, index) in PageOrder.upcoming(request.page.index, pages.size, limit)) {
            // The reader moved: start again from the new position.
            if (latest !== request) return
            if (!chapterSweep && withText >= wanted) break
            val chapter = if (inNext) request.next ?: continue else current
            val target = load(chapter, index, inNext) ?: continue
            // FAST_CHAPTER: first two pages of each chapter get tiny/quick OCR;
            // every later page gets the selected accurate OCR immediately.
            // HYBRID_LOOKAHEAD retains its original quick-ahead/accurate-miss behaviour.
            val quick = when (mode) {
                OcrScheduleMode.HYBRID_LOOKAHEAD -> true
                OcrScheduleMode.SEQUENTIAL, OcrScheduleMode.FAST_CHAPTER -> index < QUICK_PAGES
            }
            val level = if (quick) preferences.scoutLevel().get().coerceIn(QUICK_LEVEL, 1) else ACCURATE_LEVEL
            when (read(target, level, final = !quick, quick = quick) {
                PageOrder.rank(chapter.chapter.id, index)
            }) {
                true -> withText++
                // A quick OCR miss is not proof that a page is blank.
                false -> if (quick) quickMisses.add(target)
                // null means the pretranslation did not complete (for example a provider/OCR
                // exception). Give quick-pass pages one accurate attempt instead of silently
                // dropping them from the lookahead queue.
                null -> if (quick) quickMisses.add(target)
            }
        }
        for (target in quickMisses) {
            if (latest !== request) return
            val key = target.chapter.chapter.id to target.index
            if (key in readStrongly) continue
            val found = read(target, ACCURATE_LEVEL, final = true, quick = false) { BACKGROUND_RANK + target.index }
            if (found != null) readStrongly.add(key)
        }
    }

    private suspend fun load(chapter: ReaderChapter, index: Int, inNext: Boolean): Target? = try {
        if (inNext) preload(chapter)
        chapter.pages?.getOrNull(index)?.takeIf { awaitReady(it) }?.let { Target(chapter, it, index) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        logcat(LogPriority.WARN, e) { "Could not load an upcoming page" }
        null
    }

    /**
     * Returns once the page has been read: true when it holds text, false when not, null when unknown.
     * Its translation carries on by itself, so the next page can be read meanwhile.
     */
    private suspend fun read(target: Target, level: Int, final: Boolean, quick: Boolean, priority: () -> Int): Boolean? {
        val found = CompletableDeferred<Boolean?>()
        scope.launch(Dispatchers.IO) {
            try {
                val bytes = target.page.stream?.invoke()?.use { it.readBytes() } ?: return@launch
                val scan = PageTranslationService.Scan(level, final, quick) { found.complete(it) }
                PageTranslationService.pretranslate(bytes, target.chapter.chapter.manga_id, scan, priority)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Could not translate an upcoming page" }
            } finally {
                found.complete(null)
            }
        }
        return found.await()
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
        const val MAX_SCAN = 20
        const val MAX_CHAPTER_SCAN = 60
        const val QUICK_PAGES = 2
        const val QUICK_LEVEL = 0
        const val ACCURATE_LEVEL = 2
        const val BACKGROUND_RANK = 10_000
    }
}
// KMK <--
