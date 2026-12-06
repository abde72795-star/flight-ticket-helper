package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Base64
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * Official Z.AI GLM-OCR MaaS integration.
 * The page is sent directly to Z.AI as a data URI; the API key is supplied by the
 * Android Keystore-backed vault and is never embedded in source or APK resources.
 */
class GlmOcrCloudEngine(
    private val client: OkHttpClient,
    private val tokenProvider: () -> String?,
) : OcrEngine {
    override val id = "glm-ocr-cloud-zai-v1"

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val token = tokenProvider()?.trim().orEmpty()
        if (token.isBlank()) {
            throw PageTranslationException("أضف مفتاح GLM-OCR من إعدادات GLM-OCR السحابي أولاً.")
        }

        val jpeg = encodePage(bitmap)
        val dataUri = "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP)
        val payload = JSONObject()
            .put("model", MODEL)
            .put("file", dataUri)
            .put("need_layout_visualization", true)
        val request = Request.Builder()
            .url(ENDPOINT)
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        try {
            val response = client.newCall(request).execute().use { http ->
                val body = http.body?.string().orEmpty()
                if (!http.isSuccessful) {
                    val message = runCatching { JSONObject(body).optString("message") }.getOrNull().orEmpty()
                    throw PageTranslationException(
                        if (message.isBlank()) "GLM-OCR Cloud HTTP ${http.code}" else "GLM-OCR Cloud: $message",
                    )
                }
                runCatching { JSONObject(body) }.getOrElse {
                    throw PageTranslationException("استجابة GLM-OCR ليست JSON صالحاً.")
                }
            }
            val blocks = parseLayout(response, bitmap)
            if (blocks.isEmpty()) {
                throw PageTranslationException("GLM-OCR لم يُرجع مربعات نص موثوقة لهذه الصفحة.")
            }
            return PaddleOcrMath.mergeVerticalColumns(PaddleOcrMath.orderBlocks(blocks))
        } catch (e: CancellationException) {
            throw e
        } catch (e: PageTranslationException) {
            throw e
        } catch (e: Throwable) {
            throw PageTranslationException("GLM-OCR Cloud: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun encodePage(bitmap: Bitmap): ByteArray {
        var current = bitmap
        var scaled: Bitmap? = null
        try {
            val maxDimension = 2560
            if (maxOf(bitmap.width, bitmap.height) > maxDimension) {
                val ratio = maxDimension.toFloat() / maxOf(bitmap.width, bitmap.height)
                scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
                    (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
                    true,
                )
                current = scaled
            }
            var quality = 88
            var bytes: ByteArray
            do {
                bytes = ByteArrayOutputStream().use { out ->
                    check(current.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                        "تعذر تجهيز صورة الصفحة لـ GLM-OCR."
                    }
                    out.toByteArray()
                }
                if (bytes.size <= MAX_IMAGE_BYTES || quality <= 60) break
                quality -= 8
            } while (true)
            if (bytes.size > MAX_IMAGE_BYTES) {
                throw PageTranslationException("صورة الصفحة أكبر من حد GLM-OCR البالغ 10MB حتى بعد ضغطها.")
            }
            return bytes
        } finally {
            if (scaled != null && scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        }
    }

    private fun parseLayout(json: JSONObject, bitmap: Bitmap): List<TextBlock> {
        val pages = json.optJSONArray("layout_details") ?: JSONArray()
        val output = ArrayList<TextBlock>()
        for (pageIndex in 0 until pages.length()) {
            val elements = pages.optJSONArray(pageIndex) ?: continue
            val pageMeta = json.optJSONObject("data_info")
                ?.optJSONArray("pages")?.optJSONObject(pageIndex)
            val sourceWidth = pageMeta?.optInt("width", bitmap.width)?.takeIf { it > 0 } ?: bitmap.width
            val sourceHeight = pageMeta?.optInt("height", bitmap.height)?.takeIf { it > 0 } ?: bitmap.height

            for (i in 0 until elements.length()) {
                val item = elements.optJSONObject(i) ?: continue
                // Deliberately ignore image/table regions and decorative layout elements.
                if (item.optString("label") !in setOf("text", "title", "caption", "header")) continue
                val text = item.optString("content").trim()
                if (text.isEmpty() || text.none { it.isLetterOrDigit() }) continue
                val box = item.optJSONArray("bbox_2d") ?: continue
                if (box.length() < 4) continue
                val x1 = box.optDouble(0, Double.NaN)
                val y1 = box.optDouble(1, Double.NaN)
                val x2 = box.optDouble(2, Double.NaN)
                val y2 = box.optDouble(3, Double.NaN)
                if (listOf(x1, y1, x2, y2).any { !it.isFinite() } ||
                    x1 < 0.0 || y1 < 0.0 || x2 <= x1 || y2 <= y1
                ) continue

                // Z.AI raw MaaS bbox_2d values are absolute pixels in data_info.pages.
                // Compatible gateways may normalize them to 0..1, so support both safely.
                val normalized = maxOf(x1, y1, x2, y2) <= 1.0
                val left = if (normalized) x1 else x1 / sourceWidth
                val top = if (normalized) y1 else y1 / sourceHeight
                val right = if (normalized) x2 else x2 / sourceWidth
                val bottom = if (normalized) y2 else y2 / sourceHeight
                val rect = Rect(
                    (left * bitmap.width).toInt().coerceIn(0, bitmap.width),
                    (top * bitmap.height).toInt().coerceIn(0, bitmap.height),
                    (right * bitmap.width).toInt().coerceIn(0, bitmap.width),
                    (bottom * bitmap.height).toInt().coerceIn(0, bitmap.height),
                )
                if (rect.width() < 3 || rect.height() < 3) continue
                output += TextBlock(rect, text, confidence = null)
            }
        }
        return output
    }

    private companion object {
        const val ENDPOINT = "https://open.bigmodel.cn/api/paas/v4/layout_parsing"
        const val MODEL = "glm-ocr"
        const val MAX_IMAGE_BYTES = 9_500_000
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
