package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Color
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
class AscentRegionDecoderTest {

    @Test
    fun testDecodesTheRequestedRectangleWithoutChangingItsPixelCoordinates() {
        val decoder = AscentRegionDecoder(encodedPage())
        val region = decoder.decode(top = 5, bottom = 15, width = 20)

        region?.width shouldBe 20
        region?.height shouldBe 10
        region?.getPixel(0, 0) shouldBe Color.rgb(5, 40, 90)
        region?.getPixel(19, 9) shouldBe Color.rgb(14, 40, 90)

        region?.recycle()
        decoder.close()
    }

    @Test
    fun testReturnsNullWhenTheRequestExceedsTheSourceImageBounds() {
        val decoder = AscentRegionDecoder(encodedPage())

        decoder.decode(top = 25, bottom = 35, width = 20) shouldBe null
        decoder.decode(top = 0, bottom = 5, width = 21) shouldBe null

        decoder.close()
    }

    @Test
    fun testCloseReleasesTheDecoderAndLaterRequestsUseTheFullImageFallback() {
        val decoder = AscentRegionDecoder(encodedPage())
        decoder.close()
        decoder.close()

        val region = decoder.decode(top = 10, bottom = 15, width = 20)
        region?.width shouldBe 20
        region?.height shouldBe 5
        region?.getPixel(0, 0) shouldBe Color.rgb(10, 40, 90)
        region?.recycle()
        decoder.close()
    }

    private fun encodedPage(): ByteArray {
        val bitmap = Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888)
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                bitmap.setPixel(x, y, Color.rgb(y, 40, 90))
            }
        }
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }
}
