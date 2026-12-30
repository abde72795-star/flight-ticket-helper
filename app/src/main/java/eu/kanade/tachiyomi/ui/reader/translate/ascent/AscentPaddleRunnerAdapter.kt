package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap

/** Adapter that exposes the real b2k page OCR engine as a single-page Paddle route. */
internal fun interface AscentPaddlePageRecognizer {
    suspend fun recognize(
        pixels: IntArray,
        width: Int,
        height: Int,
        language: AscentOcrModelRegistry.Language,
    ): AscentPaddlePageOcrEngine.PageResult?
}

/** Style/layout resolver is delegated to the csb style port, not guessed in the OCR bridge. */
internal fun interface AscentOcrRenderRegionFactory {
    fun create(detectedText: AscentPaddlePageOcrEngine.DetectedText): AscentRenderRegion
}

/**
 * Converts the encoded page into ARGB pixels, invokes the Ascent detector/recognizer, and
 * maps each accepted quadrilateral into the csb render-region contract.
 */
internal class AscentPaddleRunnerAdapter(
    private val imageCodec: AscentTranslationImageCodec,
    private val recognizerForLanguage: (AscentOcrModelRegistry.Language) -> AscentPaddlePageRecognizer?,
    private val renderRegionFactory: AscentOcrRenderRegionFactory,
) : AscentPaddleRunner {

    override suspend fun recognize(
        image: ByteArray,
        language: AscentOcrModelRegistry.Language,
        sourceSwitchOrdinal: Int,
    ): List<AscentPageOcr.Region>? {
        val recognizer = recognizerForLanguage(language) ?: return null
        val bitmap = imageCodec.decode(image) ?: return null
        try {
            val width = bitmap.width
            val height = bitmap.height
            if (width <= 0 || height <= 0) return null
            val pixelCount = Math.multiplyExact(width, height)
            val pixels = IntArray(pixelCount)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

            val result = recognizer.recognize(
                pixels = pixels,
                width = width,
                height = height,
                language = language,
            ) ?: return null

            return result.texts.map { detected ->
                AscentPageOcr.Region(
                    sourceText = detected.text,
                    renderRegion = renderRegionFactory.create(detected),
                )
            }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }
}
