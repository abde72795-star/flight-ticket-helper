package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.system.logcat
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Chromium Lens OCR adapter.
 *
 * The wire layout is independently implemented from the public Chromium Lens protocol research in
 * bropines/chrome-lens-py (MIT, Copyright 2024 Bropines). No Python implementation is bundled.
 *
 * This is an unofficial Google endpoint. It needs internet access, sends the page image to Google,
 * and can stop working if Google changes or restricts the private Chromium endpoint.
 */
internal class ChromiumLensOcrEngine(
    client: OkHttpClient,
) : OcrEngine {
    // The Lens endpoint works anonymously with the published Chromium client key.
    // Never forward source-site or Google account cookies from Shinpo's shared network client.
    private val client = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    override val id = "chromium-lens-crupload-protobuf-full-page-v2"

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val started = SystemClock.elapsedRealtime()
        val encoded = encodePage(bitmap)
        val ocrLanguage = sourceLanguage.takeUnless { it == TranslationLanguages.AUTO }.orEmpty()
        val detected = queryLens(encoded, ocrLanguage)

        val scaleX = bitmap.width.toFloat() / encoded.width
        val scaleY = bitmap.height.toFloat() / encoded.height
        val primary = if (scaleX == 1f && scaleY == 1f) {
            detected
        } else {
            detected.mapNotNull { block -> scaleBack(block, scaleX, scaleY, bitmap.width, bitmap.height) }
        }
        // Google Lens sometimes drops entire speech bubbles containing trailing ellipsis dots (`……`)
        // while still returning content_language=zh-Hani. Retry only flat unread bubbles with removed
        // isolated dots on a throwaway crop via the exact same Chromium Lens endpoint (zero local OCR).
        val recovered = retryMissedEllipsisBubbles(bitmap, primary, ocrLanguage)
        val result = if (recovered.isEmpty()) {
            primary
        } else {
            (primary + recovered)
                .sortedWith(compareBy({ it.box.top }, { it.box.left }))
                .mapIndexed { index, block -> block.copy(readingOrder = index) }
        }
        logcat(LogPriority.INFO) {
            "Chromium Lens OCR: ${bitmap.width}x${bitmap.height}, sent=${encoded.width}x${encoded.height}, " +
                "paragraphs=${primary.size}, recovered=${recovered.size}, elapsed=${SystemClock.elapsedRealtime() - started}ms"
        }
        return result
    }

    private suspend fun queryLens(encoded: EncodedPage, ocrLanguage: String): List<TextBlock> {
        val payload = ChromiumLensProtocol.buildRequest(
            imageBytes = encoded.bytes,
            width = encoded.width,
            height = encoded.height,
            ocrLanguage = ocrLanguage,
        )
        val request = Request.Builder()
            .url(ENDPOINT)
            .header("X-Goog-Api-Key", PUBLIC_CHROMIUM_API_KEY)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "*/*")
            .post(payload.toRequestBody(PROTOBUF_MEDIA_TYPE))
            .build()

        val responseBytes = try {
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful) {
                    val detail = response.body?.string()?.replace(Regex("\\s+"), " ")?.take(180).orEmpty()
                    throw PageTranslationException(
                        when (response.code) {
                            401, 403 -> "Chromium Lens رفض الطلب (HTTP ${response.code}). قد يكون مفتاح Chromium العام مقيّداً."
                            429 -> "Chromium Lens وضع حدّاً مؤقتاً للطلبات (HTTP 429). جرّب لاحقاً."
                            else -> "فشل Chromium Lens (HTTP ${response.code})${detail.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()}"
                        },
                    )
                }
                response.body?.bytes()
                    ?: throw PageTranslationException("Chromium Lens أعاد استجابة فارغة.")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: PageTranslationException) {
            throw error
        } catch (error: Exception) {
            throw PageTranslationException("تعذّر الاتصال بخدمة Chromium Lens: ${error.message ?: error.javaClass.simpleName}", error)
        }

        return try {
            ChromiumLensProtocol.parseResponse(responseBytes, encoded.width, encoded.height)
        } catch (error: Exception) {
            throw PageTranslationException("تعذّر تحليل استجابة Chromium Lens Protobuf: ${error.message ?: error.javaClass.simpleName}", error)
        }
    }

    private suspend fun retryMissedEllipsisBubbles(
        bitmap: Bitmap,
        existing: List<TextBlock>,
        ocrLanguage: String,
    ): List<TextBlock> {
        val candidates = try {
            val scale = max(1, bitmap.width / MISSED_SCAN_WIDTH)
            val sw = max(1, bitmap.width / scale)
            val sh = max(1, bitmap.height / scale)
            val small = if (sw == bitmap.width && sh == bitmap.height) {
                bitmap
            } else {
                Bitmap.createScaledBitmap(bitmap, sw, sh, true)
            }
            val pixels = IntArray(sw * sh)
            try {
                small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
            } finally {
                if (small !== bitmap) small.recycle()
            }
            val hitBoxes = existing.map { intArrayOf(it.box.left, it.box.top, it.box.right, it.box.bottom) }
            ChromiumLensBubbleRetry.findCandidates(pixels, sw, sh, bitmap.width, bitmap.height, scale, hitBoxes)
                .take(MAX_MISSED_BUBBLES)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            return emptyList()
        }
        if (candidates.isEmpty()) return emptyList()

        val recovered = ArrayList<TextBlock>()
        for (bubble in candidates) {
            val cw = bubble.right - bubble.left
            val ch = bubble.bottom - bubble.top
            if (cw < 32 || ch < 32) continue
            val cropPixels = IntArray(cw * ch)
            bitmap.getPixels(cropPixels, 0, cw, bubble.left, bubble.top, cw, ch)
            val paper = ChromiumLensBubbleRetry.paperColour(cropPixels, cw, ch) ?: continue
            if (ChromiumLensBubbleRetry.interiorInkCount(cropPixels, cw, ch, paper) < MIN_BUBBLE_INK) continue
            val maxDot = (bitmap.width / 56).coerceIn(10, 28)
            val cleaned = ChromiumLensBubbleRetry.stripIsolatedDots(cropPixels, cw, ch, paper, maxDot)
            if (cleaned.dots.size < MIN_ELLIPSIS_DOTS) continue

            val cropBitmap = Bitmap.createBitmap(cleaned.pixels, cw, ch, Bitmap.Config.ARGB_8888)
            val (blocks, encodedWidth, encodedHeight) = try {
                val encoded = encodePage(cropBitmap)
                Triple(queryLens(encoded, ocrLanguage), encoded.width, encoded.height)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                Triple(emptyList(), cw, ch)
            } finally {
                cropBitmap.recycle()
            }
            if (blocks.isEmpty()) continue
            val sx = cw.toFloat() / encodedWidth
            val sy = ch.toFloat() / encodedHeight
            val rescaled = if (sx == 1f && sy == 1f) {
                blocks
            } else {
                blocks.mapNotNull { scaleBack(it, sx, sy, cw, ch) }
            }
            for (block in rescaled) {
                val expanded = ChromiumLensBubbleRetry.expandForDots(
                    intArrayOf(block.box.left, block.box.top, block.box.right, block.box.bottom),
                    cleaned.dots,
                )
                val moved = block.offsetBy(bubble.left, bubble.top)
                val finalBox = Rect(
                    (expanded[0] + bubble.left).coerceIn(0, bitmap.width),
                    (expanded[1] + bubble.top).coerceIn(0, bitmap.height),
                    (expanded[2] + bubble.left).coerceIn(0, bitmap.width),
                    (expanded[3] + bubble.top).coerceIn(0, bitmap.height),
                )
                recovered += if (finalBox == moved.box) {
                    moved
                } else {
                    moved.copy(
                        box = finalBox,
                        corners = TextGeometry.rectCorners(
                            finalBox.left.toFloat(),
                            finalBox.top.toFloat(),
                            finalBox.right.toFloat(),
                            finalBox.bottom.toFloat(),
                        ),
                    )
                }
            }
        }
        return recovered
    }

    private fun scaleBack(
        block: TextBlock,
        sx: Float,
        sy: Float,
        width: Int,
        height: Int,
    ): TextBlock? {
        val box = scaleRect(block.box, sx, sy, width, height) ?: return null
        val wordBoxes = block.wordBoxes.mapNotNull { word ->
            val wordBox = scaleRect(word.box, sx, sy, width, height) ?: return@mapNotNull null
            word.copy(
                box = wordBox,
                angle = TextGeometry.scaleAngle(word.angle, sx, sy),
                corners = scaleCorners(word.corners, sx, sy),
            )
        }
        return block.copy(
            box = box,
            angle = TextGeometry.scaleAngle(block.angle, sx, sy),
            corners = scaleCorners(block.corners, sx, sy),
            wordBoxes = wordBoxes,
        )
    }

    private fun scaleRect(rect: Rect, sx: Float, sy: Float, width: Int, height: Int): Rect? {
        val left = floor(rect.left * sx).toInt().coerceIn(0, width)
        val top = floor(rect.top * sy).toInt().coerceIn(0, height)
        val right = ceil(rect.right * sx).toInt().coerceIn(left, width)
        val bottom = ceil(rect.bottom * sy).toInt().coerceIn(top, height)
        if (right <= left || bottom <= top) return null
        return Rect(left, top, right, bottom)
    }

    private fun scaleCorners(corners: List<Float>, sx: Float, sy: Float): List<Float> =
        if (corners.size == 8) corners.mapIndexed { index, value ->
            value * if (index % 2 == 0) sx else sy
        } else {
            emptyList()
        }

    private fun encodePage(bitmap: Bitmap): EncodedPage {
        val pixelScale = sqrt(MAX_IMAGE_PIXELS.toDouble() / (bitmap.width.toLong() * bitmap.height))
            .toFloat().coerceAtMost(1f)
        val edgeScale = MAX_IMAGE_EDGE.toFloat() / max(bitmap.width, bitmap.height)
        val scale = min(pixelScale, edgeScale).coerceAtMost(1f)
        val outWidth = max(1, (bitmap.width * scale).toInt())
        val outHeight = max(1, (bitmap.height * scale).toInt())
        val scaled = if (outWidth != bitmap.width || outHeight != bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, outWidth, outHeight, true)
        } else {
            null
        }
        val source = scaled ?: bitmap
        return try {
            val output = ByteArrayOutputStream()
            if (!source.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) {
                throw PageTranslationException("تعذّر ضغط صفحة المانغا لإرسالها إلى Chromium Lens.")
            }
            EncodedPage(output.toByteArray(), source.width, source.height)
        } finally {
            scaled?.recycle()
        }
    }

    private data class EncodedPage(val bytes: ByteArray, val width: Int, val height: Int)

    private companion object {
        const val ENDPOINT = "https://lensfrontend-pa.googleapis.com/v1/crupload"
        // This client key is published by the Chromium Lens protocol implementation; it is not a
        // personal Google credential. Google can revoke or restrict it at any time.
        const val PUBLIC_CHROMIUM_API_KEY = "AIzaSyDr2UxVnv_U85AbhhY8XSHSIavUW0DC-sY"
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        val PROTOBUF_MEDIA_TYPE = "application/x-protobuf".toMediaType()
        const val MAX_IMAGE_PIXELS = 2_000_000L
        const val MAX_IMAGE_EDGE = 2200
        const val JPEG_QUALITY = 94
        const val MISSED_SCAN_WIDTH = 300
        const val MAX_MISSED_BUBBLES = 4
        const val MIN_BUBBLE_INK = 80
        const val MIN_ELLIPSIS_DOTS = 2
    }
}

