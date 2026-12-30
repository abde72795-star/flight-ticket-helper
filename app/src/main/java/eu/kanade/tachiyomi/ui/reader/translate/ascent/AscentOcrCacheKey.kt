package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Source concatenation used by n9i through pxh.m33565r(modelName, quickSuffix, options).
 * No delimiter is inserted between the three source strings.
 */
internal object AscentOcrCacheKey {
    fun build(
        modelName: String,
        quickSuffix: String,
        options: String,
    ): String = modelName + quickSuffix + options
}
