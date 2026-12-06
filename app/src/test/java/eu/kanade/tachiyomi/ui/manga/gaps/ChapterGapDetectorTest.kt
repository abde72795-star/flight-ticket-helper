package eu.kanade.tachiyomi.ui.manga.gaps

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ChapterGapDetectorTest {

    private fun list(vararg numbers: Double) = numbers.map { GapChapter(it, "Chapter ${it.toInt()}") }

    @Test
    fun `48 49 50 52 reports 51 as probably missing`() {
        val gaps = ChapterGapDetector.detect(list(48.0, 49.0, 50.0, 52.0))
        gaps shouldBe listOf(MissingChapter(51, GapStatus.PROBABLE_MISSING))
    }

    @Test
    fun `decimal chapters neither fill nor create gaps`() {
        val chapters = list(49.0, 50.0) + GapChapter(50.5, "Chapter 50.5") + list(51.0)
        ChapterGapDetector.detect(chapters) shouldBe emptyList()
        // 50.5 alone does not stand in for 51
        val gaps = ChapterGapDetector.detect(list(49.0, 50.0, 52.0) + GapChapter(50.5, "Chapter 50.5"))
        gaps.map { it.number } shouldBe listOf(51)
    }

    @Test
    fun `specials intro and outro are ignored`() {
        val chapters = list(1.0, 2.0, 3.0) + listOf(
            GapChapter(10.0, "Special: Omake"),
            GapChapter(99.0, "Epilogue"),
            GapChapter(0.0, "Prologue"),
        )
        ChapterGapDetector.detect(chapters) shouldBe emptyList()
    }

    @Test
    fun `a number written only in the name fills the gap`() {
        val chapters = list(1.0, 2.0, 4.0) + GapChapter(-1.0, "Chapter 3 - The storm")
        ChapterGapDetector.detect(chapters) shouldBe emptyList()
    }

    @Test
    fun `unreliable numbering gives uncertain instead of missing`() {
        val unnumbered = (1..6).map { GapChapter(-1.0, "Untitled $it") }
        val gaps = ChapterGapDetector.detect(list(1.0, 2.0, 4.0) + unnumbered)
        gaps.map { it.status } shouldBe listOf(GapStatus.UNCERTAIN)
        val jump = ChapterGapDetector.detect(list(1.0, 2.0, 60.0))
        jump.all { it.status == GapStatus.UNCERTAIN } shouldBe true
    }

    @Test
    fun `chapter found in another source is marked and listed once`() {
        val gaps = ChapterGapDetector.detect(list(48.0, 49.0, 50.0, 52.0))
        val other = mapOf("Other" to list(50.0, 51.0, 52.0), "Same" to list(51.0))
        val resolved = ChapterGapDetector.resolve(gaps, other)
        resolved shouldBe listOf(MissingChapter(51, GapStatus.IN_OTHER_SOURCE, listOf("Other", "Same")))
        ChapterGapDetector.resolve(resolved, other).size shouldBe 1
    }

    @Test
    fun `missing everywhere is verified only when two sources span the range`() {
        val gaps = ChapterGapDetector.detect(list(48.0, 49.0, 50.0, 52.0))
        val one = ChapterGapDetector.resolve(gaps, mapOf("A" to list(49.0, 50.0, 52.0, 53.0)))
        one.single().status shouldBe GapStatus.PROBABLE_MISSING
        val two = ChapterGapDetector.resolve(
            gaps,
            mapOf("A" to list(49.0, 50.0, 52.0, 53.0), "B" to list(48.0, 50.0, 52.0)),
        )
        two.single().status shouldBe GapStatus.VERIFIED
    }

    @Test
    fun `importable chapters match the gap without duplicates`() {
        val other = list(50.0, 51.0, 51.0, 52.0) + GapChapter(51.5, "Chapter 51.5")
        val found = ChapterGapDetector.importable(MissingChapter(51, GapStatus.IN_OTHER_SOURCE), other)
        found.map { it.number } shouldBe listOf(51.0, 51.5)
    }

    @Test
    fun `a complete list and a tiny list report nothing`() {
        ChapterGapDetector.detect(list(1.0, 2.0, 3.0)) shouldBe emptyList()
        ChapterGapDetector.detect(list(5.0)) shouldBe emptyList()
        ChapterGapDetector.detect(emptyList()) shouldBe emptyList()
    }
}
