package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentZrbFactoryTest {

    @Test
    fun mapsEveryBackgroundFieldAndKeepsTheSeparateQ1LayoutRect() {
        val sourceRect = Rect(11, 12, 91, 92)
        val overrideRect = Rect(21, 22, 81, 82)
        val run = intArrayOf(42, 13, 72)
        val source = region(
            bounds = sourceRect,
            scanlineRuns = listOf(run),
            d = Rect(1, 2, 99, 100),
            e = Rect(3, 4, 97, 98),
            f = 5,
            g = 6,
            h = 7,
            i = true,
            j = true,
            k = 8,
            rects = listOf(Rect(9, 10, 90, 91)),
            lineValue = 0.25f,
            s = overrideRect,
        )

        val result = AscentZrbFactory.create(source, name = "page-ocr", scale = 1.75f)
        val zrb = result.region

        assertEquals("page-ocr", zrb.a)
        assertArrayEquals(run, zrb.b.single())
        assertEquals(Rect(1, 2, 99, 100), zrb.c)
        assertEquals(Rect(3, 4, 97, 98), zrb.d)
        assertEquals(overrideRect, zrb.e)
        assertEquals(7, zrb.f)
        assertEquals(true, zrb.g)
        assertEquals(5, zrb.h)
        assertEquals(6, zrb.i)
        assertEquals(true, zrb.j)
        assertEquals(8, zrb.k)
        assertEquals(Rect(9, 10, 90, 91), zrb.l.single())
        assertEquals(0.25f, zrb.m)
        assertEquals(1.75f, zrb.n)
        assertNull(zrb.o)
        assertEquals(sourceRect, result.layoutRectOverride)
        assertEquals(sourceRect, result.layoutRect())

        // The source holds independent Rect/scanline data in zrb and q1.
        source.b.set(0, 0, 1, 1)
        source.s?.set(0, 0, 2, 2)
        run[0] = -1
        assertEquals(Rect(21, 22, 81, 82), zrb.e)
        assertArrayEquals(intArrayOf(42, 13, 72), zrb.b.single())
        assertEquals(Rect(11, 12, 91, 92), result.layoutRect())
    }

    @Test
    fun missingYjhSUsesBForZrbEAndDoesNotCreateQ1Override() {
        val source = region(
            bounds = Rect(11, 12, 91, 92),
            s = null,
        )

        val result = AscentZrbFactory.create(source, name = "root", scale = 0.8f)

        assertEquals(Rect(11, 12, 91, 92), result.region.e)
        assertNull(result.layoutRectOverride)
        assertEquals(Rect(11, 12, 91, 92), result.layoutRect())
        assertNull(result.region.o)
    }

    @Test
    fun childrenUseEmptyNameAndUnitScaleAndRemainNestedInSourceOrder() {
        val first = region(bounds = Rect(1, 2, 10, 12), s = null)
        val second = region(bounds = Rect(20, 30, 40, 50), s = Rect(21, 31, 39, 49))
        val parent = region(bounds = Rect(0, 0, 100, 100), children = listOf(first, second))

        val result = AscentZrbFactory.create(parent, name = "parent", scale = 2.25f)
        val children = result.region.p

        assertEquals(2, children.size)
        assertEquals("", children[0].a)
        assertEquals(1f, children[0].n)
        assertEquals("", children[1].a)
        assertEquals(1f, children[1].n)
        assertEquals(Rect(1, 2, 10, 12), children[0].e)
        assertEquals(Rect(21, 31, 39, 49), children[1].e)

        // Recursive woh.a1 calls also populate the same q1 layout map.
        assertEquals(2, result.layoutRectOverrides.size)
        assertEquals(Rect(1, 2, 10, 12), result.layoutRect(children[0]))
        assertEquals(Rect(20, 30, 40, 50), result.layoutRect(children[1]))
    }

    private fun region(
        bounds: Rect,
        scanlineRuns: List<IntArray> = emptyList(),
        d: Rect = Rect(2, 3, 40, 41),
        e: Rect = Rect(4, 5, 38, 39),
        f: Int = 1,
        g: Int = 2,
        h: Int = 3,
        i: Boolean = false,
        j: Boolean = false,
        k: Int = 4,
        rects: List<Rect> = emptyList(),
        lineValue: Float = 0.5f,
        children: List<AscentYjh> = emptyList(),
        s: Rect? = bounds,
    ) = AscentYjh(
        a = "ignored-by-a1",
        b = Rect(bounds),
        c = scanlineRuns,
        d = Rect(d),
        e = Rect(e),
        f = f,
        g = g,
        h = h,
        i = i,
        j = j,
        k = k,
        l = rects.map(::Rect),
        m = lineValue,
        n = emptyList(),
        o = 0.75f,
        p = true,
        q = 9,
        r = children,
        s = s?.let(::Rect),
        t = true,
    )
}
