package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class HedgedCallTest {
    private fun call() = HedgedCall(initialDelayMs = 100, minDelayMs = 100, maxDelayMs = 400)

    @Test
    fun aFastCallIsNotRepeated() = runBlocking {
        val attempts = AtomicInteger()
        val result = call().run {
            attempts.incrementAndGet()
            delay(10)
            "ok"
        }
        result shouldBe "ok"
        attempts.get() shouldBe 1
    }

    @Test
    fun aSlowCallIsBeatenByTheSecondAttemptAndTheLoserIsCancelled() = runBlocking {
        val attempts = AtomicInteger()
        val cancelled = AtomicInteger()
        val result = call().run {
            val number = attempts.incrementAndGet()
            try {
                delay(if (number == 1) 5_000 else 20)
                "attempt$number"
            } catch (e: CancellationException) {
                cancelled.incrementAndGet()
                throw e
            }
        }
        delay(50)
        result shouldBe "attempt2"
        cancelled.get() shouldBe 1
    }

    @Test
    fun aConnectionFailureIsRetriedAtOnce() = runBlocking {
        val attempts = AtomicInteger()
        val result = call().run { if (attempts.incrementAndGet() == 1) throw IOException("reset") else "ok" }
        result shouldBe "ok"
    }

    @Test
    fun anAnswerTheServerGaveOnPurposeIsNotRepeated() = runBlocking {
        val attempts = AtomicInteger()
        val error = runCatching {
            call().run<String> {
                attempts.incrementAndGet()
                throw IllegalStateException("limited")
            }
        }.exceptionOrNull()
        (error is IllegalStateException) shouldBe true
        attempts.get() shouldBe 1
    }

    @Test
    fun twoFailedAttemptsReportTheFirstError() = runBlocking {
        val attempts = AtomicInteger()
        val error = runCatching {
            call().run<String> { throw IOException("e${attempts.incrementAndGet()}") }
        }.exceptionOrNull()
        error?.message shouldBe "e1"
        attempts.get() shouldBe 2
    }

    @Test
    fun theDelayFollowsTheAnswerTime() = runBlocking {
        val hedged = call()
        hedged.hedgeDelayMs() shouldBe 100L
        hedged.run { delay(300) }
        hedged.run { delay(300) }
        hedged.hedgeDelayMs() shouldBe 400L
    }
}
// KMK <--
