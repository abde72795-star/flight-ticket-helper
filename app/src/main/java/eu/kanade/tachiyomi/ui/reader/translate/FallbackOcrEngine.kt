package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap

/** Explicitly selected OCR engines may use a single fallback when no text is found. */
class FallbackOcrEngine(
    private val primary: OcrEngine,
    private val fallback: OcrEngine,
) : OcrEngine {
    override val id = "${primary.id}+fallback-${fallback.id}"

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> =
        primary.recognise(bitmap, sourceLanguage).ifEmpty {
            fallback.recognise(bitmap, sourceLanguage)
        }
}
