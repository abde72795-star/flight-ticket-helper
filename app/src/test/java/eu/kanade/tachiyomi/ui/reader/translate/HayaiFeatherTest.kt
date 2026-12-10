package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class HayaiFeatherTest {

    @Test
    fun `feather keeps outside pixels untouched and restores the centre fully`() {
        val mask = FloatArray(512 * 512)
        for (y in 100..400) for (x in 100..400) mask[y * 512 + x] = 1f

        val alpha = LamaEraser.featherAlpha(mask, 6f)

        alpha[0] shouldBe 0f
        alpha[250 * 512 + 250] shouldBe 1f
        alpha[100 * 512 + 250] shouldBeGreaterThan 0f
        alpha[100 * 512 + 250] shouldBeLessThan 1f
    }

    @Test
    fun `feather increases smoothly from boundary toward mask centre`() {
        val mask = FloatArray(512 * 512)
        for (y in 100..400) for (x in 100..400) mask[y * 512 + x] = 1f

        val alpha = LamaEraser.featherAlpha(mask, 6f)
        val edge = alpha[100 * 512 + 250]
        val middle = alpha[104 * 512 + 250]
        val inner = alpha[110 * 512 + 250]

        (middle > edge) shouldBe true
        (inner >= middle) shouldBe true
        inner shouldBe 1f
    }
}
