package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension
import io.kotest.matchers.shouldBe

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentAutoOcrEngineTest {
    private fun page() = Bitmap.createBitmap(128, 96, Bitmap.Config.ARGB_8888)
    private fun block(left: Int, text: String) = TextBlock(Rect(left, 10, left + 30, 30), text)

    private class FakeMlKit(
        private val result: List<TextBlock> = emptyList(),
        private val failure: Exception? = null,
    ) : OcrEngine {
        override val id = "fake-mlkit"
        var calls = 0
        override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
            calls++
            failure?.let { throw it }
            return result
        }
    }

    private class FakePaddle : ResidualOcrEngine {
        override val id = "fake-ppocr-v5"
        var fullCalls = 0
        var residualCalls = 0
        var lastAlreadyRead: List<TextBlock> = emptyList()
        var fullResult: List<TextBlock> = emptyList()
        var residualResult: List<TextBlock> = emptyList()
        var quickResult: List<TextBlock> = emptyList()
        var quickCalls = 0
        val residualByLanguage = mutableMapOf<String, List<TextBlock>>()
        val languagesUsed = mutableListOf<String>()
        override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
            fullCalls++
            return fullResult
        }
        override suspend fun recogniseUncovered(
            bitmap: Bitmap,
            sourceLanguage: String,
            alreadyRead: List<TextBlock>,
        ): List<TextBlock> {
            residualCalls++
            languagesUsed += sourceLanguage
            lastAlreadyRead = alreadyRead
            return residualByLanguage[sourceLanguage] ?: residualResult
        }
        override suspend fun recogniseQuickUncovered(
            bitmap: Bitmap,
            sourceLanguage: String,
            alreadyRead: List<TextBlock>,
        ): List<TextBlock> {
            quickCalls++
            languagesUsed += "quick:$sourceLanguage"
            lastAlreadyRead = alreadyRead
            return quickResult
        }
    }

    @Test
    fun `ML Kit readings are retained and Paddle receives only the residual pass input`() = runBlocking {
        val ml = FakeMlKit(listOf(block(10, "hello")))
        val pp = FakePaddle().apply { residualResult = listOf(block(60, "world")) }
        val engine = AscentAutoOcrEngine(ml, pp)
        val bitmap = page()
        try {
            val result = engine.recognise(bitmap, "en")
            result.map { it.text } shouldBe listOf("hello", "world")
            ml.calls shouldBe 1
            pp.fullCalls shouldBe 0
            pp.residualCalls shouldBe 1
            pp.lastAlreadyRead.map { it.text } shouldBe listOf("hello")
            engine.lastDecision?.mlKitBlocks shouldBe 1
            engine.lastDecision?.paddleResidualBlocks shouldBe 1
            engine.lastDecision?.totalBlocks shouldBe 2
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `empty ML Kit output still invokes detector-backed residual recognition`() = runBlocking {
        val ml = FakeMlKit(emptyList())
        val pp = FakePaddle().apply { residualResult = listOf(block(20, "recovered")) }
        val engine = AscentAutoOcrEngine(ml, pp)
        val bitmap = page()
        try {
            engine.recognise(bitmap, "en").map { it.text } shouldBe listOf("recovered")
            pp.fullCalls shouldBe 0
            pp.residualCalls shouldBe 1
            pp.lastAlreadyRead shouldBe emptyList()
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `unsupported script bypasses ML Kit and uses its PP language recogniser`() = runBlocking {
        val ml = FakeMlKit(listOf(block(10, "wrong latin")))
        val pp = FakePaddle().apply { fullResult = listOf(block(20, "العربية")) }
        val engine = AscentAutoOcrEngine(ml, pp)
        val bitmap = page()
        try {
            engine.recognise(bitmap, "ar").map { it.text } shouldBe listOf("العربية")
            ml.calls shouldBe 0
            pp.fullCalls shouldBe 1
            pp.residualCalls shouldBe 0
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `optional module failure uses temporary PP route without globally disabling ML Kit`() = runBlocking {
        val ml = FakeMlKit(failure = IllegalStateException("optional module is not installed"))
        val pp = FakePaddle().apply { fullResult = listOf(block(20, "fallback")) }
        val engine = AscentAutoOcrEngine(ml, pp)
        val bitmap = page()
        try {
            engine.recognise(bitmap, "en").single().text shouldBe "fallback"
            ml.calls shouldBe 1
            pp.fullCalls shouldBe 1
            engine.lastDecision?.reason?.contains("Optional ML Kit module") shouldBe true
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `generic ML Kit runtime failure switches subsequent pages to PP OCR`() = runBlocking {
        val ml = FakeMlKit(failure = IllegalStateException("ML Kit service unavailable"))
        val pp = FakePaddle().apply { fullResult = listOf(block(20, "fallback")) }
        val engine = AscentAutoOcrEngine(ml, pp)
        val bitmap = page()
        try {
            engine.recognise(bitmap, "en").single().text shouldBe "fallback"
            engine.recognise(bitmap, "en").single().text shouldBe "fallback"
            ml.calls shouldBe 1
            pp.fullCalls shouldBe 2
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `closed ML Kit recogniser is transient and does not poison later pages`() = runBlocking {
        var first = true
        val ml = object : OcrEngine {
            override val id = "fake-mlkit"
            var calls = 0
            override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
                calls++
                if (first) {
                    first = false
                    throw IllegalStateException("RecogniserClosed")
                }
                return listOf(block(10, "recovered by mlkit"))
            }
        }
        val pp = FakePaddle().apply { fullResult = listOf(block(20, "temporary pp")) }
        val engine = AscentAutoOcrEngine(ml, pp)
        val bitmap = page()
        try {
            engine.recognise(bitmap, "en").single().text shouldBe "temporary pp"
            engine.recognise(bitmap, "en").single().text shouldBe "recovered by mlkit"
            ml.calls shouldBe 2
            pp.fullCalls shouldBe 1
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    @Test
    fun `optional English quick recogniser shares the main manager and main model fills residuals`() = runBlocking {
        val ml = FakeMlKit(listOf(block(10, "mlkit")))
        val pp = FakePaddle().apply {
            quickResult = listOf(block(45, "quick"))
            residualResult = listOf(block(85, "accurate"))
        }
        val engine = AscentAutoOcrEngine(ml, pp, quickFirstEnabled = { true })
        val bitmap = page()
        try {
            val result = engine.recognise(bitmap, "en")
            result.map { it.text } shouldBe listOf("mlkit", "quick", "accurate")
            pp.quickCalls shouldBe 1
            pp.residualCalls shouldBe 1
            pp.languagesUsed shouldBe listOf("quick:en", "en")
            pp.lastAlreadyRead.map { it.text } shouldBe listOf("mlkit", "quick")
            engine.lastDecision?.quickBlocks shouldBe 1
            engine.lastDecision?.paddleResidualBlocks shouldBe 2
        } finally {
            bitmap.recycle()
        }
    }
    @Test
    fun `quick recogniser is not applied to a non-default script`() = runBlocking {
        val ml = FakeMlKit(emptyList())
        val quick = FakePaddle()
        val main = FakePaddle().apply { fullResult = listOf(block(20, "العربية")) }
        val engine = AscentAutoOcrEngine(ml, main, quickPaddle = quick, quickFirstEnabled = { true })
        val bitmap = page()
        try {
            engine.recognise(bitmap, "ar").map { it.text } shouldBe listOf("العربية")
            quick.residualCalls shouldBe 0
            quick.fullCalls shouldBe 0
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `Auto resolves a recognised Latin script to the compatible Latin model family`() = runBlocking {
        val ml = FakeMlKit(listOf(block(10, "hello world")))
        val pp = FakePaddle().apply {
            residualByLanguage["fr"] = listOf(block(60, "bonjour"))
        }
        val engine = AscentAutoOcrEngine(ml, pp)
        val bitmap = page()
        try {
            val result = engine.recognise(bitmap, TranslationLanguages.AUTO)
            result.map { it.text } shouldBe listOf("hello world", "bonjour")
            pp.languagesUsed shouldBe listOf("fr")
            engine.lastDecision?.modelId shouldBe pp.activeRecognizerRepository
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `Auto can route mixed recognised scripts to separate language models`() = runBlocking {
        val ml = FakeMlKit(listOf(block(5, "hello"), block(70, "مرحبا")))
        val pp = FakePaddle().apply {
            residualByLanguage["fr"] = listOf(block(35, "bonjour"))
            residualByLanguage["ar"] = listOf(block(95, "العربية"))
        }
        val engine = AscentAutoOcrEngine(ml, pp)
        val bitmap = page()
        try {
            val result = engine.recognise(bitmap, TranslationLanguages.AUTO)
            result.map { it.text } shouldBe listOf("hello", "bonjour", "مرحبا", "العربية")
            pp.languagesUsed shouldBe listOf("fr", "ar")
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `Auto requests language selection instead of guessing when ML Kit cannot identify a script`() = runBlocking {
        val ml = FakeMlKit(emptyList())
        val pp = FakePaddle()
        val engine = AscentAutoOcrEngine(ml, pp)
        val bitmap = page()
        try {
            val error = runCatching { engine.recognise(bitmap, TranslationLanguages.AUTO) }.exceptionOrNull()
            (error is PageTranslationException) shouldBe true
            pp.fullCalls shouldBe 0
            engine.lastDecision?.modelStatus shouldBe "language-selection-required"
            engine.lastDecision?.reason?.contains("could not be identified") shouldBe true
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `Auto rejects an unsupported writing system instead of silently choosing the default model`() = runBlocking {
        val ml = FakeMlKit()
        val pp = FakePaddle()
        val engine = AscentAutoOcrEngine(ml, pp)
        val bitmap = page()
        try {
            val error = runCatching { engine.recognise(bitmap, "he") }.exceptionOrNull()
            (error is PageTranslationException) shouldBe true
            ml.calls shouldBe 0
            pp.fullCalls shouldBe 0
        } finally {
            bitmap.recycle()
        }
    }
}
