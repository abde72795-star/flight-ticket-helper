package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.abs

class TextEraserRotationTest {
    @Test
    fun `small horizontal baseline slopes are retained`() {
        (abs(TextEraser.normaliseTextRotation(8.5) - 8.5f) < 0.001f) shouldBe true
        (abs(TextEraser.normaliseTextRotation(-12.0) + 12.0f) < 0.001f) shouldBe true
    }

    @Test
    fun `vertical and steep ambiguous angles are rejected`() {
        TextEraser.normaliseTextRotation(90.0) shouldBe 0f
        TextEraser.normaliseTextRotation(67.0) shouldBe 0f
    }

    @Test
    fun `manhwa slanted captions through 45 degrees are retained in both directions`() {
        (abs(TextEraser.normaliseTextRotation(9.0) - 9.0f) < 0.001f) shouldBe true
        (abs(TextEraser.normaliseTextRotation(-18.0) + 18.0f) < 0.001f) shouldBe true
        (abs(TextEraser.normaliseTextRotation(35.0) - 35.0f) < 0.001f) shouldBe true
        (abs(TextEraser.normaliseTextRotation(-35.0) + 35.0f) < 0.001f) shouldBe true
    }

    @Test
    fun `steep captions remain supported while near vertical directions are rejected`() {
        TextEraser.normaliseTextRotation(46.0) shouldBe 46f
        TextEraser.normaliseTextRotation(-55.0) shouldBe -55f
        TextEraser.normaliseTextRotation(60.0) shouldBe 60f
        TextEraser.normaliseTextRotation(61.0) shouldBe 0f
        TextEraser.normaliseTextRotation(-67.0) shouldBe 0f
        TextEraser.normaliseTextRotation(-32.0) shouldBe -32f
    }

    @Test
    fun `non finite and near zero angles are rejected`() {
        TextEraser.normaliseTextRotation(Double.NaN) shouldBe 0f
        TextEraser.normaliseTextRotation(0.5) shouldBe 0f
    }
}
