package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AscentDetectorTensorPreprocessorTest {

    @Test
    fun testC2kRegionPreservesSourceFields() {
        val pixels = intArrayOf(0xff010203.toInt(), 0xff040506.toInt())
        val quad = doubleArrayOf(0.0, 0.0, 2.0, 0.0, 2.0, 1.0, 0.0, 1.0)
        val region = AscentOcrRegion(pixels, 2, 1, quad, true)

        region.pixels.contentEquals(pixels) shouldBe true
        region.width shouldBe 2
        region.height shouldBe 1
        region.quadrilateral.contentEquals(quad) shouldBe true
        region.alreadyRotated shouldBe true
    }

    @Test
    fun testD2kAxisUsesHalfPixelCentersAndClampedEdges() {
        val axis = AscentBilinearAxis(outputSize = 4, inputSize = 2)

        axis.lowerIndices.toList() shouldBe listOf(0, 0, 0, 1)
        axis.upperIndices.toList() shouldBe listOf(1, 1, 1, 1)
        axis.upperWeights.toList() shouldBe listOf(0f, 0.25f, 0.75f, 0f)
    }

    @Test
    fun testD2kDownscaleMapsOutputCentersIntoInputGrid() {
        val axis = AscentBilinearAxis(outputSize = 2, inputSize = 4)

        axis.lowerIndices.toList() shouldBe listOf(0, 2)
        axis.upperIndices.toList() shouldBe listOf(1, 3)
        axis.upperWeights.toList() shouldBe listOf(0.5f, 0.5f)
    }

    @Test
    fun testE2kNormalizationConstantsAndChannelOrderMatchSource() {
        AscentOcrTensorFormat.means.toList() shouldBe listOf(0.485f, 0.456f, 0.406f)
        AscentOcrTensorFormat.standardDeviations.toList() shouldBe listOf(0.229f, 0.224f, 0.225f)
        AscentOcrTensorFormat.channelBitOffsets.toList() shouldBe listOf(0, 8, 16)
        AscentOcrTensorFormat.normalizedValue(0, 255) shouldBe ((1f - 0.485f) / 0.229f)
    }

    @Test
    fun testEqualSizePreprocessingUsesSourceChannelLookupTables() {
        val region = AscentOcrRegion(
            pixels = intArrayOf(0xff112233.toInt()),
            width = 1,
            height = 1,
            quadrilateral = doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0),
            alreadyRotated = false,
        )

        val output = AscentDetectorTensorPreprocessor.toPlanarNchw(region, 1, 1)
        output.size shouldBe 3
        output[0] shouldBe AscentOcrTensorFormat.normalizedValue(0, 0x33)
        output[1] shouldBe AscentOcrTensorFormat.normalizedValue(1, 0x22)
        output[2] shouldBe AscentOcrTensorFormat.normalizedValue(2, 0x11)
    }

    @Test
    fun testResizedPreprocessingBilinearlyInterpolatesAllChannels() {
        val gray127 = 0xff7f7f7f.toInt()
        val gray129 = 0xff818181.toInt()
        val region = AscentOcrRegion(
            pixels = intArrayOf(gray127, gray129, gray127, gray129),
            width = 2,
            height = 2,
            quadrilateral = doubleArrayOf(0.0, 0.0, 2.0, 0.0, 2.0, 2.0, 0.0, 2.0),
            alreadyRotated = false,
        )

        val output = AscentDetectorTensorPreprocessor.toPlanarNchw(region, 1, 1)
        for (channel in 0 until 3) {
            output[channel] shouldBe AscentOcrTensorFormat.normalizedValue(channel, 128)
        }
    }

    @Test
    fun testE2kWriterPlacesPlanesAtIndependentOffsets() {
        val buffer = ByteBuffer.allocateDirect(3 * 4 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        AscentOcrTensorFormat.writePlanarRow(
            buffer = buffer,
            rowStart = 0,
            rowWidth = 2,
            planeStride = 4,
            plane0 = floatArrayOf(1f, 2f),
            plane1 = floatArrayOf(3f, 4f),
            plane2 = floatArrayOf(5f, 6f),
            rowIndex = 1,
        )

        buffer.get(2) shouldBe 1f
        buffer.get(3) shouldBe 2f
        buffer.get(6) shouldBe 3f
        buffer.get(7) shouldBe 4f
        buffer.get(10) shouldBe 5f
        buffer.get(11) shouldBe 6f
    }
}
