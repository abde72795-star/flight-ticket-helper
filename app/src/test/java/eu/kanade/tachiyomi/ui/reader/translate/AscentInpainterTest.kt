package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.abs

class AscentInpainterTest {

    private class Page(override val width: Int, override val height: Int) : AscentInpainter.Canvas {
        val pixels = IntArray(width * height) { gray(255) }
        override fun pixel(x: Int, y: Int) = pixels[y * width + x]
        override fun read(box: BalloonField.Box) = IntArray(box.width * box.height) {
            pixel(box.left + it % box.width, box.top + it / box.width)
        }

        override fun write(box: BalloonField.Box, pixels: IntArray) {
            for (i in pixels.indices) {
                this.pixels[(box.top + i / box.width) * width + box.left + i % box.width] = pixels[i]
            }
        }

        fun fill(left: Int, top: Int, right: Int, bottom: Int, colour: Int) {
            for (y in top until bottom) for (x in left until right) pixels[y * width + x] = colour
        }
    }

    @Test
    fun `outlined characters in a balloon are removed with their insides and the outline stays`() {
        val page = Page(900, 900)
        page.fill(0, 0, 900, 900, gray(150))
        for (y in 0 until 900) {
            for (x in 0 until 900) {
                val dx = (x - 300) / 180.0
                val dy = (y - 300) / 220.0
                val d = dx * dx + dy * dy
                if (d <= 1.0) {
                    page.pixels[y * 900 + x] = gray(255)
                } else if (d <= 1.07) {
                    page.pixels[y * 900 + x] = gray(0)
                }
            }
        }
        val columns = listOf(240, 290, 340)
        for (left in columns) {
            for (top in 170 until 420 step 44) {
                page.fill(left, top, left + 30, top + 34, gray(0))
                page.fill(left + 4, top + 4, left + 26, top + 30, PINK)
            }
        }
        val outline = page.pixels.count { it == gray(0) }
        val field = BalloonField.create(page.pixels.copyOf(), 900, 900, 1, false, BalloonField.Profile.SHINOBU)!!
        val box = BalloonField.Box(240, 170, 370, 424)
        val balloon = field.claim(box) ?: field.claim(BalloonField.Box(240, 170, 270, 424))!!

        val erased = AscentErasePlan.erase(
            page,
            listOf(
                AscentErasePlan.Block(
                    box = box,
                    lines = columns.map { BalloonField.Box(it, 170, it + 30, 424) },
                    paper = balloon.ground,
                    vertical = false,
                    onArt = false,
                    balloon = balloon.bounds,
                    runs = balloon.runs(),
                ),
            ),
        )

        erased[0] shouldBe true
        var left = 0
        for (y in 150 until 450) for (x in 230 until 380) if ((page.pixel(x, y) and 255) < 245) left++
        left shouldBe 0
        // Only the lettering's black is gone.
        (page.pixels.count { it == gray(0) } < outline) shouldBe true
        (page.pixel(117, 300) and 255) shouldBe 0
    }

    @Test
    fun `lettering on artwork is rebuilt from the artwork around it`() {
        val page = Page(500, 300)
        for (y in 0 until 300) for (x in 0 until 500) page.pixels[y * 500 + x] = gray(60 + x / 5)
        for (left in 150 until 340 step 40) {
            page.fill(left - 3, 117, left + 9, 163, gray(255))
            page.fill(left - 3, 117, left + 27, 129, gray(255))
            page.fill(left, 120, left + 6, 160, gray(0))
            page.fill(left, 120, left + 24, 126, gray(0))
        }
        val block = AscentErasePlan.Block(BalloonField.Box(147, 117, 337, 163), emptyList(), gray(110), false, true)

        AscentErasePlan.erase(page, listOf(block))[0] shouldBe true

        var far = 0
        for (y in 117 until 163) for (x in 147 until 337) if (abs((page.pixel(x, y) and 255) - (60 + x / 5)) > 25) far++
        far shouldBe 0
    }

    @Test
    fun `large overflowing SFX beside a dark panel does not wipe artwork far outside its box`() {
        val page = Page(700, 600)
        // Left side bright artwork (purple/light robe), right side solid black panel background.
        page.fill(0, 0, 320, 600, 0xFFB89CB8.toInt())
        page.fill(320, 0, 700, 600, gray(0))
        // White SFX glyph mostly straddling the right side of the artwork edge.
        page.fill(340, 200, 500, 230, gray(255))
        page.fill(400, 200, 430, 400, gray(255))

        val balloonBox = BalloonField.Box(320, 0, 700, 600)
        val runs = (0 until 600).map { y -> intArrayOf(y, 320, 699) }
        val sfxBox = BalloonField.Box(300, 180, 520, 420)
        val block = AscentErasePlan.Block(
            box = sfxBox,
            lines = listOf(sfxBox),
            paper = gray(0),
            vertical = false,
            onArt = false,
            balloon = balloonBox,
            runs = runs,
        )

        AscentErasePlan.erase(page, listOf(block))

        // Pixels well to the left of the SFX box (where an uncapped 0.3*size pad ~66px used to reach) stay untouched.
        for (y in 200 until 400) {
            page.pixel(260, y) shouldBe 0xFFB89CB8.toInt()
        }
        // The artwork edge just inside the left side of the SFX box stays bright, never filled black.
        for (y in 250 until 350) {
            page.pixel(308, y) shouldBe 0xFFB89CB8.toInt()
        }
        // The white SFX strokes on the black panel side are erased.
        (page.pixel(415, 300) and 255) shouldBe 0
    }

