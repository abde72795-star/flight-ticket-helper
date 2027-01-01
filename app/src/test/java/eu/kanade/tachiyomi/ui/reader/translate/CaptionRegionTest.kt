package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CaptionRegionTest {

    private val white = 0xFFFFFF

    /** A white caption from (20,20) to (80,180) on a black page, with two dark columns inside. */
    private val pixels = IntArray(200 * 300) { index ->
        val x = index % 200
        val y = index / 200
        val inside = x in 20 until 80 && y in 20 until 180
        val ink = (x in 30 until 40 || x in 60 until 70) && y in 40 until 160
        if (inside && !ink) white else 0
    }

    @Test
    fun `fill flows around the neighbouring column to the caption edge`() {
        val area = CaptionRegion.fill(pixels, 200, 300, PageRenderer.Area(60, 40, 70, 160), white)

        area shouldBe PageRenderer.Area(20, 20, 80, 180)
    }

    @Test
    fun `Ascent strip expansion follows a flat caption and stops at its outline`() {
        val width = 120
        val height = 100
        val fill = 0xFFFFFF
        val pixels = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            if (x in 20 until 80 && y in 20 until 80) fill else 0
        }

        val expanded = CaptionRegion.expandAscent(
            pixels,
            width,
            height,
            PageRenderer.Area(40, 30, 60, 70),
            fill,
            limit = 20,
        )

        expanded shouldBe PageRenderer.Area(20, 20, 80, 80)
    }

    @Test
    fun `Ascent strip expansion tolerates sparse antialias noise but not a dark outline`() {
        val width = 80
        val height = 120
        val fill = 0xFFFFFF
        val pixels = IntArray(width * height) { fill }
        // One isolated dark sample in a 50-sample strip is exactly within Ascent's 2% tolerance.
        pixels[10 * width + 28] = 0
        // A solid dark outline to the right must stop further expansion.
        for (y in 0 until height) pixels[y * width + 50] = 0

        val expanded = CaptionRegion.expandAscent(
            pixels,
            width,
            height,
            PageRenderer.Area(30, 10, 40, 110),
            fill,
            limit = 8,
        )

        (expanded!!.right <= 50) shouldBe true
        (expanded.left <= 22) shouldBe true
    }

    @Test
    fun `columns of one caption group right to left`() {
        val caption = PageRenderer.Area(20, 20, 80, 180)
        val boxes = listOf(PageRenderer.Area(30, 40, 40, 160), PageRenderer.Area(60, 40, 70, 160))

        CaptionRegion.group(boxes, listOf(caption, caption)) shouldBe listOf(listOf(1, 0))
    }

    @Test
    fun `room grows to the outline and not past it`() {
        val page = IntArray(200 * 300) { index ->
            val x = index % 200
            val y = index / 200
            if (x in 20 until 180 && y in 20 until 120) white else 0
        }

        val room = CaptionRegion.grow(page, 200, 300, PageRenderer.Area(80, 50, 120, 90), white)

        (room!!.left >= 20 && room.right <= 180 && room.top >= 20 && room.bottom <= 120) shouldBe true
        (room.right - room.left >= 90) shouldBe true
    }

    @Test
    fun `columns from a real report join into one sentence each side of the gap`() {
        // Boxes reported by PP-OCRv6 Manga on a 1446x2110 page.
        val boxes = listOf(
            PageRenderer.Area(1274, 815, 1331, 965),
            PageRenderer.Area(1218, 816, 1273, 1050),
            PageRenderer.Area(1161, 816, 1218, 1009),
            PageRenderer.Area(873, 823, 926, 935),
        )

        val groups = CaptionRegion.tightColumns(boxes, List(boxes.size) { true })

        groups.toSet() shouldBe setOf(listOf(0, 1, 2), listOf(3))
    }

    @Test
    fun `a lone column is widened inside the page`() {
        PageRenderer.widen(PageRenderer.Area(0, 0, 40, 400), 800) shouldBe PageRenderer.Area(0, 0, 120, 400)
    }

    @Test
    fun `two banners in one circle stay two texts`() {
        val boxes = listOf(PageRenderer.Area(847, 1626, 907, 1927), PageRenderer.Area(991, 1826, 1099, 2119))

        CaptionRegion.apart(boxes, listOf(60, 108)) shouldBe listOf(listOf(0), listOf(1))
    }

    @Test
    fun `lines of one paragraph stay one text`() {
        val boxes = listOf(PageRenderer.Area(100, 100, 400, 140), PageRenderer.Area(120, 160, 380, 200))

        CaptionRegion.apart(boxes, listOf(40, 40)) shouldBe listOf(listOf(0, 1))
    }

    @Test
    fun `a room leaking above a bubble is centred on the original text`() {
        val box = PageRenderer.Area(340, 1040, 660, 1120)

        val room = PageRenderer.centred(PageRenderer.Area(20, 600, 1060, 1180), box)

        room shouldBe PageRenderer.Area(244, 980, 756, 1180)
    }

    @Test
    fun `a bubble centred on its text keeps its room`() {
        val box = PageRenderer.Area(300, 300, 700, 400)
        val bubble = PageRenderer.Area(250, 260, 750, 440)

        PageRenderer.centred(bubble, box) shouldBe bubble
    }
}
// KMK <--
