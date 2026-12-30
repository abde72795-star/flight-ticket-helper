package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Executes the source-configured b2k detector and converts its probability map into run and
 * connected-component data for h2k contour extraction.
 */
internal class AscentDetectorOcrPipeline(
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
        val output = runner.run(inputName, input, inputShape)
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
            sessions: AscentOnnxSessionFactory.Sessions,
        ): AscentDetectorOcrPipeline = AscentDetectorOcrPipeline(
            inputName = sessions.detectorInputName,
            runner = SessionRunner { name, input, shape ->
                val output = sessions.detector.run(name, input, shape)
                TensorOutput(output.shape, output.values)
            },
        )
    }
}
