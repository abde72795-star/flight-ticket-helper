package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Color
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

// KMK -->
@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class SurroundColourTest {

    @Test
    fun `ring lies outside the outline and never inside it`() {
        val w = 40
        val h = 40
        val inside = BooleanArray(w * h) { (it % w) in 15..24 && (it / w) in 15..24 }
        val ring = TextEraser.ringMask(inside, w, h, gap = 2, reach = 6)
        for (i in ring.indices) if (ring[i]) inside[i] shouldBe false
        ring[20 * w + 20] shouldBe false
        // 3 px from the outline: inside the band; 1 px away: in the gap; 8 px away: past the reach.
        ring[20 * w + 12] shouldBe true
        ring[20 * w + 14] shouldBe false
        ring[20 * w + 7] shouldBe false
    }

    @Test
    fun `red letters inside do not decide the colour taken from the ring`() {
        val w = 40
        val h = 40
        val inside = BooleanArray(w * h) { (it % w) in 15..24 && (it / w) in 15..24 }
        val pixels = IntArray(w * h) { if (inside[it]) Color.RED else Color.WHITE }
        val ring = TextEraser.ringMask(inside, w, h, gap = 2, reach = 6)
        TextEraser.dominantColour(pixels, ring) shouldBe Color.WHITE
        TextEraser.dominantColour(pixels, inside) shouldBe Color.RED
    }
}
// KMK <--
