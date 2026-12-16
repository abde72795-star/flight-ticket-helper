package eu.kanade.tachiyomi.ui.reader.translate

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension
import java.util.Random

/**
 * Synthetic-page regression tests for [BalloonField] and for the [BubbleRegionDetector] adapter around it.
 * Pages are rasterized with Android graphics APIs under Robolectric, matching the app's bitmap pipeline.
 */
@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
class BalloonFieldTest {

    private val width = 600
    private val height = 800

    private class Scene(val pixels: IntArray, val truth: BooleanArray, val text: BalloonField.Box)

    private fun paint(color: Int, style: Paint.Style = Paint.Style.FILL, strokeWidth: Float = 0f) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.style = style
            this.strokeWidth = strokeWidth
        }

    private fun page(bg: Int = Color.WHITE): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }

    private fun ellipse(cx: Double, cy: Double, rx: Double, ry: Double) =
        Path().apply {
            addOval(
                RectF(
                    (cx - rx).toFloat(),
                    (cy - ry).toFloat(),
                    (cx + rx).toFloat(),
                    (cy + ry).toFloat(),
                ),
                Path.Direction.CW,
            )
        }

    private fun mask(path: Path): BooleanArray {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.BLACK)
        canvas.drawPath(path, paint(Color.WHITE))
        val pixels = pixelsOf(image)
        image.recycle()
        return BooleanArray(pixels.size) { (pixels[it] ushr 16 and 255) >= 128 }
    }

    private fun pixelsOf(image: Bitmap): IntArray {
        val out = IntArray(width * height)
        image.getPixels(out, 0, width, 0, 0, width, height)
        return out
    }

    /** Draws three "lines of text" as rows of thin glyph-like strokes, returns their bounding box. */
    private fun glyphs(canvas: Canvas, cx: Int, cy: Int, lineWidth: Int = 220): BalloonField.Box {
        val ink = paint(Color.BLACK)
        val left = cx - lineWidth / 2
        for (row in 0 until 3) {
            val y = cy - 36 + row * 26
            var x = left
            while (x < left + lineWidth) {
                // A thin glyph: real lettering covers well under a fifth of its box with ink.
                canvas.drawRect(x.toFloat(), y.toFloat(), (x + 2).toFloat(), (y + 15).toFloat(), ink)
                canvas.drawRect(x.toFloat(), (y + 6).toFloat(), (x + 6).toFloat(), (y + 8).toFloat(), ink)
                x += 9
            }
        }
        return BalloonField.Box(left, cy - 36, left + lineWidth, cy - 36 + 2 * 26 + 18)
    }

    private fun balloon(
        shape: Path,
        fill: (Canvas, Path) -> Unit = { canvas, path -> canvas.drawPath(path, paint(Color.WHITE)) },
        gaps: Boolean = false,
    ): Scene {
        val image = page()
        val canvas = Canvas(image)
        fill(canvas, shape)
        canvas.drawPath(shape, paint(Color.BLACK, Paint.Style.STROKE, 3f))
        if (gaps) {
            val bounds = RectF()
            shape.computeBounds(bounds, true)
            val gapPaint = paint(Color.WHITE)
            canvas.drawRect(
                bounds.right - 6f,
                bounds.centerY() - 4f,
                bounds.right + 4f,
                bounds.centerY() + 4f,
                gapPaint,
            )
            canvas.drawRect(
                bounds.centerX() - 5f,
                bounds.top - 3f,
                bounds.centerX() + 5f,
                bounds.top + 5f,
                gapPaint,
            )
        }
        val box = glyphs(canvas, 300, 400)
        return Scene(pixelsOf(image), mask(shape), box).also { image.recycle() }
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

    private val oval get() = ellipse(300.0, 400.0, 190.0, 110.0)

    @Test
    fun plainWhiteBalloonIsFoundWithBothProfiles() {
        val scene = balloon(oval)
        for (profile in BalloonField.Profile.values()) {
            val engine = field(scene, profile)
            val found = engine.claim(scene.text)
            check(found != null) { "plain profile=$profile refusal=${engine.lastRefusal} summary=${engine.summary()} rejects=${engine.rejects.contentToString()}" }
            (iou(found!!, scene.truth) >= 0.85) shouldBe true
        }
    }

    @Test
    fun outlineWithTwoGapsLeaksForAscentAndIsClosedInShinobu() {
        val scene = balloon(oval, gaps = true)
        field(scene, BalloonField.Profile.ASCENT).claim(scene.text) shouldBe null
        val shinobu = field(scene, BalloonField.Profile.SHINOBU)
        val found = shinobu.claim(scene.text)
        check(found != null) { "gapped SHINOBU refusal=${shinobu.lastRefusal} summary=${shinobu.summary()} rejects=${shinobu.rejects.contentToString()}" }
        (iou(found!!, scene.truth) >= 0.85) shouldBe true
    }

    @Test
    fun shadedGradientBalloonIsFoundByShinobu() {
        val scene = balloon(oval, { canvas, path ->
            val gradient = LinearGradient(
                110f,
                290f,
                110f,
                510f,
                Color.WHITE,
                Color.rgb(200, 200, 205),
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = gradient })
        })
        val engine = field(scene, BalloonField.Profile.SHINOBU)
        val found = engine.claim(scene.text)
        check(found != null) { "gradient SHINOBU refusal=${engine.lastRefusal} summary=${engine.summary()} rejects=${engine.rejects.contentToString()}" }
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
        check(found != null) { "JPEG SHINOBU refusal=${field.lastRefusal} summary=${field.summary()} rejects=${field.rejects.contentToString()}" }
        (iou(found!!, scene.truth) >= 0.85) shouldBe true
    }

    @Test
    fun twoBalloonsJoinedByThinNeckAreNotMerged() {
        val left = ellipse(230.0, 400.0, 130.0, 95.0)
        val right = ellipse(480.0, 400.0, 100.0, 85.0)
        val neck = Path().apply { addRect(350f, 397f, 390f, 403f, Path.Direction.CW) }
        val both = Path(left).apply {
            check(op(right, Path.Op.UNION))
            check(op(neck, Path.Op.UNION))
        }
        val image = page()
        val canvas = Canvas(image)
        canvas.drawPath(both, paint(Color.WHITE))
        canvas.drawPath(both, paint(Color.BLACK, Paint.Style.STROKE, 3f))
        val box = glyphs(canvas, 230, 400, lineWidth = 150)
        val pixels = pixelsOf(image)
        image.recycle()
        val field = BalloonField.create(pixels, width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        val found = field.claim(box)
        check(found != null) { "thin-neck SHINOBU refusal=${field.lastRefusal} summary=${field.summary()} rejects=${field.rejects.contentToString()}" }
        found!!.contains(480, 400) shouldBe false
        found.contains(230, 330) shouldBe true
    }

    @Test
    fun textOverNoisyArtworkAndOnBareWhitePageIsRefused() {
        val art = page()
        val canvas = Canvas(art)
        val random = Random(11)
        for (i in 0 until 4000) {
            val color = Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256))
            val x = random.nextInt(width)
            val y = random.nextInt(height)
            val size = 3 + random.nextInt(8)
            canvas.drawRect(x.toFloat(), y.toFloat(), (x + size).toFloat(), (y + size).toFloat(), paint(color))
        }
        val artBox = glyphs(canvas, 300, 400)
        val artPixels = pixelsOf(art)
        art.recycle()
        val artField = BalloonField.create(artPixels, width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        artField.claim(artBox) shouldBe null

        val bare = page()
        val bareBox = glyphs(Canvas(bare), 300, 400)
        val barePixels = pixelsOf(bare)
        bare.recycle()
        val bareField = BalloonField.create(barePixels, width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        bareField.claim(bareBox) shouldBe null
    }

    @Test
    fun linesInOneBalloonShareAnIdAndOtherBalloonDoesNot() {
        val left = ellipse(170.0, 300.0, 130.0, 90.0)
        val right = ellipse(430.0, 560.0, 130.0, 90.0)
        val image = page()
        val canvas = Canvas(image)
        for (shape in listOf(left, right)) {
            canvas.drawPath(shape, paint(Color.WHITE))
            canvas.drawPath(shape, paint(Color.BLACK, Paint.Style.STROKE, 3f))
        }
        val upperRows = glyphs(canvas, 170, 270, lineWidth = 150)
        val lowerRows = glyphs(canvas, 170, 330, lineWidth = 150)
        val first = BalloonField.Box(upperRows.left, upperRows.top, upperRows.right, upperRows.top + 20)
        val second = BalloonField.Box(lowerRows.left, lowerRows.top + 52, lowerRows.right, lowerRows.top + 70)
        val other = glyphs(canvas, 430, 560, lineWidth = 150)
        val pixels = pixelsOf(image)
        image.recycle()
        val field = BalloonField.create(pixels, width, height, 1, false, BalloonField.Profile.SHINOBU)!!
        val a = field.claim(first)

        val b = field.claim(second)

        val c = field.claim(other)

        check(a != null && b != null && c != null) { "line grouping a=${a != null} b=${b != null} c=${c != null} refusal=${field.lastRefusal} summary=${field.summary()} rejects=${field.rejects.contentToString()}" }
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
