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

    // KMK -->
    @Test
    fun aReservedPermitLetsTheVisiblePageSkipBackgroundWork() = runBlocking {
        val gate = PriorityGate(permits = 2, urgentUpTo = 0)
        gate.acquire { 3 } // a background page is translating
        val second = async { gate.acquire { 4 }.let { true } }
        delay(50)
        second.isCompleted shouldBe false // a second background page may not take the reserved permit
        gate.acquire { 0 } // the visible page goes straight in
        gate.release()
        delay(50)
        second.isCompleted shouldBe false
        gate.release() // the first background page is done: the queued one continues
        second.await() shouldBe true
        gate.release()
    }

    @Test
    fun withoutAnUrgentLimitPermitsAreSharedByEveryone() = runBlocking {
        val gate = PriorityGate(permits = 2)
        gate.acquire { 3 }
        gate.acquire { 4 }
        val third = async { gate.acquire { 0 }.let { true } }
        delay(50)
        third.isCompleted shouldBe false
        gate.release()
        third.await() shouldBe true
        gate.release()
        gate.release()
    }

    @Test
    fun theNearestEligibleWaiterGetsAFreedPermit() = runBlocking {
        val gate = PriorityGate(permits = 2, urgentUpTo = 0)
        val order = mutableListOf<String>()
        gate.acquire { 3 }
        val far = launch { gate.acquire { 9 }; order += "far"; gate.release() }
        val near = launch { gate.acquire { 2 }; order += "near"; gate.release() }
        delay(50)
        gate.release()
        far.join()
        near.join()
        order shouldBe listOf("near", "far")
    }

    @Test
    fun theWarmUpWaitsBehindThePageOnScreen() = runBlocking {
        val gate = PriorityGate()
        val order = mutableListOf<String>()
        gate.acquire { 1 }
        val warm = launch { gate.acquire { Int.MAX_VALUE }; order += "warm"; gate.release() }
        delay(50)
        val page = launch { gate.acquire { 0 }; order += "page"; gate.release() }
        delay(50)
        gate.release()
        warm.join()
        page.join()
        order shouldBe listOf("page", "warm")
    }
    // KMK <--
}
// KMK <--
