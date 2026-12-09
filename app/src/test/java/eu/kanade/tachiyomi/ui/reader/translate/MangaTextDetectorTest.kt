package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MangaTextDetectorTest {

    @Test
    fun `skips supplemental region OCR when primary pass is dense and confident`() {
        val blocks = (0 until 24).map { index ->
            TextBlock(Rect(10, index * 30, 200, index * 30 + 24), "Recognised sentence $index", confidence = 0.94f)
        }
        shouldRunSupplementalMangaOcr(blocks) shouldBe false
    }

    @Test
    fun `keeps supplemental region OCR for sparse pages`() {
        val blocks = (0 until 5).map { index ->
            TextBlock(Rect(10, index * 30, 200, index * 30 + 24), "Line $index", confidence = 0.96f)
        }
        shouldRunSupplementalMangaOcr(blocks) shouldBe true
    }

    @Test
    fun `keeps supplemental region OCR when confidence is weak`() {
        val blocks = (0 until 20).map { index ->
            TextBlock(Rect(10, index * 30, 200, index * 30 + 24), "Line $index", confidence = 0.60f)
        }
        shouldRunSupplementalMangaOcr(blocks) shouldBe true
    }

    @Test
    fun `keeps supplemental region OCR when confidence metadata is missing`() {
        val blocks = (0 until 20).map { index ->
            TextBlock(Rect(10, index * 30, 200, index * 30 + 24), "Line $index")
        }
        shouldRunSupplementalMangaOcr(blocks) shouldBe true
    }
}
