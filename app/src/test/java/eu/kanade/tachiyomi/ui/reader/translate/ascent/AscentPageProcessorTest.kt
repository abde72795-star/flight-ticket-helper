package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.junit.jupiter.RobolectricExtension
import java.io.ByteArrayOutputStream

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AscentPageProcessorTest {

    @Test
    fun testPngHeaderDimensionsAreReadWithoutFullBitmapDecode() {
        val dimensions = AscentImageDimensions.read(pngImage())
        dimensions?.width shouldBe 40
        dimensions?.height shouldBe 100
    }

    @Test
    fun testJpegDimensionsAreReadFromStartOfFrameMarker() {
        val jpegHeader = byteArrayOf(
            0xff.toByte(), 0xd8.toByte(),
            0xff.toByte(), 0xc0.toByte(),
            0x00, 0x11,
            0x08,
            0x00, 0x64,
            0x00, 0x28,
            0x03,
            0x01, 0x11, 0x00,
            0x02, 0x11, 0x00,
            0x03, 0x11, 0x00,
        )

        val dimensions = AscentImageDimensions.read(jpegHeader)
        dimensions?.width shouldBe 40
        dimensions?.height shouldBe 100
    }

    @Test
    fun testJpegNonSofSegmentAdvancesByLengthPlusTwoBeforeTheNextMarker() {
        val bytes = byteArrayOf(
            0xff.toByte(), 0xd8.toByte(),
            0xff.toByte(), 0xe0.toByte(),
            0x00, 0x04, 0x01, 0x02,
            0xff.toByte(), 0xc0.toByte(),
            0x00, 0x11,
            0x08, 0x00, 0x64, 0x00, 0x28,
            0x03, 0x01, 0x11, 0x00,
            0x02, 0x11, 0x00,
        )

        val dimensions = AscentImageDimensions.read(bytes)
        dimensions?.width shouldBe 40
        dimensions?.height shouldBe 100
    }

    @Test
    fun testJpegMarkerCursorRejectsArbitraryBytesInsteadOfSearchingAhead() {
        val bytes = byteArrayOf(
            0xff.toByte(), 0xd8.toByte(),
            0x00, 0x00,
            0xff.toByte(), 0xc0.toByte(),
            0x00, 0x11,
            0x08, 0x00, 0x64, 0x00, 0x28,
            0x03, 0x01, 0x11, 0x00,
            0x02, 0x11, 0x00,
        )

        AscentImageDimensions.read(bytes) shouldBe null
    }

    @Test
    fun testJpegRepeatedMarkerFillBytesKeepTheLastPrefixAsTheCursor() {
        val bytes = byteArrayOf(
            0xff.toByte(), 0xd8.toByte(),
            0xff.toByte(), 0xff.toByte(), 0xc0.toByte(),
            0x00, 0x11,
            0x08, 0x00, 0x64, 0x00, 0x28,
            0x03, 0x01, 0x11, 0x00,
            0x02, 0x11, 0x00,
        )

        val dimensions = AscentImageDimensions.read(bytes)
        dimensions?.width shouldBe 40
        dimensions?.height shouldBe 100
    }

    @Test
    fun testJpegStopsAtRepeatedSoiMarkerLikeTheSourceParser() {
        val bytes = byteArrayOf(
            0xff.toByte(), 0xd8.toByte(),
            0xff.toByte(), 0xd8.toByte(),
            0x00, 0x02,
            0xff.toByte(), 0x00,
            0xff.toByte(), 0xc0.toByte(),
            0x00, 0x11,
            0x08, 0x00, 0x64, 0x00, 0x28,
            0x03, 0x01, 0x11, 0x00,
            0x02, 0x11, 0x00,
        )

        AscentImageDimensions.read(bytes) shouldBe null
    }

    @Test
    fun testJpegRejectsShortSofSegment() {
        val bytes = byteArrayOf(
            0xff.toByte(), 0xd8.toByte(),
            0xff.toByte(), 0xc0.toByte(),
            0x00, 0x06,
            0x08, 0x00, 0x64, 0x00, 0x28,
        )

        AscentImageDimensions.read(bytes) shouldBe null
    }

    @Test
    fun testInvalidAndTruncatedHeadersReturnNull() {
        AscentImageDimensions.read(byteArrayOf(1, 2, 3)) shouldBe null
        AscentImageDimensions.read(ByteArray(32)) shouldBe null
    }


    @Test
    fun testWebpLossyVp8DimensionsMatchOriginalNnjParser() {
        val bytes = webpHeader("VP8 ").apply {
            this[23] = 0x9d.toByte()
            this[24] = 0x01
            this[25] = 0x2a
            this[26] = 0x80.toByte()
            this[27] = 0x02
            this[28] = 0xe0.toByte()
            this[29] = 0x01
        }

        val dimensions = AscentImageDimensions.read(bytes)
        dimensions?.width shouldBe 640
        dimensions?.height shouldBe 480
    }

    @Test
    fun testWebpLosslessVp8lPackedDimensionsMatchOriginalNnjParser() {
        val bytes = webpHeader("VP8L").apply {
            this[20] = 0x2f
            this[21] = 0x34
            this[22] = 0xa5.toByte()
            this[23] = 0x12
            this[24] = 0x03
        }

        val dimensions = AscentImageDimensions.read(bytes)
        dimensions?.width shouldBe 9_525
        dimensions?.height shouldBe 3_147
    }

    @Test
    fun testWebpExtendedVp8xCanvasDimensionsMatchOriginalNnjParser() {
        val bytes = webpHeader("VP8X").apply {
            // VP8X stores each canvas dimension minus one as a 24-bit little-endian value.
            this[24] = 0x7f
            this[25] = 0x02
            this[26] = 0x00
            this[27] = 0xdf.toByte()
            this[28] = 0x01
            this[29] = 0x00
        }

        val dimensions = AscentImageDimensions.read(bytes)
        dimensions?.width shouldBe 640
        dimensions?.height shouldBe 480
    }

    @Test
    fun testUnknownAndTruncatedWebpChunkFallsBackWithoutInventedDimensions() {
        AscentImageDimensions.read(webpHeader("VP8?")) shouldBe null
        AscentImageDimensions.read(webpHeader("VP8 ").copyOf(29)) shouldBe null
    }

    private fun webpHeader(chunk: String): ByteArray = ByteArray(30).apply {
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(this, 0)
        "WEBP".toByteArray(Charsets.US_ASCII).copyInto(this, 8)
        chunk.toByteArray(Charsets.US_ASCII).copyInto(this, 12)
    }

    @Test
    fun testLayoutUsesOriginalSliceCountAndKeys() {
        val processor = AscentPageProcessor(
            encodedImage = pngImage(),
            pageKey = "chapter:page",
        )

        val layout = requireNotNull(processor.layout())
        layout.width shouldBe 40
        layout.height shouldBe 100
        layout.slices.size shouldBe 1
        layout.slices.single().top shouldBe 0
        layout.slices.single().bottom shouldBe 100
        layout.slices.single().key shouldBe "chapter:page"
        processor.close()
    }

    @Test
    fun testTallPageSlicesDecodeAndCompositeAtOriginalVerticalOffsets() {
        val image = solidPage(width = 20, height = 101)
        val processor = AscentPageProcessor(image, "long-page")
        val layout = requireNotNull(processor.layout())

        layout.slices.size shouldBe 3
        val destination = Bitmap.createBitmap(20, 101, Bitmap.Config.ARGB_8888)
        layout.slices.forEach { slice ->
            val bitmap = requireNotNull(processor.decodeSlice(slice))
            processor.drawSlice(destination, slice, bitmap) shouldBe true
            bitmap.recycle()
        }

        destination.getPixel(0, 0) shouldBe Color.rgb(0, 80, 140)
        destination.getPixel(0, 100) shouldBe Color.rgb(100, 80, 140)
        destination.recycle()
        processor.close()
    }


    @Test
    fun testPreviewSliceUsesOriginalP4pRegionDecoderAtSampleSize32() {
        val processor = AscentPageProcessor(
            encodedImage = solidPage(width = 640, height = 320),
            pageKey = "preview-page",
        )
        val slice = requireNotNull(processor.layout()).slices.single()
        val preview = requireNotNull(processor.decodePreviewSlice(slice, sampleSize = 32))

        preview.width shouldBe 20
        preview.height shouldBe 10

        preview.recycle()
        processor.close()
    }

    @Test
    fun testRejectsDecodedSlicesWithMismatchedDimensions() {
        val processor = AscentPageProcessor(solidPage(20, 30), "page")
        val destination = Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888)
        val slice = AscentSliceGeometry.slice(20, 30, "page", 0, 1)
        val wrong = Bitmap.createBitmap(10, 30, Bitmap.Config.ARGB_8888)

        processor.drawSlice(destination, slice, wrong) shouldBe false

        wrong.recycle()
        destination.recycle()
        processor.close()
    }

    private fun pngImage(): ByteArray = solidPage(width = 40, height = 100)

    private fun solidPage(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                bitmap.setPixel(x, y, Color.rgb(y.coerceAtMost(255), 80, 140))
            }
        }
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }
}
