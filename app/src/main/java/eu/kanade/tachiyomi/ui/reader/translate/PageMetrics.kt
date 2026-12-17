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

    private val marks = LinkedHashMap<String, Long>()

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
            "first_batch_drawn_ms=$firstDraw " +
            "page_done_ms=${now() - started} requests=$requests partial_redraws=$redraws " +
            "translated=$translated/$total heap_mb=$usedMemoryMb native_mb=$nativeMemoryMb"
}
// KMK <--
