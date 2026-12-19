package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/** Timing of one page, for the log and the diagnostics report. Times are from the start of the page. */
internal class PageMetrics(private val now: () -> Long) {
    private val started = now()
    private var firstTranslation = -1L
    private var firstDraw = -1L
    private var requests = 0
    private var redraws = 0
    private var readDone = -1L
    private var firstSlice = -1L
    private var slices = 0
    private val sliceTimes = ArrayList<Long>()
    private var handovers = 0
    private var handoverWait = 0L

    private val rejections = ArrayList<String>()

    private val marks = LinkedHashMap<String, Long>()

    private companion object {
        const val MAX_SLICE_TIMES = 40
    }

    /** Milliseconds from the start of the page to a named step (the OCR queue, decoding), for finding where time goes. */
    fun mark(name: String) {
        marks.getOrPut(name) { now() - started }
    }

    /** OCR of the whole page has finished. */
    fun read() {
        readDone = now() - started
    }

    fun sliceCompleted() {
        slices++
        if (firstSlice < 0) firstSlice = now() - started
        if (sliceTimes.size < MAX_SLICE_TIMES) sliceTimes += now() - started
    }

    /** The page gave its turn to a nearer page at an OCR yield point and waited [waitedMs] to get it back. */
    fun handedOver(waitedMs: Long) {
        handovers++
        handoverWait += waitedMs
    }

    /** A block left untranslated by the quality gate, with its source text and the gate's reason. */
    fun rejected(source: String, translated: String, reason: String) {
        if (rejections.size < MAX_SLICE_TIMES) {
            rejections += "\"${source.take(40).replace('\n', ' ')}\" -> \"${translated.take(40).replace('\n', ' ')}\" ($reason)"
        }
    }

    fun request() {
        mark("first_request")
        requests++
    }

    fun translated() {
        if (firstTranslation < 0) firstTranslation = now() - started
    }

    /** A partial image was handed to the reader. */
    fun drawn() {
        if (firstDraw < 0) firstDraw = now() - started
        redraws++
    }

    fun report(translated: Int, total: Int, usedMemoryMb: Long, nativeMemoryMb: Long): String =
        "== TIMING ==\n" + marks.entries.joinToString("") { "${it.key}_at_ms=${it.value} " } + "ocr_first_slice_ms=$firstSlice ocr_slices=$slices ocr_done_ms=$readDone first_translation_ms=$firstTranslation " +
            "slice_done_at_ms=${sliceTimes.joinToString(",", "[", "]")} handovers=$handovers handover_wait_ms=$handoverWait " +
            "first_batch_drawn_ms=$firstDraw " +
            "page_done_ms=${now() - started} requests=$requests partial_redraws=$redraws " +
            "translated=$translated/$total heap_mb=$usedMemoryMb native_mb=$nativeMemoryMb" +
            (if (rejections.isEmpty()) "" else "\nrejected_by_gate:\n" + rejections.joinToString("\n") { "  $it" })
}
// KMK <--
