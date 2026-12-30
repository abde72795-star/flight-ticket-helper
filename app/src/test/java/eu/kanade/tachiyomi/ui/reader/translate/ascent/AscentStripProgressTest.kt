package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class AscentStripProgressTest {

    @Test
    fun \`ahead task uses the sentinel position and does not invalidate the page\`() {
        val stored = mutableListOf<String>()
        val stale = mutableListOf<String>()
        val progress = AscentStripProgress(
            ahead = true,
            onScreen = { floatArrayOf(0.6f, 1f) },
            isActive = { true },
            next = AtomicReference(0f),
            howFar = { 2 },
            turns = AscentTurns(),
            pageId = { "page-7" },
            storePartial = { key, _ -> stored += key },
            onPageStale = { stale += it },
        )

        progress.readingAt() shouldBe -2f
        progress.soFar("strip-key", byteArrayOf(1))
        stored shouldBe listOf("strip-key")
        stale shouldBe emptyList()
    }

    @Test
    fun \`visible task stores progress and marks the owning page stale\`() {
        val next = AtomicReference(0f)
        val stored = mutableListOf<String>()
        val stale = mutableListOf<String>()
        val progress = AscentStripProgress(
            ahead = false,
            onScreen = { floatArrayOf(0.4f, 1f) },
            isActive = { true },
            next = next,
            howFar = { 3 },
            turns = AscentTurns(),
            pageId = { "page-3" },
            storePartial = { key, _ -> stored += key },
            onPageStale = { stale += it },
        )

        progress.readingAt() shouldBe 0.4f
        progress.wanted(0.7f) shouldBe true
        next.get() shouldBe 0.7f
        progress.soFar("partial-3", byteArrayOf(3))
        stored shouldBe listOf("partial-3")
        stale shouldBe listOf("page-3")
        progress.gaveWay() shouldBe false
    }

    @Test
    fun \`inactive progress is rejected without updating the next position\`() {
        val next = AtomicReference(0.2f)
        val progress = AscentStripProgress(
            ahead = false,
            onScreen = null,
            isActive = { false },
            next = next,
            howFar = { 2 },
            turns = AscentTurns(),
            pageId = { "page" },
            storePartial = { _, _ -> },
            onPageStale = {},
        )

        progress.wanted(0.8f) shouldBe false
        next.get() shouldBe 0.2f
        progress.readingAt() shouldBe 0f
    }

    @Test
    fun \`progress gives way when a nearer reader is waiting\`() {
        val turns = AscentTurns()
        val executor = Executors.newSingleThreadExecutor()
        val queued = CountDownLatch(1)
        try {
            turns.enter(far = { 0 }) shouldBe true
            val near = executor.submit<Boolean> {
                val acquired = turns.enter(
                    far = { 1 },
                    isActive = {
                        queued.countDown()
                        true
                    },
                    nearerMayAsk = { false },
                )
                if (acquired) turns.leave()
                acquired
            }
            queued.await(1, TimeUnit.SECONDS) shouldBe true

            val next = AtomicReference(0f)
            val progress = AscentStripProgress(
                ahead = false,
                onScreen = null,
                isActive = { true },
                next = next,
                howFar = { 10 },
                turns = turns,
                pageId = { "page" },
                storePartial = { _, _ -> },
                onPageStale = {},
            )

            progress.wanted(0.9f) shouldBe false
            progress.gaveWay() shouldBe true
            next.get() shouldBe 0.9f

            turns.leave()
            near.get(2, TimeUnit.SECONDS) shouldBe true
        } finally {
            executor.shutdownNow()
        }
    }
}
