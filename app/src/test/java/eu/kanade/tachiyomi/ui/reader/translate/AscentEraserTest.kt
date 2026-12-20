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
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
class AscentEraserTest {

    @Test
    fun otsuSeparatesTwoLuminancePopulations() {
        val histogram = IntArray(256)
        histogram[12] = 40
        histogram[235] = 60

        AscentEraser.otsuThreshold(histogram) shouldBe 12
    }

    @Test
    fun otsuRejectsConstantOrEmptyHistogram() {
        AscentEraser.otsuThreshold(IntArray(256)) shouldBe -1
        val constant = IntArray(256)
        constant[128] = 20
        AscentEraser.otsuThreshold(constant) shouldBe -1
    }

    @Test
    fun horizontalAndVerticalGrowthFormsSquareMask() {
        val source = BooleanArray(25)
        source[2 * 5 + 2] = true

        val result = AscentEraser.dilateMask(source, 5, 5, 1)

        result.count { it } shouldBe 9
        result[1 * 5 + 1] shouldBe true
        result[3 * 5 + 3] shouldBe true
        result[0] shouldBe false
    }

    @Test
    fun reconstructsAFlatBackgroundUnderARecognisedStroke() {
        val bitmap = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val pixels = IntArray(80 * 60) { Color.WHITE }
        for (y in 28..31) {
            for (x in 25..54) {
                pixels[y * 80 + x] = Color.BLACK
            }
        }
        bitmap.setPixels(pixels, 0, 80, 0, 0, 80, 60)

        val restored = AscentEraser.erase(
            bitmap,
            Rect(15, 15, 65, 45),
            listOf(Rect(25, 28, 55, 32)),
            listOf(TextGeometry.rectCorners(19f, 22f, 61f, 38f)),
        )

        restored shouldBe true
        bitmap.getPixel(40, 30) shouldBe Color.WHITE
        bitmap.getPixel(5, 5) shouldBe Color.WHITE
        bitmap.recycle()
    }

    private fun patch(colour: (x: Int, y: Int) -> Int) = IntArray(100 * 60) { colour(it % 100, it / 100) }

    private fun lettering() = BooleanArray(100 * 60) { it % 100 in 30 until 70 && it / 100 in 20 until 40 }

    @Test
    fun erasesTheInsideOfOutlinedLetters() {
        val grey = Color.rgb(150, 150, 150)
        // A white letter with a black edge: only the edge looks like ink, the inside is walled off by it.
        val pixels = patch { x, y ->
            when {
                x in 40 until 60 && y in 24 until 36 ->
                    if (x < 43 || x >= 57 || y < 27 || y >= 33) Color.BLACK else Color.WHITE
                else -> grey
            }
        }

        val restored = AscentEraser.inpaint(pixels, 100, 60, lettering(), 20)!!

        restored[30 * 100 + 50] shouldBe grey
        restored[25 * 100 + 41] shouldBe grey
        restored[5 * 100 + 5] shouldBe grey
    }

    @Test
    fun keepsAGradientUnderTheLettering() {
        val gradient = { x: Int -> Color.rgb(120 + x, 140 + x / 2, 200) }
        val pixels = patch { x, y -> if (x in 35 until 65 && y in 28 until 32) Color.BLACK else gradient(x) }

        val restored = AscentEraser.inpaint(pixels, 100, 60, lettering(), 20)!!

        for (x in listOf(36, 50, 63)) {
            val expected = gradient(x)
            val actual = restored[30 * 100 + x]
            (AscentEraser.colourDistance(actual, expected) < 30) shouldBe true
        }
    }

    @Test
    fun clearsACrumbBesideTheLettering() {
        // A dot of a letter just outside the zone of the text box.
        val pixels = patch { x, y ->
            when {
                x in 40 until 60 && y in 28 until 32 -> Color.BLACK
                x in 80 until 83 && y in 29 until 31 -> Color.BLACK
                else -> Color.WHITE
            }
        }

        val restored = AscentEraser.inpaint(pixels, 100, 60, lettering(), 20)!!

        restored[29 * 100 + 81] shouldBe Color.WHITE
    }

