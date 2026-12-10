package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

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
    fun `padded regions stay inside the page`() {
        val region = RegionPlanner.regions(listOf(Rect(0, 0, 50, 20)), 60, 30).single()
        (region.left >= 0 && region.top >= 0 && region.right <= 60 && region.bottom <= 30) shouldBe true
    }
}
// KMK <--
