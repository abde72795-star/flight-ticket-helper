package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class DetectionThresholdTest {

    @Test
    fun `fast level reads faint lettering as the medium level does`() {
        PaddleOcrMath.detectionThreshold(0, manga = false) shouldBe 0.22f
        PaddleOcrMath.detectionThreshold(0, manga = true) shouldBe 0.12f
    }

    @Test
    fun `careful level lowers the threshold further`() {
        for (manga in listOf(false, true)) {
            PaddleOcrMath.detectionThreshold(1, manga) shouldBe PaddleOcrMath.detectionThreshold(0, manga)
            PaddleOcrMath.detectionThreshold(2, manga) shouldBeLessThan PaddleOcrMath.detectionThreshold(1, manga)
        }
    }

    @Test
    fun `box score floor rises with the level and starts at zero`() {
        PaddleOcrMath.detectionBoxScoreFloor(0) shouldBe 0f
        PaddleOcrMath.detectionBoxScoreFloor(1) shouldBe 0.22f
        PaddleOcrMath.detectionBoxScoreFloor(2) shouldBe 0.30f
    }

    @Test
    fun shortNumericQuickResultsAreSentToTheLargerRecognizer() {
        PaddleOcrMath.isCleanQuickText("10") shouldBe false
        PaddleOcrMath.isCleanQuickText("15") shouldBe false
        PaddleOcrMath.isCleanQuickText("2026") shouldBe true
        PaddleOcrMath.isCleanQuickText("IS") shouldBe true
    }
}
// KMK <--
