package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AscentRereadTest {

    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()
    private val side = 500
    private val window = AscentEdgeLook.Box(0, 0, side, side)
    private val balloon = (20 until 480).map { intArrayOf(it, 20, 479) }

    private fun page() = IntArray(side * side) { white }

    private fun IntArray.fill(left: Int, top: Int, right: Int, bottom: Int) {
        for (y in top until bottom) for (x in left until right) this[y * side + x] = black
    }

    /** A 30 by 30 glyph: three bars joined by a stem. */
    private fun IntArray.glyph(left: Int, top: Int) {
        for (bar in intArrayOf(0, 13, 27)) fill(left, top + bar, left + 30, top + bar + 3)
        fill(left + 13, top, left + 16, top + 30)
    }

    private fun IntArray.column(left: Int) {
        for (k in 0 until 5) glyph(left, 105 + 40 * k)
    }

    private fun search(pixels: IntArray, line: AscentEdgeLook.Box) = AscentLeftovers.find(
        pixels,
        window,
        balloon,
        white,
        AscentLeftovers.Text(line, listOf(line), true, 0.9f, 5, 30),
        emptyList(),
        true,
    )

    @Test
    fun `a column no line covers is found`() {
        val pixels = page().apply {
            column(305)
            column(245)
        }
        val found = search(pixels, AscentEdgeLook.Box(305, 105, 335, 295))
        assertEquals(1, found.size)
        val place = found.single()
        assertTrue(place.left in 238..245 && place.right in 275..282, "$place")
        assertTrue(place.top <= 105 && place.bottom >= 295, "$place")
    }

    @Test
    fun `characters past the end of a line are read with it`() {
        val found = search(page().apply { column(305) }, AscentEdgeLook.Box(305, 105, 335, 255))
        assertEquals(1, found.size)
        val place = found.single()
        assertTrue(place.top <= 105 && place.bottom >= 295, "$place")
    }

    @Test
    fun `a balloon read in full has nothing left`() {
        assertTrue(search(page().apply { column(305) }, AscentEdgeLook.Box(305, 105, 335, 295)).isEmpty())
    }

    @Test
    fun `a large drawing is not lettering`() {
        val pixels = page().apply {
            column(305)
            fill(40, 40, 280, 44)
            fill(40, 40, 44, 440)
            fill(40, 436, 280, 440)
        }
        assertTrue(search(pixels, AscentEdgeLook.Box(305, 105, 335, 295)).isEmpty())
    }

    private fun line(text: String, left: Int, confidence: Float) =
        AscentReread.Line(text, AscentEdgeLook.Box(left, 100, left + 30, 300), confidence)

    @Test
    fun `a fuller reading replaces the line it covers`() {
        val merged = AscentReread.merge(listOf(line("我为什么", 300, 0.6f)), listOf(line("我为什么偏要", 300, 0.9f)), "zh")
        assertEquals(listOf("我为什么偏要"), merged?.lines?.map { it.text })
        assertEquals(0.9f, merged?.confidence)
    }

    @Test
    fun `a sure reading beside the lines is added and an unsure one is not`() {
        val old = listOf(line("我为什么", 300, 0.6f))
        assertEquals(2, AscentReread.merge(old, listOf(line("在这里", 240, 0.9f)), "zh")?.lines?.size)
        assertTrue(AscentReread.merge(old, listOf(line("在这里", 240, 0.5f)), "zh") == null)
        assertTrue(AscentReread.merge(old, listOf(line("在", 240, 0.9f)), "zh") == null)
    }

    @Test
    fun `an unsure near empty box is thin`() {
        val box = AscentEdgeLook.Box(0, 0, 200, 200)
        val thin = AscentReread.classify(false, true, listOf(box), 40, 0.2f, 2, box)
        assertEquals(AscentReread.Reason.THIN, thin)
        assertTrue(AscentReread.classify(false, true, listOf(box), 40, 0.6f, 2, box) == null)
    }

    @Test
    fun `an unconfirmed thin text is dropped unless read the same`() {
        val old = AscentReread.Reading("黑県", 0.13f, false)
        val other = AscentReread.Reading("", 0f, false)
        assertFalse(AscentReread.accepts(AscentReread.Reason.THIN, old, other, "zh"))
        assertFalse(AscentReread.keepsRefused(AscentReread.Reason.THIN, old, other, "zh"))
        val same = AscentReread.Reading("黑県…", 0.1f, false)
        assertTrue(AscentReread.keepsRefused(AscentReread.Reason.THIN, old, same, "zh"))
    }

    @Test
    fun `the second reading of a column needs more confidence`() {
        val old = AscentReread.Reading("鸣鸣不要", 0.4f, true)
        val better = AscentReread.Reading("鸣鸣不要", 0.6f, false)
        assertTrue(AscentReread.accepts(AscentReread.Reason.COLUMNS, old, better, "zh"))
        val barely = AscentReread.Reading("鸣鸣不要", 0.45f, false)
        assertFalse(AscentReread.accepts(AscentReread.Reason.COLUMNS, old, barely, "zh"))
    }
}
// KMK <--
