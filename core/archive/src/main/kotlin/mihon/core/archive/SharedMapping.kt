package mihon.core.archive

import java.io.IOException

// KMK -->
/**
 * Keeps a memory mapping alive while anything still reads it. Closing the owner while a page stream is open
 * used to unmap the file under libarchive, which killed the app (SIGSEGV).
 */
class SharedMapping(private val unmap: () -> Unit) {
    private var users = 0
    private var closed = false
    private var unmapped = false

    /** @throws IOException when the owner is already closed. */
    @Synchronized
    fun acquire() {
        if (closed) throw IOException("Archive is closed")
        users++
    }

    @Synchronized
    fun release() {
        users--
        unmapIfUnused()
    }

    @Synchronized
    fun close() {
        closed = true
        unmapIfUnused()
    }

    private fun unmapIfUnused() {
        if (closed && users == 0 && !unmapped) {
            unmapped = true
            unmap()
        }
    }
}
// KMK <--
