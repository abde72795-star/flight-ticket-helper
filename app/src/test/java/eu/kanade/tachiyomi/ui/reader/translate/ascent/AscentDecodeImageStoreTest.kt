package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.junit.jupiter.RobolectricExtension
import java.io.ByteArrayOutputStream

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AscentDecodeImageStoreTest {

    @Test
    fun testStoreGeneratesNonzeroIdentifiersAndReportsImageMetadata() {
        val store = storeWithIds(17L)
        val inserted = store.insert(encodedPage())

        val result = inserted as AscentDecodeImageStore.InsertResult.Stored
        result.image.id shouldBe 17L
        result.image.width shouldBe 20
        result.image.height shouldBe 30
        result.image.encodedBytes shouldBe encodedPage().size
        store.totalEncodedBytes() shouldBe result.image.encodedBytes.toLong()
        store.close()
    }

    @Test
    fun testLRURegistryEvictsTheLeastRecentlyAccessedImageAtEightEntries() {
        var nextId = 100L
        val store = AscentDecodeImageStore(
            imageInspector = { AscentDecodeImageStore.ImageDimensions(20, 30) },
            idGenerator = { nextId++ },
        )
        val ids = (0 until 8).map {
            (store.insert(encodedPage()) as AscentDecodeImageStore.InsertResult.Stored).image.id
        }

        store.contains(ids[0]) shouldBe true
        val touched = store.decode(ids[0], sampleSize = 1)
        assertTrue(touched is AscentDecodeImageStore.DecodeResult.Success)
        (touched as AscentDecodeImageStore.DecodeResult.Success).bitmap.recycle()
        val ninth = (store.insert(encodedPage()) as AscentDecodeImageStore.InsertResult.Stored).image.id

        store.entryCount() shouldBe 8
        store.contains(ids[0]) shouldBe true
        store.contains(ids[1]) shouldBe false
        store.contains(ninth) shouldBe true
        store.close()
    }

    @Test
    fun testReleaseRemovesTheEncodedBytesAndIsIdempotent() {
        val store = storeWithIds(7L)
        val inserted = (store.insert(encodedPage()) as AscentDecodeImageStore.InsertResult.Stored).image

        store.release(inserted.id) shouldBe true
        store.release(inserted.id) shouldBe false
        store.contains(inserted.id) shouldBe false
        store.entryCount() shouldBe 0
        store.totalEncodedBytes() shouldBe 0L
        store.close()
    }

    @Test
    fun testCompleteImageDecodeReturnsARGBPixelsAndRespectsSampleSizeClamp() {
        val store = storeWithIds(8L)
        val image = (store.insert(encodedPage()) as AscentDecodeImageStore.InsertResult.Stored).image

        val result = store.decode(image.id, sampleSize = 0)
        val bitmap = (result as AscentDecodeImageStore.DecodeResult.Success).bitmap
        bitmap.config shouldBe Bitmap.Config.ARGB_8888
        bitmap.width shouldBe 20
        bitmap.height shouldBe 30
        bitmap.getPixel(0, 0) shouldBe Color.rgb(0, 40, 90)
        bitmap.recycle()
        store.close()
    }

    @Test
    fun testRegionDecodeClipsTheRequestedRectangleToImageBounds() {
        val store = storeWithIds(9L)
        val image = (store.insert(encodedPage()) as AscentDecodeImageStore.InsertResult.Stored).image

        val result = store.decode(image.id, sampleSize = 1, region = Rect(-3, 5, 10, 15))
        val bitmap = (result as AscentDecodeImageStore.DecodeResult.Success).bitmap
        bitmap.width shouldBe 10
        bitmap.height shouldBe 10
        bitmap.getPixel(0, 0) shouldBe Color.rgb(5, 40, 90)
        bitmap.recycle()
        store.close()
    }

    @Test
    fun testEmptyAndMissingRegionsReturnTheirSourceStatusCodes() {
        val store = storeWithIds(10L)
        val image = (store.insert(encodedPage()) as AscentDecodeImageStore.InsertResult.Stored).image

        (store.decode(image.id, sampleSize = 1, region = Rect(50, 50, 60, 60)) as
            AscentDecodeImageStore.DecodeResult.Failure).status shouldBe
            AscentDecodeImageStore.Status.INVALID_REGION_OR_DECODER
        (store.decode(123L, sampleSize = 1) as AscentDecodeImageStore.DecodeResult.Failure).status shouldBe
            AscentDecodeImageStore.Status.IMAGE_NOT_FOUND_OR_DECODER_CLOSED
        store.close()
    }

    @Test
    fun testSourceLimitsRemainSeparateFromSliceAndImageProcessingLimits() {
        AscentDecodeImageStore.MAX_INPUT_BYTES shouldBe 32 * 1024 * 1024
        AscentDecodeImageStore.MAX_ENTRIES shouldBe 8
        AscentDecodeImageStore.MAX_TOTAL_BYTES shouldBe 96L * 1024L * 1024L
        AscentDecodeImageStore.MAX_OUTPUT_PIXELS shouldBe 16_000_000L
    }

    private fun storeWithIds(vararg ids: Long): AscentDecodeImageStore {
        val iterator = ids.iterator()
        return AscentDecodeImageStore(idGenerator = { iterator.next() })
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
