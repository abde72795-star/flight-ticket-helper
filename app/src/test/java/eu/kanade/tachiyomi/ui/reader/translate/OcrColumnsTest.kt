package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
// KMK -->
@Config(sdk = [34], application = android.app.Application::class)
// KMK <--
class OcrColumnsTest {

    @Test
    fun `adjacent Chinese columns are read right to left`() {
        val left = TextBlock(Rect(100, 50, 140, 250), "我们回家")
        val right = TextBlock(Rect(150, 50, 190, 250), "今天晚上")

        val lines = PaddleOcrMath.mergeLines(listOf(left, right), joinStacked = true)
        val merged = PaddleOcrMath.mergeVerticalColumns(lines)

        merged.map { it.text } shouldBe listOf("今天晚上我们回家")
    }

    @Test
    fun `doubtful Hangul noise does not replace a better Chinese reading`() {
        val chinese = ScriptReading(Script.CHINESE, TextBlock(Rect(10, 10, 50, 200), "最終發見", confidence = 0.6f))
        val noise = ScriptReading(Script.KOREAN, TextBlock(Rect(10, 10, 50, 200), "케꽃급", confidence = 0.12f))

        OcrReadingSelector.select(listOf(noise, chinese), "ko").map { it.text } shouldBe listOf("最終發見")
    }

    @Test
    fun `only one reading of a place survives`() {
        val korean = ScriptReading(Script.KOREAN, TextBlock(Rect(10, 10, 200, 50), "안녕하세요", confidence = 0.7f))
        val noise = ScriptReading(Script.LATIN, TextBlock(Rect(12, 11, 198, 49), "OHSMIQ", confidence = 0.8f))

        OcrReadingSelector.select(listOf(noise, korean), "auto").map { it.text } shouldBe listOf("안녕하세요")
    }
}
// KMK <--
