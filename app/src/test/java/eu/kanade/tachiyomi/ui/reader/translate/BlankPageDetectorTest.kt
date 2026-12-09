package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class BlankPageDetectorTest {

    @Test
    fun `flat page with scan specks is blank`() {
        val luma = IntArray(256 * 256) { 250 }
        repeat(40) { luma[it * 1000] = 10 }
        BlankPageDetector.isBlank(luma) shouldBe true
    }

    @Test
    fun `a single short line of text is not blank`() {
        val luma = IntArray(256 * 256) { 250 }
        for (x in 60 until 200) for (y in 120 until 126) luma[y * 256 + x] = 20
        BlankPageDetector.isBlank(luma) shouldBe false
    }

    @Test
    fun `black page is blank too`() {
        BlankPageDetector.isBlank(IntArray(1000) { 3 }) shouldBe true
    }
}
