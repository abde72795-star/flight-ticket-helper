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
}
// KMK <--
