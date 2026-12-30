package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Color
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentGbcMaskOpsTest {

    @Test
    fun testCollectSampleHonorsImageBoundsAndOptionalFilter() {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
            setPixel(0, 0, Color.RED)
            setPixel(1, 0, Color.GREEN)
        }
        val samples = mutableListOf<Int>()

        AscentGbcMaskOps.collectSample(bitmap, 0, 0, samples)
        AscentGbcMaskOps.collectSample(bitmap, 1, 0, samples) { x, _ -> x == 0 }
        AscentGbcMaskOps.collectSample(bitmap, -1, 0, samples)
        AscentGbcMaskOps.collectSample(bitmap, 2, 0, samples)

        samples shouldBe listOf(Color.RED)
        bitmap.recycle()
    }

    @Test
    fun testColorClusteringUsesManhattanThresholdAndStableMostCommonOrder() {
        val red = Color.rgb(100, 10, 10)
        val nearRed = Color.rgb(110, 10, 10)
        val blue = Color.rgb(10, 10, 100)
        val clusters = AscentGbcMaskOps.clusterColors(
            samples = listOf(red, nearRed, blue, blue, blue),
            maximumDistance = 40,
        )

        clusters shouldHaveSize 2
        clusters[0] shouldBe AscentGbcMaskOps.ColorCluster(blue, 3)
        clusters[1] shouldBe AscentGbcMaskOps.ColorCluster(
            Color.rgb(105, 10, 10),
            2,
        )
    }

    @Test
    fun testDilationExpandsInBothAxesThenClipsToAllowedMask() {
        val seeds = BooleanArray(25).apply { this[12] = true }
        val allowed = BooleanArray(25) { true }.apply { this[7] = false }
        val result = AscentGbcMaskOps.dilateWithinMask(
            seeds = seeds,
            allowed = allowed,
            width = 5,
            height = 5,
            radius = 1,
        )

        result.count { it } shouldBe 8
        result[12] shouldBe true
        result[7] shouldBe false
        result[11] shouldBe true
        result[13] shouldBe true
        result[17] shouldBe true
    }

    @Test
    fun testDilationRadiusZeroReturnsOnlySeedPixelsInsideMask() {
        val seeds = booleanArrayOf(true, false, true, true)
        val allowed = booleanArrayOf(true, true, false, true)
        AscentGbcMaskOps.dilateWithinMask(seeds, allowed, 2, 2, 0).toList() shouldBe
            listOf(true, false, false, true)
    }

    @Test
    fun testRgbDistanceIgnoresAlphaAndSumsChannelDifferences() {
        AscentGbcMaskOps.rgbDistance(
            Color.argb(255, 100, 120, 140),
            Color.argb(0, 90, 150, 140),
        ) shouldBe 40
    }

    @Test
    fun testEnqueueMarksOnceAndRespectsBlockedPixels() {
        val visited = BooleanArray(4)
        val blocked = booleanArrayOf(false, true, false, false)
        val queue = IntArray(4)

        var tail = AscentGbcMaskOps.enqueueIfAvailable(visited, blocked, queue, 0, 0)
        tail = AscentGbcMaskOps.enqueueIfAvailable(visited, blocked, queue, tail, 0)
        tail = AscentGbcMaskOps.enqueueIfAvailable(visited, blocked, queue, tail, 1)
        tail = AscentGbcMaskOps.enqueueIfAvailable(visited, blocked, queue, tail, 2)

        tail shouldBe 2
        queue.take(tail) shouldBe listOf(0, 2)
        visited.toList() shouldBe listOf(true, false, true, false)
    }
}
