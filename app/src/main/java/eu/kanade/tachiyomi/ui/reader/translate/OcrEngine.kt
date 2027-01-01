package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap

/** Single OCR contract for the Chromium Lens page service. */
interface OcrEngine {
    val id: String

    suspend fun warm(sourceLanguage: String) = Unit

    suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock>
}
