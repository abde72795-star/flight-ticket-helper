package eu.kanade.tachiyomi.ui.reader.translate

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
        // Arabic caps the doubled ratio at 0.11: only half of the stroke shows, so this is about 1 px per 20 px.
        (abs(PageRenderer.effectiveStrokeWidth("مرحبا", 40f, 0.11f) - 4.4f) < 0.001f) shouldBe true
        // Very small configured widths keep a minimum that is still visible.
        PageRenderer.effectiveStrokeWidth("مرحبا", 20f, 0.01f) shouldBe 1.6f
        // Latin caps the ratio at 0.14; the renderer's default 0.055 gives 0.132.
        (abs(PageRenderer.effectiveStrokeWidth("Hello", 40f, 0.11f) - 5.6f) < 0.001f) shouldBe true
        (abs(PageRenderer.effectiveStrokeWidth("Hello", 40f, 0.055f) - 5.28f) < 0.001f) shouldBe true
        // Arabic stays narrower than Latin at the same size.
        (PageRenderer.effectiveStrokeWidth("مرحبا", 30f, 0.055f) < PageRenderer.effectiveStrokeWidth("Hello", 30f, 0.055f)) shouldBe true
    }

    @Test
    fun `ink sampling uses solid glyph interior and ignores contrasting outline`() {
        // Pure ARGB pixel buffer: no Android Bitmap calls in a host-JVM unit test.
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val blue = 0xFF1E5AD2.toInt()
        val pixels = IntArray(24 * 24) { white }
        // A dark outline surrounds a blue fill. The extracted colour must come from the fill.
        for (y in 4 until 20) {
            for (x in 4 until 20) {
                val border = x < 6 || x >= 18 || y < 6 || y >= 18
                pixels[y * 24 + x] = if (border) black else blue
            }
        }

        PageRenderer.sampleInkPixels(pixels, 24, 24, white) shouldBe blue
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
