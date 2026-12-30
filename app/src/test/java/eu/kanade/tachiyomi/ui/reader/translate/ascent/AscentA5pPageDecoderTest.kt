package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.app.Application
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
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AscentA5pPageDecoderTest {

    @Test
    fun initialSampleSizeUsesIntegerDivisionAndTheTwentyMillionPixelLimit() {
        AscentA5pPageDecoder.initialSampleSize(4_000, 4_000) shouldBe 1
        AscentA5pPageDecoder.initialSampleSize(8_000, 8_000) shouldBe 2
        AscentA5pPageDecoder.initialSampleSize(12_000, 12_000) shouldBe 4
    }

    @Test
    fun retrySampleRequiresTheScaledWidthToRemainAtLeastTheScreenSide() {
        AscentA5pPageDecoder.nextRetrySampleSize(
            width = 4_000,
            currentSampleSize = 1,
            shortestDisplaySide = 1_000,
        ) shouldBe 2

        AscentA5pPageDecoder.nextRetrySampleSize(
            width = 4_000,
            currentSampleSize = 2,
            shortestDisplaySide = 1_000,
        ) shouldBe 4

        AscentA5pPageDecoder.nextRetrySampleSize(
            width = 4_000,
            currentSampleSize = 4,
            shortestDisplaySide = 1_000,
        ) shouldBe null

        AscentA5pPageDecoder.nextRetrySampleSize(
            width = 4_000,
            currentSampleSize = 1,
            shortestDisplaySide = 0,
        ) shouldBe null
    }

    @Test
    fun decodesAtTheInitialSourceSampleAndReturnsOwnedBitmap() {
        val encoded = pngImage(640, 480)
        val decoded = AscentA5pPageDecoder.decode(
            encodedImage = encoded,
            width = 640,
            height = 480,
            shortestDisplaySide = 1_000,
        )

        requireNotNull(decoded).use {
            it.sampleSize shouldBe 1
            it.attempts.size shouldBe 1
            it.attempts.single().widthAtSample shouldBe 640
            it.bitmap.width shouldBe 640
            it.bitmap.height shouldBe 480
        }
    }

    @Test
    fun invalidImageReturnsNullAndReportsOnlyActualDecodeAttempts() {
        val attempts = mutableListOf<AscentA5pPageDecoder.DecodeAttempt>()
        val decoded = AscentA5pPageDecoder.decode(
            encodedImage = byteArrayOf(1, 2, 3, 4),
            width = 640,
            height = 480,
            shortestDisplaySide = 100,
            onFailedAttempt = attempts::add,
        )

        decoded shouldBe null
        attempts.size shouldBe 3
        attempts.map { it.sampleSize } shouldBe listOf(1, 2, 4)
    }

    private fun pngImage(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(90, 110, 130))
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }
}
