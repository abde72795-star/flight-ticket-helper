package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap

/**
 * The OCR adapter uses Ascent's woh/znh/n9i/b2k implementation. It receives adjacent page
 * context so the recognizer can apply the same cross-page/script reasoning as Ascent.
 */
internal interface AscentPageOcr {
    data class Context(
        val pageKey: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val previousImage: ByteArray?,
        val followingImage: ByteArray?,
        val coreFrom: Int,
        val coreTo: Int,
        val want: Int,
        val moreAbove: Boolean,
        val moreBelow: Boolean,
    )

    data class Region(
        val sourceText: String,
        val renderRegion: AscentRenderRegion,
    )

    suspend fun recognize(image: ByteArray, context: Context): List<Region>
}

/** Image decode/encode is injected to preserve the page format/quality policy of the host. */
internal interface AscentTranslationImageCodec {
    fun decode(image: ByteArray): Bitmap?
    fun encode(bitmap: Bitmap): ByteArray?
}

/** This callback is wired to Shinpo's existing TextTranslator; it does not own providers. */
internal fun interface ShinpoTextTranslation {
    suspend fun translate(text: String, sourceLanguage: String, targetLanguage: String): String?
}

/**
 * Adapter between PageTranslation and Shinpo's text translation function.
 *
 * It preserves the original Ascent translate/translateStrip method contract. OCR regions
 * and rendering are provided by Ascent; only the text-translation operation is delegated
 * to the existing Shinpo TextTranslator callback.
 */
internal class AscentShinpoTranslatorAdapter(
    private val ocr: AscentPageOcr,
    private val imageCodec: AscentTranslationImageCodec,
    private val textTranslation: ShinpoTextTranslation,
    private val renderPage: (Bitmap, List<AscentRenderRegion>) -> Boolean,
    private val currentTargetLanguage: () -> String,
) : AscentPageTranslator {

    override suspend fun translate(
        image: ByteArray,
        key: String,
        sourceLanguage: String,
    ): ByteArray? {
        return translateImage(
            image = image,
            context = AscentPageOcr.Context(
                pageKey = key,
                sourceLanguage = sourceLanguage,
                targetLanguage = currentTargetLanguage(),
                previousImage = null,
                followingImage = null,
                coreFrom = 0,
                coreTo = 0,
                want = 0,
                moreAbove = false,
                moreBelow = false,
            ),
        )
    }

    override suspend fun translateStrip(
        keys: List<String>,
        images: List<ByteArray>,
        want: Int,
        coreFrom: Int,
        coreTo: Int,
        sourceLanguage: String,
        targetLanguage: String,
        moreAbove: Boolean,
        moreBelow: Boolean,
        progress: AscentPageTranslator.Progress,
        nextKeys: List<String>,
        nextImages: List<ByteArray>,
    ): Map<String, ByteArray>? {
        require(keys.size == images.size) { "Strip keys and images must have the same size" }
        require(nextKeys.size == nextImages.size) { "Follow-up keys and images must have the same size" }
        if (keys.isEmpty()) return emptyMap()

        val output = LinkedHashMap<String, ByteArray>()
        val total = keys.size
        for (index in keys.indices) {
            if (!progress.wanted((index + 1).toFloat() / total.toFloat())) break

            val previousImage = images.getOrNull(index - 1)
            val followingImage = images.getOrNull(index + 1)
                ?: nextImages.firstOrNull()

            val context = AscentPageOcr.Context(
                pageKey = keys[index],
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                previousImage = previousImage,
                followingImage = followingImage,
                coreFrom = coreFrom,
                coreTo = coreTo,
                want = want,
                moreAbove = moreAbove || index > 0,
                moreBelow = moreBelow || index < keys.lastIndex || nextImages.isNotEmpty(),
            )

            val translated = translateImage(images[index], context) ?: continue
            output[keys[index]] = translated
            progress.soFar(keys[index], translated)
        }
        return output
    }

    private suspend fun translateImage(
        image: ByteArray,
        context: AscentPageOcr.Context,
    ): ByteArray? {
        val bitmap = imageCodec.decode(image) ?: return null
        try {
            val recognized = ocr.recognize(image, context)
            if (recognized.isEmpty()) return ByteArray(0)

            val translatedRegions = ArrayList<AscentRenderRegion>(recognized.size)
            for (region in recognized) {
                val translatedText = textTranslation.translate(
                    text = region.sourceText,
                    sourceLanguage = context.sourceLanguage,
                    targetLanguage = context.targetLanguage,
                ) ?: return null
                translatedRegions += region.renderRegion.copy(translatedText = translatedText)
            }

            if (!renderPage(bitmap, translatedRegions)) return null
            return imageCodec.encode(bitmap)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }
}
