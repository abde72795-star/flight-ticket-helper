package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DetectorParagraphSplitTest {

    private fun map(w: Int, h: Int, rows: List<IntRange>, bridgeX: Int?): FloatArray {
        val prob = FloatArray(w * h)
        for (rowRange in rows) for (y in rowRange) for (x in 10 until w - 10) prob[y * w + x] = 0.9f
        if (bridgeX != null) for (y in rows.first().first..rows.last().last) prob[y * w + bridgeX] = 0.9f
        return prob
    }

    @Test
    fun `lines of a dense paragraph that touch in the map come back one box each`() {
        val rows = listOf(5..14, 20..29, 35..44)
        val boxes = PaddleOcrMath.detectBoxes(map(400, 200, rows, bridgeX = 100), 400, 200, minScore = 0.5f)
        boxes.size shouldBe 3
        boxes.map { (it.top + it.bottom) / 2 }.sorted().zip(rows).forEach { (centre, row) ->
            (centre in row) shouldBe true
        }
    }

    @Test
    fun `a single line is never cut`() {
        val boxes = PaddleOcrMath.detectBoxes(map(400, 200, listOf(10..24), bridgeX = null), 400, 200, minScore = 0.5f)
        boxes.size shouldBe 1
    }

    @Test
    fun `a tall vertical column is not split into pieces`() {
        val w = 60
        val h = 200
        val prob = FloatArray(w * h)
        for (y in 10 until 190) for (x in 20 until 36) if (y % 30 != 0) prob[y * w + x] = 0.9f
        for (y in 10 until 190) prob[y * w + 28] = 0.9f
        PaddleOcrMath.detectBoxes(prob, w, h, minScore = 0.5f).size shouldBe 1
    }
}
// KMK <--
