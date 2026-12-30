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
        AscentCsbRenderStyle.contrastingOutlineColor(0xff000000.toInt()) shouldBe 0xffffffff.toInt()
        AscentCsbRenderStyle.contrastingOutlineColor(0xff808080.toInt()) shouldBe 0xff000000.toInt()
        AscentCsbRenderStyle.contrastingOutlineColor(0xff505050.toInt()) shouldBe 0xffffffff.toInt()
    }

    @Test
    fun testPreferenceOverrideUsesContrastEvenForArtOrSmallRegions() {
        AscentCsbRenderStyle.colors(
            sourceFillColor = 0xffffffff.toInt(),
            preferenceHex = "#000000",
            sourceArtOutline = 0xffff0000.toInt(),
            sourceSmallOutline = 0xff00ff00.toInt(),
            isArt = true,
            isSmall = true,
        ) shouldBe AscentCsbRenderStyle.Colors(
            fill = 0xff000000.toInt(),
            outline = 0xffffffff.toInt(),
            hasPreferenceOverride = true,
        )
    }

    @Test
    fun testFallbackOutlinePreservesArtAndSmallSourceColors() {
        AscentCsbRenderStyle.colors(
            sourceFillColor = 0xffffffff.toInt(),
            preferenceHex = null,
            sourceArtOutline = 0xffff0000.toInt(),
            sourceSmallOutline = 0xff00ff00.toInt(),
            isArt = true,
            isSmall = false,
        ).outline shouldBe 0xffff0000.toInt()

        AscentCsbRenderStyle.colors(
            sourceFillColor = 0xffffffff.toInt(),
            preferenceHex = null,
            sourceArtOutline = 0xffff0000.toInt(),
            sourceSmallOutline = 0xff00ff00.toInt(),
            isArt = false,
            isSmall = true,
        ).outline shouldBe 0xff00ff00.toInt()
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

        (abs(AscentCsbRenderStyle.outlineWidthPx(20f, isArt = true, isSmall = false) - 4.4f) < 0.0001f) shouldBe true
        (abs(AscentCsbRenderStyle.outlineWidthPx(20f, isArt = false, isSmall = true) - 3.2f) < 0.0001f) shouldBe true
        AscentCsbRenderStyle.outlineWidthPx(20f, isArt = false, isSmall = false) shouldBe 2f
    }

    @Test
    fun testWidestLineWidthIgnoresNegativeWidths() {
        AscentCsbRenderStyle.widestLineWidth(listOf(-3f, 12f, 18f, 4f)) shouldBe 18f
        AscentCsbRenderStyle.widestLineWidth(emptyList()) shouldBe 0f
    }
    @Test
    fun testSourceBinaryFitSearchFindsLargestFeasibleSizeInNineSteps() {
        val size = AscentCsbRenderStyle.largestFittingTextSize(
            minimumTextSizePx = 10f,
            maximumTextSizePx = 20f,
        ) { it <= 15f }

        size shouldBe 15f
    }

    @Test
    fun testSourceBinaryFitSearchReturnsNullWhenNoCandidateFits() {
        AscentCsbRenderStyle.largestFittingTextSize(
            minimumTextSizePx = 10f,
            maximumTextSizePx = 20f,
        ) { false } shouldBe null
    }

    @Test
    fun testSourceBinaryFitSearchRejectsMaximumBelowMinimum() {
        AscentCsbRenderStyle.largestFittingTextSize(
            minimumTextSizePx = 10f,
            maximumTextSizePx = 9f,
        ) { true } shouldBe null
    }

}