/**
 * Pure pixel-geometry helper (zero OCR) that locates bright flat speech bubbles Chromium Lens skipped
 * and removes isolated ellipsis dot sequences (`……`) on a throwaway crop so Lens reads the text.
 */
internal object ChromiumLensBubbleRetry {
    data class Bubble(val left: Int, val top: Int, val right: Int, val bottom: Int)
    data class Dot(val left: Int, val top: Int, val right: Int, val bottom: Int)
    data class CleanedCrop(val pixels: IntArray, val dots: List<Dot>)

    private fun luma(p: Int): Int = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
    private fun dist(a: Int, b: Int): Int =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) +
            abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) +
            abs((a and 0xFF) - (b and 0xFF))

    fun findCandidates(
        pixels: IntArray,
        sw: Int,
        sh: Int,
        fullWidth: Int,
        fullHeight: Int,
        scale: Int,
        existingBoxes: List<IntArray>,
    ): List<Bubble> {
        val seen = BooleanArray(sw * sh)
        val queue = IntArray(sw * sh)
        val minPixels = (sw * sh * 0.008).toInt()
        val maxPixels = (sw * sh * 0.25).toInt()
        val found = ArrayList<Bubble>()
        for (sy in 0 until sh) {
            for (sx in 0 until sw) {
                val start = sy * sw + sx
                if (seen[start] || luma(pixels[start]) < 145) continue
                val seed = pixels[start]
                var head = 0
                var tail = 0
                queue[tail++] = start
                seen[start] = true
                var minX = sx
                var maxX = sx
                var minY = sy
                var maxY = sy
                var touchesEdge = false
                while (head < tail) {
                    val i = queue[head++]
                    val x = i % sw
                    val y = i / sw
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    if (x == 0 || y == 0 || x == sw - 1 || y == sh - 1) touchesEdge = true
                    if (x > 0) {
                        val j = i - 1
                        if (!seen[j] && luma(pixels[j]) >= 140 && dist(pixels[j], seed) <= 45) {
                            seen[j] = true
                            queue[tail++] = j
                        }
                    }
                    if (x < sw - 1) {
                        val j = i + 1
                        if (!seen[j] && luma(pixels[j]) >= 140 && dist(pixels[j], seed) <= 45) {
                            seen[j] = true
                            queue[tail++] = j
                        }
                    }
                    if (y > 0) {
                        val j = i - sw
                        if (!seen[j] && luma(pixels[j]) >= 140 && dist(pixels[j], seed) <= 45) {
                            seen[j] = true
                            queue[tail++] = j
                        }
                    }
                    if (y < sh - 1) {
                        val j = i + sw
                        if (!seen[j] && luma(pixels[j]) >= 140 && dist(pixels[j], seed) <= 45) {
                            seen[j] = true
                            queue[tail++] = j
                        }
                    }
                }
                if (touchesEdge || tail < minPixels || tail > maxPixels) continue
                val area = (maxX - minX + 1) * (maxY - minY + 1)
                if (tail < area * 0.45) continue
                val fx0 = (minX * scale).coerceIn(0, fullWidth)
                val fy0 = (minY * scale).coerceIn(0, fullHeight)
                val fx1 = ((maxX + 1) * scale).coerceIn(fx0, fullWidth)
                val fy1 = ((maxY + 1) * scale).coerceIn(fy0, fullHeight)
                if (existingBoxes.any { it[0] < fx1 && it[2] > fx0 && it[1] < fy1 && it[3] > fy0 }) continue
                found += Bubble(fx0, fy0, fx1, fy1)
            }
        }
        return found
    }

    fun paperColour(pixels: IntArray, width: Int, height: Int): Int? {
        var sr = 0L
        var sg = 0L
        var sb = 0L
        var count = 0L
        for (y in 0 until height step 2) {
            for (x in 0 until width step 2) {
                val c = pixels[y * width + x]
                if (luma(c) >= 145) {
                    sr += (c shr 16) and 0xFF
                    sg += (c shr 8) and 0xFF
                    sb += c and 0xFF
                    count++
                }
            }
        }
        if (count == 0L) return null
        return (0xFF shl 24) or ((sr / count).toInt() shl 16) or ((sg / count).toInt() shl 8) or (sb / count).toInt()
    }

    fun interiorInkCount(pixels: IntArray, width: Int, height: Int, paper: Int): Int {
        var count = 0
        for (y in 10 until height - 10) {
            val row = y * width
            for (x in 10 until width - 10) {
                val c = pixels[row + x]
                if (dist(c, paper) > 95 && luma(c) < 100) {
                    var sides = 0
                    if (dist(pixels[row + x - 10], paper) <= 50) sides++
                    if (dist(pixels[row + x + 10], paper) <= 50) sides++
                    if (dist(pixels[(y - 10) * width + x], paper) <= 50) sides++
                    if (dist(pixels[(y + 10) * width + x], paper) <= 50) sides++
                    if (sides >= 2) count++
                }
            }
        }
        return count
    }

    fun stripIsolatedDots(pixels: IntArray, width: Int, height: Int, paper: Int, maxDot: Int = 16): CleanedCrop {
        val out = pixels.copyOf()
        val seen = BooleanArray(width * height)
        val queue = IntArray(width * height)
        val dots = ArrayList<Dot>()
        val maxArea = maxDot * maxDot * 4 / 5
        for (i in pixels.indices) {
            if (seen[i] || dist(pixels[i], paper) <= 65) continue
            var head = 0
            var tail = 0
            queue[tail++] = i
            seen[i] = true
            var x0 = i % width
            var x1 = x0
            var y0 = i / width
            var y1 = y0
            while (head < tail) {
                val p = queue[head++]
                val px = p % width
                val py = p / width
                if (px < x0) x0 = px
                if (px > x1) x1 = px
                if (py < y0) y0 = py
                if (py > y1) y1 = py
                for (dy in -1..1) {
                    val ny = py + dy
                    if (ny !in 0 until height) continue
                    for (dx in -1..1) {
                        val nx = px + dx
                        if (nx !in 0 until width) continue
                        val j = ny * width + nx
                        if (!seen[j] && dist(pixels[j], paper) > 65) {
                            seen[j] = true
                            queue[tail++] = j
                        }
                    }
                }
            }
            val bw = x1 - x0 + 1
            val bh = y1 - y0 + 1
            if (tail in 4..maxArea && bw <= maxDot && bh <= maxDot && abs(bw - bh) <= 6) {
                var isolated = true
                for (y in max(0, y0 - 5)..min(height - 1, y1 + 5)) {
                    for (x in max(0, x0 - 5)..min(width - 1, x1 + 5)) {
                        if (x in (x0 - 1)..(x1 + 1) && y in (y0 - 1)..(y1 + 1)) continue
                        if (dist(pixels[y * width + x], paper) > 65) {
                            isolated = false
                            break
                        }
                    }
                    if (!isolated) break
                }
                if (isolated) {
                    val l = max(0, x0 - 3)
                    val t = max(0, y0 - 3)
                    val r = min(width, x1 + 4)
                    val b = min(height, y1 + 4)
                    for (y in t until b) {
                        for (x in l until r) out[y * width + x] = paper
                    }
                    dots += Dot(l, t, r, b)
                }
            }
        }
        return CleanedCrop(out, dots)
    }

    /** Expands a recovered text box to include ellipsis dots sitting on the same horizontal line. */
    fun expandForDots(box: IntArray, dots: List<Dot>): IntArray {
        val h = max(1, box[3] - box[1])
        val maxGap = max(24, h * 3)
        var left = box[0]
        var top = box[1]
        var right = box[2]
        var bottom = box[3]
        for (dot in dots) {
            val dotCenterY = (dot.top + dot.bottom) / 2
            val overlapsY = dotCenterY in (box[1] - h / 2)..(box[3] + h / 2)
            val nearX = dot.left <= right + maxGap && dot.right >= left - maxGap
            if (overlapsY && nearX) {
                left = min(left, dot.left)
                top = min(top, dot.top)
                right = max(right, dot.right)
                bottom = max(bottom, dot.bottom)
            }
        }
        return intArrayOf(left, top, right, bottom)
    }
}

