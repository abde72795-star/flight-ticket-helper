package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AscentEdgeLookTest {

    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()
    private val pageW = 500
    private val pageH = 500
    private val whole = AscentEdgeLook.Box(0, 0, pageW, pageH)

    private fun page() = IntArray(pageW * pageH) { white }

    private fun IntArray.fill(left: Int, top: Int, right: Int, bottom: Int) {
        for (y in top until bottom) for (x in left until right) this[y * pageW + x] = black
    }

    /** A 30 by 30 glyph: three bars joined by a stem. */
    private fun IntArray.glyph(left: Int, top: Int) {
        for (bar in intArrayOf(0, 13, 27)) fill(left, top + bar, left + 30, top + bar + 3)
        fill(left + 13, top, left + 16, top + 30)
    }

    private fun IntArray.column(left: Int) {
        for (k in 0 until 5) glyph(left, 105 + 40 * k)
    }

    private fun IntArray.row(top: Int) {
        for (k in 0 until 5) glyph(105 + 40 * k, top)
    }

    private val columns = listOf(
        AscentEdgeLook.Box(300, 100, 340, 300),
        AscentEdgeLook.Box(240, 100, 280, 300),
    )
    private val columnRoom = AscentEdgeLook.Box(240, 100, 340, 300)

    private fun twoColumns() = page().apply {
        column(305)
        column(245)
    }

    private fun look(pixels: IntArray, room: AscentEdgeLook.Box = columnRoom) =
        AscentEdgeLook.find(pixels, whole, room, columns, emptyList(), 40, true, white)

    @Test
    fun `a column standing just past the lettering is found`() {
        val found = look(twoColumns().apply { column(185) })
        assertEquals(1, found.size)
        val read = found.single().read
        assertTrue(read.left in 170..185 && read.right in 215..230, "$read")
        assertTrue(read.top <= 105 && read.bottom >= 295, "$read")
    }

    @Test
    fun `nothing is found beside bare paper`() {
        assertTrue(look(twoColumns()).isEmpty())
    }

    @Test
    fun `a balloon wider than its lettering is not looked past`() {
        val pixels = twoColumns().apply { column(185) }
        assertTrue(look(pixels, AscentEdgeLook.Box(150, 60, 420, 340)).isEmpty())
    }

    @Test
    fun `a drawing that goes on is not taken for a column`() {
        val pixels = twoColumns().apply { fill(120, 120, 215, 290) }
        assertTrue(look(pixels).isEmpty())
    }

    @Test
    fun `a line below the last one is found`() {
        val rows = listOf(AscentEdgeLook.Box(100, 100, 300, 140), AscentEdgeLook.Box(100, 160, 300, 200))
        val pixels = page().apply {
            row(105)
            row(165)
            row(225)
        }
        val room = AscentEdgeLook.Box(100, 100, 300, 200)
        val found = AscentEdgeLook.find(pixels, whole, room, rows, emptyList(), 40, false, white)
        assertTrue(found.any { it.read.top in 195..225 && it.read.bottom >= 255 }, "$found")
    }

    @Test
    fun `a reading is taken only when it is sure and in the page's script`() {
        assertTrue(AscentEdgeLook.accepts("我们走吧", 0.93f, "zh"))
        assertTrue(AscentEdgeLook.accepts("行こう", 0.9f, "ja"))
        assertFalse(AscentEdgeLook.accepts("我们走吧", 0.6f, "zh"))
        assertFalse(AscentEdgeLook.accepts("abc", 0.95f, "zh"))
        assertFalse(AscentEdgeLook.accepts("我", 0.95f, "zh"))
    }

    @Test
    fun `on automatic the page's own lettering names the language`() {
        assertEquals("zh", AscentEdgeLook.language("auto", listOf("我们走吧")))
        assertEquals("ja", AscentEdgeLook.language("auto", listOf("一緒に行こう")))
        assertEquals("ko", AscentEdgeLook.language("auto", listOf("같이 가자")))
        assertEquals("zh", AscentEdgeLook.language("zh-Hans", emptyList()))
        assertEquals(null, AscentEdgeLook.language("auto", listOf("LET'S GO")))
        assertEquals(null, AscentEdgeLook.language("en", listOf("我们走吧")))
    }
}
// KMK <--
