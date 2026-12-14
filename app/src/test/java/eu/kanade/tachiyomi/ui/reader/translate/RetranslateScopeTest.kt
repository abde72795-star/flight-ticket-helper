package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class RetranslateScopeTest {

    // Ten texts of 100 characters down the page: batches are 0..3, then 4..9.
    private val texts = List(10) { "a".repeat(100) }
    private val boxes = List(10) { RetranslateScope.Box(0, it * 100, 100, it * 100 + 50) }

    @Test
    fun `only the batch on screen is sent again`() {
        val visible = RetranslateScope.Box(0, 500, 100, 700)
        RetranslateScope.selected(texts, boxes, visible) shouldBe (4..9).toSet()
    }

    @Test
    fun `with no text on screen the nearest batch is chosen`() {
        val visible = RetranslateScope.Box(200, 0, 300, 100)
        RetranslateScope.selected(texts, boxes, visible) shouldBe (0..3).toSet()
    }

    @Test
    fun `saved bubbles are matched by their place`() {
        val moved = listOf(RetranslateScope.Box(2, 101, 101, 152), RetranslateScope.Box(500, 500, 600, 600))
        RetranslateScope.match(moved, boxes) shouldBe listOf(1, -1)
    }
}