/** Small protobuf-wire implementation for the Chromium Lens objects request and text response only. */
internal object ChromiumLensProtocol {
    private val random = SecureRandom()

    fun buildRequest(
        imageBytes: ByteArray,
        width: Int,
        height: Int,
        ocrLanguage: String,
    ): ByteArray {
        require(imageBytes.isNotEmpty()) { "The page image is empty." }
        require(width > 0 && height > 0) { "Invalid page dimensions." }

        val requestId = ProtoWriter().apply {
            varint(1, random.nextLong() and Long.MAX_VALUE) // uuid: uint64
            varint(2, 1) // sequence_id: int32
            varint(3, 1) // image_sequence_id: int32
            varint(7, System.currentTimeMillis() * 1_000L) // time_usec: uint64
        }.toByteArray()

        val locale = ProtoWriter().apply {
            if (ocrLanguage.isNotBlank()) string(1, ocrLanguage)
            string(2, "DZ")
            string(3, "Africa/Algiers")
        }.toByteArray()

        val filters = ProtoWriter().apply {
            val autoFilter = ProtoWriter().apply { varint(1, 7) }.toByteArray() // AUTO_FILTER
            message(1, autoFilter)
        }.toByteArray()

        val rendering = ProtoWriter().apply { varint(2, 14) }.toByteArray() // LENS_OVERLAY
        val clientContext = ProtoWriter().apply {
            varint(1, 3) // PLATFORM_WEB
            varint(2, 4) // SURFACE_CHROMIUM
            message(4, locale)
            message(17, filters)
            message(20, rendering)
        }.toByteArray()

        val requestContext = ProtoWriter().apply {
            message(3, requestId)
            message(4, clientContext)
        }.toByteArray()

        val imagePayload = ProtoWriter().apply { bytes(1, imageBytes) }.toByteArray()
        val imageMetadata = ProtoWriter().apply {
            varint(1, width.toLong())
            varint(2, height.toLong())
        }.toByteArray()
        val imageData = ProtoWriter().apply {
            message(1, imagePayload)
            message(3, imageMetadata)
        }.toByteArray()

        val objectsRequest = ProtoWriter().apply {
            message(1, requestContext)
            message(3, imageData)
        }.toByteArray()
        return ProtoWriter().apply { message(1, objectsRequest) }.toByteArray()
    }

