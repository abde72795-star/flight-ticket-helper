package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * The state of one page, kept apart from reading progress. A page is [COMPLETE] only when every stage it needs
 * is over and no candidate region is left unresolved; finding some texts, or showing a half-drawn image, never
 * completes it.
 */
internal enum class PageProgress {
    /** Reading has not started. */
    OCR_PENDING,

    /** Some regions were read and others are still missing. */
    OCR_PARTIAL,

    /** Doubtful regions are being read again. */
    RECOVERY,

    /** Texts are with the translation provider. */
    TRANSLATING,

    /** Some translations are drawn; the page is not finished. */
    RENDERED_PARTIAL,

    /** Every stage is over. */
    COMPLETE,
    ;

    companion object {
        /**
         * The state of a page from what is known of it.
         *
         * @param started reading began
         * @param candidates regions that look like text
         * @param unresolved candidates that have no acceptable reading yet
         * @param recovering a second reading of doubtful regions is running
         * @param pendingTranslation texts read but not translated yet
         * @param drawn translations already drawn
         * @param renderFailed the last drawing failed
         */
        fun of(
            started: Boolean,
            candidates: Int,
            unresolved: Int,
            recovering: Boolean,
            pendingTranslation: Int,
            drawn: Int,
            renderFailed: Boolean = false,
        ): PageProgress = when {
            !started -> OCR_PENDING
            recovering -> RECOVERY
            unresolved > 0 -> if (candidates > unresolved) OCR_PARTIAL else OCR_PENDING
            pendingTranslation > 0 -> if (drawn > 0) RENDERED_PARTIAL else TRANSLATING
            renderFailed -> RENDERED_PARTIAL
            else -> COMPLETE
        }
    }
}

/**
 * Which page job the reader's toolbar reports. Only the page in front of the reader counts: work on pages read
 * ahead stays silent, and a page that was finished in the background is shown as finished when the reader
 * reaches it, without any scanning.
 *
 * A job belongs to the front when its [Job.priority] is 0. Priorities are read at the moment of asking, so a job
 * started for the next page becomes the front job when the reader turns to it.
 */
internal class FrontPageStatus<S : Any>(
    private val idle: S,
    private val isBusy: (S) -> Boolean,
) {
    class Job<S : Any>(val priority: () -> Int, @Volatile var status: S)

    private val active = ArrayList<Job<S>>()
    private var lastFinished: Job<S>? = null

    @Synchronized
    fun start(priority: () -> Int, status: S): Job<S> = Job(priority, status).also { active += it }

    @Synchronized
    fun update(job: Job<S>, status: S) {
        job.status = status
    }

    @Synchronized
    fun finish(job: Job<S>, status: S = job.status) {
        job.status = status
        active.remove(job)
        lastFinished = job
    }

    /** What the toolbar shows right now. */
    @Synchronized
    fun current(): S {
        val front = active.filter { it.priority() == 0 }
        front.firstOrNull { isBusy(it.status) }?.let { return it.status }
        front.lastOrNull()?.let { return it.status }
        return lastFinished?.takeIf { it.priority() == 0 }?.status ?: idle
    }
}
// KMK <--
