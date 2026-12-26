package eu.kanade.tachiyomi.ui.reader.ascent

import java.io.File

/**
 * The only reader-host data required by Ascent's persistent page cache.
 *
 * These values belong to the embedding reader. The cache algorithm itself
 * is ported from Ascent KeptPages.smali.
 */
internal interface AscentPageHost {
    val cacheFolder: File?
    val installStamp: Long
    val incognito: Boolean
}
