package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min

/** Horizontal slices of a long page: each is read with an overlap and owns the lines centred in its core. */
internal object OcrSlicePlanner {
    const val CORE_HEIGHT = 1500
    const val OVERLAP = 100

    /** A centre this far past a core still counts, so a line on a border is never dropped by both slices. */
    private const val BORDER_SLACK = 8

    class Slice(val readArea: Rect, val coreArea: Rect)

    fun plan(width: Int, height: Int): List<Slice> {
        if (width <= 0 || height <= 0) return emptyList()
        val result = ArrayList<Slice>()
        var top = 0
        while (top < height) {
            val coreBottom = min(height, top + CORE_HEIGHT)
            result += Slice(
                readArea = Rect(0, (top - OVERLAP).coerceAtLeast(0), width, min(height, coreBottom + OVERLAP)),
                coreArea = Rect(0, top, width, coreBottom),
            )
            top = coreBottom
        }
        return result
    }

    /**
     * The lines of every slice in page coordinates. [local] holds each slice's lines relative to its read area.
     * A line both neighbours claim is kept once, as the taller (less clipped) reading.
     */
    fun merge(slices: List<Slice>, local: List<List<TextBlock>>): List<TextBlock> {
        val kept = ArrayList<TextBlock>()
        val owners = ArrayList<Int>()
        slices.forEachIndexed { index, slice ->
            for (line in local[index]) {
                val block = line.mapToPage(slice.readArea.left, slice.readArea.top)
                val centre = block.box.centerY()
                if (centre < slice.coreArea.top - BORDER_SLACK || centre >= slice.coreArea.bottom + BORDER_SLACK) continue
                val twin = kept.indices.firstOrNull {
                    owners[it] == index - 1 && sameLine(kept[it], block)
                }
                if (twin == null) {
                    kept += block
                    owners += index
                } else if (block.box.height() > kept[twin].box.height()) {
                    kept[twin] = block
                    owners[twin] = index
                }
            }
        }
        return PaddleOcrMath.orderBlocks(kept)
    }

    private fun sameLine(a: TextBlock, b: TextBlock): Boolean =
        PageWindows.overlaps(a.box, b.box) && abs(a.box.centerY() - b.box.centerY()) * 2 <= min(a.box.height(), b.box.height())
}

/** From a slice's own coordinates to the page's, with the outline OCR measured. */
internal fun TextBlock.mapToPage(offsetX: Int, offsetY: Int): TextBlock = offsetBy(offsetX, offsetY)
// KMK <--
