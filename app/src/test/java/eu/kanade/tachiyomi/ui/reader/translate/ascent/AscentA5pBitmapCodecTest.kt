package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.BitmapFactory
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.junit.jupiter.RobolectricExtension
import java.io.ByteArrayOutputStream

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AscentA5pBitmapCodecTest {

    @Test
    fun mutableDecoderUsesArgb8888AndKeepsTheDecodedBitmapMutable() {
        val decoded = AscentA5pBitmapCodec.decodeMutableArgb8888(pngImage())
        requireNotNull(decoded).let { bitmap ->
            bitmap.config shouldBe Bitmap.Config.ARGB_8888
            bitmap.isMutable shouldBe true
            bitmap.width shouldBe 24
            bitmap.height shouldBe 37
            bitmap.recycle()
        }
    }

    @Test
    fun mutableDecoderReturnsNullForInvalidData() {
        AscentA5pBitmapCodec.decodeMutableArgb8888(byteArrayOf(1, 2, 3, 4)) shouldBe null
    }

    @Test
    fun jpegEncoderUsesTheSourceQualityAndProducesAnImage() {
        val bitmap = Bitmap.createBitmap(24, 37, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(110, 80, 140))

        val encoded = AscentA5pBitmapCodec.encodeJpeg92(bitmap)
        encoded[0].toInt() and 0xff shouldBe 0xff
        encoded[1].toInt() and 0xff shouldBe 0xd8

        val decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)
        requireNotNull(decoded).let {
            it.width shouldBe 24
            it.height shouldBe 37
            it.recycle()
        }
        bitmap.recycle()
    }

    private fun pngImage(): ByteArray {
        val bitmap = Bitmap.createBitmap(24, 37, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(110, 80, 140))
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }
}
