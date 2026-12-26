package eu.kanade.tachiyomi.ui.reader.ascent

/**
 * Kotlin port of ReaderHost.PageTranslator's public contract.
 *
 * The signatures and default warm() behavior match the extracted Ascent
 * interface. In Ascent, warm() is a no-op default method; it is not evidence
 * of OCR model loading or session creation.
 */
internal interface AscentPageTranslator {

    fun warm(sourceLang: String) = Unit

    fun translate(
        image: ByteArray,
        key: String,
        sourceLang: String,
    ): ByteArray?

    fun translateStrip(
        keys: List<String>,
        images: List<ByteArray>,
        want: Int,
        coreFrom: Int,
        coreTo: Int,
        sourceLang: String,
        targetLang: String,
        moreAbove: Boolean,
        moreBelow: Boolean,
        progress: Progress,
        nextKeys: List<String>,
        nextImages: List<ByteArray>,
    ): Map<String, ByteArray>

    interface Progress {
        fun readingAt(): Float

        fun wanted(part: Float): Boolean

        fun soFar(key: String, image: ByteArray)
    }
}
