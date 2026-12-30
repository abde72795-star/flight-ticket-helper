package eu.kanade.tachiyomi.ui.reader.translate.ascent

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun interface AscentRecognizerSessionRunner {
    fun run(
        role: AscentOnnxSessionFactory.Role,
        session: OrtSession,
        inputName: String,
        input: FloatArray,
        inputShape: LongArray,
        labels: List<String>,
    ): AscentRecognitionResult
}

/** Concrete ONNX Runtime execution for the b2k recognizer session. */
internal class AscentOrtRecognizerSessionRunner(
    private val environment: OrtEnvironment,
) : AscentRecognizerSessionRunner {

    override fun run(
        role: AscentOnnxSessionFactory.Role,
        session: OrtSession,
        inputName: String,
        input: FloatArray,
        inputShape: LongArray,
        labels: List<String>,
    ): AscentRecognitionResult {
        val tensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(input),
            inputShape,
        )
        try {
            val output = session.run(mapOf(inputName to tensor))
            try {
                val outputTensor = output[0].value as? OnnxTensor
                    ?: error("Ascent recognizer output is not an ONNX tensor")
                val dimensions = outputTensor.info.shape
                require(dimensions.size >= 2) {
                    "Ascent recognizer output must contain time and class dimensions"
                }
                require(dimensions.dropLast(2).fold(1L) { result, value -> result * value } == 1L) {
                    "Ascent recognizer output batch dimensions must be one"
                }

                val timeSteps = dimensions[dimensions.size - 2].toInt()
                val classCount = dimensions.last().toInt()
                require(timeSteps >= 0 && classCount > 0)

                val floatBuffer = outputTensor.floatBuffer.duplicate()
                val expectedValues = Math.multiplyExact(timeSteps, classCount)
                require(floatBuffer.remaining() >= expectedValues) {
                    "Ascent recognizer output buffer is shorter than its declared shape"
                }

                val values = FloatArray(expectedValues)
                floatBuffer.get(values)
                return AscentCtcGreedyDecoder.decode(
                    scores = values,
                    timeSteps = timeSteps,
                    classCount = classCount,
                    labels = labels,
                )
            } finally {
                output.close()
            }
        } finally {
            tensor.close()
        }
    }
}

/**
 * Runs Ascent's 48px recognizer preprocessing and ONNX CTC decoder.
 * Quick recognition is attempted only under b2k.k() eligibility and falls back to the
 * main recognizer when confidence or text validity does not pass.
 */
internal class AscentPaddleTextRecognizer(
    private val runner: AscentRecognizerSessionRunner,
    isValidText: (String) -> Boolean,
) {
    private val quickFallback = AscentQuickRecognizerFallback(isValidText)

    suspend fun recognize(
        region: AscentOcrRegion,
        sessions: AscentOnnxSessionFactory.Sessions,
        dictionary: List<String>,
        quickDictionary: List<String>?,
        quickConfidenceThreshold: Float,
    ): AscentRecognitionResult = withContext(Dispatchers.Default) {
        val shape = AscentRecognizerTensorPreprocessor.targetShape(region)
        val input = AscentRecognizerTensorPreprocessor.toPlanarNchw(region)
        val inputShape = longArrayOf(
            1L,
            AscentOcrTensorFormat.CHANNEL_COUNT.toLong(),
            shape.height.toLong(),
            shape.tensorWidth.toLong(),
        )

        val quickSession = sessions.quickRecognizer
        val quickInputName = sessions.quickRecognizerInputName
        val quickLabels = quickDictionary
        val canUseQuick = quickSession != null &&
            !quickLabels.isNullOrEmpty() &&
            !quickInputName.isNullOrBlank()

        quickFallback.recognize(
            region = region,
            quickRecognizerAvailable = canUseQuick,
            confidenceThreshold = quickConfidenceThreshold,
            runQuick = {
                val session = requireNotNull(quickSession)
                val inputName = requireNotNull(quickInputName)
                runner.run(
                    role = AscentOnnxSessionFactory.Role.QUICK_RECOGNIZER,
                    session = session,
                    inputName = inputName,
                    input = input,
                    inputShape = inputShape,
                    labels = requireNotNull(quickLabels),
                )
            },
            runFull = {
                runner.run(
                    role = AscentOnnxSessionFactory.Role.RECOGNIZER,
                    session = sessions.recognizer,
                    inputName = sessions.recognizerInputName,
                    input = input,
                    inputShape = inputShape,
                    labels = dictionary,
                )
            },
        )
    }

    fun quickAttemptCount(): Int = quickFallback.quickAttemptCount()

    fun quickAcceptedCount(): Int = quickFallback.quickAcceptedCount()
}
