package eu.kanade.tachiyomi.ui.reader.translate.ascent

/** Adapter that exposes the b2k page OCR engine as a single-page Paddle route. */
internal fun interface AscentPaddlePageRecognizer {
    suspend fun recognize(
        pixels: IntArray,
        width: Int,
        height: Int,
        language: AscentOcrModelRegistry.Language,
    ): AscentPaddlePageOcrEngine.PageResult?
}

internal fun interface AscentOcrRenderRegionFactory {
    fun create(detectedText: AscentPaddlePageOcrEngine.DetectedText): AscentRenderRegion
}

/** Converts the encoded page into ARGB pixels and maps accepted detections into csb regions. */
internal class AscentPaddleRunnerAdapter(
    private val imageCodec: AscentTranslationImageCodec,
    private val recognizerForLanguage: (AscentOcrModelRegistry.Language) -> AscentPaddlePageRecognizer?,
    private val renderRegionFactory: AscentOcrRenderRegionFactory,
) : AscentPaddleRunner {

    override suspend fun recognize(
        image: ByteArray,
        language: AscentOcrModelRegistry.Language,
    ): List<AscentPageOcr.Region>? {
        val bitmap = imageCodec.decode(image) ?: return null
        try {
            // Source h1n format + alpha sampling runs before selecting an OCR model or detector.
            // The encoded format check avoids treating every ARGB bitmap as a transparent page.
            if (AscentTransparentImageFilter.shouldSkip(image, bitmap)) return emptyList()

            val recognizer = recognizerForLanguage(language) ?: return null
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
