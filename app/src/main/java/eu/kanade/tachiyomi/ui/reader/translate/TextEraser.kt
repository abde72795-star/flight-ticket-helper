package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import logcat.LogPriority
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import tachiyomi.core.common.util.system.logcat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Removes lettering drawn over artwork: only the pixels of the strokes are masked, then rebuilt from
 * their surroundings. Flat bubbles are left to the faster plain fill.
 */
internal object TextEraser {

    private val available by lazy {
        runCatching { OpenCVLoader.initLocal() }
            .onFailure { logcat(LogPriority.WARN, it) { "OpenCV is not available" } }
            .getOrDefault(false)
    }

    /** True when most of the ring around [area] has the colour [background]. */
    fun isFlat(bitmap: Bitmap, area: Rect, background: Int): Boolean {
        var total = 0
        var close = 0
        fun take(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= bitmap.width || y >= bitmap.height) return
            val c = bitmap.getPixel(x, y)
            total++
            val difference = abs(Color.red(c) - Color.red(background)) +
                abs(Color.green(c) - Color.green(background)) + abs(Color.blue(c) - Color.blue(background))
            if (difference <= FLAT_DIFFERENCE) close++
        }
        val step = max(1, max(area.width(), area.height()) / 80)
        for (x in area.left until area.right step step) {
            take(x, area.top - 2)
            take(x, area.bottom + 1)
        }
        for (y in area.top until area.bottom step step) {
            take(area.left - 2, y)
            take(area.right + 1, y)
        }
        return total > 0 && close >= total * FLAT_SHARE
    }

    /**
     * Estimates the baseline angle from OCR-bounded glyph components. It never scans outside
     * the OCR region, rejects edge contours (usually balloon borders), specks, vertical layouts,
     * and multi-row regions without one dominant baseline. Zero means no safe rotation was found.
     */
    fun estimateRotation(bitmap: Bitmap, area: Rect): Float {
        if (!available || area.width() < 24 || area.height() < 8 || area.width() < area.height() * 1.25f) return 0f
        val clipped = Rect(area)
        if (!clipped.intersect(0, 0, bitmap.width, bitmap.height)) return 0f
        return runCatching {
            val patch = Bitmap.createBitmap(bitmap, clipped.left, clipped.top, clipped.width(), clipped.height())
            val mats = ArrayList<Mat>()
            try {
                val rgba = matFor(mats)
                Utils.bitmapToMat(patch, rgba)
                val gray = matFor(mats)
                Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
                val candidates = ArrayList<Pair<Float, Float>>()
                for (thresholdType in intArrayOf(
                    Imgproc.THRESH_BINARY_INV or Imgproc.THRESH_OTSU,
                    Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU,
                )) {
                    val binary = matFor(mats)
                    Imgproc.threshold(gray, binary, 0.0, 255.0, thresholdType)
                    val labels = matFor(mats)
                    val stats = matFor(mats)
                    val centroids = matFor(mats)
                    val count = Imgproc.connectedComponentsWithStats(binary, labels, stats, centroids, 8, CvType.CV_32S)
                    val centers = ArrayList<Pair<Double, Double>>()
                    val maxComponentArea = clipped.width() * clipped.height() * 0.12
                    val values = IntArray(5)
                    for (label in 1 until count) {
                        stats.get(label, 0, values)
                        val left = values[Imgproc.CC_STAT_LEFT]
                        val top = values[Imgproc.CC_STAT_TOP]
                        val width = values[Imgproc.CC_STAT_WIDTH]
                        val height = values[Imgproc.CC_STAT_HEIGHT]
                        val pixels = values[Imgproc.CC_STAT_AREA]
                        if (left <= 0 || top <= 0 || left + width >= clipped.width() - 1 ||
                            top + height >= clipped.height() - 1 || pixels < 2 || pixels > maxComponentArea ||
                            width > clipped.width() * 0.40f || height > clipped.height() * 0.65f
                        ) {
                            continue
                        }
                        centers += (left + width / 2.0) to (top + height / 2.0)
                        if (centers.size >= 160) break
                    }
                    if (centers.size < 4) continue
                    val meanX = centers.sumOf { it.first } / centers.size
                    val meanY = centers.sumOf { it.second } / centers.size
                    var xx = 0.0
                    var yy = 0.0
                    var xy = 0.0
                    for ((x, y) in centers) {
                        val dx = x - meanX
                        val dy = y - meanY
                        xx += dx * dx
                        yy += dy * dy
                        xy += dx * dy
                    }
                    if (xx <= 1.0) continue
                    val discriminant = kotlin.math.sqrt((xx - yy) * (xx - yy) + 4.0 * xy * xy)
                    val major = (xx + yy + discriminant) / 2.0
                    val minor = (xx + yy - discriminant) / 2.0
                    val coherence = 1.0 - minor / major.coerceAtLeast(1.0)
                    val span = (centers.maxOf { it.first } - centers.minOf { it.first }) / clipped.width()
                    if (coherence < 0.72 || span < 0.20) continue
                    val degrees = Math.toDegrees(0.5 * kotlin.math.atan2(2.0 * xy, xx - yy))
                    val accepted = normaliseTextRotation(degrees)
                    if (kotlin.math.abs(accepted) >= 1.2f) {
                        candidates += accepted to (coherence.toFloat() * span.toFloat())
                    }
                }
                candidates.maxByOrNull { it.second }?.first ?: 0f
            } finally {
                mats.forEach { it.release() }
                if (!patch.isRecycled) patch.recycle()
            }
        }.onFailure { logcat(LogPriority.DEBUG, it) { "Could not estimate OCR text baseline angle" } }.getOrDefault(0f)
    }

    private fun matFor(mats: MutableList<Mat>) = Mat().also(mats::add)

    /** Accept credible text-line slopes through 60 degrees; reject near-vertical or ambiguous blocks. */
    internal fun normaliseTextRotation(degrees: Double): Float {
        if (!degrees.isFinite()) return 0f
        var angle = degrees
        // Reduce equivalent baseline directions modulo 180 degrees only.
        // Preserve steep but readable captions through 60 degrees; reject near-vertical
        // directions rather than folding them into shallow angles and rotating artwork.
        while (angle > 90.0) angle -= 180.0
        while (angle < -90.0) angle += 180.0
        return angle.takeIf { kotlin.math.abs(it) in 1.2..60.0 }?.toFloat() ?: 0f
    }

    /** Rebuilds the art under the text in [area]. False when it could not, so the caller fills instead. */
    // KMK: [outlines] are the exact OCR text outlines (8 floats each, already grown by the erase margin);
    // when given, only pixels inside them can be erased.
    fun erase(bitmap: Bitmap, area: Rect, ocrLines: List<Rect> = listOf(area), outlines: List<List<Float>> = emptyList()): Boolean {
        if (area.width() < 4 || area.height() < 4 || !available) return false
        return runCatching { inpaint(bitmap, area, ocrLines, outlines) }
            .onFailure { logcat(LogPriority.WARN, it) { "Could not restore the background under a text block" } }
            .getOrDefault(false)
    }

    private fun inpaint(bitmap: Bitmap, area: Rect, ocrLines: List<Rect>, outlines: List<List<Float>>): Boolean {
        val outer = Rect(area).apply { inset(-CONTEXT_PX, -CONTEXT_PX) }
        if (!outer.intersect(0, 0, bitmap.width, bitmap.height)) return false
        val inside = org.opencv.core.Rect(
            max(0, area.left - outer.left),
            max(0, area.top - outer.top),
            min(area.width(), outer.right - area.left),
            min(area.height(), outer.bottom - area.top),
        )
        val patch = Bitmap.createBitmap(outer.width(), outer.height(), Bitmap.Config.ARGB_8888)
        val pixels = IntArray(outer.width() * outer.height())
        bitmap.getPixels(pixels, 0, outer.width(), outer.left, outer.top, outer.width(), outer.height())
        patch.setPixels(pixels, 0, outer.width(), 0, 0, outer.width(), outer.height())

        val mats = ArrayList<Mat>()
        fun mat() = Mat().also { mats.add(it) }
        try {
            val rgba = mat()
            Utils.bitmapToMat(patch, rgba)
            val rgb = mat()
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            val gray = mat()
            Imgproc.cvtColor(rgb, gray, Imgproc.COLOR_RGB2GRAY)

            // Letters are thin compared with the block: top-hat finds light strokes, black-hat dark ones.
            val side = (min(area.width(), area.height()) / 3).coerceIn(9, 41) or 1
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(side.toDouble(), side.toDouble()))
                .also { mats.add(it) }
            val light = mat()
            val dark = mat()
            Imgproc.morphologyEx(gray, light, Imgproc.MORPH_TOPHAT, kernel)
            Imgproc.morphologyEx(gray, dark, Imgproc.MORPH_BLACKHAT, kernel)
            val strokes = mat()
            Core.max(light, dark, strokes)
            val found = mat()
            val threshold = Imgproc.threshold(strokes, found, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            if (threshold < MIN_CONTRAST) Imgproc.threshold(strokes, found, MIN_CONTRAST, 255.0, Imgproc.THRESH_BINARY)

            // Recover faint/anti-aliased stroke fragments missed by the global Otsu threshold.
            // Adaptive threshold is applied to the top-hat/black-hat response, not raw artwork,
            // so it is less likely to turn manga texture into a full-page mask.
            val adaptive = mat()
            val adaptiveSide = (min(area.width(), area.height()) / 3).coerceIn(11, 41) or 1
            // KMK -->
            // A pixel counts only when it stands ABOVE its neighbourhood (negative C). With +4 every flat
            // pixel passed (0 > mean - 4), the whole block became one blob, dropOutline removed it with the
            // letters fused in, and the text stayed while the erase still reported success.
            val letters = mat()
            found.copyTo(letters)
            Imgproc.adaptiveThreshold(
                strokes,
                adaptive,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY,
                adaptiveSide,
                -ADAPTIVE_LIFT,
            )
            // KMK <--
            Core.bitwise_or(found, adaptive, found)

            // Only strokes inside the expanded OCR block are masked. Keep the entire detected
            // region available so incomplete OCR ink components can be joined before inpainting.
            val region = found.submat(inside).also { mats.add(it) }
            val kept = mat()
            region.copyTo(kept)
            dropOutline(kept, mats)
            val closeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
                .also { mats.add(it) }
            Imgproc.morphologyEx(kept, kept, Imgproc.MORPH_CLOSE, closeKernel)
            val mask = Mat.zeros(found.size(), found.type()).also { mats.add(it) }
            val target = mask.submat(inside).also { mats.add(it) }
            kept.copyTo(target)
            // Use every OCR line as a geometric guard, not only the union rectangle supplied by
            // the renderer. This keeps fragmented/short line detections from leaving stray glyphs
            // while preventing the adaptive threshold from expanding into unrelated artwork.
            val lineGuard = Mat.zeros(mask.size(), mask.type()).also { mats.add(it) }
            val guardRects = ocrLines.ifEmpty { listOf(area) }.mapNotNull { line ->
                val left = (line.left - outer.left - LINE_GUARD_MARGIN).coerceIn(0, mask.cols())
                val top = (line.top - outer.top - LINE_GUARD_MARGIN).coerceIn(0, mask.rows())
                val right = (line.right - outer.left + LINE_GUARD_MARGIN).coerceIn(0, mask.cols())
                val bottom = (line.bottom - outer.top + LINE_GUARD_MARGIN).coerceIn(0, mask.rows())
                if (right <= left || bottom <= top) null else org.opencv.core.Rect(left, top, right - left, bottom - top)
            }
            // KMK -->
            val polygons = outlines.filter { it.size == 8 }
            if (polygons.isEmpty()) {
                guardRects.forEach { lineGuard.submat(it).also { sub -> mats.add(sub) }.setTo(Scalar(255.0)) }
            } else {
                // Exact OCR outlines, turned with the text: a slanted line erases only its own strip.
                val shapes = polygons.map { corners ->
                    MatOfPoint(
                        *Array(4) { i ->
                            Point((corners[i * 2] - outer.left).toDouble(), (corners[i * 2 + 1] - outer.top).toDouble())
                        },
                    ).also { mats.add(it) }
                }
                Imgproc.fillPoly(lineGuard, shapes, Scalar(255.0))
            }
            // KMK <--
            Core.bitwise_and(mask, lineGuard, mask)
            if (Core.countNonZero(mask) == 0) return false
            // KMK -->
            // The mask must hold most of the letters OCR read; otherwise report failure so the caller
            // repaints the outline instead of drawing the translation over untouched text.
            Core.bitwise_and(letters, lineGuard, letters)
            val letterPixels = Core.countNonZero(letters)
            if (letterPixels > 0) {
                val covered = mat()
                Core.bitwise_and(letters, mask, covered)
                if (Core.countNonZero(covered) < letterPixels * MIN_LETTER_COVERAGE) return false
            }
            // KMK <--
            // Take in the soft edges around each letter; small blocks use a gentler grow and radius.
            val small = min(area.width(), area.height()) < SMALL_BLOCK_PX
            // Scale the halo with the glyph height: a fixed 7px halo misses large lettering,
            // while the same halo can erase neighbouring art on tiny captions.
            val growSide = if (small) {
                SMALL_GROW
            } else {
                ((min(area.width(), area.height()) * 0.10f).roundToInt().coerceIn(GROW, LARGE_GROW) or 1)
            }
            val grow = Imgproc.getStructuringElement(
                Imgproc.MORPH_ELLIPSE,
                Size(growSide.toDouble(), growSide.toDouble()),
            ).also { mats.add(it) }
            Imgproc.dilate(mask, mask, grow)
            val limit = Mat.zeros(mask.size(), mask.type()).also { mats.add(it) }
            val roomLeft = max(0, inside.x - LIMIT_MARGIN)
            val roomTop = max(0, inside.y - LIMIT_MARGIN)
            val room = org.opencv.core.Rect(
                roomLeft,
                roomTop,
                min(mask.cols(), inside.x + inside.width + LIMIT_MARGIN) - roomLeft,
                min(mask.rows(), inside.y + inside.height + LIMIT_MARGIN) - roomTop,
            )
            limit.submat(room).also { mats.add(it) }.setTo(Scalar(255.0))
            Core.bitwise_and(mask, limit, mask)
            // KMK: the halo grown around each letter must not leave the text outline either.
            if (outlines.any { it.size == 8 }) Core.bitwise_and(mask, lineGuard, mask)

            val restored = mat()
            Photo.inpaint(rgb, mask, restored, if (small) SMALL_INPAINT_RADIUS else INPAINT_RADIUS, Photo.INPAINT_TELEA)
            Imgproc.cvtColor(restored, rgba, Imgproc.COLOR_RGB2RGBA)
            Utils.matToBitmap(rgba, patch)
            patch.getPixels(pixels, 0, outer.width(), 0, 0, outer.width(), outer.height())
            bitmap.setPixels(pixels, 0, outer.width(), outer.left, outer.top, outer.width(), outer.height())
            return true
        } finally {
            mats.forEach { it.release() }
            patch.recycle()
        }
    }

    // KMK -->
    /**
     * Flat bubble: repaints the OCR outline with the bubble colour, except the bubble's own border when
     * the outline reaches it. Works on the outline anchored by OCR only, never on a guessed region.
     * False when the area is empty, so the caller paints the plain outline.
     */
    fun fillFlat(bitmap: Bitmap, area: Rect, outline: List<Float>, background: Int): Boolean {
        val box = Rect(area)
        if (outline.size != 8 || !box.intersect(0, 0, bitmap.width, bitmap.height) || box.width() < 2 || box.height() < 2) {
            return false
        }
        val width = box.width()
        val height = box.height()
        val inside = BooleanArray(width * height)
        val shape = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        try {
            val canvas = android.graphics.Canvas(shape)
            canvas.translate(-box.left.toFloat(), -box.top.toFloat())
            canvas.drawPath(PageRenderer.outlinePath(outline), android.graphics.Paint().apply { color = Color.WHITE })
            val alpha = IntArray(width * height)
            shape.getPixels(alpha, 0, width, 0, 0, width, height)
            for (i in alpha.indices) inside[i] = (alpha[i] ushr 24) != 0
        } finally {
            shape.recycle()
        }
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, box.left, box.top, width, height)
        // KMK -->
        // The bubble colour is read from a band just OUTSIDE the OCR outline, never from inside it: inside are
        // the letters and their halo (white edges on black text, a big red letter), which made the fill copy them.
        val bubble = surroundColour(bitmap, box, inside) ?: dominantColour(pixels, inside) ?: background
        // KMK <--
        val paint = flatFillMask(pixels, width, height, inside, bubble)
        var changed = false
        for (i in pixels.indices) {
            if (paint[i]) {
                pixels[i] = bubble or (0xFF shl 24)
                changed = true
            }
        }
        if (changed) bitmap.setPixels(pixels, 0, width, box.left, box.top, width, height)
        return changed
    }

    /**
     * Dominant colour of a band that starts [gapFor] pixels outside the OCR outline and is [bandFor] wide,
     * taken all round it, so one odd side (a tail, the border) cannot decide the colour. Null when the band
     * has too few pixels (outline against the page edge).
     */
    private fun surroundColour(bitmap: Bitmap, box: Rect, inside: BooleanArray): Int? {
        val side = min(box.width(), box.height())
        val gap = gapFor(side)
        val reach = gap + bandFor(side)
        val outer = Rect(box.left - reach, box.top - reach, box.right + reach, box.bottom + reach)
        if (!outer.intersect(0, 0, bitmap.width, bitmap.height)) return null
        val width = outer.width()
        val height = outer.height()
        val grid = BooleanArray(width * height)
        for (y in 0 until box.height()) {
            for (x in 0 until box.width()) {
                if (!inside[y * box.width() + x]) continue
                val gx = box.left + x - outer.left
                val gy = box.top + y - outer.top
                if (gx in 0 until width && gy in 0 until height) grid[gy * width + gx] = true
            }
        }
        val ring = ringMask(grid, width, height, gap, reach)
        if (ring.count { it } < MIN_RING_PIXELS) return null
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, outer.left, outer.top, width, height)
        return dominantColour(pixels, ring)
    }

    internal fun gapFor(side: Int): Int = max(2, side / 8)

    internal fun bandFor(side: Int): Int = (side / 3).coerceIn(4, 20)

    /** Pixels farther than [gap] and at most [reach] (square distance) from [inside]. */
    internal fun ringMask(inside: BooleanArray, width: Int, height: Int, gap: Int, reach: Int): BooleanArray {
        val near = dilate(inside, width, height, gap)
        val far = dilate(inside, width, height, reach)
        return BooleanArray(inside.size) { far[it] && !near[it] }
    }

    private fun dilate(mask: BooleanArray, width: Int, height: Int, radius: Int): BooleanArray {
        val horizontal = BooleanArray(mask.size)
        for (y in 0 until height) {
            var last = -1_000_000
            val row = y * width
            val reachedFromLeft = BooleanArray(width)
            for (x in 0 until width) {
                if (mask[row + x]) last = x
                reachedFromLeft[x] = x - last <= radius
            }
            last = 1_000_000
            for (x in width - 1 downTo 0) {
                if (mask[row + x]) last = x
                horizontal[row + x] = reachedFromLeft[x] || last - x <= radius
            }
        }
        val out = BooleanArray(mask.size)
        for (x in 0 until width) {
            var last = -1_000_000
            val fromTop = BooleanArray(height)
            for (y in 0 until height) {
                if (horizontal[y * width + x]) last = y
                fromTop[y] = y - last <= radius
            }
            last = 1_000_000
            for (y in height - 1 downTo 0) {
                if (horizontal[y * width + x]) last = y
                out[y * width + x] = fromTop[y] || last - y <= radius
            }
        }
        return out
    }

    /**
     * Which pixels of a flat bubble to repaint: everything inside the outline except long dark strokes
     * that touch the edge of the area and cross most of it, which are the bubble border, not letters.
     */
    internal fun flatFillMask(pixels: IntArray, width: Int, height: Int, inside: BooleanArray, background: Int): BooleanArray {
        val ink = BooleanArray(pixels.size) { inside[it] && colourGap(pixels[it], background) > BORDER_INK_GAP }
        val keep = BooleanArray(pixels.size)
        val seen = BooleanArray(pixels.size)
        val stack = IntArray(pixels.size)
        val members = IntArray(pixels.size)
        for (start in pixels.indices) {
            if (!ink[start] || seen[start]) continue
            var top = 0
            var count = 0
            stack[top++] = start
            seen[start] = true
            var minX = width
            var maxX = -1
            var minY = height
            var maxY = -1
            while (top > 0) {
                val p = stack[--top]
                members[count++] = p
                val x = p % width
                val y = p / width
                minX = min(minX, x)
                maxX = max(maxX, x)
                minY = min(minY, y)
                maxY = max(maxY, y)
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nx = x + dx
                        val ny = y + dy
                        if (nx !in 0 until width || ny !in 0 until height) continue
                        val q = ny * width + nx
                        if (ink[q] && !seen[q]) {
                            seen[q] = true
                            stack[top++] = q
                        }
                    }
                }
            }
            val touches = minX <= 0 || minY <= 0 || maxX >= width - 1 || maxY >= height - 1
            val long = maxX - minX + 1 >= width * OUTLINE_SPAN || maxY - minY + 1 >= height * OUTLINE_SPAN
            if (touches && long) for (k in 0 until count) keep[members[k]] = true
        }
        // A wrongly sampled bubble colour makes the whole background look like ink and keeps everything;
        // then nothing would be erased, so the whole outline is repainted instead.
        val insideCount = inside.count { it }
        if (insideCount > 0 && keep.count { it } > insideCount * MAX_BORDER_SHARE) return inside.copyOf()
        return BooleanArray(pixels.size) { inside[it] && !keep[it] }
    }

    /** Average of the most common colour (5 bits a channel) among the [inside] pixels. */
    internal fun dominantColour(pixels: IntArray, inside: BooleanArray): Int? {
        val counts = IntArray(1 shl 15)
        for (i in pixels.indices) {
            if (!inside[i]) continue
            val p = pixels[i]
            counts[(p shr 9 and 0x7C00) or (p shr 6 and 0x3E0) or (p shr 3 and 0x1F)]++
        }
        var bucket = -1
        var most = 0
        for (k in counts.indices) {
            if (counts[k] > most) {
                most = counts[k]
                bucket = k
            }
        }
        if (bucket < 0) return null
        var r = 0L
        var g = 0L
        var b = 0L
        var n = 0L
        for (i in pixels.indices) {
            if (!inside[i]) continue
            val p = pixels[i]
            if (((p shr 9 and 0x7C00) or (p shr 6 and 0x3E0) or (p shr 3 and 0x1F)) != bucket) continue
            r += p shr 16 and 0xFF
            g += p shr 8 and 0xFF
            b += p and 0xFF
            n++
        }
        return Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    private fun colourGap(a: Int, b: Int) =
        abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))
    // KMK <--

    /**
     * Clears the long strokes that touch the block's edge in [strokes]: they are the bubble outline,
     * not lettering, and rebuilding them is what smeared dark patches outside small bubbles.
     */
    private fun dropOutline(strokes: Mat, mats: MutableList<Mat>) {
        val labels = Mat().also { mats.add(it) }
        val stats = Mat().also { mats.add(it) }
        val centroids = Mat().also { mats.add(it) }
        val count = Imgproc.connectedComponentsWithStats(strokes, labels, stats, centroids, 8, CvType.CV_32S)
        val width = strokes.cols()
        val height = strokes.rows()
        val piece = Mat().also { mats.add(it) }
        val box = IntArray(4)
        for (label in 1 until count) {
            stats.get(label, 0, box)
            val (left, top, w, h) = box
            val touchesEdge = left <= 0 || top <= 0 || left + w >= width || top + h >= height
            val long = w >= width * OUTLINE_SPAN || h >= height * OUTLINE_SPAN
            if (touchesEdge && long) {
                Core.compare(labels, Scalar(label.toDouble()), piece, Core.CMP_EQ)
                strokes.setTo(Scalar(0.0), piece)
            }
        }
    }

    private const val LINE_GUARD_MARGIN = 5
    private const val FLAT_DIFFERENCE = 36
    private const val FLAT_SHARE = 0.85
    private const val CONTEXT_PX = 12
    private const val MIN_CONTRAST = 24.0
    private const val INPAINT_RADIUS = 4.0
    private const val SMALL_INPAINT_RADIUS = 3.0
    private const val GROW = 5
    private const val LARGE_GROW = 13
    private const val SMALL_GROW = 3
    private const val SMALL_BLOCK_PX = 56
    private const val LIMIT_MARGIN = 5
    private const val OUTLINE_SPAN = 0.55
    private const val BORDER_INK_GAP = 150 // KMK
    private const val ADAPTIVE_LIFT = 6.0 // KMK: how far above its neighbourhood a stroke pixel must be
    private const val MIN_LETTER_COVERAGE = 0.6 // KMK
    private const val MAX_BORDER_SHARE = 0.35 // KMK: more kept "border" than this means a wrong colour
    private const val MIN_RING_PIXELS = 12 // KMK: fewer pixels outside the outline is not a sample
}
// KMK <--
