package eu.kanade.tachiyomi.ui.reader.translate

import android.app.Application
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension
import java.util.Random
import kotlin.math.max
import kotlin.math.min

/**
 * Synthetic-page regression tests for [BalloonField] and for the [BubbleRegionDetector] adapter around it.
 *
 * Pages are rasterized by a small deterministic pixel painter instead of android.graphics.Canvas: Robolectric's
 * default LEGACY graphics mode records Canvas calls without drawing them, which leaves every fixture a blank
 * page. Painting into an IntArray makes the fixtures identical on every JVM and graphics mode.
 */
@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
class BalloonFieldTest {

    private val width = 600
    private val height = 800

    private val white = 0xFFFFFF
    private val black = 0x000000

    private class Scene(val pixels: IntArray, val truth: BooleanArray, val text: BalloonField.Box)

    private fun interface Shape {
        fun contains(x: Double, y: Double): Boolean
    }

    private class Oval(val cx: Double, val cy: Double, val rx: Double, val ry: Double) : Shape {
        override fun contains(x: Double, y: Double): Boolean {
            val dx = (x - cx) / rx
            val dy = (y - cy) / ry
            return dx * dx + dy * dy <= 1.0
        }
    }

    private class Union(vararg val parts: Shape) : Shape {
        override fun contains(x: Double, y: Double) = parts.any { it.contains(x, y) }
    }

    private class Slab(val l: Double, val t: Double, val r: Double, val b: Double) : Shape {
        override fun contains(x: Double, y: Double) = x >= l && x <= r && y >= t && y <= b
    }

    /** An RGB canvas stored as plain ints, with just enough drawing for the scenes below. */
    private inner class Page(background: Int = white) {
        val pixels = IntArray(width * height) { background }

        fun fillRect(left: Int, top: Int, right: Int, bottom: Int, color: Int) {
            for (y in max(0, top) until min(height, bottom)) {
                for (x in max(0, left) until min(width, right)) pixels[y * width + x] = color
            }
        }

        /**
         * Fills [shape] with [fill] and outlines it with a 3 px black stroke. Every pixel is sampled 3x3 so edges
         * are anti-aliased like a real scan.
         */
        fun balloon(
            shape: Shape,
            x0: Int,
            y0: Int,
            x1: Int,
            y1: Int,
            fill: (Int) -> Int = { white },
        ) {
            val sub = doubleArrayOf(1.0 / 6, 0.5, 5.0 / 6)
            val reach = doubleArrayOf(-1.5, 0.0, 1.5)
            for (y in max(0, y0 - 3) until min(height, y1 + 3)) {
                for (x in max(0, x0 - 3) until min(width, x1 + 3)) {
                    val base = pixels[y * width + x]
                    var r = 0
                    var g = 0
                    var b = 0
                    for (sy in sub) {
                        for (sx in sub) {
                            val px = x + sx
                            val py = y + sy
                            val inside = shape.contains(px, py)
                            var edge = false
                            loop@ for (oy in reach) {
                                for (ox in reach) {
                                    if (shape.contains(px + ox, py + oy) != inside) {
                                        edge = true
                                        break@loop
                                    }
                                }
                            }
                            val c = if (edge) {
                                black
                            } else if (inside) {
                                fill(y)
                            } else {
                                base
                            }
                            r += (c shr 16) and 255
                            g += (c shr 8) and 255
                            b += c and 255
                        }
                    }
                    pixels[y * width + x] = ((r / 9) shl 16) or ((g / 9) shl 8) or (b / 9)
                }
            }
        }
    }

    private fun mask(shape: Shape) =
        BooleanArray(width * height) { shape.contains((it % width) + 0.5, (it / width) + 0.5) }

    /** Draws three "lines of text" as rows of thin glyph-like strokes, returns their bounding box. */
    private fun glyphs(page: Page, cx: Int, cy: Int, lineWidth: Int = 220): BalloonField.Box {
        val left = cx - lineWidth / 2
        for (row in 0 until 3) {
            val y = cy - 36 + row * 26
            var x = left
            while (x < left + lineWidth) {
                // A thin glyph: real lettering covers well under a fifth of its box with ink.
                page.fillRect(x, y, x + 2, y + 15, black)
                page.fillRect(x, y + 6, x + 6, y + 8, black)
                x += 9
            }
        }
        return BalloonField.Box(left, cy - 36, left + lineWidth, cy - 36 + 2 * 26 + 18)
    }

