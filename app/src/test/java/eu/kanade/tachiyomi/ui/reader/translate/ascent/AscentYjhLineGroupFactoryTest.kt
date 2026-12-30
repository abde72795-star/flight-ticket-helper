package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentYjhLineGroupFactoryTest {

    @Test
    fun createsTheGroupedYjhWithSourceFieldMappingAndExpandedBounds() {
        val source = source(
            layout = Rect(0, 0, 10, 10),
            region = Rect(0, 0, 20, 20),
            existingLines = listOf(Rect(1, 1, 2, 2)),
        )
        val lines = listOf(
            AscentYjhTextLine("north", Rect(10, 12, 40, 26)),
            AscentYjhTextLine("south", Rect(12, 30, 44, 48)),
        )

        val result = AscentYjhLineGroupFactory.create(
            source = source,
            lines = lines,
            group = AscentYjhTextGroup("north south", fontScale = 0.85f, isArt = true),
            lineHeight = 18,
        )

        assertEquals("north south", result.a)
        assertEquals(Rect(10, 12, 44, 48), result.b)
        assertSame(source.c, result.c)
        assertEquals(Rect(10, 12, 44, 48), result.d)
        assertEquals(Rect(0, 0, 44, 48), result.e)
        assertEquals(source.f, result.f)
        assertEquals(source.g, result.g)
        assertEquals(18, result.h)
        assertEquals(true, result.i)
        assertEquals(source.j, result.j)
        assertEquals(source.k, result.k)
        assertEquals(2, result.l.size)
        assertEquals(Rect(1, 1, 2, 2), result.l[0])
        assertEquals(Rect(10, 12, 40, 26), result.l[1])
        assertEquals(Rect(12, 30, 44, 48), result.l[2])
        assertEquals(0f, result.m)
        assertNull(result.n)
        assertEquals(0.85f, result.o)
        assertEquals(source.p, result.p)
        assertEquals(2, result.q)
        assertSame(source.r, result.r)
        assertNull(result.s)
        assertEquals(false, result.t)
    }

    @Test
    fun retainsExistingLayoutRectWhenItIsAtLeastAsLargeAsTheJoinedTextBounds() {
        val existingLayout = Rect(0, 0, 200, 100)
        val source = source(layout = existingLayout, region = Rect(0, 0, 300, 200))
        val lines = listOf(AscentYjhTextLine("row", Rect(20, 20, 80, 50)))

        val result = AscentYjhLineGroupFactory.create(
            source = source,
            lines = lines,
            group = AscentYjhTextGroup("row", fontScale = 1f, isArt = false),
            lineHeight = 0,
        )

        assertSame(existingLayout, result.d)
        assertEquals(1, result.h)
        assertEquals(Rect(0, 0, 300, 200), result.e)
    }

    @Test
    fun appendsDefensiveCopiesOfEveryLineRectangle() {
        val original = Rect(10, 10, 30, 20)
        val source = source()
        val result = AscentYjhLineGroupFactory.create(
            source = source,
            lines = listOf(AscentYjhTextLine("row", original)),
            group = AscentYjhTextGroup("row", fontScale = 1f, isArt = false),
            lineHeight = 5,
        )

        original.offset(100, 100)

        assertEquals(Rect(10, 10, 30, 20), result.l.single())
    }

    @Test
    fun rejectsEmptyLineGroupsInsteadOfIndexingAnAbsentFirstLine() {
        assertThrows(IllegalArgumentException::class.java) {
            AscentYjhLineGroupFactory.create(
                source = source(),
                lines = emptyList(),
                group = AscentYjhTextGroup("empty", fontScale = 1f, isArt = false),
                lineHeight = 1,
            )
        }
    }

    private fun source(
        layout: Rect = Rect(0, 0, 100, 100),
        region: Rect = Rect(0, 0, 100, 100),
        existingLines: List<Rect> = emptyList(),
    ) = AscentYjh(
        a = "source",
        b = Rect(1, 1, 10, 10),
        c = listOf(intArrayOf(1, 2)),
        d = layout,
        e = region,
        f = 3,
        g = 4,
        h = 5,
        i = false,
        j = true,
        k = 6,
        l = existingLines,
        m = 0.4f,
        n = null,
        o = 0.7f,
        p = true,
        q = 7,
        r = listOf(),
        s = null,
        t = true,
    )
}
