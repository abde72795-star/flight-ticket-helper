package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OcrEngineModeTest {
    @Test
    fun `new and legacy automatic settings select Ascent Auto`() {
        assertEquals(OcrEngineMode.ASCENT_AUTO, OcrEngineMode.fromId("auto"))
        assertEquals(OcrEngineMode.ASCENT_AUTO, OcrEngineMode.fromId("smart"))
        assertEquals(OcrEngineMode.ASCENT_AUTO, OcrEngineMode.fromId("automatic"))
        assertEquals(OcrEngineMode.ASCENT_AUTO, OcrEngineMode.fromId("unknown-retired-engine"))
    }

    @Test
    fun `explicit manual selections remain manual`() {
        assertEquals(OcrEngineMode.PADDLE, OcrEngineMode.fromId("paddle"))
        assertEquals(OcrEngineMode.PADDLE, OcrEngineMode.fromId("PADDLE"))
        assertEquals(OcrEngineMode.PADDLE_V5, OcrEngineMode.fromId("paddle-v5"))
        assertEquals(OcrEngineMode.MLKIT, OcrEngineMode.fromId("mlkit"))
        assertEquals(OcrEngineMode.NCNN, OcrEngineMode.fromId("ncnn"))
        assertEquals(OcrEngineMode.CHROMIUM_LENS, OcrEngineMode.fromId("chromium-lens"))
    }
}
