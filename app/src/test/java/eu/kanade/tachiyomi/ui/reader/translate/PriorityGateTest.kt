package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test

class PriorityGateTest {

    @Test
    fun aHolderKeepsThePermitWhenTheWaiterIsNotNearer() = runBlocking {
        val gate = PriorityGate()
        gate.acquire { 0 }
        val farther = async { gate.acquire { 3 }.let { true } }
        delay(50)
        gate.yieldToNearer({ 0 }) {}
        farther.isCompleted shouldBe false
        gate.release()
        farther.await() shouldBe true
        gate.release()
    }

    @Test
    fun aHolderYieldsToANearerWaiterAndGetsThePermitBack() = runBlocking {
        val gate = PriorityGate()
        val order = mutableListOf<String>()
        gate.acquire { 5 }
        val nearer = launch {
            gate.acquire { 0 }
            order += "nearer"
            gate.release()
        }
        delay(50)
        gate.yieldToNearer({ 5 }) {}
        order += "holder"
        gate.release()
        nearer.join()
        order shouldBe listOf("nearer", "holder")
    }

    @Test
    fun aHolderCancelledWhileWaitingForItsPermitIsToldItLostIt() = runBlocking {
        val gate = PriorityGate()
        var lost = false
        val release = CompletableDeferred<Unit>()
        gate.acquire { 5 }
        val nearer = launch {
            gate.acquire { 0 }
            release.await()
            gate.release()
        }
        delay(50)
        val holder = launch { gate.yieldToNearer({ 5 }) { lost = true } }
        yield()
        delay(50)
        holder.cancel()
        holder.join()
        lost shouldBe true
        release.complete(Unit)
        nearer.join()
        // The permit is free again for the next page.
        gate.acquire { 1 }
        gate.release()
    }
}
// KMK <--
