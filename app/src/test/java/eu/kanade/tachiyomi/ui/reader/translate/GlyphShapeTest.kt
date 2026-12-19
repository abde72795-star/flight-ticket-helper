package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class GlyphShapeTest {
    private val templates = mapOf(
        'S' to listOf(".#####.", "##...##", "#......", "##.....", ".#####.", ".....##", "......#", "##...##", ".#####."),
        '5' to listOf("#######", "#......", "#......", "######.", ".....##", "......#", "......#", "##...##", ".#####."),
        'O' to listOf("..####..", ".##..##.", "##....##", "#......#", "#......#", "#......#", "##....##", ".##..##.", "..####.."),
        '0' to listOf(".####.", "##..##", "#....#", "#....#", "#....#", "#....#", "#....#", "##..##", ".####."),
        'T' to listOf("#######", "...#...", "...#...", "...#...", "...#...", "...#...", "...#...", "...#...", "...#..."),
        '1' to listOf("..##.", ".###.", "#.##.", "..##.", "..##.", "..##.", "..##.", "..##.", "#####"),
        'I' to listOf("###", "###", "###", "###", "###", "###", "###", "###", "###"),
        'H' to listOf("#.....#", "#.....#", "#.....#", "#.....#", "#######", "#.....#", "#.....#", "#.....#", "#.....#"),
        '.' to listOf(".", ".", ".", ".", ".", ".", ".", "#", "#"),
        '2' to listOf(".####.", "#....#", ".....#", "....#.", "...#..", "..#...", ".#....", "#.....", "######"),
    )

    /** The line drawn from [shapes], each template cell [scale] pixels, with a gap of one cell. */
    private fun line(shapes: String, scale: Int = 3): Triple<BooleanArray, Int, Int> {
        val glyphs = shapes.map { templates.getValue(it) }
        val gap = scale
        val width = glyphs.sumOf { it[0].length * scale + gap } + gap
        val height = 9 * scale + 2 * scale
        val ink = BooleanArray(width * height)
        var left = gap
        for (glyph in glyphs) {
            for ((row, text) in glyph.withIndex()) {
                for ((column, cell) in text.withIndex()) {
                    if (cell != '#') continue
                    for (dy in 0 until scale) {
                        for (dx in 0 until scale) {
                            ink[(scale + row * scale + dy) * width + left + column * scale + dx] = true
                        }
                    }
                }
            }
            left += glyph[0].length * scale + gap
        }
        return Triple(ink, width, height)
    }

    private fun fix(text: String, shapes: String): String {
        val (ink, w, h) = line(shapes)
        return GlyphShapeFixer.fixText(text, ink, w, h)
    }

    @Test
    fun `a round O and a narrow zero are told apart`() {
        fun glyph(shape: Char): Glyph {
            val rows = templates.getValue(shape)
            return Glyph(rows[0].length, rows.size, BooleanArray(rows[0].length * rows.size) { rows[it / rows[0].length][it % rows[0].length] == '#' })
        }
        GlyphShape.zeroOrO(glyph('O')) shouldBe 'O'
        GlyphShape.zeroOrO(glyph('0')) shouldBe '0'
        GlyphShape.zeroOrO(glyph('S')) shouldBe null
    }

    @Test
    fun `a 5 and an S are told apart by the top bar`() {
        fun glyph(shape: Char): Glyph {
            val rows = templates.getValue(shape)
            return Glyph(rows[0].length, rows.size, BooleanArray(rows[0].length * rows.size) { rows[it / rows[0].length][it % rows[0].length] == '#' })
        }
        GlyphShape.fiveOrS(glyph('5')) shouldBe '5'
        GlyphShape.fiveOrS(glyph('S')) shouldBe 'S'
    }

    @Test
    fun `a 1, an I and a T are told apart`() {
        fun glyph(shape: Char): Glyph {
            val rows = templates.getValue(shape)
            return Glyph(rows[0].length, rows.size, BooleanArray(rows[0].length * rows.size) { rows[it / rows[0].length][it % rows[0].length] == '#' })
        }
        GlyphShape.oneOrBar(glyph('1')) shouldBe '1'
        GlyphShape.oneOrBar(glyph('I')) shouldBe 'I'
        GlyphShape.oneOrBar(glyph('T')) shouldBe 'T'
    }

    @Test
    fun `a fifty drawn as S and O is SO`() {
        fix("50", "SO") shouldBe "SO"
        fix("...50", "...SO") shouldBe "...SO"
    }

    @Test
    fun `a fifty drawn with a 5 and a zero stays a number`() {
        fix("50", "50") shouldBe "50"
        fix("1O", "10") shouldBe "10"
        fix("10O", "100") shouldBe "100"
    }

    @Test
    fun `a digit drawn as a letter is a letter, and one in a number stays a digit`() {
        fix("1T", "IT") shouldBe "IT"
        fix("1T", "TT") shouldBe "TT"
        // A 2 makes it a number; the wide O-like zero does not turn it into a word.
        fix("2O", "2O") shouldBe "2O"
    }

    @Test
    fun `lines whose glyphs do not match the characters are left alone`() {
        fix("50", "S") shouldBe "50"
        fix("5O0", "SO") shouldBe "5O0"
        fix("so5", "SO5") shouldBe "so5"
    }

    @Test
    fun `contradicting shapes settle nothing`() {
        fix("50", "5O") shouldBe "50"
    }
}
// KMK <--
