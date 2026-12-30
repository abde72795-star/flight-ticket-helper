package eu.kanade.tachiyomi.ui.reader.translate.ascent

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * Executes the source-configured b2k detector session and converts its probability map into
 * the run/component representation consumed by the contour and polygon stages.
 *
 * The tensor contract ([1, 3, height, width] input and [1, 1, mapHeight, mapWidth] output)
 * follows b2k.m2364j(). Geometry and recognition remain separate stages.
 */
internal class AscentDetectorOcrPipeline(
    private val session: OrtSession,
    private val inputName: String,
    private val runner: SessionRunner,
) {
    data class Detection(
        val input: AscentDetectorPostprocessor.InputShape,
        val outputWidth: Int,
        val outputHeight: Int,
        val probabilities: FloatArray,
        val runs: List<AscentDetectorPostprocessor.Run>,
        val components: List<AscentDetectorPostprocessor.Component>,
    )

    data class TensorOutput(
        val shape: LongArray,
        val probabilities: FloatArray,
    )

    fun interface SessionRunner {
        fun run(
            session: OrtSession,
            inputName: String,
            input: FloatArray,
            inputShape: LongArray,
        ): TensorOutput
    }

    fun detect(
        pixels: IntArray,
        width: Int,
        height: Int,
        maxPixels: Int,
    ): Detection {
        require(inputName.isNotBlank()) { "Detector input name must not be blank" }

        val prepared = AscentDetectorPostprocessor.prepareInput(
            pixels = pixels,
            width = width,
            height = height,
            maxPixels = maxPixels,
        )
        val shape = prepared.shape
        val input = AscentDetectorTensorPreprocessor.toPlanarNchw(
            region = prepared.region,
            targetWidth = shape.tensorWidth,
            targetHeight = shape.tensorHeight,
        )
        val inputShape = longArrayOf(
            1L,
            AscentOcrTensorFormat.CHANNEL_COUNT.toLong(),
            shape.tensorHeight.toLong(),
            shape.tensorWidth.toLong(),
        )
        val output = runner.run(
            session = session,
            inputName = inputName,
            input = input,
            inputShape = inputShape,
        )
        require(output.shape.size == 4) {
            "Detector output must have [batch, channels, height, width] dimensions"
        }
        require(output.shape[0] == 1L && output.shape[1] == 1L) {
            "Detector output batch and channel dimensions must both be one"
        }
        val outputHeight = output.shape[2].toInt()
        val outputWidth = output.shape[3].toInt()
        require(outputHeight > 0 && outputWidth > 0) {
            "Detector output map dimensions must be positive"
        }
        val requiredValues = Math.multiplyExact(outputHeight, outputWidth)
        require(output.probabilities.size == requiredValues) {
            "Detector probability count does not match its output dimensions"
        }

        val runs = AscentDetectorPostprocessor.extractRuns(
            probabilities = output.probabilities,
            width = outputWidth,
            height = outputHeight,
        )
        val components = AscentDetectorPostprocessor.connectedComponents(runs)

        return Detection(
            input = shape,
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            probabilities = output.probabilities,
            runs = runs,
            components = components,
        )
    }

    companion object {
        fun forSessions(
            environment: OrtEnvironment,
            sessions: AscentOnnxSessionFactory.Sessions,
        ): AscentDetectorOcrPipeline = AscentDetectorOcrPipeline(
            session = sessions.detector,
            inputName = sessions.detectorInputName,
            runner = AscentOrtDetectorSessionRunner(environment),
        )
    }
}

/** ONNX Runtime implementation of the source b2k detector inference call. */
internal class AscentOrtDetectorSessionRunner(
    private val environment: OrtEnvironment,
) : AscentDetectorOcrPipeline.SessionRunner {

    override fun run(
        session: OrtSession,
        inputName: String,
        input: FloatArray,
        inputShape: LongArray,
    ): AscentDetectorOcrPipeline.TensorOutput {
        val expectedInputSize = inputShape.fold(1L) { total, dimension ->
            require(dimension > 0L) { "Detector input dimensions must be positive" }
            Math.multiplyExact(total, dimension)
        }
        require(expectedInputSize == input.size.toLong()) {
            "Detector input buffer does not match its tensor shape"
        }

        val tensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(input),
            inputShape,
        )
        try {
            val result = session.run(mapOf(inputName to tensor))
            try {
                require(result.size() > 0) { "Detector returned no output tensors" }
                val output = result[0] as? OnnxTensor
                    ?: error("Detector output is not an ONNX tensor")
                val outputShape = output.info.shape.copyOf()
                val buffer = output.floatBuffer.duplicate()
                val values = FloatArray(buffer.remaining())
                buffer.get(values)
                return AscentDetectorOcrPipeline.TensorOutput(
                    shape = outputShape,
                    probabilities = values,
                )
            } finally {
                result.close()
            }
        } finally {
            tensor.close()
        }
    }
}
