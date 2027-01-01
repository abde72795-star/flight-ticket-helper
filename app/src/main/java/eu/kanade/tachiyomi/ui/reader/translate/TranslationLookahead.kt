package eu.kanade.tachiyomi.ui.reader.translate

import android.app.Application
import android.os.Build
import android.os.PowerManager
import androidx.core.content.getSystemService
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.injectLazy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Reads ahead of the reader the way Ascent's PageTranslation.translateAhead does: the next [AHEAD_PAGES] pages,
 * and [NEXT_CHAPTER_PAGES] of the next chapter once those reach it. One pass runs at a time. A new page does not
 * cancel the page being read; the pass ends after it and starts again from where the reader now is.
 */
class TranslationLookahead(
    private val scope: CoroutineScope,
    private val preload: suspend (ReaderChapter) -> Unit,
) {
    private class Request(val page: ReaderPage, val next: ReaderChapter?)
    private data class Key(val chapterId: Long?, val index: Int)
    private class Target(val chapter: ReaderChapter, val page: ReaderPage, val index: Int) {
        val key get() = Key(chapter.chapter.id, index)
    }

    private val requests = Channel<Request>(Channel.CONFLATED)
    private val latest = MutableStateFlow<Request?>(null)
    private val visible = MutableStateFlow(true)
    private val preferences: TranslationPreferences by injectLazy()
    private val readStrongly = ConcurrentHashMap.newKeySet<Key>()

    // KMK -->
    private val application: Application by injectLazy()
    private val power by lazy { application.getSystemService<PowerManager>() }
    // KMK <--

    // KMK --> Ascent's PageRetries: what failed is tried again after a wait, and left alone once out of tries.
    private val retries = AscentPageRetries<Key>()
    private val failed = ConcurrentHashMap.newKeySet<Key>()
    private val givenUp = ConcurrentHashMap.newKeySet<Key>()
    // KMK <--

    @Volatile
    private var activeJob: Job? = null

    init {
        scope.launch {
            for (request in requests) {
                val job = launch(Dispatchers.IO) {
                    visible.first { it }
                    process(request)
                }
                activeJob = job
                job.join()
            }
        }
    }

    /** Background reading stops when the reader leaves the screen and resumes from its newest position. */
    fun setVisible(value: Boolean) {
        visible.value = value
        if (!value) {
            activeJob?.cancel()
        } else if (activeJob?.isActive != true) {
            latest.value?.let { requests.trySend(it) }
        }
    }

    fun onPageSelected(page: ReaderPage, next: ReaderChapter?) {
        PageOrder.moveTo(page.chapter.chapter.id, page.index, next?.chapter?.id)
        val request = Request(page, next)
        latest.value = request
        requests.trySend(request)
    }

    private fun stale(request: Request) = latest.value !== request

    private suspend fun process(request: Request) {
        if (!preferences.enabled().get()) return
        val current = request.page.chapter
        val pages = current.pages ?: return
        val mode = OcrScheduleMode.fromId(preferences.ocrScheduleMode().get())
        // The chapter mode keeps reading to the end of the chapter; the others keep Ascent's window.
        val reach = if (mode == OcrScheduleMode.FAST_CHAPTER) pages.size else AHEAD_PAGES
        val from = request.page.index
        val here = (from + 1..minOf(pages.lastIndex, from + reach)).map { Target(current, pages[it], it) }
        try {
            if (!translateInOrder(here, request, mode)) return
            var window = here
            val next = request.next
            if (next != null && from + reach >= pages.lastIndex && loaded(next, request)) {
                val ahead = next.pages.orEmpty().take(NEXT_CHAPTER_PAGES)
                    .mapIndexed { index, page -> Target(next, page, index) }
                window = here + ahead
                if (!translateInOrder(ahead, request, mode)) return
            }
            retryFailed(window, request)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logcat(LogPriority.WARN, error) { "Could not fill the next-page translation reserve" }
        }
    }

    /** False once the reader has moved on, so the pass must start again. */
    private suspend fun translateInOrder(targets: List<Target>, request: Request, mode: OcrScheduleMode): Boolean {
        // Every missing page is asked for at once, so a slow one does not hold back the rest.
        targets.forEach { it.page.chapter.pageLoader?.loadAhead(it.page) }
        for (target in targets) {
            visible.first { it }
            if (stale(request)) return false
            if (tooFarForHeat(target, request)) break // KMK
            val key = target.key
            if (key in givenUp || key in failed) continue
            if (arrives(target.page, request)) translate(target, mode)
        }
        return !stale(request)
    }

    private suspend fun translate(target: Target, mode: OcrScheduleMode) {
        val quick = when (mode) {
            OcrScheduleMode.HYBRID_LOOKAHEAD -> true
            OcrScheduleMode.SEQUENTIAL, OcrScheduleMode.FAST_CHAPTER -> target.index < QUICK_PAGES
        }
        // KMK: read ahead with the reader's own mode; a stronger pass than asked for only made the pages late.
        val level = userLevel()
        val firstLevel = if (quick) min(preferences.scoutLevel().get().coerceIn(QUICK_LEVEL, 1), level) else level
        val first = read(target, firstLevel, final = !quick, quick = quick)
        val key = target.key

        // A quick miss is only a scout result. Retry that page accurately, not the whole chapter.
        var last = first // KMK
        if (quick && !first.blank && first.found != true && key !in readStrongly) {
            val accurate = read(target, level, final = true, quick = false)
            last = accurate // KMK
            if (accurate.found != null) readStrongly.add(key)
        } else if (!quick && first.found != null) {
            readStrongly.add(key)
        }
        // KMK -->
        if (last.failed) {
            retries.failed(key)
            failed.add(key)
        }
        // KMK <--
    }

    // KMK -->
    private fun userLevel() = preferences.translationSpeed().get().coerceIn(QUICK_LEVEL, MAX_LEVEL)
    // KMK <--

    // KMK -->
    /** Whether the phone is too warm to read this far from the page on screen; see [AheadHeat]. */
    private fun tooFarForHeat(target: Target, request: Request): Boolean {
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power?.currentThermalStatus ?: 0 else 0
        val from = request.page.index
        val distance = if (target.chapter === request.page.chapter) {
            target.index - from
        } else {
            (request.page.chapter.pages?.lastIndex ?: from) - from + target.index + 1
        }
        return distance > AheadHeat.pages(status)
    }
    // KMK <--

    // KMK --> Failed pages are tried again once the others have been read.
    private suspend fun retryFailed(window: List<Target>, request: Request) {
        val waiting = ArrayDeque(window.filter { it.key in failed })
        while (waiting.isNotEmpty()) {
            val target = waiting.removeFirst()
            val key = target.key
            val wait = retries.waitBeforeRetry(key)
            if (wait == null) {
                failed.remove(key)
                givenUp.add(key)
                continue
            }
            if (withTimeoutOrNull(wait) { latest.first { it !== request } } != null) return
            visible.first { it }
            if (tooFarForHeat(target, request)) continue // KMK
            if (!retries.take(key)) {
                waiting.addLast(target)
                continue
            }
            if (read(target, userLevel(), final = true, quick = false).failed) { // KMK
                retries.failed(key)
                waiting.addLast(target)
            } else {
                failed.remove(key)
                retries.loaded(key)
            }
        }
    }
    // KMK <--

    private class Outcome(val found: Boolean?, val blank: Boolean, val failed: Boolean = false)

    private suspend fun read(target: Target, level: Int, final: Boolean, quick: Boolean): Outcome {
        val found = CompletableDeferred<Boolean?>()
        val blank = AtomicBoolean(false)
        try {
            val bytes = target.page.stream?.invoke()?.use { it.readBytes() } ?: return Outcome(null, false)
            val scan = PageTranslationService.Scan(
                level = level,
                final = final,
                quick = quick,
                onBlank = { blank.set(true) },
                onRecognised = { found.complete(it) },
            )
            PageTranslationService.pretranslate(
                bytes,
                target.chapter.chapter.manga_id,
                scan,
                PageRef(target.chapter.chapter.id ?: -1L, target.index), // KMK
            ) { PageOrder.rank(target.chapter.chapter.id, target.index) }
            // pretranslate reports OCR/translation errors as a null result; do not leave the window worker waiting.
            val failed = !found.isCompleted // KMK: a page without text reports false itself
            if (failed) found.complete(false)
            return Outcome(found.await(), blank.get(), failed)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logcat(LogPriority.WARN, error) { "Could not translate an upcoming page" }
            return Outcome(null, blank.get(), failed = true)
        }
    }

    private suspend fun loaded(chapter: ReaderChapter, request: Request): Boolean {
        preload(chapter)
        if (chapter.state is ReaderChapter.State.Loading) {
            withTimeoutOrNull(CHAPTER_LOAD_TIMEOUT_MS) {
                merge(
                    chapter.stateFlow.filter {
                        it is ReaderChapter.State.Loaded || it is ReaderChapter.State.Error
                    }.map {},
                    latest.filter { it !== request }.map {},
                ).first()
            }
        }
        return !stale(request) && chapter.state is ReaderChapter.State.Loaded
    }

    /** Waits for the page's download, giving up as soon as the reader has moved on. */
    private suspend fun arrives(page: ReaderPage, request: Request): Boolean {
        if (page.status == Page.State.Ready) return true
        val loader = page.chapter.pageLoader ?: return false
        return coroutineScope {
            val loading = if (loader.loadAhead(page)) null else launch { loader.loadPage(page) }
            val ready = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                merge(
                    page.statusFlow.filter { it == Page.State.Ready || it is Page.State.Error }
                        .map { it == Page.State.Ready },
                    latest.filter { it !== request }.map { false },
                ).first()
            }
            loading?.cancel()
            ready == true
        }
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 20_000L
        const val QUICK_PAGES = 2

        // Ascent: aheadTier * 2 + 8 and aheadTier + 4; the tier is 0 on a metered network and, as nothing in
        // Ascent's sources raises it, everywhere else too.
        const val AHEAD_PAGES = 8
        const val NEXT_CHAPTER_PAGES = 4
        const val CHAPTER_LOAD_TIMEOUT_MS = 45_000L
        const val QUICK_LEVEL = 0
        const val MAX_LEVEL = 2
    }
}
