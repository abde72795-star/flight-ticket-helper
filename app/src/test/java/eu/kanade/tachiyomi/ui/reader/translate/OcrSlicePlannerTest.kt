package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.app.Application
import android.graphics.Rect
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
class OcrSlicePlannerTest {

    private fun line(top: Int, bottom: Int, text: String) = TextBlock(Rect(10, top, 200, bottom), text)

    @Test
    fun slicesCoverTheEntirePageWithoutGaps() {
        val slices = OcrSlicePlanner.plan(800, 3500)
        slices.size shouldBe 3
        var expectedTop = 0
        for (slice in slices) {
            slice.coreArea.top shouldBe expectedTop
            (slice.coreArea.height() > 0) shouldBe true
            expectedTop = slice.coreArea.bottom
        }
        expectedTop shouldBe 3500
    }

    @Test
    fun neighbouringSlicesHaveOverlap() {
        val slices = OcrSlicePlanner.plan(800, 3500)
        (slices[0].readArea.bottom > slices[0].coreArea.bottom) shouldBe true
        (slices[1].readArea.top < slices[1].coreArea.top) shouldBe true
    }

    @Test
    fun invalidDimensionsReturnNoSlices() {
        OcrSlicePlanner.plan(0, 1000).shouldBeEmpty()
        OcrSlicePlanner.plan(1000, 0).shouldBeEmpty()
    }

    @Test
    fun aLineOnABorderIsKeptExactlyOnceWithPageCoordinates() {
        val slices = OcrSlicePlanner.plan(800, 3000)
        // The same line around row 1500, read by both slices with a slightly different centre.
        val first = listOf(line(1480, 1522, "border"))
        val second = listOf(line(1480 - 1400 - 2, 1522 - 1400 - 2, "border"))
        val merged = OcrSlicePlanner.merge(slices, listOf(first, second))
        merged.map { it.text } shouldBe listOf("border")
    }

    @Test
    fun aLineWhoseCentreMovesAcrossTheBorderIsNotLost() {
        val slices = OcrSlicePlanner.plan(800, 3000)
        // Slice one sees the centre just below its core, slice two just above its own.
        val first = listOf(line(1481, 1521, "kept"))
        val second = listOf(line(1479 - 1400, 1519 - 1400, "kept"))
        OcrSlicePlanner.merge(slices, listOf(first, second)).size shouldBe 1
    }

    @Test
    fun mappingKeepsTheOutline() {
        val block = TextBlock(Rect(1, 2, 3, 4), "a", corners = listOf(1f, 2f, 3f, 2f, 3f, 4f, 1f, 4f))
        val mapped = block.mapToPage(10, 100)
        mapped.box shouldBe Rect(11, 102, 13, 104)
        mapped.corners shouldBe listOf(11f, 102f, 13f, 102f, 13f, 104f, 11f, 104f)
    }
}
// KMK <--
