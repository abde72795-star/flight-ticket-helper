package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test

class KeyedMutexTest {

    @Test
    fun sameKeyNeverRunsTwoActionsAtOnce() = runBlocking {
        val locks = KeyedMutex<String>()
        var active = 0
        var maximumActive = 0
        coroutineScope {
            repeat(20) {
                launch {
                    locks.withLock("same-page") {
                        active++
                        maximumActive = maxOf(maximumActive, active)
                        delay(2)
                        active--
                    }
                }
            }
        }
        maximumActive shouldBe 1
        locks.trackedKeyCount() shouldBe 0
    }

    @Test
    fun twoRequestsForOnePageDoTheWorkOnce() = runBlocking {
        val locks = KeyedMutex<String>()
        val cache = HashMap<String, String>()
        var work = 0
        coroutineScope {
            repeat(2) {
                launch {
                    locks.withLock("page") {
                        cache.getOrPut("page") {
                            delay(5)
                            "result-${++work}"
                        }
                    }
                }
            }
        }
        work shouldBe 1
        cache["page"] shouldBe "result-1"
    }

    @Test
    fun aCancelledWaiterLeavesNoEntryBehind() = runBlocking {
        val locks = KeyedMutex<String>()
        val release = CompletableDeferred<Unit>()
        val holder = launch { locks.withLock("page") { release.await() } }
        yield()
        val waiter = launch { locks.withLock("page") { error("must never run") } }
        yield()
        waiter.cancelAndJoin()
        locks.trackedKeyCount() shouldBe 1
        release.complete(Unit)
        holder.join()
        locks.trackedKeyCount() shouldBe 0
    }
}
// KMK <--