    fun parseResponse(responseBytes: ByteArray, imageWidth: Int, imageHeight: Int): List<TextBlock> {
        require(responseBytes.isNotEmpty()) { "Empty response." }
        val serverResponse = ProtoReader(responseBytes).readFields()
        serverResponse.firstBytes(1)?.let { errorBytes ->
            val errorType = ProtoReader(errorBytes).readFields().firstVarint(1)?.toInt() ?: 0
            if (errorType != 0) {
                throw IllegalStateException("Lens API server error type $errorType.")
            }
        }
        val objectsBytes = serverResponse.firstBytes(2) ?: return emptyList()
        val objectsResponse = ProtoReader(objectsBytes).readFields()
        val textBytes = objectsResponse.firstBytes(3) ?: return emptyList()
        val textMessage = ProtoReader(textBytes).readFields()
        val layoutBytes = textMessage.firstBytes(1) ?: return emptyList()
        val layout = ProtoReader(layoutBytes).readFields()

        return layout.filter { it.number == 1 && it.wireType == 2 }
            .mapNotNull { paragraphField ->
                parseParagraph(paragraphField.bytes!!, imageWidth, imageHeight)
            }
            .mapIndexed { index, block -> block.copy(readingOrder = index) }
    }

    private fun parseParagraph(bytes: ByteArray, imageWidth: Int, imageHeight: Int): TextBlock? {
        val paragraph = ProtoReader(bytes).readFields()
        val lineFields = paragraph.filter { it.number == 2 && it.wireType == 2 }
        if (lineFields.isEmpty()) return null

        val lines = lineFields.map { parseLine(it.bytes!!, imageWidth, imageHeight) }
        val text = lines.map { it.text }.filter { it.isNotBlank() }.joinToString("\n").trim()
        if (text.isBlank()) return null

        val direction = paragraph.firstVarint(4)?.toInt() ?: 0
        val paragraphGeometry = paragraph.firstBytes(3)?.let {
            parseGeometry(it, imageWidth, imageHeight)
        }
        val wordBoxes = lines.flatMap { it.words }
        val fallback = lines.mapNotNull { it.geometry } +
            wordBoxes.map { ParsedGeometry(it.box, it.angle, it.corners) }
        val geometry = paragraphGeometry ?: union(fallback) ?: return null
        return TextBlock(
            box = geometry.box,
            text = text,
            verticalSource = direction == 2,
            angle = geometry.angle,
            corners = geometry.corners,
            wordBoxes = wordBoxes,
        )
    }

