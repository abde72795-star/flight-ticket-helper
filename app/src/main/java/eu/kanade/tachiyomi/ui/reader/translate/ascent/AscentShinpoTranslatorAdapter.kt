package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap

/**
 * Batch OCR contract for Ascent's PageTranslator.translateStrip operation.
 *
 * The implementation receives the complete strip once; the caller must preserve key/image
 * ordering, core bounds, want count, context flags, progress and follow-up pages.
 */
internal interface AscentPageOcr {

    data class StripRequest(
        val keys: List<String>,
        val images: List<ByteArray>,
        val want: Int,
        val coreFrom: Int,
        val coreTo: Int,
        val sourceLanguage: String,
        val targetLanguage: String,
        val moreAbove: Boolean,
        val moreBelow: Boolean,
        val nextKeys: List<String>,
        val nextImages: List<ByteArray>,
        val progress: AscentPageTranslator.Progress,
    )

    data class Region(
        val sourceText: String,
        val renderRegion: AscentRenderRegion,
    )

    data class PageRegions(
        val key: String,
        val regions: List<Region>,
    )

    suspend fun recognizeStrip(request: StripRequest): List<PageRegions>
}

/** Image decode/encode is injected to preserve the page format/quality policy of the host. */
internal interface AscentTranslationImageCodec {
    fun decode(image: ByteArray): Bitmap?
    fun encode(bitmap: Bitmap): ByteArray?
}

/** This callback is wired to Shinpo's existing TextTranslator; it does not own providers. */
internal fun interface ShinpoTextTranslation {
    suspend fun translate(
        texts: List<String>,
        sourceLanguage: String,
        targetLanguage: String,
    ): List<String>?
}

/**
 * Adapter between Ascent PageTranslator and Shinpo's existing text translation function.
 *
 * translateStrip invokes the Ascent OCR adapter exactly once for the whole strip, preserving
 * page grouping and context. Only recognized text is sent to Shinpo's current translator.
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
        val progress = object : AscentPageTranslator.Progress {
            override fun readingAt(): Float = 0f
            override fun wanted(part: Float): Boolean = true
            override fun soFar(key: String, image: ByteArray) = Unit
        }
        val request = AscentPageOcr.StripRequest(
            keys = listOf(key),
            images = listOf(image),
            want = 1,
            coreFrom = 0,
            coreTo = 0,
            sourceLanguage = sourceLanguage,
            targetLanguage = currentTargetLanguage(),
            moreAbove = false,
            moreBelow = false,
            nextKeys = emptyList(),
            nextImages = emptyList(),
            progress = progress,
        )
        val recognized = ocr.recognizeStrip(request)
        val regions = recognized.firstOrNull { it.key == key }?.regions.orEmpty()
        if (regions.isEmpty()) return ByteArray(0)
        val translated = textTranslation.translate(
            regions.map(AscentPageOcr.Region::sourceText),
            sourceLanguage,
            currentTargetLanguage(),
        ) ?: return null
        if (translated.size != regions.size) return null
        return renderTranslatedPage(image, regions, translated)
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
        require(keys.size == images.size) {
            "Strip keys and images must have the same size"
        }
        require(nextKeys.size == nextImages.size) {
            "Follow-up keys and images must have the same size"
        }
        if (keys.isEmpty()) return emptyMap()

        // One Ascent OCR call for the entire strip, not one call per page.
        val recognizedPages = ocr.recognizeStrip(
            AscentPageOcr.StripRequest(
                keys = keys,
                images = images,
                want = want,
                coreFrom = coreFrom,
                coreTo = coreTo,
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                moreAbove = moreAbove,
                moreBelow = moreBelow,
                nextKeys = nextKeys,
                nextImages = nextImages,
                progress = progress,
            ),
        )
        val recognizedByKey = recognizedPages.associateBy(AscentPageOcr.PageRegions::key)
        val result = LinkedHashMap<String, ByteArray>()
        data class PendingPage(
            val index: Int,
            val key: String,
            val regions: List<AscentPageOcr.Region>,
        )

        val pending = ArrayList<PendingPage>()
        val texts = ArrayList<String>()
        for (index in keys.indices) {
            val key = keys[index]
            if (!progress.wanted((index + 1).toFloat() / keys.size.toFloat())) break
            val regions = recognizedByKey[key]?.regions ?: continue
            if (regions.isEmpty()) {
                result[key] = ByteArray(0)
                continue
            }
            pending += PendingPage(index, key, regions)
            texts += regions.map(AscentPageOcr.Region::sourceText)
        }

        // Use Shinpo's existing list-based text service once for the complete strip.
        val translatedTexts = if (texts.isEmpty()) {
            emptyList()
        } else {
            textTranslation.translate(texts, sourceLanguage, targetLanguage) ?: return null
        }
        if (translatedTexts.size != texts.size) return null

        var translatedOffset = 0
        for (page in pending) {
            val pageTexts = translatedTexts.subList(
                translatedOffset,
                translatedOffset + page.regions.size,
            )
            translatedOffset += page.regions.size
            val translated = renderTranslatedPage(
                image = images[page.index],
                regions = page.regions,
                translatedTexts = pageTexts,
            ) ?: continue
            result[page.key] = translated
            progress.soFar(page.key, translated)
        }
        return result
    }

    private suspend fun renderTranslatedPage(
        image: ByteArray,
        regions: List<AscentPageOcr.Region>,
        translatedTexts: List<String>,
    ): ByteArray? {
        if (regions.size != translatedTexts.size) return null
        val bitmap = imageCodec.decode(image) ?: return null
        try {
            val translatedRegions = regions.mapIndexed { index, region ->
                region.renderRegion.copy(translatedText = translatedTexts[index])
            }
            if (!renderPage(bitmap, translatedRegions)) return null
            return imageCodec.encode(bitmap)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }
}
