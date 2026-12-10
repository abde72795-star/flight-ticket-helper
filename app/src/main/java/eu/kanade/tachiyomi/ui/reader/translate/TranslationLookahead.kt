package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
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
 * Translates the chapter ahead of the reader in fixed page pairs (1-2, 3-4, ...), each pair finished before
 * the next starts, through to the end of the chapter and into the next one. Blank pages are skipped without
 * OCR. Scheduling of the OCR strength is selectable: sequential first-two-page quick OCR, or hybrid
 * quick-lookahead OCR with accurate recovery for pages the quick pass reads as empty.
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
        // KMK: OCR diagnostics no longer switch reading ahead off; each page keeps its report until it is reached.
        if (!preferences.enabled().get()) return
        val current = request.page.chapter
        val pages = current.pages ?: return
        val mode = OcrScheduleMode.fromId(preferences.ocrScheduleMode().get())
        // Pages go in fixed pairs: 1-2 first, then 3-4, then 5-6 ... Each pair is read, translated, erased and
        // drawn before the next one starts, and the work carries on to the end of the chapter (then into the
        // next one) while the reader reads, so pages are ready before they are reached. The page on screen is
        // handled by its own holder; pages already passed are not redone.
        val here = request.page.index
        val firstPair = here - here % 2
        val ahead = (firstPair until pages.size).filter { it > here }.map { false to it }
        val next = if (request.next == null) emptyList() else (0 until NEXT_CHAPTER_PAGES).map { true to it }
        val pairs = (firstPair until pages.size step 2).map { pairStart ->
            ahead.filter { (_, index) -> index == pairStart || index == pairStart + 1 }
        }.filter { it.isNotEmpty() } + next.chunked(PAIR)
        for (pair in pairs) {
            if (latest !== request) return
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
            if (misses.isNotEmpty() && latest === request) {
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
    private suspend fun read(target: Target, level: Int, final: Boolean, quick: Boolean, priority: () -> Int): Outcome {
        val found = CompletableDeferred<Boolean?>()
        val blank = java.util.concurrent.atomic.AtomicBoolean(false)
        scope.launch(Dispatchers.IO) {
            try {
                val bytes = target.page.stream?.invoke()?.use { it.readBytes() } ?: return@launch
                val scan = PageTranslationService.Scan(level, final, quick, onBlank = { blank.set(true) }) { found.complete(it) }
                PageTranslationService.pretranslate(bytes, target.chapter.chapter.manga_id, scan, priority)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Could not translate an upcoming page" }
            } finally {
                found.complete(null)
            }
        }
        return Outcome(found.await(), blank.get())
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
        const val NEXT_CHAPTER_PAGES = 4
        const val QUICK_LEVEL = 0
        const val ACCURATE_LEVEL = 2
    }
}
// KMK <--
