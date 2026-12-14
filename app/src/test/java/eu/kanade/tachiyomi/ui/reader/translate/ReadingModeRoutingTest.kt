package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReadingModeRoutingTest {

    @Test
    fun `fastest remains ML Kit only`() {
        assertEquals(ReadingEngineRoute.ML_KIT, ReadingMode.forLevel(0, "ja").engineRoute("ja"))
        assertEquals(ReadingEngineRoute.ML_KIT, ReadingMode.forLevel(0, "en").engineRoute("en"))
    }

    @Test
    fun `balanced routes Japanese and Korean through script aware recognition`() {
        assertEquals(ReadingEngineRoute.ML_PLUS_PP, ReadingMode.forLevel(1, "ja").engineRoute("ja"))
        assertEquals(ReadingEngineRoute.ML_PLUS_PP, ReadingMode.forLevel(1, "ko").engineRoute("ko"))
        assertEquals(ReadingEngineRoute.PP_MANGA_V6, ReadingMode.forLevel(1, "zh").engineRoute("zh"))
        assertEquals(ReadingEngineRoute.PP_V6_QUICK, ReadingMode.forLevel(1, "en").engineRoute("en"))
    }

    @Test
    fun `careful avoids horizontal only V6 for vertical scripts`() {
        assertEquals(ReadingEngineRoute.ML_PLUS_PP, ReadingMode.forLevel(2, "auto").engineRoute("auto"))
        assertEquals(ReadingEngineRoute.PP_MANGA_V6, ReadingMode.forLevel(2, "ja").engineRoute("ja"))
        assertEquals(ReadingEngineRoute.PP_MANGA_V6, ReadingMode.forLevel(2, "zh").engineRoute("zh"))
        assertEquals(ReadingEngineRoute.PP_V5_VERTICAL, ReadingMode.forLevel(2, "ko").engineRoute("ko"))
        assertEquals(ReadingEngineRoute.PP_V6_QUICK, ReadingMode.forLevel(2, "en").engineRoute("en"))
    }
}
