package eu.kanade.tachiyomi.ui.reader.translate

/** The calls and answers between [AscentDecodeClient] and the decoding process, numbered as Ascent has them. */
internal object AscentDecodeProtocol {
    const val STORE = 1
    const val DECODE = 2
    const val RELEASE = 3

    const val OK = 0
    const val UNDECODABLE = 1
    const val GONE = 2
    const val NO_REGIONS = 3
    const val TOO_LARGE = 4

    const val MAX_FILE = 32 * 1024 * 1024
    const val MAX_PIXELS = 16_000_000L
}
