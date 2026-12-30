package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentYjhRowMergerTest {

    @Test
    fun joinsAnUnpunctuatedLooseRowBelowItsBalloonAndRetainsSourceMetadata() {
        val balloon = row(
            text = "Hello",
            bounds = Rect(10, 10, 90, 40),
            confidence = 0.7f,
            region = Rect(0, 0, 100, 100),
            childRects = listOf(Rect(15, 15, 85, 35)),
            rowHeight = 30,
        )
        val loose = row(
            text = "world ",
            bounds = Rect(20, 45, 80, 75),
            region = Rect(18, 43, 82, 77),
            rowHeight = 30,
            confidence = 0.8f,
            paragraphCount = 3,
        )
        val unrelated = row(
            text = "Next",
            bounds = Rect(200, 10, 280, 40),
            region = Rect(190, 0, 290, 100),
            isArt = true,
        )

        val result = AscentYjhRowMerger.merge(listOf(balloon, loose, unrelated))

        assertEquals(2, result.size)
        val joined = result.first()
        assertEquals("Hello world ", joined.a)
        assertEquals(Rect(10, 10, 90, 75), joined.b)
        assertEquals(Rect(0, 0, 100, 100), joined.e)
        assertSame(balloon.c, joined.c)
        assertSame(balloon.d, joined.d)
        assertEquals(balloon.f, joined.f)
        assertEquals(balloon.g, joined.g)
        assertEquals(balloon.h, joined.h)
        assertEquals(balloon.k, joined.k)
        assertSame(balloon.l, joined.l)
        assertEquals(0f, joined.m)
        assertNull(joined.n)
        assertEquals(0.7f, joined.o)
        assertEquals(balloon.p, joined.p)
        assertEquals(3, joined.q)
        assertSame(loose, joined.r.single())
        assertSame(balloon.s, joined.s)
        assertFalse(joined.i)
        assertFalse(joined.j)
        assertFalse(joined.t)
        assertSame(unrelated, result[1])
    }

    @Test
    fun joinsRowsInReadingOrderWhenLooseRowIsAboveTheBalloon() {
        val balloon = row(
            text = "bottom",
            bounds = Rect(10, 45, 90, 75),
            region = Rect(0, 0, 100, 100),
            rowHeight = 30,
        )
        val loose = row(
            text = "top",
            bounds = Rect(20, 10, 80, 40),
            region = Rect(0, 0, 100, 100),
            confidence = 0.9f,
            paragraphCount = 1,
            rowHeight = 30,
        )

        val result = AscentYjhRowMerger.merge(listOf(balloon, loose))

        assertEquals(1, result.size)
        assertEquals("top bottom", result.single().a)
    }

    @Test
    fun doesNotJoinRowsWhenUpperRowEndsWithSourceSentencePunctuation() {
        val balloon = row(
            text = "Hello",
            bounds = Rect(10, 45, 90, 75),
            confidence = 0.7f,
            region = Rect(0, 0, 100, 100),
            rowHeight = 30,
        )
        val loose = row(
            text = "world.",
            bounds = Rect(20, 10, 80, 40),
            region = Rect(0, 0, 100, 100),
            confidence = 0.9f,
            paragraphCount = 1,
            rowHeight = 30,
        )

        val result = AscentYjhRowMerger.merge(listOf(balloon, loose))

        assertSame(balloon, result[0])
        assertSame(loose, result[1])
    }

    @Test
    fun doesNotJoinRowsWhenHorizontalOverlapIsBelowHalfTheNarrowerRow() {
        val balloon = row(
            text = "Hello",
            bounds = Rect(10, 10, 90, 40),
            region = Rect(0, 0, 100, 100),
            rowHeight = 30,
        )
        val loose = row(
            text = "world",
            bounds = Rect(65, 45, 120, 75),
            region = Rect(0, 0, 140, 100),
            confidence = 0.9f,
            paragraphCount = 1,
            rowHeight = 30,
        )

        val result = AscentYjhRowMerger.merge(listOf(balloon, loose))

        assertSame(balloon, result[0])
        assertSame(loose, result[1])
    }

    @Test
    fun mergeablePredicateMatchesWohWFieldChecks() {
        assertTrue(AscentYjhRowMerger.isMergeable(row()))
        assertFalse(AscentYjhRowMerger.isMergeable(row(isArt = true)))
        assertFalse(AscentYjhRowMerger.isMergeable(row(metadata = listOf("filled"))))
        assertFalse(AscentYjhRowMerger.isMergeable(row(children = listOf(row()))))
    }

    @Test
    fun returnsOriginalListWhenNoMergeIsPossible() {
        val rows = listOf(row(text = "one"), row(text = "two"))

        assertSame(rows, AscentYjhRowMerger.merge(rows))
    }

    private fun row(
        text: String = "row",
        bounds: Rect = Rect(10, 10, 90, 40),
        region: Rect = Rect(0, 0, 100, 100),
        childRects: List<Rect> = emptyList(),
        rowHeight: Int = 30,
        confidence: Float = 0f,
        paragraphCount: Int = 0,
        isArt: Boolean = false,
        metadata: List<Any>? = null,
        children: List<AscentYjh> = emptyList(),
    ) = AscentYjh(
        a = text,
        b = Rect(bounds),
        c = if (paragraphCount > 0 || isArt) emptyList() else listOf(intArrayOf(1, 2, 3)),
        d = Rect(0, 0, 100, 100),
        e = Rect(region),
        f = 1,
        g = 2,
        h = rowHeight,
        i = isArt,
        j = false,
        k = 4,
        l = childRects.map(::Rect),
        m = if (metadata == null) 0f else 1f,
        n = metadata,
        o = confidence,
        p = isArt,
        q = paragraphCount,
        r = children,
        s = null,
        t = false,
    )
}
