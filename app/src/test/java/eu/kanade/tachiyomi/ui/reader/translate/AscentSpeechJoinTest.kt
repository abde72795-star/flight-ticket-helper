package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentSpeechJoinTest {

    private val balloon = BubbleRegionDetector.Bounds(0, 0, 400, 130)

    private fun host(text: String = "I NEVER THOUGHT\nTHAT YOU") = AscentSpeechJoin.Piece(
        text,
        BubbleRegionDetector.Bounds(100, 40, 300, 100),
        lines = 2,
        confidence = 0.9f,
        angle = 0f,
        balloon = balloon,
    )

    private fun loose(top: Int, confidence: Float = 0.9f) = AscentSpeechJoin.Piece(
        "WOULD COME.",
        BubbleRegionDetector.Bounds(120, top, 280, top + 30),
        lines = 1,
        confidence = confidence,
        angle = 0f,
        balloon = null,
    )

    @Test
    fun `a row below an unfinished balloon sentence joins it`() {
        AscentSpeechJoin.pairs(listOf(host(), loose(top = 108))) shouldBe listOf(0 to 1)
    }

    @Test
    fun `a finished sentence, a far row and an unsure row stay apart`() {
        AscentSpeechJoin.pairs(listOf(host("STOP RIGHT\nTHERE!"), loose(top = 108))) shouldBe emptyList()
        AscentSpeechJoin.pairs(listOf(host(), loose(top = 200))) shouldBe emptyList()
        AscentSpeechJoin.pairs(listOf(host(), loose(top = 108, confidence = 0.4f))) shouldBe emptyList()
    }
}
