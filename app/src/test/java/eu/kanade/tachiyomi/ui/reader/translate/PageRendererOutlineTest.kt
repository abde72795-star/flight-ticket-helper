package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PageRendererOutlineTest {

    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()

    @Test
    fun `outline is the opposite of the lettering`() {
        PageRenderer.outlineFor(black) shouldBe white
        PageRenderer.outlineFor(white) shouldBe black
    }
}
// KMK <--
