package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension
import java.io.ByteArrayOutputStream

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
@Disabled("SharedMemory/Binder ashmem transactions require an Android kernel; run this integration test on-device")
class AscentDecodeServiceTest {

    @Test
    fun testBinderTx1Tx2AndTx3PreserveSharedMemoryProtocol() {
        val controller = Robolectric.buildService(AscentDecodeService::class.java).create()
        val service = controller.get()
        val binder = service.onBind(Intent())
        val client = AscentDecodeBinderClient(binder)

        val stored = client.storeImage(encodedPage())
        stored.status shouldBe AscentDecodeImageStore.Status.SUCCESS.wireCode
        stored.width shouldBe 20
        stored.height shouldBe 30

        val decoded = client.decodeImage(requireNotNull(stored.id))
        decoded.status shouldBe AscentDecodeImageStore.Status.SUCCESS.wireCode
        val bitmap = requireNotNull(decoded.bitmap)
        bitmap.width shouldBe 20
        bitmap.height shouldBe 30
        bitmap.getPixel(0, 0) shouldBe Color.rgb(0, 40, 90)
        bitmap.recycle()

        client.releaseImage(requireNotNull(stored.id)) shouldBe
            AscentDecodeImageStore.Status.SUCCESS.wireCode

        client.decodeImage(requireNotNull(stored.id)).status shouldBe
            AscentDecodeImageStore.Status.IMAGE_NOT_FOUND_OR_DECODER_CLOSED.wireCode

        controller.destroy()
    }

    @Test
    fun testBinderCanDecodeAClippedRegionAndRejectInvalidRegions() {
        val controller = Robolectric.buildService(AscentDecodeService::class.java).create()
        val client = AscentDecodeBinderClient(controller.get().onBind(Intent()))
        val stored = client.storeImage(encodedPage())
        val id = requireNotNull(stored.id)

        val decoded = client.decodeImage(id, region = android.graphics.Rect(-2, 5, 10, 15))
        decoded.status shouldBe AscentDecodeImageStore.Status.SUCCESS.wireCode
        val bitmap = requireNotNull(decoded.bitmap)
        bitmap.width shouldBe 10
        bitmap.height shouldBe 10
        bitmap.getPixel(0, 0) shouldBe Color.rgb(5, 40, 90)
        bitmap.recycle()

        val invalid = client.decodeImage(id, region = android.graphics.Rect(50, 50, 60, 60))
        invalid.status shouldBe AscentDecodeImageStore.Status.INVALID_REGION_OR_DECODER.wireCode
        client.releaseImage(id)
        controller.destroy()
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
