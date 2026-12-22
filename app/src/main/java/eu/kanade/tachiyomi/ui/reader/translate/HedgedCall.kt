package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Runs a network call and, when it is slow or fails for a connection reason, starts one second attempt
 * next to it. The first success wins and the other attempt is cancelled. A request on a stalled mobile
 * connection then costs about a second more instead of waiting for the socket timeout.
 *
 * The delay before the second attempt follows the recent answer time (2.5 times the average, within
 * [minDelayMs]..[maxDelayMs]), so a fast engine is rarely asked twice. Errors the server answered on purpose
 * (rate limit, bad reply) are not repeated: [retryable] decides.
 */
internal class HedgedCall(
    private val initialDelayMs: Long = 2_500L,
    private val minDelayMs: Long = 1_200L,
    private val maxDelayMs: Long = 6_000L,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    @Volatile
    private var averageMs = 0.0

    fun hedgeDelayMs(): Long {
        val average = averageMs
        return if (average <= 0.0) initialDelayMs else (average * 2.5).toLong().coerceIn(minDelayMs, maxDelayMs)
    }

    private fun record(elapsedMs: Long) {
        val average = averageMs
        averageMs = if (average <= 0.0) elapsedMs.toDouble() else average * 0.8 + elapsedMs * 0.2
    }

    suspend fun <T> run(
        retryable: (Throwable) -> Boolean = { it is IOException || it.cause is IOException },
        block: suspend () -> T,
    ): T = coroutineScope { race(retryable, block) }

    private suspend fun <T> CoroutineScope.race(
        retryable: (Throwable) -> Boolean,
        block: suspend () -> T,
    ): T {
        val outcomes = Channel<Result<T>>(Channel.UNLIMITED)
        val attempts = ArrayList<Job>(2)
        fun start() {
            attempts += launch {
                val outcome = try {
                    Result.success(block())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Result.failure(e)
                }
                outcomes.trySend(outcome)
            }
        }

        val startedAt = now()
        val hedgeAt = startedAt + hedgeDelayMs()
        start()
        var finished = 0
        var firstError: Throwable? = null
        while (true) {
            val outcome = if (attempts.size < 2) {
                withTimeoutOrNull((hedgeAt - now()).coerceAtLeast(0L)) { outcomes.receive() }
            } else {
                outcomes.receive()
            }
            if (outcome == null) {
                start() // slow: ask again beside the first attempt
                continue
            }
            finished++
            if (outcome.isSuccess) {
                record(now() - startedAt)
                attempts.forEach { it.cancel() }
                return outcome.getOrThrow()
            }
            val failure = outcome.exceptionOrNull() ?: IllegalStateException("attempt ended without a result")
            val earlier = firstError ?: failure
            firstError = earlier
            if (!retryable(failure)) {
                attempts.forEach { it.cancel() }
                throw failure
            }
            if (finished == attempts.size) {
                if (attempts.size < 2) start() else throw earlier
            }
        }
    }
}
// KMK <--
