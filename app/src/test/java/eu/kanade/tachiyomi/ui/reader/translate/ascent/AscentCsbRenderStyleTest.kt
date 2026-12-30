package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.abs

class AscentCsbRenderStyleTest {

    @Test
    fun testLetteringPreferenceAcceptsOnlyExactSevenCharacterRgbHex() {
        AscentCsbRenderStyle.parseLetteringColor("#12aBcD") shouldBe 0xff12abcd.toInt()
        AscentCsbRenderStyle.parseLetteringColor("12aBcD") shouldBe null
        AscentCsbRenderStyle.parseLetteringColor("#12abcz") shouldBe null
        AscentCsbRenderStyle.parseLetteringColor("#fff") shouldBe null
        AscentCsbRenderStyle.parseLetteringColor(null) shouldBe null
    }

    @Test
    fun testContrastOutlineUsesLinearSrgbLuminanceThreshold() {
        AscentCsbRenderStyle.contrastingOutlineColor(0xffffffff.toInt()) shouldBe 0xff000000.toInt()
        AscentCsbRenderStyle.contrastingOutlineColor(Color.BLACK) shouldBe Color.WHITE
        AscentCsbRenderStyle.contrastingOutlineColor(0xff808080.toInt()) shouldBe Color.BLACK
        AscentCsbRenderStyle.contrastingOutlineColor(0xff505050.toInt()) shouldBe Color.WHITE
    }

    @Test
    fun testPreferenceOverrideUsesContrastEvenForArtOrSmallRegions() {
        AscentCsbRenderStyle.colors(
            sourceFillColor = Color.WHITE,
            preferenceHex = "#000000",
            sourceArtOutline = 0xffff0000.toInt(),
            sourceSmallOutline = 0xff00ff00.toInt(),
            isArt = true,
            isSmall = true,
        ) shouldBe AscentCsbRenderStyle.Colors(
            fill = Color.BLACK,
            outline = Color.WHITE,
            hasPreferenceOverride = true,
        )
    }

    @Test
    fun testFallbackOutlinePreservesArtAndSmallSourceColors() {
        AscentCsbRenderStyle.colors(
            sourceFillColor = Color.WHITE,
            preferenceHex = null,
            sourceArtOutline = Color.RED,
            sourceSmallOutline = Color.GREEN,
            isArt = true,
            isSmall = false,
        ).outline shouldBe Color.RED

        AscentCsbRenderStyle.colors(
            sourceFillColor = Color.WHITE,
            preferenceHex = null,
            sourceArtOutline = Color.RED,
            sourceSmallOutline = Color.GREEN,
            isArt = false,
            isSmall = true,
        ).outline shouldBe Color.GREEN
    }

    @Test
    fun testPreferredFontMaximumUsesSourceVerticalScaleFormula() {
        AscentCsbRenderStyle.preferredMaximumTextSize(20f, isVertical = false, scale = 1f) shouldBe 20f
        AscentCsbRenderStyle.preferredMaximumTextSize(20f, isVertical = true, scale = 1f) shouldBe 18f
        AscentCsbRenderStyle.preferredMaximumTextSize(8f, isVertical = false, scale = 1f) shouldBe 13f
    }

    @Test
    fun testSourceWidthAndStrokeWidthThresholds() {
        AscentCsbRenderStyle.isTooNarrow(widthPx = 44.9f, textSizePx = 10f) shouldBe true
        AscentCsbRenderStyle.isTooNarrow(widthPx = 45f, textSizePx = 10f) shouldBe false

        abs(AscentCsbRenderStyle.outlineWidthPx(20f, isArt = true, isSmall = false) - 4.4f) < 0.0001f shouldBe true
        abs(AscentCsbRenderStyle.outlineWidthPx(20f, isArt = false, isSmall = true) - 3.2f) < 0.0001f shouldBe true
        AscentCsbRenderStyle.outlineWidthPx(20f, isArt = false, isSmall = false) shouldBe 2f
    }

    @Test
    fun testWidestLineWidthIgnoresNegativeWidths() {
        AscentCsbRenderStyle.widestLineWidth(listOf(-3f, 12f, 18f, 4f)) shouldBe 18f
        AscentCsbRenderStyle.widestLineWidth(emptyList()) shouldBe 0f
    }
}
