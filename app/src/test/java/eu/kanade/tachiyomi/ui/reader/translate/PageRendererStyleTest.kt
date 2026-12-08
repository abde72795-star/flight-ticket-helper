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
        // Arabic caps the configured ratio at 0.05 to keep joins and counters open.
        (abs(PageRenderer.effectiveStrokeWidth("مرحبا", 20f, 0.11f) - 1.0f) < 0.001f) shouldBe true
        // Very small configured widths still retain the 0.55 px minimum for legibility.
        PageRenderer.effectiveStrokeWidth("مرحبا", 20f, 0.01f) shouldBe 0.55f
        // Latin caps the ratio at 0.055; the renderer's default is 0.055f.
        (abs(PageRenderer.effectiveStrokeWidth("Hello", 20f, 0.11f) - 1.1f) < 0.001f) shouldBe true
    }

    @Test
    fun `ink sampling uses solid glyph interior and ignores contrasting outline`() {
        // Pure ARGB pixel buffer: no Android Bitmap calls in a host-JVM unit test.
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val blue = 0xFF1E5AD2.toInt()
        val pixels = IntArray(24 * 24) { white }
        // A dark outline surrounds a blue fill. The extracted colour must come from the fill.
        for (y in 4 until 20) for (x in 4 until 20) {
            val border = x < 6 || x >= 18 || y < 6 || y >= 18
            pixels[y * 24 + x] = if (border) black else blue
        }

        PageRenderer.sampleInkPixels(pixels, 24, 24, white) shouldBe blue
    }


    @Test
    fun `text angle normalisation keeps diagonal lines and ignores vertical columns`() {
        TextEraser.normaliseRotation(-17f, 120f, 28f) shouldBe -17f
        TextEraser.normaliseRotation(-73f, 24f, 120f) shouldBe 17f
        TextEraser.normaliseRotation(-90f, 24f, 120f) shouldBe 0f
        TextEraser.normaliseRotation(Float.NaN, 120f, 28f) shouldBe 0f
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
