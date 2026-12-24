package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

// KMK -->
@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class PageWindowsTest {
    @Test
    fun `the cores cover the page once and every window reads past its core`() {
        val windows = PageWindows.plan(1000, 1500)
        windows.first().core.top shouldBe 0
        windows.last().core.bottom shouldBe 1500
        windows.zipWithNext().forEach { (a, b) -> a.core.bottom shouldBe b.core.top }
        windows.forEach { (it.area.height() >= it.core.height()) shouldBe true }
        windows[1].area.top shouldBe windows[1].core.top - PageWindows.MARGIN
    }

    @Test
    fun `a short page is one window and a short tail joins the last window`() {
        PageWindows.plan(1000, 500).size shouldBe 1
        PageWindows.plan(1000, PageWindows.CORE_HEIGHT * 2 + 100).size shouldBe 2
    }

    @Test
    fun `a wide page is not enlarged`() {
        (PageWindows.factor(1000, 720, 10_000_000L) > 1.3f) shouldBe true
        (PageWindows.factor(1600, 720, 10_000_000L) < PageWindows.MIN_ENLARGE) shouldBe true
    }

    @Test
    fun `only lines nothing covers are added`() {
        val known = TextBlock(Rect(0, 0, 100, 20), "known", confidence = 0.9f)
        val same = TextBlock(Rect(2, 2, 98, 20), "known", confidence = 0.9f)
        val missed = TextBlock(Rect(0, 100, 100, 120), "missed", confidence = 0.8f)
        val weak = TextBlock(Rect(0, 200, 100, 220), "weak", confidence = 0.3f)
        PageWindows.addMissed(listOf(known), listOf(same, missed, weak)).map { it.text }.toSet() shouldBe setOf("known", "missed")
    }

    @Test
    fun `fallback merge retains a new short low-confidence line but removes a repeated line`() {
        val known = TextBlock(Rect(0, 0, 100, 20), "known", confidence = 0.9f)
        val repeated = TextBlock(Rect(2, 2, 98, 20), "known again", confidence = 0.99f)
        val shortWeak = TextBlock(Rect(0, 100, 50, 120), "I", confidence = 0.2f)
        val merged = PageWindows.addUnseen(listOf(known), listOf(repeated, shortWeak))
        merged.map { it.text }.toSet() shouldBe setOf("known", "I")
    }
}
// KMK <--
