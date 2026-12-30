package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Direct enum port of Ascent n9i.l()'s m9i return value.
 *
 * The four source constants and their declaration order are:
 * READY, FETCHING, FAILED, NONE.
 * UNKNOWN is a defensive adapter state for an invalid value crossing a non-enum boundary;
 * it is not an additional Ascent runtime state.
 */
internal enum class AscentPaddleAvailability {
    READY,
    FETCHING,
    FAILED,
    NONE,
    UNKNOWN;

    companion object {
        fun fromSourceOrdinal(ordinal: Int): AscentPaddleAvailability =
            entries.getOrNull(ordinal) ?: UNKNOWN
    }
}
