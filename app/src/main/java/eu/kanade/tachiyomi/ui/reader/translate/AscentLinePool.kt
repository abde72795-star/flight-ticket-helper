package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ascent reads a page's lines side by side on a fixed pool of two to six threads, each recogniser run on one
 * thread (b2k). Its thread count comes from the processor layout; here it is the cores faster than the slowest.
 */
internal object AscentLinePool {
    private val pool by lazy {
        val number = AtomicInteger()
        Executors.newFixedThreadPool(threadCount(frequencies(), Runtime.getRuntime().availableProcessors())) { task ->
            Thread(task, "ocr-line-${number.incrementAndGet()}").apply { isDaemon = true }
        }
    }

    fun threadCount(maxFrequencies: List<Long>, processors: Int): Int {
        val slowest = maxFrequencies.minOrNull()
        val fast = maxFrequencies.count { it != slowest }
        return (if (fast > 0) fast else processors).coerceIn(2, 6)
    }

    /**
     * [read] for every item, results in the items' order. Returns or throws only when no read is still
     * running, so the caller may close what the reads used. A failed read is thrown as it was.
     */
    fun <T, R> map(items: List<T>, read: (T) -> R): List<R> {
        if (items.size < 2) return items.map(read)
        val done = pool.invokeAll(items.map { item -> Callable { read(item) } })
        return done.map {
            try {
                it.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
    }

    private fun frequencies(): List<Long> =
        (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { core ->
            runCatching {
                File("/sys/devices/system/cpu/cpu$core/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            }.getOrNull()
        }
}
// KMK <--