    private fun parseLine(
        bytes: ByteArray,
        imageWidth: Int,
        imageHeight: Int,
    ): ParsedLine {
        val line = ProtoReader(bytes).readFields()
        val wordFields = line.filter { it.number == 1 && it.wireType == 2 }
        val words = wordFields.mapNotNull { wordField ->
            val word = ProtoReader(wordField.bytes!!).readFields()
            val text = word.firstString(2).orEmpty()
            val separator = word.firstString(3).orEmpty()
            val geometry = word.firstBytes(4)?.let { parseGeometry(it, imageWidth, imageHeight) }
                ?: return@mapNotNull null
            OcrWordBox(text, separator, geometry.box, geometry.angle, geometry.corners)
        }
        val lineText = wordFields.joinToString("") { wordField ->
            val word = ProtoReader(wordField.bytes!!).readFields()
            word.firstString(2).orEmpty() + word.firstString(3).orEmpty()
        }.trim()
        val geometry = line.firstBytes(2)?.let { parseGeometry(it, imageWidth, imageHeight) }
        return ParsedLine(lineText, geometry, words)
    }

    private fun union(geometries: List<ParsedGeometry>): ParsedGeometry? {
        if (geometries.isEmpty()) return null
        val left = geometries.minOf { it.box.left }
        val top = geometries.minOf { it.box.top }
        val right = geometries.maxOf { it.box.right }
        val bottom = geometries.maxOf { it.box.bottom }
        if (right <= left || bottom <= top) return null
        val corners = listOf(
            left.toFloat(), top.toFloat(),
            right.toFloat(), top.toFloat(),
            right.toFloat(), bottom.toFloat(),
            left.toFloat(), bottom.toFloat(),
        )
        return ParsedGeometry(Rect(left, top, right, bottom), 0f, corners)
    }

