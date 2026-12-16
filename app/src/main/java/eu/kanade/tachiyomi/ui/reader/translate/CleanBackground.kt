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
        // A patch file is named by the rectangle it was asked for, then where its picture starts.
        val saved = directory.listFiles().orEmpty().mapNotNull { file ->
            val n = file.name.removeSuffix(".png").split('_').mapNotNull { it.toIntOrNull() }
            if (n.size == 6) Triple(file, Rect(n[0], n[1], n[2], n[3]), n[4] to n[5]) else null
        }
        val canvas = Canvas(bitmap)
        val covered = mutableListOf<IntArray>()
        for ((file, rect, origin) in saved) {
            if (!Rect.intersects(rect, area)) continue
            val patch = BitmapFactory.decodeFile(file.absolutePath) ?: continue
            canvas.save()
            canvas.clipRect(Rect(area).apply { inset(-REACH, -REACH) })
            canvas.drawBitmap(patch, origin.first.toFloat(), origin.second.toFloat(), null)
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
        // A model may also repair a little outside what it was asked for, so that is watched too.
        val around = Rect(grown).apply {
            inset(-REACH, -REACH)
            intersect(0, 0, bitmap.width, bitmap.height)
        }
        val snapshotPixels = around.width().toLong() * around.height().toLong()
        if (snapshotPixels > MAX_PATCH_PIXELS) return run(grown)
        val before = try {
            IntArray(snapshotPixels.toInt())
        } catch (_: OutOfMemoryError) {
            return run(grown)
        }
        bitmap.getPixels(before, 0, around.width(), around.left, around.top, around.width(), around.height())
        if (!run(grown)) return false
        runCatching {
            directory.mkdirs()
            val after = IntArray(before.size)
            bitmap.getPixels(after, 0, around.width(), around.left, around.top, around.width(), around.height())
            val patch = Bitmap.createBitmap(
                changesOnly(before, after),
                around.width(),
                around.height(),
                Bitmap.Config.ARGB_8888,
            )
            try {
                val name = listOf(
                    grown.left,
                    grown.top,
                    grown.right,
                    grown.bottom,
                    around.left,
                    around.top,
                ).joinToString("_") + ".png"
                File(directory, name).outputStream().use {
                    patch.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            } finally {
                patch.recycle()
            }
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
        private const val MARGIN = 4
        private const val MAX_PATCH_PIXELS = 512_000L

        /** How far outside the asked rectangle a repair is kept and pasted back. */
        private const val REACH = 64

        /**
         * [after] with every pixel that did not change made transparent, so that pasting a patch never brings
         * back lettering another patch has erased.
         */
        fun changesOnly(before: IntArray, after: IntArray): IntArray =
            IntArray(after.size) { if (after[it] == before[it]) 0 else after[it] }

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
