package eu.kanade.tachiyomi.ui.reader.translate

import android.app.Application
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

// KMK -->
@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
// KMK <--
class PageRendererRotationFitTest {

    @Test
    fun `caption bounds account for the source slope before drawing`() {
        PageRenderer.rotatedBoundsFit(200f, 120f, 180f, 24f, 30f) shouldBe true
        PageRenderer.rotatedBoundsFit(200f, 60f, 180f, 24f, 30f) shouldBe false
    }

    @Test
    fun `shallow slopes preserve normal text size when projected bounds fit`() {
        PageRenderer.rotatedBoundsFit(200f, 60f, 180f, 24f, 9f) shouldBe true
        PageRenderer.rotatedBoundsFit(200f, 60f, 180f, 24f, 0f) shouldBe true
    }

    @Test
    fun `every target follows a real tilt, Arabic ignores only slight slopes`() {
        PageRenderer.outputRotation("ar", 24f) shouldBe 24f * PageRenderer.TILT_FOLLOW
        PageRenderer.outputRotation("ar", 5f) shouldBe 0f
        PageRenderer.outputRotation("en", 24f) shouldBe 24f * PageRenderer.TILT_FOLLOW
        PageRenderer.outputRotation("en", 80f) shouldBe 60f * PageRenderer.TILT_FOLLOW
        PageRenderer.outputRotation("ar", -75f) shouldBe -60f * PageRenderer.TILT_FOLLOW
    }

    @Test
    fun `Arabic page text gets a larger readable baseline than Latin`() {
        PageRenderer.commonTextSize(listOf(12f), 800, "ar") shouldBe 25.6f
        PageRenderer.commonTextSize(listOf(12f), 800, "en") shouldBe 19.2f
    }

    @Test
    fun `horizontal captions are not constrained by rotation geometry`() {
        PageRenderer.rotatedBoundsFit(200f, 24f, 180f, 24f, 0f) shouldBe true
    }

    @Test
    fun `every Arabic target code and Arabic text follows a real tilt`() {
        PageRenderer.outputRotation("ar-SA", 18f) shouldBe (18f * PageRenderer.TILT_FOLLOW)
        PageRenderer.outputRotation("fa", -12f) shouldBe (-12f * PageRenderer.TILT_FOLLOW)
        PageRenderer.outputRotation("", 12f, "مرحبا") shouldBe (12f * PageRenderer.TILT_FOLLOW)
        PageRenderer.outputRotation("ar-SA", 3f) shouldBe 0f
        PageRenderer.outputRotation("fr", 12f, "Bonjour") shouldBe (12f * PageRenderer.TILT_FOLLOW)
    }

    @Test
    fun `Arabic never shrinks under a readable floor`() {
        PageRenderer.arabicReadableFloor(400) shouldBe 18f
        PageRenderer.arabicReadableFloor(1000) shouldBe (28f plusOrMinus 0.01f)
    }

    @Test
    fun `the Arabic floor follows the size of the text it replaces`() {
        // page 1000 wide: the page-wide floor is 28 px
        PageRenderer.arabicFloorFor(0f, 1000) shouldBe (28f plusOrMinus 0.01f)
        PageRenderer.arabicFloorFor(20f, 1000) shouldBe (22f plusOrMinus 0.01f) // a little above the original
        PageRenderer.arabicFloorFor(60f, 1000) shouldBe (28f plusOrMinus 0.01f) // never above the page floor
        PageRenderer.arabicFloorFor(6f, 1000) shouldBe 12f // never below a legible size
    }

    @Test
    fun `the size of replaced text is read from its box and characters`() {
        val block = TranslatedBlock(android.graphics.Rect(0, 0, 360, 70), "I COULD IGNORE IT IN THE PAST", "x")
        // 360 * 70 / 24 characters -> about 32 * 1.2
        (PageRenderer.sourceEm(block) in 33f..44f) shouldBe true
        PageRenderer.sourceEm(TranslatedBlock(android.graphics.Rect(0, 0, 10, 10), "A", "x")) shouldBe 0f
    }
}
