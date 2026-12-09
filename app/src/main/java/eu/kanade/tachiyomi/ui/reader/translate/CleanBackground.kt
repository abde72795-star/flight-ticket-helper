package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import java.io.File

/**
 * Art already rebuilt by a model, kept per page image and model only: another font, translator or OCR engine
 * pastes it back, and the model runs just on what was never rebuilt.
 */
internal class CleanBackground(private val root: File, private val maxBytes: Long = 150L * 1024 * 1024) {

    fun erase(
        imageHash: String,
        bitmap: Bitmap,
        area: Rect,
        run: (Rect) -> Boolean,
    ): Boolean {
        val directory = File(root, imageHash)
        val saved = directory.listFiles().orEmpty().mapNotNull { file ->
            val n = file.name.removeSuffix(".png").split('_').mapNotNull { it.toIntOrNull() }
            if (n.size == 4) file to Rect(n[0], n[1], n[2], n[3]) else null
        }
        val canvas = Canvas(bitmap)
        val covered = mutableListOf<IntArray>()
        for ((file, rect) in saved) {
            if (!Rect.intersects(rect, area)) continue
            val patch = BitmapFactory.decodeFile(file.absolutePath) ?: continue
            canvas.save()
            canvas.clipRect(area)
            canvas.drawBitmap(patch, rect.left.toFloat(), rect.top.toFloat(), null)
            canvas.restore()
            patch.recycle()
            covered.add(intArrayOf(rect.left, rect.top, rect.right, rect.bottom))
        }
        directory.setLastModified(System.currentTimeMillis())
        val missing = uncovered(intArrayOf(area.left, area.top, area.right, area.bottom), covered) ?: return true
        // A small margin, so the next reading with a slightly different box needs no new run.
        val grown = Rect(missing[0], missing[1], missing[2], missing[3]).apply {
            inset(-MARGIN, -MARGIN)
            intersect(0, 0, bitmap.width, bitmap.height)
        }
        if (!run(grown)) return false
        runCatching {
            directory.mkdirs()
            val patch = Bitmap.createBitmap(bitmap, grown.left, grown.top, grown.width(), grown.height())
            File(directory, "${grown.left}_${grown.top}_${grown.right}_${grown.bottom}.png").outputStream().use {
                patch.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            if (patch !== bitmap) patch.recycle()
            trim()
        }
        return true
    }

    /** Drops the saved patches of one page, so it is erased again from scratch. */
    fun forget(imageHash: String) {
        File(root, imageHash).deleteRecursively()
    }

    fun clear() {
        root.deleteRecursively()
    }

    private fun trim() {
        val pages = root.listFiles().orEmpty().sortedBy { it.lastModified() }
        val sizes = pages.associateWith { page -> page.listFiles().orEmpty().sumOf { it.length() } }
        var total = sizes.values.sum()
        for (page in pages) {
            if (total <= maxBytes) break
            total -= sizes.getValue(page)
            page.deleteRecursively()
        }
    }

    companion object {
        private const val MARGIN = 8

        /** Slivers this thin come from OCR jitter, not from lettering that still shows. */
        private const val SLIVER = 6

        /** Bounds of the part of [area] outside every one of [covered] (left, top, right, bottom). */
        fun uncovered(area: IntArray, covered: List<IntArray>): IntArray? {
            var pieces = listOf(area)
            for (c in covered) {
                pieces = pieces.flatMap { p ->
                    if (c[0] >= p[2] || c[2] <= p[0] || c[1] >= p[3] || c[3] <= p[1]) {
                        listOf(p)
                    } else {
                        val top = maxOf(p[1], c[1])
                        val bottom = minOf(p[3], c[3])
                        listOf(
                            intArrayOf(p[0], p[1], p[2], top),
                            intArrayOf(p[0], bottom, p[2], p[3]),
                            intArrayOf(p[0], top, maxOf(p[0], c[0]), bottom),
                            intArrayOf(minOf(p[2], c[2]), top, p[2], bottom),
                        ).filter { it[2] > it[0] && it[3] > it[1] }
                    }
                }
            }
            val left = pieces.filter { it[2] - it[0] > SLIVER && it[3] - it[1] > SLIVER }
            if (left.isEmpty()) return null
            return intArrayOf(left.minOf { it[0] }, left.minOf { it[1] }, left.maxOf { it[2] }, left.maxOf { it[3] })
        }
    }
}
// KMK <--
