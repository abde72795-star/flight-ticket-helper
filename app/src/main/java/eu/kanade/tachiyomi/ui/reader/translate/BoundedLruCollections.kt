package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/** A thread-safe set that keeps only the [maxEntries] most recently used keys. */
internal class BoundedLruSet<T>(private val maxEntries: Int) {
    init {
        require(maxEntries > 0) { "maxEntries must be greater than zero" }
    }

    private val entries = LinkedHashMap<T, Unit>(16, 0.75f, true)

    @Synchronized
    fun add(value: T): Boolean {
        val isNew = !entries.containsKey(value)
        entries[value] = Unit
        trim()
        return isNew
    }

    /** Reading an existing key makes it the most recently used. */
    @Synchronized
    operator fun contains(value: T): Boolean = entries[value] != null

    @Synchronized
    fun remove(value: T): Boolean = entries.remove(value) != null

    @Synchronized
    fun clear() = entries.clear()

    @get:Synchronized
    val size: Int
        get() = entries.size

    private fun trim() {
        val iterator = entries.entries.iterator()
        while (entries.size > maxEntries && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }
}

/** A thread-safe map that keeps only the [maxEntries] most recently used entries. */
internal class BoundedLruMap<K, V>(private val maxEntries: Int) {
    init {
        require(maxEntries > 0) { "maxEntries must be greater than zero" }
    }

    private val entries = LinkedHashMap<K, V>(16, 0.75f, true)

    @Synchronized
    operator fun get(key: K): V? = entries[key]

    @Synchronized
    operator fun set(key: K, value: V) {
        entries[key] = value
        trim()
    }

    @Synchronized
    fun clear() = entries.clear()

    @get:Synchronized
    val size: Int
        get() = entries.size

    private fun trim() {
        val iterator = entries.entries.iterator()
        while (entries.size > maxEntries && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }
}
// KMK <--
