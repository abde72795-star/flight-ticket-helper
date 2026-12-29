package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.cos
import kotlin.math.sin

class AscentSameLineTest {

    /** A 200 by 30 line tilted 20 degrees, moved [along] its slope and [across] it. */
    private fun line(along: Float, across: Float): TextBlock {
        val cos = cos(Math.toRadians(20.0)).toFloat()
        val sin = sin(Math.toRadians(20.0)).toFloat()
        val corners = listOf(0f to 0f, 200f to 0f, 200f to 30f, 0f to 30f).flatMap { (x, y) ->
            val u = x + along
            val v = y + across
            listOf(100f + u * cos - v * sin, 100f + u * sin + v * cos)
        }
        return TextBlock(Rect(0, 0, 1, 1), "A", angle = 20f, corners = corners)
    }

    @Test
    fun `a slanted line read twice is one line`() {
        AscentSameLine.same(line(0f, 0f), line(10f, 4f)) { false } shouldBe true
    }

    @Test
    fun `the next slanted line is another line`() {
        AscentSameLine.same(line(0f, 0f), line(0f, 36f)) { true } shouldBe false
        AscentSameLine.same(line(0f, 0f), line(150f, 0f)) { true } shouldBe false
    }

    @Test
    fun `upright lines keep the caller's rule`() {
        val upright = TextBlock(Rect(0, 0, 100, 30), "A")
        AscentSameLine.same(upright, upright) { false } shouldBe false
        AscentSameLine.same(upright, upright) { true } shouldBe true
    }
}
// KMK <--
