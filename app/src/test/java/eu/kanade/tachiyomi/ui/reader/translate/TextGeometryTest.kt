package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TextGeometryTest {

    @Test
    fun `angle comes from the OCR top edge`() {
        val corners = TextGeometry.centredRectangle(100.0, 100.0, 120.0, 20.0, 15f)
        TextGeometry.angleOf(corners) shouldBe (15f plusOrMinus 0.01f)
    }

    @Test
    fun `vertical layouts and tiny slopes are not tilts`() {
        TextGeometry.normaliseAngle(90.0) shouldBe 0f
        TextGeometry.normaliseAngle(0.4) shouldBe 0f
        TextGeometry.normaliseAngle(-170.0) shouldBe 10f
    }

    @Test
    fun `rotated outline is recovered from axis bounds and angle`() {
        val outline = TextGeometry.centredRectangle(200.0, 100.0, 160.0, 30.0, 20f)
        val bounds = TextGeometry.bounds(outline)
        val recovered = TextGeometry.cornersFromBounds(bounds[0], bounds[1], bounds[2], bounds[3], 20f)
        val (width, height) = TextGeometry.frameSize(recovered)
        width shouldBe (160f plusOrMinus 0.5f)
        height shouldBe (30f plusOrMinus 0.5f)
    }

    @Test
    fun `oriented bounds of a slanted line stay smaller than its axis box`() {
        val line = TextGeometry.centredRectangle(200.0, 200.0, 300.0, 24.0, 30f)
        val grown = TextGeometry.orientedBounds(line, 30f, grow = 4f)
        val (width, height) = TextGeometry.frameSize(grown)
        width shouldBe (308f plusOrMinus 0.5f)
        height shouldBe (32f plusOrMinus 0.5f)
        val axis = TextGeometry.bounds(line)
        val axisArea = (axis[2] - axis[0]) * (axis[3] - axis[1])
        (width * height < axisArea / 3f) shouldBe true
    }

    @Test
    fun `lines that disagree share no tilt`() {
        TextGeometry.mergedAngle(listOf(10f, 12f), listOf(1f, 1f)) shouldBe (11f plusOrMinus 0.01f)
        TextGeometry.mergedAngle(listOf(-20f, 25f), listOf(1f, 1f)) shouldBe 0f
    }

    @Test
    fun `pixel moments find the slope of a long line only`() {
        var n = 0L
        var sx = 0.0
        var sy = 0.0
        var sxx = 0.0
        var syy = 0.0
        var sxy = 0.0
        for (x in 0 until 200) {
            for (t in 0 until 6) {
                val px = x.toDouble()
                val py = x * 0.2679 + t // tan(15 degrees)
                n++
                sx += px
                sy += py
                sxx += px * px
                syy += py * py
                sxy += px * py
            }
        }
        TextGeometry.principalAngle(n, sx, sy, sxx, syy, sxy) shouldBe (15f plusOrMinus 0.5f)
        // A square blob has no direction.
        TextGeometry.principalAngle(100, 450.0, 450.0, 2850.0, 2850.0, 2025.0) shouldBe 0f
    }

    @Test
    fun `unequal scaling changes the slope`() {
        TextGeometry.scaleAngle(30f, 1f, 1f) shouldBe (30f plusOrMinus 0.01f)
        TextGeometry.scaleAngle(20f, 2f, 1f) shouldBe (10.31f plusOrMinus 0.05f)
    }
}