    private fun parseGeometry(bytes: ByteArray, imageWidth: Int, imageHeight: Int): ParsedGeometry? {
        val geometryFields = ProtoReader(bytes).readFields()
        val rotatedBytes = geometryFields.firstBytes(1) ?: return null
        val rotated = ProtoReader(rotatedBytes).readFields()
        val cx = rotated.firstFixed32(1) ?: return null
        val cy = rotated.firstFixed32(2) ?: return null
        val boxWidth = rotated.firstFixed32(3) ?: return null
        val boxHeight = rotated.firstFixed32(4) ?: return null
        val radians = rotated.firstFixed32(5) ?: 0f
        val coordinateType = rotated.firstVarint(6)?.toInt() ?: 0
        // Chromium reports NORMALIZED=1 or IMAGE=2. Unspecified coordinates follow Chromium's
        // normalized default, matching the reference client.
        val sx = if (coordinateType == 2) 1f else imageWidth.toFloat()
        val sy = if (coordinateType == 2) 1f else imageHeight.toFloat()
        val cosine = cos(radians)
        val sine = sin(radians)
        val halfWidth = boxWidth / 2f
        val halfHeight = boxHeight / 2f
        val local = listOf(
            -halfWidth to -halfHeight,
            halfWidth to -halfHeight,
            halfWidth to halfHeight,
            -halfWidth to halfHeight,
        )
        val corners = local.flatMap { (u, v) ->
            val x = (cx + u * cosine - v * sine) * sx
            val y = (cy + u * sine + v * cosine) * sy
            listOf(x, y)
        }
        val xs = corners.filterIndexed { index, _ -> index % 2 == 0 }
        val ys = corners.filterIndexed { index, _ -> index % 2 == 1 }
        val minX = xs.minOrNull() ?: return null
        val maxX = xs.maxOrNull() ?: return null
        val minY = ys.minOrNull() ?: return null
        val maxY = ys.maxOrNull() ?: return null
        val left = floor(minX).toInt().coerceIn(0, imageWidth)
        val top = floor(minY).toInt().coerceIn(0, imageHeight)
        val right = ceil(maxX).toInt().coerceIn(left, imageWidth)
        val bottom = ceil(maxY).toInt().coerceIn(top, imageHeight)
        if (right <= left || bottom <= top) return null

        var degrees = Math.toDegrees(atan2(sine.toDouble() * sy, cosine.toDouble() * sx)) % 180.0
        if (degrees > 90.0) degrees -= 180.0
        if (degrees <= -90.0) degrees += 180.0
        val angle = if (abs(degrees) < TextGeometry.MIN_TILT.toDouble() || abs(degrees) > TextGeometry.MAX_TILT.toDouble()) 0f else degrees.toFloat()
        return ParsedGeometry(Rect(left, top, right, bottom), angle, corners)
    }

