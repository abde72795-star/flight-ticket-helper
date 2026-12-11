package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OcrReadingSelectorTest {
    private fun block(left: Int, text: String, confidence: Float = 0.95f) =
        TextBlock(Rect(left, 0, left + 80, 24), text, confidence = confidence)

    @Test
    fun `unsupported Arabic output from Latin recogniser is discarded for PP OCR recovery`() {
        val hallucinated = ScriptReading(Script.LATIN, block(0, "سلام"))
        OcrReadingSelector.select(listOf(hallucinated), "ar").shouldBeEmpty()
    }

    @Test
    fun `unsupported Cyrillic output from Latin recogniser is discarded for PP OCR recovery`() {
        val hallucinated = ScriptReading(Script.LATIN, block(0, "Привет"))
        OcrReadingSelector.select(listOf(hallucinated), "ru").shouldBeEmpty()
    }

    @Test
    fun `valid Latin and CJK readings remain available`() {
        val latin = block(0, "Hello")
        val japanese = block(100, "こんにちは")
        val result = OcrReadingSelector.select(
            listOf(
                ScriptReading(Script.LATIN, latin),
                ScriptReading(Script.JAPANESE, japanese),
            ),
            TranslationLanguages.AUTO,
        )
        assertEquals(setOf("Hello", "こんにちは"), result.map { it.text }.toSet())
    }

    private fun List<TextBlock>.shouldBeEmpty() {
        assertEquals(emptyList<TextBlock>(), this)
    }
}
