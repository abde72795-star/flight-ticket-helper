package eu.kanade.tachiyomi.ui.reader.translate.ascent

import java.util.concurrent.atomic.AtomicReference

/**
 * Port of Ascent PageTranslation.strip progress callbacks.
 * Cache writes and reader invalidation are injected into the Shinpo adapter.
 */
internal class AscentStripProgress(
    private val ahead: Boolean,
    private val onScreen: (() -> FloatArray?)?,
    private val isActive: () -> Boolean,
    private val next: AtomicReference<Float>,
    private val howFar: () -> Int,
    private val turns: AscentTurns,
    private val pageId: () -> String,
    private val storePartial: (key: String, image: ByteArray) -> Unit,
    private val onPageStale: (pageId: String) -> Unit,
) : AscentPageTranslator.Progress {

    private var gaveWay = false

    override fun readingAt(): Float {
        if (ahead) return AHEAD_READING_POSITION
        return runCatching { onScreen?.invoke()?.getOrNull(0) }.getOrNull() ?: 0f
    }

    override fun wanted(part: Float): Boolean {
        if (!isActive()) return false
        next.set(part)
        if (turns.nearerWaits(howFar())) {
            gaveWay = true
            return false
        }
        return true
    }

    override fun soFar(key: String, image: ByteArray) {
        storePartial(key, image)
        if (!ahead) onPageStale(pageId())
    }

    fun gaveWay(): Boolean = gaveWay

    private companion object {
        const val AHEAD_READING_POSITION = -2f
    }
}
