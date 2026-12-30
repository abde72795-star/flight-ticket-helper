package eu.kanade.tachiyomi.ui.reader.translate.ascent

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * Narrow execution boundary between Ascent algorithms and ONNX Runtime's native library.
 * This lets unit tests exercise preprocessing, geometry and CTC fallback without loading JNI.
 */
internal interface AscentInferenceSession : AutoCloseable {
    val inputNames: Set<String>

    fun run(
        inputName: String,
        input: FloatArray,
        inputShape: LongArray,
    ): AscentInferenceTensor
}

internal data class AscentInferenceTensor(
    val shape: LongArray,
    val values: FloatArray,
)

internal class AscentOrtInferenceSession(
    private val environment: OrtEnvironment,
    private val delegate: OrtSession,
) : AscentInferenceSession {

    override val inputNames: Set<String>
        get() = delegate.inputNames

    override fun run(
        inputName: String,
        input: FloatArray,
        inputShape: LongArray,
    ): AscentInferenceTensor {
        val expectedSize = inputShape.fold(1L) { product, dimension ->
            require(dimension > 0L) { "ONNX input dimensions must be positive" }
            Math.multiplyExact(product, dimension)
        }
        require(expectedSize == input.size.toLong()) {
            "ONNX input buffer does not match its declared shape"
        }

        val tensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(input),
            inputShape,
        )
        try {
            val result = delegate.run(mapOf(inputName to tensor))
            try {
                require(result.size() > 0) { "ONNX session returned no output tensors" }
                val output = result[0] as? OnnxTensor
                    ?: error("ONNX output is not a tensor")
                val outputShape = output.info.shape.copyOf()
                val buffer = output.floatBuffer.duplicate()
                val values = FloatArray(buffer.remaining())
                buffer.get(values)
                return AscentInferenceTensor(outputShape, values)
            } finally {
                result.close()
            }
        } finally {
            tensor.close()
        }
    }

    override fun close() = delegate.close()
}
