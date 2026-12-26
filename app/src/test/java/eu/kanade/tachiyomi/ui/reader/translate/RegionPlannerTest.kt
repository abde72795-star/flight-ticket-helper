package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension
import kotlin.math.roundToInt

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class RegionPlannerTest {

    @Test
    fun `the lines of one bubble become one region`() {
        val lines = listOf(Rect(100, 100, 300, 130), Rect(90, 135, 310, 165), Rect(130, 170, 270, 200))
        val regions = RegionPlanner.regions(lines, 720, 2000)
        regions.size shouldBe 1
        regions[0].contains(Rect(90, 100, 310, 200)) shouldBe true
    }

    @Test
    fun `the first and last line of one bubble are read together when the middle ones were missed`() {
        val lines = listOf(Rect(160, 290, 473, 315), Rect(129, 414, 503, 436))
        RegionPlanner.regions(lines, 800, 2000).size shouldBe 1
    }

    @Test
    fun `specks of art are not lettering`() {
        RegionPlanner.isTextSized(Rect(227, 20, 233, 25)) shouldBe false
        RegionPlanner.isTextSized(Rect(39, 183, 478, 196)) shouldBe true
    }

    @Test
    fun `two bubbles far apart stay two regions`() {
        val lines = listOf(Rect(100, 100, 300, 130), Rect(100, 600, 300, 630))
        RegionPlanner.regions(lines, 720, 2000).size shouldBe 2
    }

    @Test
    fun `a big title and small text under it are not joined by size alone`() {
        val lines = listOf(Rect(100, 100, 600, 200), Rect(100, 330, 600, 350))
        RegionPlanner.regions(lines, 720, 2000).size shouldBe 2
    }

    @Test
    fun overlappingDetectorBoxesFromAdjacentStripsAreDeduplicated() {
        val boxes = RegionPlanner.deduplicateBoxes(
            listOf(
                Rect(100, 100, 200, 140),
                Rect(102, 101, 201, 141),
                Rect(300, 100, 400, 140),
            ),
        )
        boxes.size shouldBe 2
        boxes.first().contains(Rect(100, 100, 201, 141)) shouldBe true
    }

    @Test
    fun paddedRegionsStayInsideThePage() {
        val region = RegionPlanner.regions(listOf(Rect(0, 0, 50, 20)), 60, 30).single()
        (region.left >= 0 && region.top >= 0 && region.right <= 60 && region.bottom <= 30) shouldBe true
    }

    @Test
    fun reference691By1536MangaPageCanUseAvailableHighResolutionBudget() {
        val factor = RegionPlanner.scaleFactor(691, 1536, 2_000_000L)
        (factor > 1f) shouldBe true
        (691.0 * factor * 1536.0 * factor <= 2_000_000.0) shouldBe true
        ((691f * factor).roundToInt().toLong() * (1536f * factor).roundToInt() <= 2_000_000L) shouldBe true
    }

    @Test
    fun tall800By1700RegionIsEnlargedWithoutExceedingTwoMillionPixels() {
        val factor = RegionPlanner.scaleFactor(800, 1700, 2_000_000L)
        (factor > 1f) shouldBe true
        (800.0 * factor * 1700.0 * factor <= 2_000_000.0) shouldBe true
        ((800f * factor).roundToInt().toLong() * (1700f * factor).roundToInt() <= 2_000_000L) shouldBe true
    }

    @Test
    fun region800By5000IsReducedOnlyAsMuchAsTheTwoMillionPixelBudgetRequires() {
        val factor = RegionPlanner.scaleFactor(800, 5000, 2_000_000L)
        (factor < 1f) shouldBe true
        (800.0 * factor * 5000.0 * factor <= 2_000_000.0) shouldBe true
        ((800f * factor).roundToInt().toLong() * (5000f * factor).roundToInt() <= 2_000_000L) shouldBe true
    }

    @Test
    fun lowMemoryRegionRemainsWithinSevenHundredThousandPixels() {
        val factor = RegionPlanner.scaleFactor(800, 1700, 700_000L)
        (factor < 1f) shouldBe true
        (800.0 * factor * 1700.0 * factor <= 700_000.0) shouldBe true
        ((800f * factor).roundToInt().toLong() * (1700f * factor).roundToInt() <= 700_000L) shouldBe true
    }

    @Test
    fun smallCropEnlargementRemainsCappedAtThreeTimes() {
        RegionPlanner.scaleFactor(100, 100, 2_000_000L) shouldBe 3f
    }
}
// KMK <--
