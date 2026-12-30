package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Color
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentCsbRenderStyleTest {

    @Test
    fun testLetteringPreferenceAcceptsOnlyExactSevenCharacterRgbHex() {
        AscentCsbRenderStyle.parseLetteringColor("#12aBcD") shouldBe Color.rgb(18, 171, 205)
        AscentCsbRenderStyle.parseLetteringColor("12aBcD") shouldBe null
        AscentCsbRenderStyle.parseLetteringColor("#12abcz") shouldBe null
        AscentCsbRenderStyle.parseLetteringColor("#fff") shouldBe null
        AscentCsbRenderStyle.parseLetteringColor(null) shouldBe null
    }

    @Test
    fun testContrastOutlineUsesLinearSrgbLuminanceThreshold() {
        AscentCsbRenderStyle.contrastingOutlineColor(Color.WHITE) shouldBe Color.BLACK
        AscentCsbRenderStyle.contrastingOutlineColor(Color.BLACK) shouldBe Color.WHITE
        AscentCsbRenderStyle.contrastingOutlineColor(Color.rgb(128, 128, 128)) shouldBe Color.BLACK
        AscentCsbRenderStyle.contrastingOutlineColor(Color.rgb(80, 80, 80)) shouldBe Color.WHITE
    }

    @Test
    fun testPreferenceOverrideUsesContrastEvenForArtOrSmallRegions() {
        AscentCsbRenderStyle.colors(
            sourceFillColor = Color.WHITE,
            preferenceHex = "#000000",
            sourceArtOutline = Color.RED,
            sourceSmallOutline = Color.GREEN,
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
        AscentCsbRenderStyle.preferredMaximumTextSize(20f, isVertical = false, scale = 1f) shouldBe 28f
        AscentCsbRenderStyle.preferredMaximumTextSize(20f, isVertical = true, scale = 1f) shouldBe 18f
        AscentCsbRenderStyle.preferredMaximumTextSize(8f, isVertical = false, scale = 1f) shouldBe 13f
    }

    @Test
    fun testSourceWidthAndStrokeWidthThresholds() {
        AscentCsbRenderStyle.isTooNarrow(widthPx = 44.9f, textSizePx = 10f) shouldBe true
        AscentCsbRenderStyle.isTooNarrow(widthPx = 45f, textSizePx = 10f) shouldBe false

        AscentCsbRenderStyle.outlineWidthPx(20f, isArt = true, isSmall = false) shouldBe 4.4f
        AscentCsbRenderStyle.outlineWidthPx(20f, isArt = false, isSmall = true) shouldBe 3.2f
        AscentCsbRenderStyle.outlineWidthPx(20f, isArt = false, isSmall = false) shouldBe 2f
    }

    @Test
    fun testWidestLineWidthIgnoresNegativeWidths() {
        AscentCsbRenderStyle.widestLineWidth(listOf(-3f, 12f, 18f, 4f)) shouldBe 18f
        AscentCsbRenderStyle.widestLineWidth(emptyList()) shouldBe 0f
    }
}
