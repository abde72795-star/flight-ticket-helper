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
}
