package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.RectF
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Reader viewport expressed as fractions of the page image. */
internal class PageFocus(val area: suspend () -> RectF?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PageFocus>
}
