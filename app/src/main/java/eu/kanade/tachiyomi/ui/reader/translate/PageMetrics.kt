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
    private val exchanges = ArrayList<String>()
    private val eraserNotes = LinkedHashMap<String, String>()
    private val layoutNotes = LinkedHashMap<Int, String>()

    private val marks = LinkedHashMap<String, Long>()
    private val notes = LinkedHashMap<String, String>() // KMK

    private companion object {
        const val MAX_SLICE_TIMES = 40
        const val MAX_NOTES = 60
    }

    /** Milliseconds from the start of the page to a named step (the OCR queue, decoding), for finding where time goes. */
    fun mark(name: String) {
        marks.getOrPut(name) { now() - started }
    }

    /** A named fact of the page (blocks the early translation covered, time per OCR script); the first one wins. */
    fun note(name: String, value: Any) {
        notes.getOrPut(name) { value.toString() }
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

    /** What one translation request carried and what the model answered, to tell OCR faults from translator faults. */
    fun exchange(
        batch: Int,
        sent: List<String>,
        received: List<String>,
        withImage: Boolean,
        context: List<String>,
        engine: String = "", // KMK
        elapsedMs: Long = -1L, // KMK
    ) {
        if (exchanges.size >= MAX_SLICE_TIMES) return
        fun one(text: String) = text.take(60).replace('\n', ' ')
        exchanges += "batch=$batch image=$withImage context=${context.size}" +
            (if (engine.isNotBlank()) " engine=$engine" else "") + // KMK
            (if (elapsedMs >= 0L) " ms=$elapsedMs" else "") + // KMK
            context.take(3).joinToString("") { "\n    ctx: ${one(it)}" } +
            sent.indices.joinToString("") { "\n    $it: ${one(sent[it])}  =>  ${one(received.getOrNull(it).orEmpty())}" }
    }

    // KMK -->
    /** A second request for lines the first answer did not translate: it goes to another provider and costs time. */
    fun qualityRetry(engine: String, elapsedMs: Long, texts: Int) {
        if (exchanges.size < MAX_SLICE_TIMES) exchanges += "quality_retry engine=$engine ms=$elapsedMs texts=$texts"
    }
    // KMK <--

    private val finals = ArrayList<String>()

    /** What each block of the finished page says and what was drawn for it, to tell a request fault from a cache or mapping fault. */
    fun finalBlocks(lines: List<String>) {
        finals.clear()
        finals += lines.take(MAX_NOTES)
    }

    /** The last thing the eraser did at one place (erased, or why it skipped), keyed by the place. */
    fun eraser(note: String) {
        if (eraserNotes.size < MAX_NOTES) eraserNotes[note.substringBefore(' ')] = note
    }

    /** Where one block's translation was placed and at what size; the latest draw of each block wins. */
    fun layout(order: Int, note: String) {
        if (layoutNotes.size < MAX_NOTES || order in layoutNotes) layoutNotes[order] = note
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
        "== TIMING ==\n" + marks.entries.joinToString("") { "${it.key}_at_ms=${it.value} " } +
            notes.entries.joinToString("") { "${it.key}=${it.value} " } +
            "ocr_first_slice_ms=$firstSlice ocr_slices=$slices ocr_done_ms=$readDone first_translation_ms=$firstTranslation " +
            "slice_done_at_ms=${sliceTimes.joinToString(",", "[", "]")} handovers=$handovers handover_wait_ms=$handoverWait " +
            "first_batch_drawn_ms=$firstDraw " +
            "page_done_ms=${now() - started} requests=$requests partial_redraws=$redraws " +
            "translated=$translated/$total heap_mb=$usedMemoryMb native_mb=$nativeMemoryMb" +
            (if (exchanges.isEmpty()) "" else "\nsent_received:\n" + exchanges.joinToString("\n") { "  $it" }) +
            (if (finals.isEmpty()) "" else "\nfinal_blocks:\n" + finals.joinToString("\n") { "  $it" }) +
            (if (eraserNotes.isEmpty()) "" else "\neraser:\n" + eraserNotes.values.joinToString("\n") { "  $it" }) +
            (if (layoutNotes.isEmpty()) "" else "\nlayout:\n" + layoutNotes.values.joinToString("\n") { "  $it" }) +
            (if (rejections.isEmpty()) "" else "\nrejected_by_gate:\n" + rejections.joinToString("\n") { "  $it" })
}
// KMK <--
