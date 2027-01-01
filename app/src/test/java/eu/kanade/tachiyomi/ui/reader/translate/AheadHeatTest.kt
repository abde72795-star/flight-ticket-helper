package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AheadHeatTest {

    @Test
    fun `a cool phone reads ahead without a limit from heat`() {
        assertEquals(Int.MAX_VALUE, AheadHeat.pages(0))
        assertEquals(Int.MAX_VALUE, AheadHeat.pages(1))
    }

    @Test
    fun `a warm phone reads only a little ahead and a hot one not at all`() {
        assertEquals(AheadHeat.WARM_PAGES, AheadHeat.pages(2))
        assertEquals(0, AheadHeat.pages(3))
        assertEquals(0, AheadHeat.pages(6))
    }
}
