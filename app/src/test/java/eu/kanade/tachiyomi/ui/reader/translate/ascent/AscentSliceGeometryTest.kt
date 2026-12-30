package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentSliceGeometryTest {

    @Test
    fun \`normal images remain a single slice and threshold is strict\`() {
        AscentSliceGeometry.sliceCount(100, 400) shouldBe 1
        AscentSliceGeometry.sliceCount(100, 401) shouldBe 2
        AscentSliceGeometry.sliceCount(0, 900) shouldBe 1
        AscentSliceGeometry.sliceCount(-1, 900) shouldBe 1
    }

    @Test
    fun \`tall image slice count uses the original two point five width target\`() {
        AscentSliceGeometry.sliceCount(100, 1_000) shouldBe 4
        AscentSliceGeometry.sliceCount(200, 2_100) shouldBe 5
        AscentSliceGeometry.sliceCount(100, 2_500) shouldBe 10
    }

    @Test
    fun \`slice bounds are proportional even aligned and preserve exact outer edges\`() {
        val first = AscentSliceGeometry.slice(80, 101, "p", 0, 3)
        val second = AscentSliceGeometry.slice(80, 101, "p", 1, 3)
        val third = AscentSliceGeometry.slice(80, 101, "p", 2, 3)

        first.top shouldBe 0
        first.bottom shouldBe 32
        second.top shouldBe 32
        second.bottom shouldBe 66
        third.top shouldBe 66
        third.bottom shouldBe 101
    }

    @Test
    fun \`single slice keeps original key and whole page bounds\`() {
        val slice = AscentSliceGeometry.slice(50, 40, "chapter:page", 0, 1)

        slice.key shouldBe "chapter:page"
        slice.top shouldBe 0
        slice.bottom shouldBe 40
        slice.width shouldBe 50
        slice.height shouldBe 40
    }

    @Test
    fun \`multi slice key encodes slice index and total count\`() {
        AscentSliceGeometry.slice(100, 1_000, "chapter:page", 2, 4).key shouldBe "chapter:page#2/4"
    }
}
