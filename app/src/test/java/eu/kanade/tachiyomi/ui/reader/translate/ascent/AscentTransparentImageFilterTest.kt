package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Color
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AscentTransparentImageFilterTest {

    @Test
    fun jpegAndLossyWebpCannotTriggerTheTransparencyPath() {
        AscentTransparentImageFilter.encodedFormatMayCarryTransparency(jpegHeader()) shouldBe false
        AscentTransparentImageFilter.encodedFormatMayCarryTransparency(webp("VP8 ", ByteArray(0))) shouldBe false
    }

    @Test
    fun pngAlphaColorTypesAndTrnsChunkAreDetected() {
        AscentTransparentImageFilter.encodedFormatMayCarryTransparency(pngHeader(colorType = 6)) shouldBe true
        AscentTransparentImageFilter.encodedFormatMayCarryTransparency(pngHeader(colorType = 4)) shouldBe true
        AscentTransparentImageFilter.encodedFormatMayCarryTransparency(pngWithTrns()) shouldBe true
        AscentTransparentImageFilter.encodedFormatMayCarryTransparency(pngHeader(colorType = 2)) shouldBe false
    }

    @Test
    fun webpLosslessAndExtendedAlphaFlagsAreReadFromTheirSourceOffsets() {
        AscentTransparentImageFilter.encodedFormatMayCarryTransparency(
            webp("VP8L", ByteArray(13).apply { this[8] = 0x10 }),
        ) shouldBe true
        AscentTransparentImageFilter.encodedFormatMayCarryTransparency(
            webp("VP8X", ByteArray(9).apply { this[4] = 0x10 }),
        ) shouldBe true
        AscentTransparentImageFilter.encodedFormatMayCarryTransparency(
            webp("VP8L", ByteArray(13)),
        ) shouldBe false
    }

    @Test
    fun alphaSamplingRequiresEightSamplesAndAtLeastOnePercent() {
        val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            for (index in 0 until 8) {
                bitmap.setPixel((index % 4) * 4, (index / 4) * 4, Color.TRANSPARENT)
            }
            AscentTransparentImageFilter.hasSignificantAlpha(bitmap) shouldBe true

            bitmap.eraseColor(Color.WHITE)
            for (index in 0 until 7) {
                bitmap.setPixel((index % 4) * 4, (index / 4) * 4, Color.TRANSPARENT)
            }
            AscentTransparentImageFilter.hasSignificantAlpha(bitmap) shouldBe false
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun alphaPixelsDoNotTriggerTheCombinedFilterForJpeg() {
        val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.TRANSPARENT)
            AscentTransparentImageFilter.shouldSkip(jpegHeader(), bitmap) shouldBe false
        } finally {
            bitmap.recycle()
        }
    }

    private fun jpegHeader() = byteArrayOf(
        0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(),
        0x00, 0x10, 0x4a, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01,
    )

    private fun pngHeader(colorType: Int): ByteArray = pngChunks(
        colorType = colorType,
        trailingChunk = "IEND",
        trailingData = byteArrayOf(),
    )

    private fun pngWithTrns(): ByteArray = pngChunks(
        colorType = 2,
        trailingChunk = "tRNS",
        trailingData = byteArrayOf(0),
    )

    private fun pngChunks(
        colorType: Int,
        trailingChunk: String,
        trailingData: ByteArray,
    ): ByteArray {
        val headerChunk = ByteArray(25)
        headerChunk[3] = 13
        "IHDR".toByteArray().copyInto(headerChunk, 4)
        headerChunk[8 + 3] = 1 // width = 1
        headerChunk[12 + 3] = 1 // height = 1
        headerChunk[16] = 8 // bit depth
        headerChunk[17] = colorType.toByte()
        val trailingChunkBytes = ByteArray(12 + trailingData.size)
        val length = trailingData.size
        trailingChunkBytes[3] = length.toByte()
        trailingChunk.toByteArray().copyInto(trailingChunkBytes, 4)
        trailingData.copyInto(trailingChunkBytes, 8)

        return byteArrayOf(
            0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
        ) + headerChunk + trailingChunkBytes
    }

    private fun webp(chunk: String, payload: ByteArray): ByteArray {
        val bytes = ByteArray(30)
        "RIFF".toByteArray().copyInto(bytes, 0)
        "WEBP".toByteArray().copyInto(bytes, 8)
        chunk.toByteArray().copyInto(bytes, 12)
        payload.copyInto(bytes, 16, endIndex = minOf(payload.size, bytes.size - 16))
        return bytes
    }
}
