package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class OcrCoordinateTransformTest {

    @Test
    fun `enlarged crop maps back to its exact page offset`() {
        val transform = OcrCoordinateTransform.cropToOriginalPage(3f, left = 120, top = 240)

        transform.sourceSpace shouldBe OcrCoordinateSpace.REGION_CROP
        transform.targetSpace shouldBe OcrCoordinateSpace.ORIGINAL_PAGE
        transform.mapPoint(30f, 60f) shouldBe (130f to 260f)
        transform.mapBounds(30, 60, 90, 120).toList() shouldBe listOf(130, 260, 150, 280)
    }

    @Test
    fun `non uniform resize maps corners and line slope independently`() {
        val transform = OcrCoordinateTransform.resizedPageToOriginal(2f, 1f)

        transform.mapPoint(10f, 20f) shouldBe (20f to 20f)
        transform.mapAngle(20f) shouldBe (10.31f plusOrMinus 0.02f)
    }

    @Test
    fun `affine rotation transforms all four rectangle corners`() {
        val radians = Math.toRadians(15.0)
        val transform = OcrCoordinateTransform(
            sourceSpace = OcrCoordinateSpace.REGION_CROP,
            targetSpace = OcrCoordinateSpace.ORIGINAL_PAGE,
            a = kotlin.math.cos(radians),
            b = kotlin.math.sin(radians),
            c = -kotlin.math.sin(radians),
            d = kotlin.math.cos(radians),
        )

        transform.mapAngle(10f) shouldBe (25f plusOrMinus 0.01f)
        transform.mapBounds(0, 0, 100, 20).toList() shouldBe listOf(-6, 0, 97, 46)
    }

    @Test
    fun `composed transform round trips through inverse`() {
        val first = OcrCoordinateTransform.scaleTranslate(
            OcrCoordinateSpace.REGION_CROP,
            OcrCoordinateSpace.RESIZED_PAGE,
            scaleX = 0.5f,
            scaleY = 0.25f,
            translateX = 12f,
            translateY = 8f,
        )
        val second = OcrCoordinateTransform.resizedPageToOriginal(2f, 4f)
        val composed = first.then(second)
        val source = 50f to 80f
        val mapped = composed.mapPoint(source.first, source.second)
        val restored = composed.inverse().mapPoint(mapped.first, mapped.second)

        composed.sourceSpace shouldBe OcrCoordinateSpace.REGION_CROP
        composed.targetSpace shouldBe OcrCoordinateSpace.ORIGINAL_PAGE
        restored.first shouldBe (source.first plusOrMinus 0.001f)
        restored.second shouldBe (source.second plusOrMinus 0.001f)
    }
}
