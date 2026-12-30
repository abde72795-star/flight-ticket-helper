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

    private val keyFactory: (String, String, String) -> String =
        { model, quickSuffix, options -> "$model$quickSuffix|$options" }

    private fun manager(
        createSession: (AscentPaddleEngineManager.SessionRequest) -> FakeSession,
        clock: () -> Long = { System.nanoTime() / 1_000_000L },
    ) = AscentPaddleEngineManager(
        createSession = createSession,
        quickEligible = { it == AscentOcrModelRegistry.Language.LATIN },
        cacheKeyFactory = keyFactory,
        runtimeOptions = "threads=4,quick=1",
        clockMillis = clock,
    )

    @Test
    fun testDefaultCacheKeyUsesSourceConcatenation() {
        val manager = AscentPaddleEngineManager(
            createSession = { FakeSession(it.cacheKey) },
            quickEligible = { false },
            runtimeOptions = "raw-options",
            clockMillis = { 0L },
        )
        val session = manager.acquire(
            AscentOcrModelRegistry.Language.LATIN,
            profile(),
            dictionaryEntries = listOf("a"),
            quickModeEnabled = false,
        )

        session?.id shouldBe "latin.onnx+quickraw-options"
        manager.close()
    }

    @Test
    fun testReusesAMatchingSessionAndRetainsLeastRecentlyUsedOrder() {
        val created = mutableListOf<FakeSession>()
        val manager = manager(
            createSession = { FakeSession(it.cacheKey).also(created::add) },
        )
        val profile = profile()

        val latin = manager.acquire(
            AscentOcrModelRegistry.Language.LATIN,
            profile,
            dictionaryEntries = listOf("a", "b"),
            quickModeEnabled = false,
        )
        val han = manager.acquire(
            AscentOcrModelRegistry.Language.CHINESE,
            profile,
            dictionaryEntries = listOf("汉"),
            quickModeEnabled = false,
        )
        manager.acquire(
            AscentOcrModelRegistry.Language.LATIN,
            profile,
            dictionaryEntries = listOf("a", "b"),
            quickModeEnabled = false,
        ) shouldBe latin

        val korean = manager.acquire(
            AscentOcrModelRegistry.Language.KOREAN,
            profile,
            dictionaryEntries = listOf("한"),
            quickModeEnabled = false,
        )
        korean shouldBe created.last()
        han!!.closes shouldBe 1
        latin!!.closes shouldBe 0
        manager.sessionCount() shouldBe 2
        manager.close()
        latin.closes shouldBe 1
        korean!!.closes shouldBe 1
    }

    @Test
    fun testQuickRecognizerIsAttachedOnlyWhenEligibilityAndBothAssetsHold() {
        val created = mutableListOf<AscentPaddleEngineManager.SessionRequest>()
        val manager = manager(
            createSession = { created += it; FakeSession(it.cacheKey) },
        )
        val quickAssets = AscentPaddleEngineManager.QuickRecognizerAssets(
            model = AscentOcrModelRegistry.quick.model,
            dictionaryEntries = listOf("a", "b"),
        )
        val latin = AscentOcrModelRegistry.Language.LATIN
        val han = AscentOcrModelRegistry.Language.CHINESE

        manager.acquire(
            latin,
            profile(),
            dictionaryEntries = listOf("a", "b"),
            quickModeEnabled = true,
            quickAssets = quickAssets,
        )
        created.last().quickRecognizer shouldBe quickAssets
        created.last().cacheKey.endsWith("+quick|threads=4,quick=1") shouldBe false

        manager.acquire(
            latin,
            profile(),
            dictionaryEntries = listOf("a", "b"),
            quickModeEnabled = true,
            quickAssets = null,
        )
        created.last().quickRecognizer shouldBe null
        created.last().cacheKey.endsWith("+quick|threads=4,quick=1") shouldBe true

        manager.acquire(
            han,
            profile(),
            dictionaryEntries = listOf("汉"),
            quickModeEnabled = true,
            quickAssets = quickAssets,
        )
        created.last().quickRecognizer shouldBe null
        created.last().cacheKey.endsWith("+quick|threads=4,quick=1") shouldBe true
    }

    @Test
    fun testSessionCreationFailureUses30SecondExponentialBackoffCappedAtTenMinutes() {
        var now = 5_000L
        var attempts = 0
        val manager = manager(
            createSession = {
                attempts++
                throw IllegalStateException("ONNX init failed")
            },
            clock = { now },
        )

        manager.acquire(
            AscentOcrModelRegistry.Language.LATIN,
            profile(),
            dictionaryEntries = listOf("a"),
            quickModeEnabled = false,
        ) shouldBe null
        manager.nextRetryInMillis(AscentOcrModelRegistry.Language.LATIN) shouldBe 30_000L
        manager.acquire(
            AscentOcrModelRegistry.Language.LATIN,
            profile(),
            dictionaryEntries = listOf("a"),
            quickModeEnabled = false,
        ) shouldBe null
        attempts shouldBe 1

        now += 30_000L
        manager.acquire(
            AscentOcrModelRegistry.Language.LATIN,
            profile(),
            dictionaryEntries = listOf("a"),
            quickModeEnabled = false,
        ) shouldBe null
        manager.nextRetryInMillis(AscentOcrModelRegistry.Language.LATIN) shouldBe 60_000L

        repeat(5) {
            val wait = manager.nextRetryInMillis(AscentOcrModelRegistry.Language.LATIN)!!
            now += wait
            manager.acquire(
                AscentOcrModelRegistry.Language.LATIN,
                profile(),
                dictionaryEntries = listOf("a"),
                quickModeEnabled = false,
            )
        }
        manager.nextRetryInMillis(AscentOcrModelRegistry.Language.LATIN) shouldBe 600_000L
    }

    @Test
    fun testLinkageErrorMarksTheRuntimeUnavailableWithoutDisposingCachedSessions() {
        val created = mutableListOf<FakeSession>()
        var fail = false
        val manager = manager(
            createSession = {
                if (fail) throw UnsatisfiedLinkError("runtime missing")
                FakeSession(it.cacheKey).also(created::add)
            },
        )
        val latin = manager.acquire(
            AscentOcrModelRegistry.Language.LATIN,
            profile(),
            dictionaryEntries = listOf("a"),
            quickModeEnabled = false,
        )

        fail = true
        manager.acquire(
            AscentOcrModelRegistry.Language.CHINESE,
            profile(),
            dictionaryEntries = listOf("汉"),
            quickModeEnabled = false,
        ) shouldBe null
        manager.isRuntimeUnavailable() shouldBe true
        manager.sessionCount() shouldBe 1
        latin!!.closes shouldBe 0
    }

    @Test
    fun testDeviceProfileMatchesSourceMemoryPixelBlockAndSpinPolicy() {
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
        normal.threads shouldBe 4

        val overridden = AscentPaddleEngineManager.deviceProfile(
            is64Bit = false,
            totalMemoryBytes = 8_000_000_000L,
            deviceThreads = 2,
            deviceLines = 3,
            overrides = mapOf("max" to "123456", "block" to "1", "spin" to "0", "lines" to "7"),
        )
        overridden.maxPixels shouldBe 123_456
        overridden.block shouldBe true
        overridden.spin shouldBe false
        overridden.lines shouldBe 7
        overridden.threads shouldBe 2
    }

    @Test
    fun testTrimMemoryLevelsFollowTheSourceThresholds() {
        var now = 50_000L
        val manager = manager(
            createSession = { FakeSession(it.cacheKey) },
            clock = { now },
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
