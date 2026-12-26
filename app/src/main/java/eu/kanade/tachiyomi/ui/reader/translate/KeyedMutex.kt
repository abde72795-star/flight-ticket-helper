package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Mutual exclusion per key. An entry is removed once its last user (owner or waiter) leaves, so two
 * mutexes never exist at once for one key and finished pages leave nothing behind.
 */
internal class KeyedMutex<K> {
    private class Entry {
        val mutex = Mutex()
        var references = 0
    }

    private val entries = HashMap<K, Entry>()

    suspend fun <T> withLock(key: K, action: suspend () -> T): T {
        val entry = synchronized(entries) {
            entries.getOrPut(key) { Entry() }.also { it.references++ }
        }
        try {
            return entry.mutex.withLock { action() }
        } finally {
            synchronized(entries) {
                entry.references--
                check(entry.references >= 0) { "KeyedMutex reference counter became negative" }
                if (entry.references == 0 && !entry.mutex.isLocked && entries[key] === entry) entries.remove(key)
            }
        }
    }

    /** For diagnostics and tests. */
    fun trackedKeyCount(): Int = synchronized(entries) { entries.size }
}
// KMK <--
