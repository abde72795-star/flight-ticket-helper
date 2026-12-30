package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * A quadrilateral emitted by the source h2k contour extractor.
 * Corners are in detector probability-map coordinates, ordered as the source returns them.
 */
internal data class AscentDetectorContour(
    val corners: DoubleArray,
    val minimumSide: Double,
)

/** Adapter for the original h2k contour extraction routines. */
internal fun interface AscentDetectorContourExtractor {
    fun extract(detection: AscentDetectorOcrPipeline.Detection): List<AscentDetectorContour>
}

/** Adapter for b2k.f perspective crop/rotation. */
internal fun interface AscentOcrRegionCropper {
    fun crop(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        quadrilateral: IntArray,
    ): AscentOcrRegion?
}

/** Language-specific n9i/b2k resources needed by one page OCR run. */
internal data class AscentPaddleLanguageResources(
    val sessions: AscentOnnxSessionFactory.Sessions,
    val mainDictionary: List<String>,
    val quickDictionary: List<String>?,
    val quickConfidenceThreshold: Float,
    val deviceProfile: AscentPaddleEngineManager.DeviceProfile,
)

/**
 * Compose the source-backed detector, polygon filter, perspective-region crop adapter,
 * n9i session resources and b2k recognizer.
 *
 * The h2k contour and corner ordering use direct source ports. The b2k.f perspective cropper
 * remains injected until its full sampling/rotation implementation is connected.
 */
internal class AscentPaddlePageOcrEngine(
    private val detect: (
        pixels: IntArray,
        width: Int,
        height: Int,
        maxPixels: Int,
    ) -> AscentDetectorOcrPipeline.Detection,
    private val contourExtractor: AscentDetectorContourExtractor = AscentH2kContourExtractor,
    private val normalizeCorners: (DoubleArray) -> DoubleArray = AscentMinimumAreaRectangle::orderCorners,
    private val cropper: AscentOcrRegionCropper = AscentPerspectiveCropper,
    private val resourcesForLanguage: (AscentOcrModelRegistry.Language) -> AscentPaddleLanguageResources?,
    private val recognizer: AscentPaddleTextRecognizer,
    private val acceptBounds: (AscentDetectorPolygonFilter.Bounds) -> Boolean = { true },
) {

    data class DetectedText(
        val text: String,
        val confidence: Float,
        val quadrilateral: IntArray,
        val region: AscentOcrRegion,
    )

    data class PageResult(
        val detector: AscentDetectorOcrPipeline.Detection,
        val texts: List<DetectedText>,
        val rejectedContours: Int,
        val cropFailures: Int,
    )

    suspend fun recognize(
        pixels: IntArray,
        width: Int,
        height: Int,
        language: AscentOcrModelRegistry.Language,
    ): PageResult? {
        val resources = resourcesForLanguage(language) ?: return null
        val detection = detect(
            pixels,
            width,
            height,
            resources.deviceProfile.maxPixels,
        )
        val contours = contourExtractor.extract(detection)
        val recognized = ArrayList<DetectedText>(contours.size)
        var rejectedContours = 0
        var cropFailures = 0

        for (contour in contours) {
            val candidate = AscentDetectorPolygonFilter.filter(
                contourQuadrilateral = contour.corners,
                contourMinimumSide = contour.minimumSide,
                probabilityMap = detection.probabilities,
                mapWidth = detection.outputWidth,
                mapHeight = detection.outputHeight,
                imageWidth = width,
                imageHeight = height,
                normalizeCorners = normalizeCorners,
                acceptBounds = acceptBounds,
            )
            if (candidate == null) {
                rejectedContours++
                continue
            }

            val region = cropper.crop(
                sourcePixels = pixels,
                sourceWidth = width,
                sourceHeight = height,
                quadrilateral = candidate.quadrilateral,
            )
            if (region == null) {
                cropFailures++
                continue
            }

            val result = recognizer.recognize(
                region = region,
                sessions = resources.sessions,
                dictionary = resources.mainDictionary,
                quickDictionary = resources.quickDictionary,
                quickConfidenceThreshold = resources.quickConfidenceThreshold,
            )
            if (result.text.isBlank()) continue

            recognized += DetectedText(
                text = result.text,
                confidence = result.confidence,
                quadrilateral = candidate.quadrilateral,
                region = region,
            )
        }

        return PageResult(
            detector = detection,
            texts = recognized,
            rejectedContours = rejectedContours,
            cropFailures = cropFailures,
        )
    }
}
