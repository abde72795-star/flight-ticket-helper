package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PageRendererNeighbourTest {

    @Test
    fun partialDrawingKeepsTheNeighbouringSourceRegionSeparate() {
        val separated = PageRenderer.separateAreas(
            areas = listOf(
                PageRenderer.Area(0, 0, 100, 40),
                PageRenderer.Area(50, 0, 150, 40),
            ),
            sources = listOf(
                PageRenderer.Area(20, 10, 40, 30),
                PageRenderer.Area(80, 10, 100, 30),
            ),
        )

        separated[0].right shouldBe 60
        separated[1].left shouldBe 60
    }

    @Test
    fun leakedRoomStaysCentredOnTheOriginalTextBox() {
        val leaked = PageRenderer.Area(0, 0, 900, 1200)
        val box = PageRenderer.Area(205, 942, 558, 1193)

        val centred = PageRenderer.centred(leaked, box)

        val centerX = (centred.left + centred.right) / 2
        val centerY = (centred.top + centred.bottom) / 2
        centerX shouldBe (box.left + box.right) / 2
        centerY shouldBe (box.top + box.bottom) / 2
        (centred.top >= 600) shouldBe true
    }
}
