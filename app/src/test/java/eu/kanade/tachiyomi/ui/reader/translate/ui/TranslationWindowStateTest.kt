package eu.kanade.tachiyomi.ui.reader.translate.ui

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TranslationWindowStateTest {

    @Test
    fun aNewPressReplacesEveryEarlierRequest() {
        TranslationWindowState.cancelRetries()
        TranslationWindowState.requestRetry(chapterId = 1L, pageIndex = 2)
        TranslationWindowState.requestRetry(chapterId = 1L, pageIndex = 3)
        TranslationWindowState.retryRequests.value.map { it.pageIndex } shouldBe listOf(3)
        TranslationWindowState.retrying.value shouldBe true
        TranslationWindowState.cancelRetries()
    }

    @Test
    fun cancellingStopsTheScannerAndDropsEveryRequest() {
        TranslationWindowState.requestRetry(chapterId = 9L, pageIndex = 0)
        TranslationWindowState.cancelRetries()
        TranslationWindowState.retryRequests.value shouldBe emptyList()
        TranslationWindowState.retrying.value shouldBe false
        TranslationWindowState.retryCompleted.value shouldBe false
    }

    @Test
    fun aFinishedRequestEndsTheScannerWithASuccessMark() {
        TranslationWindowState.cancelRetries()
        TranslationWindowState.requestRetry(chapterId = 4L, pageIndex = 1)
        val id = TranslationWindowState.retryRequests.value.single().id
        TranslationWindowState.finishRetry(id, success = true)
        TranslationWindowState.retrying.value shouldBe false
        TranslationWindowState.retryCompleted.value shouldBe true
        TranslationWindowState.cancelRetries()
    }
}
// KMK <--
