package eu.kanade.tachiyomi.ui.reader.translate.ui

import android.graphics.RectF
import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

// KMK -->
/** Lets full-screen translation screens shown inside the reader close themselves. */
val LocalScreenClose = compositionLocalOf<(() -> Unit)?> { null }

/** State for the modal popup opened by the translation button in the reader toolbar. */
object TranslationWindowState {
    val expanded = MutableStateFlow(false)
    /** True while the reader temporarily previews the untouched source page. */
    val showOriginal = MutableStateFlow(false)
    /** A one-shot retry request scoped to the visible page index (zero-based). */
    val retryPageIndex = MutableStateFlow<Int?>(null)
    val retryRequest = MutableStateFlow(0)
    /** True only while a user-requested retranslation is being processed. */
    val retrying = MutableStateFlow(false)
    /** Visual confirmation that the requested retranslation produced a translated page. */
    val retryCompleted = MutableStateFlow(false)

    /** True while the reader waits for a circle drawn around a bubble. */
    val selecting = MutableStateFlow(false)

    /** Bounds of the drawn circle in window pixels. */
    val selections = MutableSharedFlow<RectF>(extraBufferCapacity = 8)

    /** A selected bubble: purple while processing, red on failure, gold during its successful redraw. */
    data class PendingMark(
        val id: Long,
        val bounds: RectF,
        val failed: Boolean = false,
        val succeeded: Boolean = false,
    )

    val pending = MutableStateFlow<List<PendingMark>>(emptyList())
    private var nextMarkId = 0L

    fun addPending(bounds: RectF): Long {
        val id = ++nextMarkId
        pending.value = pending.value + PendingMark(id, bounds)
        return id
    }

    fun markFailed(id: Long) {
        pending.value = pending.value.map { if (it.id == id) it.copy(failed = true, succeeded = false) else it }
    }

    fun markSucceeded(id: Long) {
        pending.value = pending.value.map { if (it.id == id) it.copy(failed = false, succeeded = true) else it }
    }

    fun removePending(id: Long) {
        pending.value = pending.value.filterNot { it.id == id }
    }

    fun requestRetry(pageIndex: Int) {
        retryPageIndex.value = pageIndex
        retrying.value = true
        retryCompleted.value = false
        retryRequest.value += 1
    }

    fun finishRetry(success: Boolean) {
        retrying.value = false
        retryCompleted.value = success
    }

    /** Clears the one-second success acknowledgement on the retry button. */
    fun clearRetryCompleted() {
        retryCompleted.value = false
    }
}
// KMK <--
