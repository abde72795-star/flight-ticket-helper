package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class LamaCropTest {

    @Test
    fun `crop is centred with room around the text`() {
        LamaEraser.cropFor(400, 1000, 500, 1100, 1080, 4000).toList() shouldBe listOf(194, 794, 706, 1306)
    }

    @Test
    fun `crop stays inside the page`() {
        LamaEraser.cropFor(0, 0, 50, 50, 1080, 4000).toList() shouldBe listOf(0, 0, 512, 512)
        LamaEraser.cropFor(0, 100, 700, 200, 720, 300).toList() shouldBe listOf(0, 0, 720, 300)
    }
}
