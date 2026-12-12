package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class CloserLookTest {
    private fun line(text: String, confidence: Float? = 0.95f, box: Rect = Rect(0, 0, 100, 20)) =
        TextBlock(box, text, confidence = confidence)

    @Test
    fun `a clean confident line is not read again`() {
        UncertainTextDetector.reasons(line("Hello there"), 0.75f, emptyList()).shouldBeEmpty()
    }

    @Test
    fun `low confidence and strange characters are flagged`() {
        UncertainTextDetector.reasons(line("He##o", 0.4f), 0.75f, emptyList()).size shouldBe 2
        UncertainTextDetector.reasons(line("", 0.9f), 0.75f, emptyList()) shouldContain "empty"
    }

    @Test
    fun `the second reading must clearly beat the first`() {
        val first = listOf(line("Hel1o th3re", 0.6f))
        val better = listOf(line("Hello there", 0.95f))
        val same = listOf(line("Hel1o there", 0.62f))
        OcrResultResolver.decide(first, better, "en") shouldBe CloserLookDecision.REPLACED
        OcrResultResolver.decide(first, same, "en") shouldBe CloserLookDecision.REJECTED
        OcrResultResolver.decide(first, emptyList(), "en") shouldBe CloserLookDecision.REJECTED
    }
}
