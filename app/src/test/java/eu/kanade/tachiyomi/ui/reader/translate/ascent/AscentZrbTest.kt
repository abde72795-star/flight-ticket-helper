package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentZrbTest {

    @Test
    fun backgroundStatePreservesTheParentAndEverySourceNestedRegion() {
        val child = zrb(
            name = "child",
            mainArea = Rect(2, 3, 12, 13),
            lineScale = 2,
            pageOffset = 0,
        )
        val parent = zrb(
            name = "parent",
            mainArea = Rect(1, 2, 20, 22),
            lineScale = 4,
            pageOffset = 0,
            children = listOf(child),
        )

        val state = parent.toBackgroundState(pageOffset = 7)

        assertEquals(Rect(1, 2, 20, 22), state.mainArea)
        assertEquals(1, state.nestedRegions.size)
        assertEquals(Rect(2, 3, 12, 13), state.nestedRegions.single().mainArea)
        assertEquals(2, state.nestedRegions.single().lineScale)
        assertEquals(7, state.nestedRegions.single().pageOffset)
    }

    private fun zrb(
        name: String,
        mainArea: Rect,
        lineScale: Int,
        pageOffset: Int,
        children: List<AscentZrb> = emptyList(),
    ) = AscentZrb(
        a = name,
        b = emptyList(),
        c = Rect(mainArea),
        d = Rect(0, 0, 40, 40),
        e = Rect(mainArea),
        f = lineScale,
        g = true,
        h = 0xff777777.toInt(),
        i = 0xff333333.toInt(),
        j = false,
        k = 0xffeeeeee.toInt(),
        l = listOf(Rect(mainArea)),
        m = 0f,
        n = 0f,
        o = null,
        p = children,
    )
}
