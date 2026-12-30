package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Exact PageTranslation$Languages data used to build Ascent page cache identities.
 *
 * Source: PageTranslation$Languages.getKey() and getFolder() in the original Ascent Smali.
 * The detected flag is intentionally not included in [key]; the lettering suffix is.
 */
internal data class AscentPageTranslationLanguages(
    val source: String,
    val target: String,
    val detected: Boolean,
    val lettering: String = "",
) {
    val key: String
        get() = buildString {
            append(source)
            append('>')
            append(target)
            if (lettering.isNotEmpty()) {
                append('|')
                append(lettering)
            }
        }

    val folder: String
        get() = if (detected) target else "${source}_to_${target}"
}

/**
 * Original PageTranslation page identity helpers.
 *
 * pageId = chapterId + ":" + ReaderPage.index
 * keyOf  = Languages.key + ":" + chapterId + ":" + pageIndex + ":" + imageByteCount
 *
 * The image cache deliberately keys by encoded byte length rather than image hash; the separate
 * page-processing layer appends Arrays.hashCode(imageBytes) where its source calls for it.
 */
internal object AscentReaderPageIdentity {
    fun pageId(chapterId: Long, pageIndex: Int): String =
        chapterId.toString() + ":" + pageIndex

    fun cacheKey(
        languages: AscentPageTranslationLanguages,
        chapterId: Long,
        pageIndex: Int,
        imageBytes: ByteArray,
    ): String = languages.key + ":" + chapterId + ":" + pageIndex + ":" + imageBytes.size
}
