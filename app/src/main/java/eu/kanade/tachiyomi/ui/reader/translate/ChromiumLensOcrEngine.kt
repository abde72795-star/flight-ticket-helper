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

    override val id = "chromium-lens-crupload-protobuf-full-page-v3"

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
        // Google Lens drops entire speech bubbles containing trailing ellipsis dots (`……`) —
        // including inside merged double bubbles and spiky bubbles — while still reporting
        // content_language=zh-Hani. Strip aligned ellipsis dots on a single throwaway copy of the
        // page and merge back only the newly recovered real-text blocks (zero local OCR).
        val recovered = retryWithoutEllipsisDots(bitmap, primary, ocrLanguage)
        val result = if (recovered.size == primary.size && recovered.indices.all { recovered[it] === primary[it] }) {
            primary
        } else {
            recovered
                .sortedWith(compareBy({ it.box.top }, { it.box.left }))
                .mapIndexed { index, block -> block.copy(readingOrder = index) }
        }
        logcat(LogPriority.INFO) {
            "Chromium Lens OCR: ${bitmap.width}x${bitmap.height}, sent=${encoded.width}x${encoded.height}, " +
                "primary=${primary.size}, total=${result.size}, elapsed=${SystemClock.elapsedRealtime() - started}ms"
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

    private suspend fun retryWithoutEllipsisDots(
        bitmap: Bitmap,
        primary: List<TextBlock>,
        ocrLanguage: String,
    ): List<TextBlock> {
        val origW = bitmap.width
        val origH = bitmap.height
        if (origW < 64 || origH < 64) return primary
        val scanScale = if (origW.toLong() * origH > MAX_ELLIPSIS_SCAN_PIXELS) {
            sqrt(MAX_ELLIPSIS_SCAN_PIXELS.toDouble() / (origW.toLong() * origH)).toFloat()
        } else {
            1f
        }
        val w = max(1, (origW * scanScale).toInt())
        val h = max(1, (origH * scanScale).toInt())
        val scanSource = if (w != origW || h != origH) {
            Bitmap.createScaledBitmap(bitmap, w, h, true)
        } else {
            bitmap
        }
        val cleaned = try {
            val pixels = IntArray(w * h)
            scanSource.getPixels(pixels, 0, w, 0, 0, w, h)
            ChromiumLensEllipsisRetry.stripAlignedEllipses(pixels, w, h)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            return primary
        } finally {
            if (scanSource !== bitmap) scanSource.recycle()
        }
        if (cleaned.dots.size < MIN_ELLIPSIS_DOTS) return primary

        val cleanBitmap = Bitmap.createBitmap(cleaned.pixels, w, h, Bitmap.Config.ARGB_8888)
        val secondary = try {
            val encoded = encodePage(cleanBitmap)
            val detected = queryLens(encoded, ocrLanguage)
            val sx = origW.toFloat() / encoded.width
            val sy = origH.toFloat() / encoded.height
            if (sx == 1f && sy == 1f) {
                detected
            } else {
                detected.mapNotNull { block -> scaleBack(block, sx, sy, origW, origH) }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            return primary
        } finally {
            cleanBitmap.recycle()
        }
        if (secondary.isEmpty()) return primary
        val dsx = origW.toFloat() / w
        val dsy = origH.toFloat() / h
        val scaledDots = if (dsx == 1f && dsy == 1f) {
            cleaned.dots
        } else {
            cleaned.dots.map { dot ->
                ChromiumLensEllipsisRetry.Dot(
                    floor(dot.left * dsx).toInt().coerceIn(0, origW),
                    floor(dot.top * dsy).toInt().coerceIn(0, origH),
                    ceil(dot.right * dsx).toInt().coerceIn(0, origW),
                    ceil(dot.bottom * dsy).toInt().coerceIn(0, origH),
                )
            }
        }
        return ChromiumLensEllipsisRetry.mergeRecovered(primary, secondary, scaledDots, origW, origH)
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
        const val MAX_IMAGE_PIXELS = 3_000_000L
        const val MAX_IMAGE_EDGE = 4096
        const val JPEG_QUALITY = 95
        const val MAX_ELLIPSIS_SCAN_PIXELS = 4_000_000L
        const val MIN_ELLIPSIS_DOTS = 2
    }
}

/**
 * Pure pixel-geometry helper (zero OCR) that strips horizontally aligned ellipsis dots (`……`)
 * on bright flat bubbles across a full page before a single extra Chromium Lens request, then
 * merges back only the newly recovered real-text blocks (works on merged double bubbles,
 * spiky bubbles, and punctuation-only primary hits).
 */
internal object ChromiumLensEllipsisRetry {
    data class Dot(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
        val diameter: Int get() = max(right - left, bottom - top)
    }

    data class CleanedPage(val pixels: IntArray, val dots: List<Dot>)

    private fun luma(p: Int): Int = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
    private fun dist(a: Int, b: Int): Int =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) +
            abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) +
            abs((a and 0xFF) - (b and 0xFF))

    fun hasReadableText(text: String): Boolean = text.any { it.isLetterOrDigit() }

    fun stripAlignedEllipses(pixels: IntArray, width: Int, height: Int): CleanedPage {
        val out = pixels.copyOf()
        val seen = BooleanArray(width * height)
        val queue = IntArray(1024)
        val maxDot = (width / 56).coerceIn(8, 24)
        val maxArea = maxDot * maxDot * 4 / 5
        val candidates = ArrayList<Triple<Dot, Int, Int>>()

        for (y in 4 until height - 4) {
            for (x in 4 until width - 4) {
                val i = y * width + x
                if (seen[i]) continue
                var head = 0
                var tail = 0
                val lum = luma(pixels[i])
                val polarity = when {
                    lum < 100 -> 1 // dark dots on a light bubble
                    lum > 130 -> -1 // bright/white/gray JPEG-compressed dots on a dark/black bubble (e.g. `假的……`)
                    else -> continue
                }
                queue[tail++] = i
                seen[i] = true
                var x0 = x
                var x1 = x
                var y0 = y
                var y1 = y
                var overflow = false
                while (head < tail) {
                    val p = queue[head++]
                    val cx = p % width
                    val cy = p / width
                    if (cx < x0) x0 = cx
                    if (cx > x1) x1 = cx
                    if (cy < y0) y0 = cy
                    if (cy > y1) y1 = cy
                    for (dy in -1..1) {
                        val ny = cy + dy
                        if (ny !in 0 until height) continue
                        for (dx in -1..1) {
                            val nx = cx + dx
                            if (nx !in 0 until width) continue
                            val j = ny * width + nx
                            if (!seen[j]) {
                                val jl = luma(pixels[j])
                                val same = if (polarity == 1) jl < 120 else jl > 115
                                if (same) {
                                    seen[j] = true
                                    if (tail >= queue.size) {
                                        overflow = true
                                    } else {
                                        queue[tail++] = j
                                    }
                                }
                            }
                        }
                    }
                }
                if (overflow) continue
                val bw = x1 - x0 + 1
                val bh = y1 - y0 + 1
                val aspectTol = if (min(bw, bh) <= 6) max(3, maxDot / 2) else max(3, maxDot / 3)
                if (tail !in 4..maxArea || bw > maxDot || bh > maxDot || abs(bw - bh) > aspectTol) continue

                var sr = 0L
                var sg = 0L
                var sb = 0L
                var sc = 0L
                var bad = 0L
                val rx0 = max(0, x0 - 5)
                val rx1 = min(width - 1, x1 + 5)
                val ry0 = max(0, y0 - 5)
                val ry1 = min(height - 1, y1 + 5)
                for (yy in ry0..ry1) {
                    for (xx in rx0..rx1) {
                        if (xx in (x0 - 2)..(x1 + 2) && yy in (y0 - 2)..(y1 + 2)) continue
                        val c = pixels[yy * width + xx]
                        val cl = luma(c)
                        val isInk = if (polarity == 1) cl < 140 else cl > 100
                        if (isInk) {
                            bad++
                        } else {
                            sr += (c shr 16) and 0xFF
                            sg += (c shr 8) and 0xFF
                            sb += c and 0xFF
                            sc++
                        }
                    }
                }
                if (sc == 0L || bad > sc / 10L) continue
                val paper = (0xFF shl 24) or ((sr / sc).toInt() shl 16) or ((sg / sc).toInt() shl 8) or (sb / sc).toInt()
                if (abs(lum - luma(paper)) < 75) continue
                var far = 0L
                for (yy in ry0..ry1) {
                    for (xx in rx0..rx1) {
                        if (xx in (x0 - 2)..(x1 + 2) && yy in (y0 - 2)..(y1 + 2)) continue
                        if (dist(pixels[yy * width + xx], paper) > 65) far++
                    }
                }
                if (far > (sc + bad) / 8L) continue
                candidates += Triple(Dot(x0, y0, x1 + 1, y1 + 1), paper, polarity)
            }
        }

        val erased = ArrayList<Dot>()
        for (i in candidates.indices) {
            val (a, paper, polarity) = candidates[i]
            val dia = a.diameter.coerceAtLeast(1)
            val hasAlignedMate = candidates.indices.any { j ->
                if (i == j || candidates[j].third != polarity) return@any false
                val b = candidates[j].first
                val bd = b.diameter.coerceAtLeast(1)
                abs(a.centerY - b.centerY) <= max(4, dia) &&
                    abs(dia - bd) <= max(3, dia / 2) &&
                    abs(a.centerX - b.centerX) in dia..(dia * 5)
            }
            if (!hasAlignedMate) continue
            val l = max(0, a.left - 3)
            val t = max(0, a.top - 3)
            val r = min(width, a.right + 3)
            val b = min(height, a.bottom + 3)
            for (yy in t until b) {
                for (xx in l until r) out[yy * width + xx] = paper
            }
            erased += Dot(l, t, r, b)
        }
        return CleanedPage(out, erased)
    }

    /** Expands a recovered text box horizontally to cover adjacent stripped ellipsis dots. */
    fun expandForDots(box: IntArray, dots: List<Dot>): IntArray {
        val h = max(1, box[3] - box[1])
        val maxGap = max(24, h * 3)
        var left = box[0]
        var top = box[1]
        var right = box[2]
        var bottom = box[3]
        for (dot in dots) {
            val overlapsY = dot.centerY in (box[1] - h / 2)..(box[3] + h / 2)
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

    private fun overlapRatio(a: Rect, b: Rect): Float {
        val ox = min(a.right, b.right) - max(a.left, b.left)
        val oy = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (ox <= 0 || oy <= 0) return 0f
        val areaA = (a.width().coerceAtLeast(1).toLong() * a.height().coerceAtLeast(1)).toFloat()
        return (ox.toLong() * oy).toFloat() / areaA
    }

    private fun readableLength(text: String): Int = text.count { it.isLetterOrDigit() }

    fun mergeRecovered(
        primary: List<TextBlock>,
        secondary: List<TextBlock>,
        dots: List<Dot>,
        width: Int,
        height: Int,
    ): List<TextBlock> {
        val keptPrimary = primary.filter { hasReadableText(it.text) }.toMutableList()
        val added = ArrayList<TextBlock>()
        var replacedAny = false
        for (candidate in secondary) {
            if (!hasReadableText(candidate.text)) continue
            val overlapping = keptPrimary.filter {
                overlapRatio(candidate.box, it.box) >= 0.35f || overlapRatio(it.box, candidate.box) >= 0.35f
            }
            if (overlapping.isNotEmpty()) {
                // If primary only returned a truncated line (e.g. `这声音也是`) and the ellipsis-stripped
                // pass recovered the complete multi-line paragraph (e.g. `这声音也是\n假的……`), upgrade
                // in place instead of throwing away the fuller read.
                val primaryReadable = overlapping.sumOf { readableLength(it.text) }
                if (readableLength(candidate.text) < primaryReadable + 2) continue
                keptPrimary.removeAll(overlapping)
                replacedAny = true
            }
            val expanded = expandForDots(
                intArrayOf(candidate.box.left, candidate.box.top, candidate.box.right, candidate.box.bottom),
                dots,
            )
            val finalBox = Rect(
                expanded[0].coerceIn(0, width),
                expanded[1].coerceIn(0, height),
                expanded[2].coerceIn(0, width),
                expanded[3].coerceIn(0, height),
            )
            added += if (finalBox == candidate.box) {
                candidate
            } else {
                candidate.copy(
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
        if (added.isEmpty() && !replacedAny) return primary
        // Drop punctuation-only primary blocks (like `...` / `..`) when a recovered block covers them.
        val punctuationPrimary = primary.filter { block ->
            !hasReadableText(block.text) && added.none { Rect.intersects(it.box, block.box) }
        }
        return keptPrimary + punctuationPrimary + added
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
        // Rotate in pixel space (not normalized space) so tall webtoons (e.g. 900x2000) never
        // shear quads or inflate angles by H/W (e.g. turning -12° into -34°).
        val centerX = cx * sx
        val centerY = cy * sy
        val halfWidth = boxWidth * sx / 2f
        val halfHeight = boxHeight * sy / 2f
        val local = listOf(
            -halfWidth to -halfHeight,
            halfWidth to -halfHeight,
            halfWidth to halfHeight,
            -halfWidth to halfHeight,
        )
        val corners = local.flatMap { (u, v) ->
            val x = centerX + u * cosine - v * sine
            val y = centerY + u * sine + v * cosine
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

        var degrees = Math.toDegrees(radians.toDouble()) % 180.0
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