    @Test
    fun keepsLargerShapesAndPatternsBesideTheLettering() {
        val shape = patch { x, y ->
            when {
                x in 40 until 60 && y in 28 until 32 -> Color.BLACK
                x in 78 until 90 && y in 20 until 34 -> Color.BLACK
                else -> Color.WHITE
            }
        }
        val dots = patch { x, y ->
            when {
                x in 40 until 60 && y in 28 until 32 -> Color.BLACK
                x in 78 until 98 && y in 4 until 56 && x % 5 == 0 && y % 5 == 0 -> Color.BLACK
                else -> Color.WHITE
            }
        }

        AscentEraser.inpaint(shape, 100, 60, lettering(), 20)!![25 * 100 + 84] shouldBe Color.BLACK
        AscentEraser.inpaint(dots, 100, 60, lettering(), 20)!![30 * 100 + 80] shouldBe Color.BLACK
    }

    @Test
    fun leavesArtworkAloneWhenTheInkCoversMostOfTheZone() {
        val tones = intArrayOf(Color.rgb(90, 160, 90), Color.rgb(200, 170, 90), Color.rgb(90, 120, 200))
        val pixels = patch { x, y ->
            if (x in 24 until 76 && y in 15 until 45 && (x % 8 != 0 && y % 8 != 0)) {
                Color.BLACK
            } else {
                tones[(x / 9 + y / 9) % 3]
            }
        }

        AscentEraser.inpaint(pixels, 100, 60, lettering(), 20) shouldBe null
    }

    /** A black rectangle outline, two pixels thick. */
    private fun onLine(x: Int, y: Int, left: Int, top: Int, right: Int, bottom: Int) =
        x in left until right && y in top until bottom &&
            (x < left + 2 || x >= right - 2 || y < top + 2 || y >= bottom - 2)

    @Test
    fun neverErasesTheLineOfTheBalloonUnderTheTextBox() {
        val pixels = patch { x, y ->
            if (onLine(x, y, 21, 13, 79, 47) || (x in 40 until 60 && y in 28 until 32)) Color.BLACK else Color.WHITE
        }
        // The text box is wider than the balloon, so it lies over the balloon's line.
        val box = BooleanArray(100 * 60) { it % 100 in 20 until 80 && it / 100 in 12 until 48 }

        val restored = AscentEraser.inpaint(pixels, 100, 60, box, 20)!!

        restored[30 * 100 + 50] shouldBe Color.WHITE
        restored[13 * 100 + 50] shouldBe Color.BLACK
        restored[30 * 100 + 21] shouldBe Color.BLACK
        restored[30 * 100 + 78] shouldBe Color.BLACK
    }

    @Test
    fun erasesLetteringJustOutsideTheBoxButInsideTheBalloon() {
        val pixels = patch { x, y ->
            val letter = x in 40 until 60 && y in 28 until 32
            val stray = x in 74 until 78 && y in 26 until 34
            if (onLine(x, y, 8, 6, 92, 54) || letter || stray) Color.BLACK else Color.WHITE
        }

        val restored = AscentEraser.inpaint(pixels, 100, 60, lettering(), 20)!!

        restored[30 * 100 + 76] shouldBe Color.WHITE
        restored[30 * 100 + 8] shouldBe Color.BLACK
        restored[30 * 100 + 91] shouldBe Color.BLACK
    }

    @Test
    fun leavesAPatchWithoutLetteringAlone() {
        val pixels = patch { _, _ -> Color.WHITE }

        AscentEraser.inpaint(pixels, 100, 60, lettering(), 20) shouldBe null
    }

    @Test
    fun geometryGuardPreventsGrowthOutsidePermittedRegion() {
        val source = BooleanArray(25)
        source[2 * 5 + 2] = true
        val allowed = BooleanArray(25) { it / 5 == 2 }

        val result = AscentEraser.dilateMask(source, 5, 5, 2, allowed)

        result.count { it } shouldBe 5
        result[1 * 5 + 2] shouldBe false
        result[2 * 5 + 0] shouldBe true
    }