    private fun Page.draw(shape: Oval, fill: (Int) -> Int = { white }) = balloon(
        shape,
        (shape.cx - shape.rx).toInt() - 2,
        (shape.cy - shape.ry).toInt() - 2,
        (shape.cx + shape.rx).toInt() + 2,
        (shape.cy + shape.ry).toInt() + 2,
        fill,
    )

    private fun balloon(
        shape: Oval,
        fill: (Int) -> Int = { white },
        gaps: Boolean = false,
    ): Scene {
        val page = Page()
        page.draw(shape, fill)
        if (gaps) {
            val right = shape.cx + shape.rx
            val top = shape.cy - shape.ry
            val midY = shape.cy.toInt()
            page.fillRect((right - 6).toInt(), midY - 4, (right + 4).toInt(), midY + 4, white)
            page.fillRect(shape.cx.toInt() - 5, (top - 3).toInt(), shape.cx.toInt() + 5, (top + 5).toInt(), white)
        }
        val box = glyphs(page, 300, 400)
        return Scene(page.pixels, mask(shape), box)
    }

    private fun iou(balloon: BalloonField.Balloon, truth: BooleanArray): Double {
        var inter = 0
        var union = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val actual = balloon.contains(x, y)
                val expected = truth[y * width + x]
                if (actual && expected) inter++
                if (actual || expected) union++
            }
        }
        return inter.toDouble() / union
    }

    private fun field(scene: Scene, profile: BalloonField.Profile) =
        BalloonField.create(scene.pixels, width, height, 1, false, profile)!!

    private val oval get() = Oval(300.0, 400.0, 190.0, 110.0)

    private fun why(label: String, engine: BalloonField) =
        "$label refusal=${engine.lastRefusal} summary=${engine.summary()} rejects=${engine.rejects.contentToString()}"

    @Test
    fun plainWhiteBalloonIsFoundWithBothProfiles() {
        val scene = balloon(oval)
        for (profile in BalloonField.Profile.values()) {
            val engine = field(scene, profile)
            val found = engine.claim(scene.text)
            check(found != null) { why("plain profile=$profile", engine) }
            (iou(found!!, scene.truth) >= 0.85) shouldBe true
        }
    }

    @Test
    fun outlineWithTwoGapsLeaksForAscentAndIsClosedInShinobu() {
        val scene = balloon(oval, gaps = true)
        field(scene, BalloonField.Profile.ASCENT).claim(scene.text) shouldBe null
        val shinobu = field(scene, BalloonField.Profile.SHINOBU)
        val found = shinobu.claim(scene.text)
        check(found != null) { why("gapped SHINOBU", shinobu) }
        (iou(found!!, scene.truth) >= 0.85) shouldBe true
    }

    @Test
    fun shadedGradientBalloonIsFoundByShinobu() {
        // White at the top of the balloon fading to a light grey at the bottom, like a shaded screentone-free scan.
        val scene = balloon(
            oval,
            fill = { y ->
                val t = ((y - 290) / 220.0).coerceIn(0.0, 1.0)
                val r = (255 + (200 - 255) * t).toInt()
                val b = (255 + (205 - 255) * t).toInt()
                (r shl 16) or (r shl 8) or b
            },
        )
        val engine = field(scene, BalloonField.Profile.SHINOBU)
        val found = engine.claim(scene.text)
        check(found != null) { why("gradient SHINOBU", engine) }
        (iou(found!!, scene.truth) >= 0.85) shouldBe true
    }

    @Test
    fun balloonWithJpegLikeNoiseIsStillFound() {
        val scene = balloon(oval)
        val random = Random(3)
        val noisy = IntArray(scene.pixels.size) { i ->
            val color = scene.pixels[i]
            fun channel(value: Int) = (value + random.nextGaussian() * 6).toInt().coerceIn(0, 255)
            (channel((color shr 16) and 255) shl 16) or
                (channel((color shr 8) and 255) shl 8) or
                channel(color and 255)
        }
        val field = BalloonField.create(noisy, width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        val found = field.claim(scene.text)
        check(found != null) { why("JPEG SHINOBU", field) }
        (iou(found!!, scene.truth) >= 0.85) shouldBe true
    }

    @Test
    fun twoBalloonsJoinedByThinNeckAreNotMerged() {
        val left = Oval(230.0, 400.0, 130.0, 95.0)
        val right = Oval(480.0, 400.0, 100.0, 85.0)
        val both = Union(left, right, Slab(350.0, 397.0, 390.0, 403.0))
        val page = Page()
        page.balloon(both, 90, 300, 590, 500)
        val box = glyphs(page, 230, 400, lineWidth = 150)
        val field = BalloonField.create(page.pixels, width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        val found = field.claim(box)
        check(found != null) { why("thin-neck SHINOBU", field) }
        found!!.contains(480, 400) shouldBe false
        found.contains(230, 330) shouldBe true
    }

    @Test
    fun textOverNoisyArtworkAndOnBareWhitePageIsRefused() {
        val art = Page()
        val random = Random(11)
        for (i in 0 until 4000) {
            val color = (random.nextInt(256) shl 16) or (random.nextInt(256) shl 8) or random.nextInt(256)
            val x = random.nextInt(width)
            val y = random.nextInt(height)
            val size = 3 + random.nextInt(8)
            art.fillRect(x, y, x + size, y + size, color)
        }
        val artBox = glyphs(art, 300, 400)
        val artField = BalloonField.create(art.pixels, width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        artField.claim(artBox) shouldBe null

        val bare = Page()
        val bareBox = glyphs(bare, 300, 400)
        val bareField = BalloonField.create(bare.pixels, width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        bareField.claim(bareBox) shouldBe null
    }

    @Test
    fun linesInOneBalloonShareAnIdAndOtherBalloonDoesNot() {
        val page = Page()
        page.draw(Oval(170.0, 300.0, 130.0, 90.0))
        page.draw(Oval(430.0, 560.0, 130.0, 90.0))
        val upperRows = glyphs(page, 170, 270, lineWidth = 150)
        val lowerRows = glyphs(page, 170, 330, lineWidth = 150)
        val first = BalloonField.Box(upperRows.left, upperRows.top, upperRows.right, upperRows.top + 20)
        val second = BalloonField.Box(lowerRows.left, lowerRows.top + 52, lowerRows.right, lowerRows.top + 70)
        val other = glyphs(page, 430, 560, lineWidth = 150)
        val field = BalloonField.create(page.pixels, width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        val a = field.claim(first)

        val b = field.claim(second)

        val c = field.claim(other)

        check(a != null && b != null && c != null) {
            why("line grouping a=${a != null} b=${b != null} c=${c != null}", field)
        }
        (a!!.id == b!!.id) shouldBe true
        (a.id != c!!.id) shouldBe true
    }

    @Test
    fun detectorAdapterKeepsAscentRejectionNamesInOrder() {
        BubbleRegionDetector.Rejection.values().map { it.name } shouldBe
            BalloonField.Reject.values().map { it.name }
    }

    @Test
    fun detectorAdapterReturnsSameBalloonIdForLinesOfOneBalloon() {
        val scene = balloon(oval)
        val upper = BubbleRegionDetector.Bounds(scene.text.left, scene.text.top, scene.text.right, scene.text.top + 20)
        val text = scene.text
        val lower = BubbleRegionDetector.Bounds(text.left, text.bottom - 20, text.right, text.bottom)
        val engine = BubbleRegionDetector.detectPixels(scene.pixels, width, height, upper)
        check(engine.rejection == null) { "adapter refusal=${engine.rejection} bounds=${engine.bounds}" }
        (engine.balloonId > 0) shouldBe true
        engine.bounds.contains(upper.left, upper.top, upper.right, upper.bottom) shouldBe true
        (engine.textCoverage >= 0.75f) shouldBe true
        // A second, independent session finds the same balloon for the second line.
        val again = BubbleRegionDetector.detectPixels(scene.pixels, width, height, lower)
        again.rejection shouldBe null
        again.bounds shouldBe engine.bounds
    }
}
