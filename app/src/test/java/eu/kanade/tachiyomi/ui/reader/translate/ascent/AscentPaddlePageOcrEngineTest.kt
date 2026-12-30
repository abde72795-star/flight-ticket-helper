package eu.kanade.tachiyomi.ui.reader.translate.ascent

import ai.onnxruntime.OrtSession
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

class AscentPaddlePageOcrEngineTest {

    private fun fakeSession(): OrtSession =
        Proxy.newProxyInstance(
            OrtSession::class.java.classLoader,
            arrayOf(OrtSession::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "close" -> null
                "toString" -> "fake-ort-session"
                "hashCode" -> 1
                "equals" -> false
                else -> throw UnsupportedOperationException(method.name)
            }
        } as OrtSession

    private fun sessions() = AscentOnnxSessionFactory.Sessions(
        detector = fakeSession(),
        recognizer = fakeSession(),
        quickRecognizer = null,
        detectorInputName = "detector",
        recognizerInputName = "recognizer",
        quickRecognizerInputName = null,
    )

    private fun profile() = AscentPaddleEngineManager.DeviceProfile(
        lowTier = false,
        maxPixels = 2_000_000,
        block = true,
        spin = true,
        lines = 0,
        threads = 2,
    )

    private fun region() = AscentOcrRegion(
        pixels = intArrayOf(0xff808080.toInt()),
        width = 1,
        height = 1,
        quadrilateral = doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0),
        alreadyRotated = false,
    )

    @Test
    fun testDetectorContoursAreFilteredCroppedAndRecognizedInSourceOrder() = runTest {
        val detector = AscentDetectorOcrPipeline.Detection(
            input = AscentDetectorPostprocessor.InputShape(
                sourceWidth = 20,
                sourceHeight = 20,
                tensorWidth = 64,
                tensorHeight = 64,
                paddedSource = false,
            ),
            outputWidth = 8,
            outputHeight = 8,
            probabilities = FloatArray(64) { 0.8f },
            runs = emptyList(),
            components = emptyList(),
        )
        var croppedQuad = intArrayOf()
        val engine = AscentPaddlePageOcrEngine(
            detect = { _, _, _, _, _ -> detector },
            contourExtractor = AscentDetectorContourExtractor {
                listOf(
                    AscentDetectorContour(
                        corners = doubleArrayOf(1.0, 1.0, 4.0, 1.0, 4.0, 4.0, 1.0, 4.0),
                        minimumSide = 3.0,
                    ),
                )
            },
            normalizeCorners = { it },
            cropper = AscentOcrRegionCropper { _, _, _, quad ->
                croppedQuad = quad
                region()
            },
            resourcesForLanguage = {
                AscentPaddleLanguageResources(
                    sessions = sessions(),
                    mainDictionary = listOf("", "A"),
                    quickDictionary = null,
                    quickConfidenceThreshold = 0.97f,
                    deviceProfile = profile(),
                )
            },
            recognizer = AscentPaddleTextRecognizer(
                runner = AscentRecognizerSessionRunner { _, _, _, _, _, labels ->
                    labels.size shouldBe 2
                    AscentRecognitionResult("A", 0.9f)
                },
                isValidText = { true },
            ),
        )

        val result = requireNotNull(engine.recognize(
            pixels = IntArray(20 * 20),
            width = 20,
            height = 20,
            language = AscentOcrModelRegistry.Language.LATIN,
        ))

        result.texts.map { it.text } shouldBe listOf("A")
        result.rejectedContours shouldBe 0
        result.cropFailures shouldBe 0
        croppedQuad.toList() shouldBe listOf(3, 3, 10, 3, 10, 10, 3, 10)
    }

    @Test
    fun testMissingLanguageResourcesReturnsUnavailableWithoutRunningDetector() = runTest {
        var detectorCalls = 0
        val engine = AscentPaddlePageOcrEngine(
            detect = { _, _, _, _, _ ->
                detectorCalls++
                error("Detector must not run without language resources")
            },
            contourExtractor = AscentDetectorContourExtractor { emptyList() },
            normalizeCorners = { it },
            cropper = AscentOcrRegionCropper { _, _, _, _ -> region() },
            resourcesForLanguage = { null },
            recognizer = AscentPaddleTextRecognizer(
                runner = AscentRecognizerSessionRunner { _, _, _, _, _, _ ->
                    error("Recognizer must not run")
                },
                isValidText = { true },
            ),
        )

        engine.recognize(
            pixels = IntArray(4),
            width = 2,
            height = 2,
            language = AscentOcrModelRegistry.Language.LATIN,
        ) shouldBe null
        detectorCalls shouldBe 0
    }

    @Test
    fun testRejectedPolygonDoesNotAttemptPerspectiveCrop() = runTest {
        val detector = AscentDetectorOcrPipeline.Detection(
            input = AscentDetectorPostprocessor.InputShape(20, 20, 64, 64, false),
            outputWidth = 8,
            outputHeight = 8,
            probabilities = FloatArray(64),
            runs = emptyList(),
            components = emptyList(),
        )
        var cropCalls = 0
        val engine = AscentPaddlePageOcrEngine(
            detect = { _, _, _, _, _ -> detector },
            contourExtractor = AscentDetectorContourExtractor {
                listOf(
                    AscentDetectorContour(
                        corners = doubleArrayOf(1.0, 1.0, 2.0, 1.0, 2.0, 2.0, 1.0, 2.0),
                        minimumSide = 2.0,
                    ),
                )
            },
            normalizeCorners = { it },
            cropper = AscentOcrRegionCropper { _, _, _, _ ->
                cropCalls++
                region()
            },
            resourcesForLanguage = {
                AscentPaddleLanguageResources(
                    sessions(), listOf("", "A"), null, 0.97f, profile(),
                )
            },
            recognizer = AscentPaddleTextRecognizer(
                runner = AscentRecognizerSessionRunner { _, _, _, _, _, _ ->
                    AscentRecognitionResult("A", 0.9f)
                },
                isValidText = { true },
            ),
        )

        val result = requireNotNull(engine.recognize(
            IntArray(20 * 20),
            20,
            20,
            AscentOcrModelRegistry.Language.LATIN,
        ))
        result.texts shouldBe emptyList()
        result.rejectedContours shouldBe 1
        cropCalls shouldBe 0
    }
}
