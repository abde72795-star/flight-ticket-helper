package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

// KMK -->
@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class SelectionShapeTest {
    // A triangle with corners (0, 0), (1, 0) and (0, 1) (fractions of the page).
    private val triangle = listOf(0f, 0f, 1f, 0f, 0f, 1f)

    @Test
    fun `a point is inside the shape or not`() {
        SelectionShape.contains(triangle, 0.2f, 0.2f) shouldBe true
        SelectionShape.contains(triangle, 0.8f, 0.8f) shouldBe false
    }

    @Test
    fun `a line belongs to the shape by its centre or most of its corners`() {
        val fx: (Float) -> Float = { it / 100f }
        val fy: (Float) -> Float = { it / 100f }
        SelectionShape.holds(triangle, Rect(10, 10, 30, 20), fx, fy) shouldBe true
        SelectionShape.holds(triangle, Rect(70, 70, 90, 90), fx, fy) shouldBe false
    }
}
// KMK <--
