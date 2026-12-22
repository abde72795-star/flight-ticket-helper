package eu.kanade.tachiyomi.ui.reader.translate.ui

import android.graphics.RectF
import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

// KMK -->
/** Lets full-screen translation screens shown inside the reader close themselves. */
val LocalScreenClose = compositionLocalOf<(() -> Unit)?> { null }

/** State for the modal popup opened by the translation button in the reader toolbar. */
object TranslationWindowState {
    val expanded = MutableStateFlow(false)
    /** True while the reader temporarily previews the untouched source page. */
    val showOriginal = MutableStateFlow(false)
    /** Retry requests remain queued until the matching page holder can process them. */
    data class RetryRequest(val id: Long, val chapterId: Long, val pageIndex: Int)
    data class VisibleRetryRequest(val id: Long, val chapterId: Long, val pageIndex: Int)
    val visibleRetryRequests = MutableSharedFlow<VisibleRetryRequest>(extraBufferCapacity = 16)
    private data class VisibleRetryKey(val id: Long, val chapterId: Long, val pageIndex: Int)
    private val activeVisibleRetryTasks = mutableSetOf<VisibleRetryKey>()
    private val primaryRetrySuccess = mutableMapOf<Long, Boolean>()
    private val visibleRetrySuccess = mutableMapOf<Long, Boolean>()
    val retryRequests = MutableStateFlow<List<RetryRequest>>(emptyList())
    private var nextRetryId = 0L
    /** True while at least one user-requested retranslation is pending or running. */
    val retrying = MutableStateFlow(false)
    /** Visual confirmation that the latest requested retranslation produced a translated page. */
    val retryCompleted = MutableStateFlow(false)

    /** True while the reader waits for a circle drawn around a bubble. */
    val selecting = MutableStateFlow(false)
    /** Cancelling the drawing tool wakes incomplete OCR on pages currently visible in the reader. */
    val selectionStopRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 16)

    fun stopSelectionAndWakeOcr() {
        if (selecting.value) {
            selecting.value = false
            selectionStopRequests.tryEmit(Unit)
        }
    }

    /** A drawn selection: the bounds of the shape and its outline, both in window pixels. */
    class Selection(val bounds: RectF, val outline: List<Float> = emptyList())

    val selections = MutableSharedFlow<Selection>(extraBufferCapacity = 8)

    /** Where the free-selection button is in the window, so a tap on it reaches it through the drawing layer. */
    @Volatile
    var selectButtonBounds: RectF? = null

    /** A selected bubble: purple while processing, red on failure, gold during its successful redraw. */
    data class PendingMark(
        val id: Long,
        val bounds: RectF,
        /** The drawn outline as x, y pairs in window pixels; empty means the bounds themselves. */
        val outline: List<Float> = emptyList(),
        val failed: Boolean = false,
        val succeeded: Boolean = false,
    )

    val pending = MutableStateFlow<List<PendingMark>>(emptyList())
    private var nextMarkId = 0L

    fun addPending(bounds: RectF, outline: List<Float> = emptyList()): Long {
        val id = ++nextMarkId
        pending.value = pending.value + PendingMark(id, bounds, outline)
        return id
    }

    fun markSucceeded(id: Long) {
        pending.value = pending.value.map { if (it.id == id) it.copy(failed = false, succeeded = true) else it }
    }

    fun markFailed(id: Long) {
        pending.value = pending.value.map { if (it.id == id) it.copy(failed = true, succeeded = false) else it }
    }

    fun removePending(id: Long) {
        pending.value = pending.value.filterNot { it.id == id }
    }

    @Synchronized
    fun requestRetry(chapterId: Long, pageIndex: Int, includeVisible: Boolean = false) {
        val request = RetryRequest(++nextRetryId, chapterId, pageIndex)
        // KMK -->
        // A new press replaces every earlier request, whose page work is stopped (see the page holders),
        // instead of queueing behind it: the button starts again from nothing.
        retryRequests.value = listOf(request)
        primaryRetrySuccess.clear()
        visibleRetrySuccess.clear()
        // KMK <--
        primaryRetrySuccess[request.id] = true
        visibleRetrySuccess[request.id] = true
        retrying.value = true
        retryCompleted.value = false
        if (includeVisible) visibleRetryRequests.tryEmit(VisibleRetryRequest(request.id, chapterId, pageIndex))
    }

    // KMK -->
    /**
     * Drops every pending retranslation and stops the scanner: the page holders stop their work when their
     * request leaves [retryRequests]. Called when the reader closes and when a retranslation takes too long.
     */
    @Synchronized
    fun cancelRetries() {
        retryRequests.value = emptyList()
        activeVisibleRetryTasks.clear()
        primaryRetrySuccess.clear()
        visibleRetrySuccess.clear()
        retrying.value = false
        retryCompleted.value = false
    }
    // KMK <--

    @Synchronized
    fun beginVisibleRetry(requestId: Long, chapterId: Long, pageIndex: Int): Boolean {
        val added = activeVisibleRetryTasks.add(VisibleRetryKey(requestId, chapterId, pageIndex))
        if (added) {
            visibleRetrySuccess.putIfAbsent(requestId, true)
            retrying.value = true
            retryCompleted.value = false
        }
        return added
    }

    @Synchronized
    fun finishVisibleRetry(requestId: Long, chapterId: Long, pageIndex: Int, success: Boolean) {
        if (!activeVisibleRetryTasks.remove(VisibleRetryKey(requestId, chapterId, pageIndex))) return
        visibleRetrySuccess[requestId] = (visibleRetrySuccess[requestId] ?: true) && success
        updateRetryStatus()
    }

    @Synchronized
    fun finishRetry(requestId: Long, success: Boolean) {
        retryRequests.update { requests -> requests.filterNot { it.id == requestId } }
        primaryRetrySuccess[requestId] = success
        updateRetryStatus()
    }

    private fun updateRetryStatus() {
        val pending = retryRequests.value.isNotEmpty() || activeVisibleRetryTasks.isNotEmpty()
        retrying.value = pending
        if (!pending) {
            retryCompleted.value = primaryRetrySuccess.values.all { it } && visibleRetrySuccess.values.all { it }
            primaryRetrySuccess.clear()
            visibleRetrySuccess.clear()
        }
    }

    /** Clears the one-second success acknowledgement on the retry button. */
    fun clearRetryCompleted() {
        retryCompleted.value = false
    }
}
// KMK <--