    @Test
    fun aStrokeLeavingTheTextBoxIsErasedWhole() {
        val pixels = IntArray(80 * 60) { Color.WHITE }
        for (y in 28..31) {
            for (x in 25..54) {
                pixels[y * 80 + x] = Color.BLACK
            }
        }
        for (y in 32..41) {
            for (x in 40..42) {
                pixels[y * 80 + x] = Color.BLACK
            }
        }
        val geometry = BooleanArray(80 * 60) { (it % 80) in 24 until 56 && (it / 80) in 26 until 33 }

        val restored = AscentEraser.inpaint(pixels, 80, 60, geometry, 20)!!

        restored.count { it != Color.WHITE } shouldBe 0
    }

    @Test
    fun aLineJoinedToTheLetteringFarFromTheBoxIsKept() {
        val pixels = IntArray(80 * 60) { Color.WHITE }
        for (x in 0 until 80) {
            for (y in 50..51) {
                pixels[y * 80 + x] = Color.BLACK
            }
        }
        for (y in 28..31) {
            for (x in 25..54) {
                pixels[y * 80 + x] = Color.BLACK
            }
        }
        for (y in 32..49) pixels[y * 80 + 30] = Color.BLACK
        val geometry = BooleanArray(80 * 60) { (it % 80) in 24 until 56 && (it / 80) in 26 until 33 }

        val restored = AscentEraser.inpaint(pixels, 80, 60, geometry, 8)!!

        (0 until 80).count { restored[50 * 80 + it] != Color.WHITE } shouldBe 80
    }

    @Test
    fun lettersOnAGradientLeaveNoVisibleRepair() {
        val ground = IntArray(80 * 60) { Color.rgb(200 + (it % 80) / 4, 180, 120 + (it % 80) / 2) }
        val pixels = ground.copyOf()
        for (y in 26..33) {
            for (x in 20..60) {
                if ((x / 3 + y / 2) % 2 == 0) pixels[y * 80 + x] = Color.rgb(200, 20, 20)
            }
        }
        val geometry = BooleanArray(80 * 60) { (it % 80) in 18 until 62 && (it / 80) in 24 until 36 }

        val restored = AscentEraser.inpaint(pixels, 80, 60, geometry, 10)!!

        var worst = 0
        for (index in restored.indices) worst = maxOf(worst, AscentEraser.colourDistance(restored[index], ground[index]))
        (worst <= 12) shouldBe true
    }

    @Test
    fun theFeatherBlendsAroundTheRepairAndStaysInsideItself() {
        val mask = BooleanArray(80 * 60) { (it % 80) in 30..40 && (it / 80) in 20..30 }

        val alpha = AscentEraser.blurredMask(mask, 80, 60, 2)

        alpha[25 * 80 + 35] shouldBe 1f
        (alpha[25 * 80 + 29] > 0f && alpha[25 * 80 + 29] < 0.5f) shouldBe true
        alpha[25 * 80 + 10] shouldBe 0f
    }

    @Test
    fun dilationOfALargePatchMatchesTheWindowDefinition() {
        val source = BooleanArray(60 * 40)
        source[10 * 60 + 12] = true
        source[30 * 60 + 50] = true

        val result = AscentEraser.dilateMask(source, 60, 40, 3)

        result.count { it } shouldBe 2 * 49
        result[13 * 60 + 15] shouldBe true
        result[13 * 60 + 16] shouldBe false
        result[33 * 60 + 53] shouldBe true
    }