    private data class ParsedLine(
        val text: String,
        val geometry: ParsedGeometry?,
        val words: List<OcrWordBox>,
    )

    private data class ParsedGeometry(
        val box: Rect,
        val angle: Float,
        val corners: List<Float>,
    )

    private class ProtoWriter {
        private val output = ByteArrayOutputStream()

        fun varint(field: Int, value: Long) {
            tag(field, WIRE_VARINT)
            writeVarint(value)
        }

        fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))

        fun message(field: Int, value: ByteArray) = bytes(field, value)

        fun bytes(field: Int, value: ByteArray) {
            tag(field, WIRE_LENGTH_DELIMITED)
            writeVarint(value.size.toLong())
            output.write(value)
        }

        private fun tag(field: Int, wireType: Int) = writeVarint(((field shl 3) or wireType).toLong())

        private fun writeVarint(value: Long) {
            var remaining = value
            while ((remaining and -128L) != 0L) {
                output.write(((remaining and 0x7FL) or 0x80L).toInt())
                remaining = remaining ushr 7
            }
            output.write(remaining.toInt())
        }

        fun toByteArray(): ByteArray = output.toByteArray()
    }

    private class ProtoReader(private val input: ByteArray) {
        private var offset = 0

        fun readFields(): List<ProtoField> {
            val result = ArrayList<ProtoField>()
            while (offset < input.size) {
                val tag = readVarint().toInt()
                val fieldNumber = tag ushr 3
                val wireType = tag and 7
                require(fieldNumber > 0) { "Invalid protobuf field tag." }
                when (wireType) {
                    WIRE_VARINT -> result += ProtoField(fieldNumber, wireType, scalar = readVarint())
                    WIRE_FIXED64 -> result += ProtoField(fieldNumber, wireType, scalar = readFixed64())
                    WIRE_LENGTH_DELIMITED -> result += ProtoField(fieldNumber, wireType, bytes = readBytes())
                    WIRE_FIXED32 -> result += ProtoField(fieldNumber, wireType, fixed32 = readFixed32())
                    else -> throw IllegalArgumentException("Unsupported protobuf wire type $wireType.")
                }
            }
            return result
        }

        private fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (shift < 64) {
                require(offset < input.size) { "Truncated protobuf varint." }
                val value = input[offset++].toInt() and 0xFF
                result = result or ((value and 0x7F).toLong() shl shift)
                if (value and 0x80 == 0) return result
                shift += 7
            }
            throw IllegalArgumentException("Invalid protobuf varint.")
        }

        private fun readFixed64(): Long {
            require(input.size - offset >= 8) { "Truncated protobuf fixed64." }
            var value = 0L
            repeat(8) { index -> value = value or ((input[offset++].toLong() and 0xFF) shl (index * 8)) }
            return value
        }

        private fun readFixed32(): Int {
            require(input.size - offset >= 4) { "Truncated protobuf fixed32." }
            var value = 0
            repeat(4) { index -> value = value or ((input[offset++].toInt() and 0xFF) shl (index * 8)) }
            return value
        }

        private fun readBytes(): ByteArray {
            val length = readVarint()
            require(length in 0..(input.size - offset).toLong()) { "Invalid protobuf field length." }
            val end = offset + length.toInt()
            return input.copyOfRange(offset, end).also { offset = end }
        }
    }

    private data class ProtoField(
        val number: Int,
        val wireType: Int,
        val scalar: Long = 0L,
        val bytes: ByteArray? = null,
        val fixed32: Int = 0,
    )

    private fun List<ProtoField>.firstBytes(number: Int): ByteArray? =
        firstOrNull { it.number == number && it.wireType == WIRE_LENGTH_DELIMITED }?.bytes

    private fun List<ProtoField>.firstVarint(number: Int): Long? =
        firstOrNull { it.number == number && it.wireType == WIRE_VARINT }?.scalar

    private fun List<ProtoField>.firstString(number: Int): String? =
        firstBytes(number)?.toString(Charsets.UTF_8)

    private fun List<ProtoField>.firstFixed32(number: Int): Float? =
        firstOrNull { it.number == number && it.wireType == WIRE_FIXED32 }
            ?.fixed32
            ?.let { java.lang.Float.intBitsToFloat(it) }

    private const val WIRE_VARINT = 0
    private const val WIRE_FIXED64 = 1
    private const val WIRE_LENGTH_DELIMITED = 2
    private const val WIRE_FIXED32 = 5
}
