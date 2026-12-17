package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PageProgressTest {

    private fun state(
        started: Boolean = true,
        candidates: Int = 4,
        unresolved: Int = 0,
        recovering: Boolean = false,
        pending: Int = 0,
        drawn: Int = 0,
        renderFailed: Boolean = false,
    ) = PageProgress.of(started, candidates, unresolved, recovering, pending, drawn, renderFailed)

    @Test
    fun `a page that was not started waits for its reading`() {
        state(started = false) shouldBe PageProgress.OCR_PENDING
    }

    @Test
    fun `some regions read and others missing is partial`() {
        state(unresolved = 1) shouldBe PageProgress.OCR_PARTIAL
        state(candidates = 2, unresolved = 2) shouldBe PageProgress.OCR_PENDING
    }

    @Test
    fun `doubtful regions being read again are in recovery`() {
        state(unresolved = 1, recovering = true) shouldBe PageProgress.RECOVERY
    }

    @Test
    fun `texts waiting for a provider are translating until something is drawn`() {
        state(pending = 3) shouldBe PageProgress.TRANSLATING
        state(pending = 2, drawn = 2) shouldBe PageProgress.RENDERED_PARTIAL
    }

    @Test
    fun `an image with unresolved regions or a failed drawing is never complete`() {
        state(unresolved = 1, drawn = 5) shouldBe PageProgress.OCR_PARTIAL
        state(drawn = 5, renderFailed = true) shouldBe PageProgress.RENDERED_PARTIAL
    }

    @Test
    fun `everything done is complete`() {
        state(drawn = 4) shouldBe PageProgress.COMPLETE
    }
}