    @Test
    fun erasesTheGlowAroundLetteringOnAOneColouredGround() {
        val glow = Color.rgb(20, 20, 30)
        // White lettering on black with a faint halo about six pixels deep, as a glowing title has.
        val pixels = patch { x, y ->
            when {
                x in 40 until 60 && y in 28 until 32 -> Color.WHITE
                x in 34 until 66 && y in 22 until 38 -> glow
                else -> Color.BLACK
            }
        }

        val restored = AscentEraser.inpaint(pixels, 100, 60, lettering(), 20)!!

        for ((x, y) in listOf(50 to 30, 36 to 30, 50 to 24, 63 to 36)) {
            (AscentEraser.colourDistance(restored[y * 100 + x], Color.BLACK) < 12) shouldBe true
        }
    }

    @Test
    fun erasesLightEdgesAroundDarkLettersOnAColouredGradient() {
        val width = 300
        val height = 120
        val pixels = IntArray(width * height) {
            val x = it % width
            val y = it / width
            Color.rgb(8 + x / 12 + (y * 7 % 5), 30 + y / 4 + (x * 3 % 4), 110 + x / 6 - y / 5)
        }
        val stroke = BooleanArray(pixels.size)
        for (bar in 0 until 10) {
            for (y in 40 until 80) {
                for (x in 40 + bar * 22 until 47 + bar * 22) {
                    stroke[y * width + x] = true
                }
            }
        }
        for (y in 58 until 62) {
            for (x in 40 until 250) {
                stroke[y * width + x] = true
            }
        }
        val edge = BooleanArray(pixels.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (stroke[y * width + x]) continue
                edge[y * width + x] = (-2..2).any { dy -> (-2..2).any { dx -> stroke.getOrElse((y + dy) * width + x + dx) { false } } }
            }
        }
        for (index in pixels.indices) {
            if (stroke[index]) {
                pixels[index] = Color.rgb(5, 5, 10)
            } else if (edge[index]) {
                pixels[index] = Color.rgb(235, 240, 250)
            }
        }
        // The edges are anti-aliased, as a scan's are.
        val sharp = pixels.copyOf()
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                var red = 0
                var green = 0
                var blue = 0
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val colour = sharp[(y + dy) * width + x + dx]
                        red += Color.red(colour)
                        green += Color.green(colour)
                        blue += Color.blue(colour)
                    }
                }
                pixels[y * width + x] = Color.rgb(red / 9, green / 9, blue / 9)
            }
        }
        val geometry = BooleanArray(pixels.size) { it % width in 36 until 254 && it / width in 38 until 82 }

        val restored = AscentEraser.inpaint(pixels, width, height, geometry, 42)!!

        val light = pixels.indices.count { (stroke[it] || edge[it]) && Color.red(restored[it]) > 90 }
        (light < 40) shouldBe true
    }

    @Test
    fun softFlatFillContinuesAGradientAndFadesItsEdge() {
        val width = 160
        val height = 120
        // A tinted bubble whose colour changes from top to bottom, as a pink balloon's does.
        fun ground(y: Int) = Color.rgb(250 - y / 3, 236 - y / 2, 240 - y / 2)
        val pixels = IntArray(width * height) { ground(it / width) }
        val paint = BooleanArray(pixels.size) { it % width in 50 until 110 && it / width in 40 until 80 }
        // The letters.
        for (index in pixels.indices) {
            if (paint[index] && (stripe(index) % 5 == 0)) pixels[index] = Color.rgb(90, 20, 30)
        }

        val soft = AscentEraser.softFlatFill(pixels, width, height, paint, ground(60), 30)!!

        fun step(a: Int, b: Int) = AscentEraser.colourDistance(soft[a], soft[b])
        // Inside the area every pixel follows the gradient, not one solid colour.
        for (y in listOf(42, 60, 78)) {
            (AscentEraser.colourDistance(soft[y * width + 80], ground(y)) <= 12) shouldBe true
        }
        // Across the old edge, neighbouring pixels differ by no more than the gradient itself does.
        for (y in listOf(45, 60, 75)) {
            (step(y * width + 49, y * width + 51) <= 12) shouldBe true
            (step(y * width + 108, y * width + 111) <= 12) shouldBe true
        }
    }

    private fun stripe(index: Int) = index % 160 + index / 160
}
// KMK <--
