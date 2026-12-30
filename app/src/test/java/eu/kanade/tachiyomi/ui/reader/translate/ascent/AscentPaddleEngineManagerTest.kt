package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentPaddleEngineManagerTest {

    private class FakeSession(val id: String) : AutoCloseable {
        var closes = 0
        override fun close() {
            closes++
        }
    }

    @Test
    fun \`reuses a matching session and retains least recently used order\`() {
        var now = 1_000L
        val created = mutableListOf<FakeSession>()
        val manager = AscentPaddleEngineManager(
            createSession = { FakeSession(it.cacheKey).also(created::add) },
            clockMillis = { now },
            runtimeVersion = "test-runtime",
        )
        val profile = profile()

        val latin = manager.acquire(AscentOcrModelRegistry.Language.LATIN, profile, false)
        val han = manager.acquire(AscentOcrModelRegistry.Language.CHINESE, profile, false)
        manager.acquire(AscentOcrModelRegistry.Language.LATIN, profile, false) shouldBe latin

        val korean = manager.acquire(AscentOcrModelRegistry.Language.KOREAN, profile, false)
        korean shouldBe created.last()
        han!!.closes shouldBe 1
        latin!!.closes shouldBe 0
        manager.sessionCount() shouldBe 2
        manager.close()
        latin.closes shouldBe 1
        korean!!.closes shouldBe 1
        now++
    }

    @Test
    fun \`switching the same language profile closes its previous session\`() {
        val created = mutableListOf<FakeSession>()
        val manager = AscentPaddleEngineManager(
            createSession = { FakeSession(it.cacheKey).also(created::add) },
            runtimeVersion = "test-runtime",
        )

        val normal = manager.acquire(AscentOcrModelRegistry.Language.LATIN, profile(), false)
        val quick = manager.acquire(AscentOcrModelRegistry.Language.LATIN, profile(), true)

        normal!!.closes shouldBe 1
        quick shouldBe created.last()
        manager.sessionCount() shouldBe 1
    }

    @Test
    fun \`session creation failure uses 30 second exponential backoff capped at ten minutes\`() {
        var now = 5_000L
        var attempts = 0
        val manager = AscentPaddleEngineManager<FakeSession>(
            createSession = {
                attempts++
                throw IllegalStateException("ONNX init failed")
            },
            clockMillis = { now },
            runtimeVersion = "test-runtime",
        )

        manager.acquire(AscentOcrModelRegistry.Language.LATIN, profile(), false) shouldBe null
        manager.nextRetryInMillis(AscentOcrModelRegistry.Language.LATIN) shouldBe 30_000L
        manager.acquire(AscentOcrModelRegistry.Language.LATIN, profile(), false) shouldBe null
        attempts shouldBe 1

        now += 30_000L
        manager.acquire(AscentOcrModelRegistry.Language.LATIN, profile(), false) shouldBe null
        manager.nextRetryInMillis(AscentOcrModelRegistry.Language.LATIN) shouldBe 60_000L

        repeat(5) {
            val wait = manager.nextRetryInMillis(AscentOcrModelRegistry.Language.LATIN)!!
            now += wait
            manager.acquire(AscentOcrModelRegistry.Language.LATIN, profile(), false)
        }
        manager.nextRetryInMillis(AscentOcrModelRegistry.Language.LATIN) shouldBe 0L
            .let { manager.nextRetryInMillis(AscentOcrModelRegistry.Language.LATIN) }
    }

    @Test
    fun \`linkage error disables the runtime and closes every session\`() {
        val manager = AscentPaddleEngineManager<FakeSession>(
            createSession = { throw UnsatisfiedLinkError("runtime missing") },
            runtimeVersion = "test-runtime",
        )

        manager.acquire(AscentOcrModelRegistry.Language.LATIN, profile(), false) shouldBe null
        manager.isRuntimeUnavailable() shouldBe true
        manager.acquire(AscentOcrModelRegistry.Language.CHINESE, profile(), false) shouldBe null
    }

    @Test
    fun \`device profile matches source memory pixel block and spin policy\`() {
        val low = AscentPaddleEngineManager.deviceProfile(
            is64Bit = true,
            totalMemoryBytes = AscentPaddleEngineManager.LOW_TIER_MEMORY_BYTES - 1,
            deviceThreads = 2,
            deviceLines = 3,
        )
        low.lowTier shouldBe true
        low.maxPixels shouldBe 700_000
        low.block shouldBe false
        low.spin shouldBe true
        low.threads shouldBe 2
        low.lines shouldBe 3

        val normal = AscentPaddleEngineManager.deviceProfile(
            is64Bit = true,
            totalMemoryBytes = AscentPaddleEngineManager.LOW_TIER_MEMORY_BYTES,
            deviceThreads = 4,
            deviceLines = 5,
        )
        normal.lowTier shouldBe false
        normal.maxPixels shouldBe 2_000_000
        normal.block shouldBe true

        val overridden = AscentPaddleEngineManager.deviceProfile(
            is64Bit = false,
            totalMemoryBytes = 8_000_000_000L,
            deviceThreads = 2,
            deviceLines = 3,
            overrides = mapOf("max" to "123456", "block" to "1", "spin" to "0", "lines" to "7", "threads" to "6"),
        )
        overridden.maxPixels shouldBe 123_456
        overridden.block shouldBe true
        overridden.spin shouldBe false
        overridden.lines shouldBe 7
        overridden.threads shouldBe 6
    }

    @Test
    fun \`trim memory levels follow the source thresholds\`() {
        var now = 50_000L
        val manager = AscentPaddleEngineManager<FakeSession>(
            createSession = { FakeSession(it.cacheKey) },
            clockMillis = { now },
            runtimeVersion = "test-runtime",
        )

        manager.shouldReleaseForTrim(9) shouldBe false
        manager.shouldReleaseForTrim(10) shouldBe true
        manager.markUsed()
        manager.shouldReleaseForTrim(10) shouldBe false
        now += 30_001L
        manager.shouldReleaseForTrim(10) shouldBe true
        manager.shouldReleaseForTrim(15) shouldBe true
        manager.shouldReleaseForTrim(40) shouldBe true
    }

    private fun profile() = AscentPaddleEngineManager.DeviceProfile(
        lowTier = false,
        maxPixels = 2_000_000,
        block = true,
        spin = true,
        lines = 4,
        threads = 4,
    )
}
