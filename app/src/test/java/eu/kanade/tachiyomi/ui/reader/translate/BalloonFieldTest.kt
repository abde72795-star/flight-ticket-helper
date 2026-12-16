package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Area
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.util.Random

/**
 * Synthetic-page regression tests for [BalloonField] and for the [BubbleRegionDetector] adapter around it.
 * Only shapes are drawn (no fonts), so the tests do not depend on the machine's installed fonts.
 */
class BalloonFieldTest {

    private val width = 600
    private val height = 800

    private class Scene(val pixels: IntArray, val truth: BooleanArray?, val text: BalloonField.Box)

    private fun page(bg: Color = Color.WHITE): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = bg
        g.fillRect(0, 0, width, height)
        g.dispose()
        return image
    }

    private fun ellipse(cx: Double, cy: Double, rx: Double, ry: Double) =
        Area(Ellipse2D.Double(cx - rx, cy - ry, rx * 2, ry * 2))

    private fun mask(area: Area): BooleanArray {
        val result = BooleanArray(width * height)
        val b = area.bounds
        for (y in maxOf(0, b.y) until minOf(height, b.y + b.height + 1)) {
            for (x in maxOf(0, b.x) until minOf(width, b.x + b.width + 1)) {
                if (area.contains(x + 0.5, y + 0.5)) result[y * width + x] = true
            }
        }
        return result
    }

    private fun pixelsOf(image: BufferedImage): IntArray {
        val out = IntArray(width * height)
        image.getRGB(0, 0, width, height, out, 0, width)
        return out
    }

    /** Draws three "lines of text" as rows of thin glyph-like strokes, returns their bounding box. */
    private fun glyphs(g: java.awt.Graphics2D, cx: Int, cy: Int, lineWidth: Int = 220): BalloonField.Box {
        g.color = Color.BLACK
        val left = cx - lineWidth / 2
        for (row in 0 until 3) {
            val y = cy - 36 + row * 26
            var x = left
            while (x < left + lineWidth) {
                // a thin glyph: real lettering covers well under a fifth of its box with ink
                g.fillRect(x, y, 2, 15)
                g.fillRect(x, y + 6, 6, 2)
                x += 9
            }
        }
        return BalloonField.Box(left, cy - 36, left + lineWidth, cy - 36 + 2 * 26 + 18)
    }

    private fun balloon(
        shape: Area,
        fill: (java.awt.Graphics2D, Area) -> Unit = { g, a -> g.color = Color.WHITE; g.fill(a) },
        gaps: Boolean = false,
    ): Scene {
        val image = page()
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        fill(g, shape)
        g.color = Color.BLACK
        g.stroke = BasicStroke(3f)
        g.draw(shape)
        if (gaps) {
            val b = shape.bounds
            g.color = Color.WHITE
            g.fillRect(b.x + b.width - 6, b.y + b.height / 2 - 4, 10, 8)
            g.fillRect(b.x + b.width / 2 - 5, b.y - 3, 10, 8)
        }
        val box = glyphs(g, 300, 400)
        g.dispose()
        return Scene(pixelsOf(image), mask(shape), box)
    }

    private fun iou(balloon: BalloonField.Balloon, truth: BooleanArray): Double {
        var inter = 0
        var union = 0
        for (y in 0 until height) for (x in 0 until width) {
            val a = balloon.contains(x, y)
            val t = truth[y * width + x]
            if (a && t) inter++
            if (a || t) union++
        }
        return inter.toDouble() / union
    }

    private fun field(scene: Scene, profile: BalloonField.Profile) =
        BalloonField.create(scene.pixels, width, height, 1, false, profile)!!

    private val oval get() = ellipse(300.0, 400.0, 190.0, 110.0)

    @Test
    fun plainWhiteBalloonIsFoundWithBothProfiles() {
        val scene = balloon(oval)
        for (profile in BalloonField.Profile.values()) {
            val found = field(scene, profile).claim(scene.text)
            (found != null) shouldBe true
            (iou(found!!, scene.truth!!) >= 0.85) shouldBe true
        }
    }

    @Test
    fun outlineWithTwoGapsLeaksForAscentAndIsClosedInShinobu() {
        val scene = balloon(oval, gaps = true)
        field(scene, BalloonField.Profile.ASCENT).claim(scene.text) shouldBe null
        val found = field(scene, BalloonField.Profile.SHINOBU).claim(scene.text)
        (found != null) shouldBe true
        (iou(found!!, scene.truth!!) >= 0.85) shouldBe true
    }

    @Test
    fun shadedGradientBalloonIsFoundByShinobu() {
        val scene = balloon(oval, { g, a ->
            g.setPaint(java.awt.GradientPaint(110f, 290f, Color(255, 255, 255), 110f, 510f, Color(200, 200, 205)))
            g.fill(a)
        })
        val found = field(scene, BalloonField.Profile.SHINOBU).claim(scene.text)
        (found != null) shouldBe true
        (iou(found!!, scene.truth!!) >= 0.85) shouldBe true
    }

    @Test
    fun balloonWithJpegLikeNoiseIsStillFound() {
        val scene = balloon(oval)
        val random = Random(3)
        val noisy = IntArray(scene.pixels.size) { i ->
            val c = scene.pixels[i]
            fun ch(v: Int) = (v + random.nextGaussian() * 6).toInt().coerceIn(0, 255)
            (ch((c shr 16) and 255) shl 16) or (ch((c shr 8) and 255) shl 8) or ch(c and 255)
        }
        val field = BalloonField.create(noisy, width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        val found = field.claim(scene.text)
        (found != null) shouldBe true
        (iou(found!!, scene.truth!!) >= 0.85) shouldBe true
    }

    @Test
    fun twoBalloonsJoinedByThinNeckAreNotMerged() {
        val left = ellipse(230.0, 400.0, 130.0, 95.0)
        val right = ellipse(480.0, 400.0, 100.0, 85.0)
        val neck = Area(java.awt.Rectangle(350, 397, 40, 6))
        val both = Area(left).apply { add(right); add(neck) }
        val image = page()
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fill(both)
        g.color = Color.BLACK
        g.stroke = BasicStroke(3f)
        g.draw(both)
        val box = glyphs(g, 230, 400, lineWidth = 150)
        g.dispose()
        val field = BalloonField.create(pixelsOf(image), width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        val found = field.claim(box)
        (found != null) shouldBe true
        found!!.contains(480, 400) shouldBe false
        found.contains(230, 330) shouldBe true
    }

    @Test
    fun textOverNoisyArtworkAndOnBareWhitePageIsRefused() {
        val art = page()
        val g = art.createGraphics()
        val random = Random(11)
        for (i in 0 until 4000) {
            g.color = Color(random.nextInt(256), random.nextInt(256), random.nextInt(256))
            g.fillRect(random.nextInt(width), random.nextInt(height), 3 + random.nextInt(8), 3 + random.nextInt(8))
        }
        val artBox = glyphs(g, 300, 400)
        g.dispose()
        val artField = BalloonField.create(pixelsOf(art), width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        artField.claim(artBox) shouldBe null

        val bare = page()
        val g2 = bare.createGraphics()
        val bareBox = glyphs(g2, 300, 400)
        g2.dispose()
        val bareField = BalloonField.create(pixelsOf(bare), width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        bareField.claim(bareBox) shouldBe null
    }

    @Test
    fun linesInOneBalloonShareAnIdAndOtherBalloonDoesNot() {
        val left = ellipse(170.0, 300.0, 130.0, 90.0)
        val right = ellipse(430.0, 560.0, 130.0, 90.0)
        val image = page()
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        for (shape in listOf(left, right)) {
            g.color = Color.WHITE
            g.fill(shape)
            g.color = Color.BLACK
            g.stroke = BasicStroke(3f)
            g.draw(shape)
        }
        val upperRows = glyphs(g, 170, 270, lineWidth = 150)
        val lowerRows = glyphs(g, 170, 330, lineWidth = 150)
        val first = BalloonField.Box(upperRows.left, upperRows.top, upperRows.right, upperRows.top + 20)
        val second = BalloonField.Box(lowerRows.left, lowerRows.top + 52, lowerRows.right, lowerRows.top + 70)
        val other = glyphs(g, 430, 560, lineWidth = 150)
        g.dispose()
        val field = BalloonField.create(pixelsOf(image), width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        val a = field.claim(first)
        val b = field.claim(second)
        val c = field.claim(other)
        (a != null && b != null && c != null) shouldBe true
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
        engine.rejection shouldBe null
        (engine.balloonId > 0) shouldBe true
        engine.bounds.contains(upper.left, upper.top, upper.right, upper.bottom) shouldBe true
        (engine.textCoverage >= 0.75f) shouldBe true
        // a second, independent session finds the same balloon for the second line
        val again = BubbleRegionDetector.detectPixels(scene.pixels, width, height, lower)
        again.rejection shouldBe null
        again.bounds shouldBe engine.bounds
    }
}
// KMK <--
