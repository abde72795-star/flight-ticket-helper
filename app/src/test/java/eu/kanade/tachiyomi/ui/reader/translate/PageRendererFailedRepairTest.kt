package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.junit.jupiter.RobolectricExtension

/** When artwork under a line cannot be repaired, it must not be painted over with a guessed colour. */
@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageRendererFailedRepairTest {

    private val side = 400
    private val box = Rect(150, 180, 250, 210)
    private val tones = intArrayOf(Color.rgb(90, 160, 90), Color.rgb(200, 170, 90), Color.rgb(90, 120, 200))

    private fun artwork() = IntArray(side * side) { tones[(it % side / 7 + it / side / 9) % 3] }

    private fun rendered(source: IntArray, style: RenderStyle): IntArray {
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(source, 0, side, 0, 0, side, side)
        PageRenderer.render(bitmap, listOf(TranslatedBlock(Rect(box), "text", "نص")), style)
        val result = IntArray(side * side)
        bitmap.getPixels(result, 0, side, 0, 0, side, side)
        bitmap.recycle()
        return result
    }


    @Test
    fun ascentErasePlanRunsBeforeTheVchFallbackEraser() {
        val bitmap = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        for (y in 26..33) {
            for (x in 20..60) {
                if ((x - 20 == y - 26) || (x - 20 == 7 - (y - 26))) {
                    bitmap.setPixel(x, y, Color.BLACK)
                }
            }
        }

        var fallbackCalls = 0
        val block = TranslatedBlock(
            box = Rect(18, 24, 63, 36),
            original = "X",
            translated = "OK",
            wordBoxes = listOf(OcrWordBox("X", "", Rect(18, 24, 63, 36))),
        )
        PageRenderer.render(
            bitmap,
            listOf(block),
            RenderStyle(),
            modelErase = { _, _, _, _ ->
                fallbackCalls++
                false
            },
        )

        fallbackCalls shouldBe 0
        bitmap.recycle()
    }

    @Test
    fun partialWordBoxesStillEraseUncoveredGlyphsInsideBlockBox() {
        val bitmap = Bitmap.createBitmap(160, 80, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(202, 210, 213))
        // Left glyph (uncovered by partial wordBoxes) + right dash (covered)
        for (y in 25..55) for (x in 25..55) if (x in 35..41 || y in 37..43) bitmap.setPixel(x, y, Color.BLACK)
        for (y in 38..42) for (x in 80..120) bitmap.setPixel(x, y, Color.BLACK)

        val block = TranslatedBlock(
            box = Rect(20, 20, 128, 60),
            original = "碰一",
            translated = "",
            wordBoxes = listOf(OcrWordBox("一", "", Rect(78, 34, 124, 46))),
        )
        // Render with a non-blank translation and inspect only the left glyph center before text overrides it.
        val translated = TranslatedBlock(
            box = block.box,
            original = block.original,
            translated = "X",
            wordBoxes = block.wordBoxes,
        )
        PageRenderer.render(bitmap, listOf(translated), RenderStyle(opacity = 0f))

        // Uncovered black glyph stroke on the left (x=28, y=40 is horizontal bar far from centered 'X') is cleared!
        val cleared = bitmap.getPixel(38, 28)
        (Color.red(cleared) > 150) shouldBe true
        bitmap.recycle()
    }

    @Test
    fun missingMiddleWordBetweenOuterWordBoxesIsStillErased() {
        val bitmap = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(202, 210, 213))
        // Left char (covered), middle char (MISSING from wordBoxes!), right bang (covered)
        for (y in 20..60) for (x in 20..50) if (x in 30..40 || y in 36..44) bitmap.setPixel(x, y, Color.BLACK)
        for (y in 20..60) for (x in 85..115) if (x in 95..105 || y in 22..30) bitmap.setPixel(x, y, Color.BLACK)
        for (y in 20..60) for (x in 155..170) bitmap.setPixel(x, y, Color.BLACK)

        val block = TranslatedBlock(
            box = Rect(18, 18, 174, 62),
            original = "假的！",
            translated = "X",
            wordBoxes = listOf(
                OcrWordBox("假", "", Rect(20, 20, 50, 60)),
                OcrWordBox("！", "", Rect(155, 20, 170, 60)),
            ),
        )
        PageRenderer.render(bitmap, listOf(block), RenderStyle(opacity = 0f))

        // Middle missing glyph (`的` at x=100, y=26) must be erased back to paper grey!
        val cleared = bitmap.getPixel(100, 26)
        (Color.red(cleared) > 150) shouldBe true
        bitmap.recycle()
    }

    @Test
    fun artworkIsLeftUntouchedWhenItsRepairFails() {
        val source = artwork()

        rendered(source, RenderStyle()).contentEquals(source) shouldBe true
    }

    @Test
    fun theSamePageIsPaintedWhenRestorationIsTurnedOff() {
        val source = artwork()

        rendered(source, RenderStyle(restoreBackground = false)).contentEquals(source) shouldBe false
    }

    @Test
    fun aFlatCaptionIsStillClearedAndWritten() {
        val source = IntArray(side * side) { Color.WHITE }
        for (y in 190 until 200) {
            for (x in 165 until 235) source[y * side + x] = Color.BLACK
        }

        rendered(source, RenderStyle()).contentEquals(source) shouldBe false
    }

    @Test
    fun isUniformFlatRejectsCrossingFloorLinesButAcceptsSolidBubbles() {
        val solid = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        solid.eraseColor(Color.rgb(245, 245, 245))
        val area = Rect(20, 20, 100, 60)
        TextEraser.isUniformFlat(solid, area, Color.rgb(245, 245, 245)) shouldBe true

        // Add crossing dark floor perspective lines right across the text ring (like STEP on wood floor).
        for (y in 0 until 80) {
            solid.setPixel(40, y, Color.rgb(80, 80, 80))
            solid.setPixel(41, y, Color.rgb(80, 80, 80))
            solid.setPixel(75, y, Color.rgb(80, 80, 80))
            solid.setPixel(76, y, Color.rgb(80, 80, 80))
        }
        TextEraser.isUniformFlat(solid, area, Color.rgb(245, 245, 245)) shouldBe false
        solid.recycle()
    }
}
// KMK <--
