package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Parser for the comma-delimited a5p.f436s options read by n9i.m30520a().
 * The first segment beginning with the exact `key=` prefix wins; values are not trimmed.
 */
internal class AscentRuntimeOptions(raw: String) {

    private val segments = raw.split(',')

    fun value(key: String): String? {
        require(key.isNotEmpty() && !key.contains('=') && !key.contains(','))
        val prefix = "$key="
        return segments.firstOrNull { it.startsWith(prefix) }?.substring(prefix.length)
    }

    fun boolean(key: String, default: Boolean): Boolean =
        value(key)?.let { it == "1" } ?: default

    fun integer(key: String, default: Int): Int =
        value(key)?.toInt() ?: default

    fun decimal(key: String, default: Float): Float =
        value(key)?.toFloat() ?: default
}
