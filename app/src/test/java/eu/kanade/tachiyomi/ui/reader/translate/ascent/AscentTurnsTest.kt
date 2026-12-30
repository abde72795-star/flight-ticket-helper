package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AscentTurnsTest {

    @Test
    fun \`nearest waiting reader acquires before farther lookahead work\`() {
        val turns = AscentTurns()
        val executor = Executors.newFixedThreadPool(2)
        val order = ConcurrentLinkedQueue<String>()
        try {
            val fartherStarted = CountDownLatch(1)
            val farther = executor.submit<Boolean> {
                val entered = turns.enter(
                    far = { 10 },
                    isActive = { true },
                    nearerMayAsk = {
                        fartherStarted.countDown()
                        true
                    },
                )
                if (entered) {
                    order.add("far")
                    turns.leave()
                }
                entered
            }

            fartherStarted.await(1, TimeUnit.SECONDS) shouldBe true
            turns.nearerWaits(11) shouldBe true

            val nearer = executor.submit<Boolean> {
                val entered = turns.enter(
                    far = { 1 },
                    isActive = { true },
                    nearerMayAsk = { false },
                )
                if (entered) {
                    order.add("near")
                    turns.leave()
                }
                entered
            }

            nearer.get(2, TimeUnit.SECONDS) shouldBe true
            farther.get(2, TimeUnit.SECONDS) shouldBe true
            order.toList() shouldBe listOf("near", "far")
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun \`inactive waiter leaves the queue without acquiring the turn\`() {
        val turns = AscentTurns()
        turns.enter(far = { 5 }, isActive = { false }, nearerMayAsk = { false }) shouldBe false
        turns.nearerWaits(100) shouldBe false
    }

    @Test
    fun \`leave releases the turn for another reader\`() {
        val turns = AscentTurns()
        turns.enter(far = { 0 }) shouldBe true
        turns.leave()
        turns.enter(far = { 0 }) shouldBe true
        turns.leave()
    }
}
