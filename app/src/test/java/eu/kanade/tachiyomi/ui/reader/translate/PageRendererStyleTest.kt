package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.abs

class PageRendererStyleTest {
    @Test
    fun `Arabic weight is capped to avoid uneven synthetic bolding`() {
        PageRenderer.effectiveFontWeight("مرحبا", 900) shouldBe 600
        PageRenderer.effectiveFontWeight("مرحبا", 450) shouldBe 450
        PageRenderer.effectiveFontWeight("Hello", 900) shouldBe 900
    }

    @Test
    fun `Arabic and Latin outlines respect their per-script width limits`() {
        // Arabic caps the configured ratio at 0.05 to keep joins and counters open.
        (abs(PageRenderer.effectiveStrokeWidth("مرحبا", 20f, 0.11f) - 1.0f) < 0.001f) shouldBe true
        // Very small configured widths still retain the 0.55 px minimum for legibility.
        PageRenderer.effectiveStrokeWidth("مرحبا", 20f, 0.01f) shouldBe 0.55f
        // Latin caps the ratio at 0.055; the renderer's default is 0.055f.
        (abs(PageRenderer.effectiveStrokeWidth("Hello", 20f, 0.11f) - 1.1f) < 0.001f) shouldBe true
    }

    @Test
    fun `ink sampling uses solid glyph interior and ignores contrasting outline`() {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            // A dark outline surrounds a blue fill. The extracted colour must come from the fill.
            for (y in 8 until 24) for (x in 8 until 24) {
                val border = x < 10 || x >= 22 || y < 10 || y >= 22
                bitmap.setPixel(x, y, if (border) Color.BLACK else Color.rgb(30, 90, 210))
            }

            PageRenderer.sampleInk(bitmap, Rect(4, 4, 28, 28), Color.WHITE)?.color shouldBe Color.rgb(30, 90, 210)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `page uses one text size and keeps real titles large`() {
        val common = PageRenderer.commonTextSize(listOf(10f, 30f, 32f, 90f, 28f), pageWidth = 800)
        common shouldBe 30f
        PageRenderer.unifiedTextSize(10f, common) shouldBe 30f
        PageRenderer.unifiedTextSize(40f, common) shouldBe 30f
        PageRenderer.unifiedTextSize(90f, common) shouldBe 90f
        PageRenderer.commonTextSize(listOf(10f), pageWidth = 1000) shouldBe 1000 * 0.024f
    }
}

// KMK -->
class PageRendererAreaTest {

    @Test
    fun `two texts sharing a bubble get separate areas`() {
        val bubble = PageRenderer.Area(0, 0, 200, 300)
        val sources = listOf(PageRenderer.Area(40, 20, 160, 80), PageRenderer.Area(40, 200, 160, 260))

        val result = PageRenderer.separateAreas(listOf(bubble, bubble), sources)

        result[0].overlaps(result[1]) shouldBe false
        result[0].bottom shouldBe 140
        result[1].top shouldBe 140
    }
}
// KMK <--