    @Test
    fun `multi-word speech balloon erases interior words even when one edge word touches the border`() {
        val page = Page(500, 300)
        page.fill(0, 0, 500, 300, gray(210))
        // Balloon covering most of the page, except left edge outside x < 40
        val balloonBox = BalloonField.Box(40, 20, 480, 280)
        val runs = (20 until 280).map { y -> intArrayOf(y, 40, 479) }
        // Word 1 grazing left border (`SOMEONE'S`) + Word 2 strictly inside (`STAY OUT`)
        page.fill(25, 160, 160, 200, gray(0))
        page.fill(180, 90, 310, 130, gray(0))

        val block = AscentErasePlan.Block(
            box = BalloonField.Box(25, 90, 310, 200),
            lines = listOf(
                BalloonField.Box(25, 160, 160, 200),
                BalloonField.Box(180, 90, 310, 130),
            ),
            paper = gray(210),
            vertical = false,
            onArt = false,
            balloon = balloonBox,
            runs = runs,
        )

        AscentErasePlan.erase(page, listOf(block))[0] shouldBe true
        // Interior word (`STAY OUT`) must be erased cleanly back to paper grey!
        ((page.pixel(245, 110) and 255) > 180) shouldBe true
    }

    @Test
    fun `pastel pink outlined white SFX on grey burst erases around glyphs without leaving pink remnants`() {
        val page = Page(500, 320)
        // Warm wall outside burst panel
        page.fill(0, 0, 500, 320, 0xFFBDA896.toInt())
        // Light grey burst panel interior
        page.fill(100, 60, 400, 260, 0xFFD8D8D8.toInt())
        // Two thick white-filled letters with pastel pink outlines (distance ~55-75 from grey)
        val pastelPink = 0xFFF2BFD0.toInt()
        val pureWhite = 0xFFFFFFFF.toInt()
        for (left in listOf(155, 255)) {
            page.fill(left, 115, left + 75, 205, pastelPink)
            page.fill(left + 12, 127, left + 63, 193, pureWhite)
        }
        val box = BalloonField.Box(150, 110, 335, 210)
        val block = AscentErasePlan.Block(
            box = box,
            lines = listOf(box),
            paper = 0xFFD8D8D8.toInt(),
            vertical = false,
            onArt = true,
        )

        AscentErasePlan.erase(page, listOf(block))[0] shouldBe true
        // Both pastel pink outline AND enclosed white interior must be rebuilt toward the grey burst.
        val pinkRemaining = page.pixel(160, 125)
        val whiteRemaining = page.pixel(190, 160)
        (AscentInpainter.distance(pinkRemaining, 0xFFD8D8D8.toInt()) < 45) shouldBe true
        (AscentInpainter.distance(whiteRemaining, 0xFFD8D8D8.toInt()) < 45) shouldBe true
        // Clean burst corner outside the glyphs stays untouched.
        page.pixel(115, 75) shouldBe 0xFFD8D8D8.toInt()
    }

    @Test
    fun `SFX over textured floor keeps clean background pixels between glyphs untouched`() {
        val page = Page(500, 300)
        val floor = 0xFFD2D0CC.toInt()
        val line = 0xFF8C8A86.toInt()
        page.fill(0, 0, 500, 300, floor)
        // Perspective floor line crossing horizontally between the letters
        for (x in 0 until 500) page.pixels[180 * 500 + x] = line
        // Two separated black letters with space in between (e.g. STEP)
        page.fill(140, 110, 175, 190, gray(0))
        page.fill(260, 110, 295, 190, gray(0))
        val box = BalloonField.Box(135, 105, 300, 195)
        val block = AscentErasePlan.Block(
            box = box,
            lines = listOf(box),
            paper = floor,
            vertical = false,
            onArt = true,
        )

        AscentErasePlan.erase(page, listOf(block))[0] shouldBe true
        // Black strokes are erased back toward floor colour
        ((page.pixel(157, 150) and 255) > 150) shouldBe true
        ((page.pixel(277, 150) and 255) > 150) shouldBe true
        // Clean floor right in the gap between the two letters stays completely untouched (no solid box!)
        page.pixel(215, 145) shouldBe floor
    }

    private companion object {
        val PINK = 0xFFFFD0D0.toInt()
        fun gray(value: Int) = (0xFF shl 24) or (value shl 16) or (value shl 8) or value
    }
}
// KMK <--
