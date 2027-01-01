package eu.kanade.tachiyomi.ui.reader.translate

import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.injectLazy

/**
 * Two-page sliding reserve. A newly selected page cancels the previous reserve immediately; workers
 * pull the next page as soon as either page finishes, rather than waiting at fixed pair barriers.
 * The visible page is translated by its holder and always wins the shared PageOrder priority gate.
 */
class TranslationLookahead(
    private val scope: CoroutineScope,
    private val preload: suspend (ReaderChapter) -> Unit,
) {
    private data class Request(val page: ReaderPage, val next: ReaderChapter?)
    private class Target(val chapter: ReaderChapter, val page: ReaderPage, val index: Int)

    private val requests = Channel<Request>(Channel.CONFLATED)
    private val visible = MutableStateFlow(true)
    private val preferences: TranslationPreferences by injectLazy()

    @Volatile
    private var latestRequest: Request? = null

    @Volatile
    private var activeJob: Job? = null

    // KMK -->
    /** The chapter the running reserve reads and the last page index it has handed out so far. */
    @Volatile
    private var frontierChapterId: Long? = null

    @Volatile
    private var frontier = -1
    // KMK <--

    init {
        scope.launch {
            for (request in requests) {
                activeJob?.cancelAndJoin()
                if (visible.value) {
                    activeJob = launch(Dispatchers.IO) { process(request) }
                } else {
                    activeJob = launch(Dispatchers.IO) {
                        visible.first { it }
                        process(request)
                    }
                }
            }
        }
    }

    /** Background reading stops when the reader leaves the screen and resumes from its newest position. */
    fun setVisible(value: Boolean) {
        visible.value = value
        if (!value) {
            activeJob?.cancel()
        } else if (activeJob?.isActive != true) {
            latestRequest?.let { requests.trySend(it) }
        }
    }

    fun onPageSelected(page: ReaderPage, next: ReaderChapter?) {
        PageOrder.moveTo(page.chapter.chapter.id, page.index, next?.chapter?.id)
        val request = Request(page, next)
        // KMK -->
        // Turning to a page the running reserve has already reached (or is reading) changes only the priorities
        // above; stopping it would throw away the page being read and start the chapter again. The reserve keeps
        // going to the end of the chapter and then the next chapter's first page.
        val running = activeJob?.isActive == true &&
            frontierChapterId == page.chapter.chapter.id &&
            page.index >= (latestRequest?.page?.index ?: Int.MAX_VALUE) &&
            page.index <= frontier
        latestRequest = request
        if (running) return
        // KMK <--
        // Do not wait for a full page, a pair, or an old chapter to finish.
        activeJob?.cancel()
        requests.trySend(request)
    }

    private suspend fun process(request: Request) = coroutineScope {
        visible.first { it }
        if (!preferences.enabled().get()) return@coroutineScope

        val current = request.page.chapter
        val pages = current.pages ?: return@coroutineScope
        // KMK -->
        frontierChapterId = current.chapter.id
        frontier = request.page.index
        // KMK <--
        val work = Channel<Target>() // Rendezvous: never queue a third decoded-page job behind the visible page.

        launch(Dispatchers.IO) {
            try {
                PageTranslationService.warmOcrForLookahead()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logcat(LogPriority.WARN, error) { "Google Lens warm-up failed; page reading will continue" }
            }
        }

        val producer = launch {
            try {
                // The open page belongs to the foreground holder; background workers start immediately after it.
                for (index in request.page.index + 1 until pages.size) {
                    currentCoroutineContext().ensureActive()
                    visible.first { it }
                    frontier = index // KMK
                    load(current, index, inNext = false)?.let { work.send(it) }
                }
                val next = request.next
                if (next != null) {
                    preload(next)
                    if (next.state is ReaderChapter.State.Loading) {
                        val state = withTimeoutOrNull(CHAPTER_LOAD_TIMEOUT_MS) {
                            next.stateFlow.first {
                                it is ReaderChapter.State.Loaded || it is ReaderChapter.State.Error
                            }
                        }
                        if (state !is ReaderChapter.State.Loaded) return@launch
                    }
                    if (next.state is ReaderChapter.State.Loaded) {
                        // KMK -->
                        // A few pages, not only the first: the reader should not wait at page 2 of the new chapter.
                        for (index in 0 until NEXT_CHAPTER_PAGES) {
                            currentCoroutineContext().ensureActive()
                            visible.first { it }
                            load(next, index, inNext = true)?.let { work.send(it) }
                        }
                        // KMK <--
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logcat(LogPriority.WARN, error) { "Could not fill the next-page translation reserve" }
            } finally {
                work.close()
            }
        }

        // KMK -->
        // Two pages at once overlap the OCR of the next page with the network wait of the previous one.
        // PageTranslationService still allows only two background pages (prefetchPermit) and one OCR at a time.
        val workers = if (Runtime.getRuntime().maxMemory() >= TWO_WORKERS_MIN_HEAP_BYTES) WINDOW_PAGES else 1
        // KMK <--
        repeat(workers) {
            launch(Dispatchers.IO) {
                for (target in work) {
                    currentCoroutineContext().ensureActive()
                    visible.first { it }
                    read(target)
                }
            }
        }
        producer.join()
    }

    private suspend fun read(target: Target) {
        try {
            val bytes = target.page.stream?.invoke()?.use { it.readBytes() } ?: return
            val scan = PageTranslationService.Scan(onRecognised = {})
            PageTranslationService.pretranslate(
                bytes,
                target.chapter.chapter.manga_id,
                scan,
                PageRef(target.chapter.chapter.id ?: -1L, target.index),
            ) { PageOrder.rank(target.chapter.chapter.id, target.index) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logcat(LogPriority.WARN, error) { "Could not translate an upcoming page through Chromium Lens" }
        }
    }

    private suspend fun load(chapter: ReaderChapter, index: Int, inNext: Boolean): Target? {
        return try {
            if (inNext && chapter.state !is ReaderChapter.State.Loaded) return null
            chapter.pages?.getOrNull(index)?.takeIf { awaitReady(it) }?.let { Target(chapter, it, index) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logcat(LogPriority.WARN, error) { "Could not load an upcoming page" }
            null
        }
    }

    private suspend fun awaitReady(page: ReaderPage): Boolean {
        if (page.status == eu.kanade.tachiyomi.source.model.Page.State.Ready) return true
        val loader = page.chapter.pageLoader ?: return false
        return coroutineScope {
            val loading = launch { loader.loadPage(page) }
            val state = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                page.statusFlow.first {
                    it == eu.kanade.tachiyomi.source.model.Page.State.Ready ||
                        it is eu.kanade.tachiyomi.source.model.Page.State.Error
                }
            }
            loading.cancel()
            state == eu.kanade.tachiyomi.source.model.Page.State.Ready
        }
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 20_000L
        // KMK: was 1.
        const val WINDOW_PAGES = 2

        /** A device with less heap than this keeps reading one page ahead at a time. */
        const val TWO_WORKERS_MIN_HEAP_BYTES = 384L * 1024 * 1024

        // KMK: pages of the next chapter read ahead once the current chapter's pages are done.
        const val NEXT_CHAPTER_PAGES = 4
        const val CHAPTER_LOAD_TIMEOUT_MS = 45_000L
    }
}
