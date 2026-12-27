package eu.kanade.tachiyomi.ui.reader.translate

/** How an oversized ordinary page is decoded, after Ascent's a5p (m264z). */
internal object AscentPageDecode {
    private const val TARGET_PIXELS = 20_000_000L

    /**
     * The `inSampleSize` for a page: 1 within [limit]; above it, halved until it holds 20 million pixels.
     * Null for an oversized long strip (height above four widths), which Ascent slices instead of shrinking.
     */
    fun sampleSize(width: Int, height: Int, limit: Long): Int? {
        if (width.toLong() * height <= limit) return 1
        if (height > width.toLong() * 4) return null
        var sample = 1
        while ((width / sample).toLong() * (height / sample) > TARGET_PIXELS) sample *= 2
        return sample
    }
}
