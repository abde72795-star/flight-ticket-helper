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
        TextEraser.normaliseTextRotation(-32.0) shouldBe 0f
    }

    @Test
    fun `non finite and near zero angles are rejected`() {
        TextEraser.normaliseTextRotation(Double.NaN) shouldBe 0f
        TextEraser.normaliseTextRotation(0.5) shouldBe 0f
    }
}
