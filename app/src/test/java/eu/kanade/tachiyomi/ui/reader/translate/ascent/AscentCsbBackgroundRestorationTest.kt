package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentCsbBackgroundRestorationTest {

    @Test
    fun runRectanglesUseShiftedSourceRectsWhileMaskRectsRemainPadded() {
        val state = AscentCsbBackgroundState(
            mainArea = Rect(10, 10, 20, 20),
            sourceRects = listOf(Rect(10, 10, 20, 20)),
            scanlineBounds = Rect(0, 0, 100, 100),
            scanlineRuns = listOf(
                intArrayOf(10, 10, 19),
                intArrayOf(19, 10, 19),
            ),
            lineScale = 10,
            pageOffset = 0,
            isArt = false,
            buildRunRectangles = true,
            optionalClip = null,
            backgroundOverride = ColorDefaults.BLACK,
        )

        val plan = requireNotNull(
            AscentGbcCsbBackgroundRestorer().buildScanlinePlan(state),
        )

        plan.shiftedSourceRects.single() shouldBe Rect(10, 10, 20, 20)
        plan.paddedRects.single() shouldBe Rect(7, 7, 23, 23)
        plan.runRects.single() shouldBe Rect(10, 10, 20, 20)
        plan.srb.allows(10, 10) shouldBe false
        plan.srb.allows(5, 5) shouldBe false
    }

    @Test
    fun sourceScanlineRowsUseAbsoluteYKeysAndPageOffsetLookup() {
        val geometry = AscentCsbScanlineGeometry(
            bounds = Rect(0, 0, 30, 30),
            pageOffset = 100,
            topByX = IntArray(30) { 5 },
            bottomByX = IntArray(30) { 15 },
            minXByRow = mapOf(10 to 5),
            maxXByRow = mapOf(10 to 25),
            rowXSegments = mapOf(110 to listOf(intArrayOf(110, 7, 17))),
        )

        geometry.inRowSegments(7, 10) shouldBe true
        geometry.inRowSegments(17, 10) shouldBe true
        geometry.inRowSegments(18, 10) shouldBe false
        geometry.inRowSegments(7, 11) shouldBe false

        geometry.inColumnAndRowEnvelope(10, 10) shouldBe true
        geometry.inColumnAndRowEnvelope(5, 10) shouldBe false
        geometry.inColumnAndRowEnvelope(25, 10) shouldBe false
        geometry.inColumnAndRowEnvelope(10, 16) shouldBe false
    }

    private object ColorDefaults {
        const val BLACK = 0xff000000.toInt()
    }
}
