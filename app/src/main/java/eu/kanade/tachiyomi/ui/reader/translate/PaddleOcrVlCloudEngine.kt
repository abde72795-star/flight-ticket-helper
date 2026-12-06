package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * PaddleOCR-VL-1.6 through Paddle's hosted document-parsing API.
 * Uses the same user-owned AI Studio token as PP-OCRv6, but a separate model/task route.
 * VL output is accepted only when the service returns region text and coordinates that Shinpo can render.
 */
class PaddleOcrVlCloudEngine(
    private val client: OkHttpClient,
    private val tokenProvider: () -> String?,
) : OcrEngine {
    override val id = "paddle-ocr-vl-1.6-cloud-official-v1"

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val token = tokenProvider()?.trim().orEmpty()
        if (token.isBlank()) throw PageTranslationException("أدخل Access Token الخاص بـ PaddleOCR Cloud من إعدادات OCR السحابي أولاً.")
        val image = ByteArrayOutputStream().use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) { "Could not encode page for PaddleOCR-VL-1.6" }
            out.toByteArray()
        }
        try {
            val jobId = submit(image, token)
            val resultUrl = poll(jobId, token)
            return parse(download(resultUrl), bitmap, sourceLanguage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: PageTranslationException) {
            throw e
        } catch (e: Throwable) {
            throw PageTranslationException("PaddleOCR-VL-1.6 Cloud: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun submit(image: ByteArray, token: String): String {
        val options = JSONObject().apply {
            put("useLayoutDetection", true)
            put("useOcrForImageBlock", true)
            put("prettifyMarkdown", false)
            put("visualize", false)
        }.toString()
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", "PaddleOCR-VL-1.6")
            .addFormDataPart("optionalPayload", options)
            .addFormDataPart("file", "shinpo-page.jpg", image.toRequestBody("image/jpeg".toMediaType()))
            .build()
        val request = Request.Builder().url("$BASE_URL$JOBS_PATH")
            .header("Authorization", "Bearer $token").post(body).build()
        val data = unwrap(executeJson(request))
        return data.optString("jobId").takeIf { it.isNotBlank() }
            ?: throw PageTranslationException("PaddleOCR-VL-1.6 لم يُرجع رقم المهمة.")
    }

    private suspend fun poll(jobId: String, token: String): String {
        val started = System.currentTimeMillis()
        var wait = 1800L
        while (System.currentTimeMillis() - started < 600_000L) {
            val request = Request.Builder().url("$BASE_URL$JOBS_PATH/$jobId")
                .header("Authorization", "Bearer $token").get().build()
            val data = unwrap(executeJson(request))
            when (data.optString("state")) {
                "done" -> return data.optJSONObject("resultUrl")?.optString("jsonUrl")
                    ?.takeIf { it.isNotBlank() }
                    ?: throw PageTranslationException("انتهت مهمة VL-1.6 دون رابط النتائج.")
                "failed" -> throw PageTranslationException(data.optString("errorMsg").ifBlank { "فشلت مهمة PaddleOCR-VL-1.6." })
                "pending", "running" -> Unit
                else -> throw PageTranslationException("حالة مهمة PaddleOCR-VL-1.6 غير معروفة.")
            }
            delay(wait)
            wait = (wait * 1.5).toLong().coerceAtMost(10_000L)
        }
        throw PageTranslationException("انتهت مهلة انتظار PaddleOCR-VL-1.6.")
    }

    private fun download(url: String): String {
        // Signed result URL: deliberately do not forward the bearer token.
        val request = Request.Builder().url(url).get().build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw PageTranslationException("تعذر تنزيل نتيجة VL-1.6: HTTP ${response.code}")
            response.body?.string()?.takeIf { it.isNotBlank() }
                ?: throw PageTranslationException("نتيجة VL-1.6 فارغة.")
        }
    }

    private fun parse(jsonl: String, bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val output = ArrayList<TextBlock>()
        jsonl.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val result = JSONObject(line).optJSONObject("result") ?: return@forEach
            val info = result.optJSONObject("dataInfo")
            val sourceWidth = info?.optInt("width", bitmap.width)?.takeIf { it > 0 } ?: bitmap.width
            val sourceHeight = info?.optInt("height", bitmap.height)?.takeIf { it > 0 } ?: bitmap.height
            val sx = bitmap.width.toFloat() / sourceWidth
            val sy = bitmap.height.toFloat() / sourceHeight
            val pages = result.optJSONArray("layoutParsingResults") ?: JSONArray()
            for (pageIndex in 0 until pages.length()) {
                val pruned = pages.optJSONObject(pageIndex)?.optJSONObject("prunedResult") ?: continue
                val texts = pruned.optJSONArray("rec_texts") ?: continue
                val scores = pruned.optJSONArray("rec_scores")
                val boxes = pruned.optJSONArray("rec_boxes")
                val polygons = pruned.optJSONArray("rec_polys")
                for (i in 0 until texts.length()) {
                    val text = texts.optString(i).trim()
                    if (text.isEmpty() || text.none { it.isLetterOrDigit() }) continue
                    val rect = readRect(boxes?.optJSONArray(i), polygons?.optJSONArray(i), sx, sy, bitmap) ?: continue
                    val confidence = scores?.opt(i)?.toString()?.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..1f }
                    output += TextBlock(rect, text, confidence = confidence)
                }
            }
        }
        if (output.isEmpty()) {
            throw PageTranslationException(
                "أعاد PaddleOCR-VL-1.6 نتيجة تحليل مستند دون صناديق نص قابلة للرسم. لا يمكن استخدام هذه النتيجة في ترجمة فقاعات المانهوا؛ استخدم PaddleOCR Cloud أو محركاً محلياً."
            )
        }
        return PaddleOcrMath.mergeVerticalColumns(PaddleOcrMath.orderBlocks(output))
    }

    private fun readRect(box: JSONArray?, poly: JSONArray?, sx: Float, sy: Float, bitmap: Bitmap): Rect? {
        val xy = if (box != null && box.length() >= 4) {
            listOf(box.optDouble(0), box.optDouble(1), box.optDouble(2), box.optDouble(3))
        } else if (poly != null && poly.length() >= 4) {
            val xs = mutableListOf<Double>()
            val ys = mutableListOf<Double>()
            for (i in 0 until poly.length()) {
                val point = poly.optJSONArray(i) ?: continue
                if (point.length() >= 2) { xs += point.optDouble(0); ys += point.optDouble(1) }
            }
            if (xs.isEmpty()) return null
            listOf(xs.minOrNull() ?: return null, ys.minOrNull() ?: return null, xs.maxOrNull() ?: return null, ys.maxOrNull() ?: return null)
        } else return null
        val left = (xy[0] * sx).toInt().coerceIn(0, bitmap.width)
        val top = (xy[1] * sy).toInt().coerceIn(0, bitmap.height)
        val right = (xy[2] * sx).toInt().coerceIn(0, bitmap.width)
        val bottom = (xy[3] * sy).toInt().coerceIn(0, bitmap.height)
        return Rect(left, top, right, bottom).takeIf { it.width() > 1 && it.height() > 1 }
    }

    private fun executeJson(request: Request): JSONObject = client.newCall(request).execute().use { response ->
        val body = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            val message = runCatching { JSONObject(body).optString("msg") }.getOrNull().orEmpty()
            throw PageTranslationException(if (message.isBlank()) "PaddleOCR-VL-1.6 HTTP ${response.code}" else "PaddleOCR-VL-1.6 HTTP ${response.code}: $message")
        }
        val json = runCatching { JSONObject(body) }.getOrElse {
            throw PageTranslationException("استجابة PaddleOCR-VL-1.6 ليست JSON صالحاً.")
        }
        if (json.optInt("code", 0) != 0) throw PageTranslationException(json.optString("msg").ifBlank { "رفض PaddleOCR-VL-1.6 الطلب." })
        json
    }

    private fun unwrap(json: JSONObject): JSONObject =
        json.optJSONObject("data") ?: throw PageTranslationException("استجابة VL-1.6 لا تحتوي بيانات المهمة.")

    private companion object {
        const val BASE_URL = "https://paddleocr.aistudio-app.com"
        const val JOBS_PATH = "/api/v2/ocr/jobs"
    }
}
