package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/** Which texts the retranslate button sends again: the batches with a text on screen. */
internal object RetranslateScope {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val area: Long
            get() = (right - left).coerceAtLeast(0).toLong() * (bottom - top).coerceAtLeast(0)

        fun overlap(other: Box): Long = Box(
            maxOf(left, other.left),
            maxOf(top, other.top),
            minOf(right, other.right),
            minOf(bottom, other.bottom),
        ).area

        fun distanceTo(x: Int, y: Int): Long {
            val dx = ((left + right) / 2 - x).toLong()
            val dy = ((top + bottom) / 2 - y).toLong()
            return dx * dx + dy * dy
        }
    }

    /** Indexes of the texts in a batch with any text on [visible]; with none on screen, the nearest batch. */
    fun selected(texts: List<String>, boxes: List<Box>, visible: Box): Set<Int> {
        if (texts.isEmpty()) return emptySet()
        val batches = TranslationBatchPlanner.plan(texts).map { batch -> batch.parts.map { it.blockIndex }.toSet() }
        val onScreen = batches.filter { batch -> batch.any { boxes[it].overlap(visible) > 0 } }
        if (onScreen.isNotEmpty()) return onScreen.flatten().toSet()
        val x = (visible.left + visible.right) / 2
        val y = (visible.top + visible.bottom) / 2
        val nearest = boxes.indices.minBy { boxes[it].distanceTo(x, y) }
        return batches.filter { nearest in it }.flatten().toSet()
    }

    /** For each new box, the index of the saved box that is the same bubble, or -1. */
    fun match(current: List<Box>, saved: List<Box>): List<Int> = current.map { box ->
        var best = -1
        var bestScore = MIN_SAME
        saved.forEachIndexed { index, other ->
            val shared = box.overlap(other)
            val union = box.area + other.area - shared
            val score = if (union > 0) shared.toDouble() / union else 0.0
            if (score >= bestScore) {
                best = index
                bestScore = score
            }
        }
        best
    }

    private const val MIN_SAME = 0.5
}
// KMK <--
