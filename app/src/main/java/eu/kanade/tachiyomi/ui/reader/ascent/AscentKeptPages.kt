package eu.kanade.tachiyomi.ui.reader.ascent

import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Host-provided values consumed by Ascent's KeptPages implementation.
 */
internal class AscentKeptPages(
    private val host: AscentPageHost,
) {
    companion object {
        private const val FOLDER = "translated-pages"
        private const val ASIDE = "-let-go-"
        private const val MOST_BYTES = 0x4000000L
        private const val OLDEST_MS = 0xF731400L
        private const val TRIM_EVERY = 0x28

        /**
         * Ascent initializes this counter to TRIM_EVERY, so the first put()
         * triggers a trim, then each subsequent 40 puts.
         */
        @Volatile
        private var putSinceTrim = TRIM_EVERY
    }

    private fun folder(): File? =
        host.cacheFolder?.let { File(it, FOLDER) }

    private fun keepsNothing(privatePage: Boolean): Boolean =
        privatePage || host.incognito

    /**
     * Ascent fileOf(): SHA-1(installStamp + "|" + logical page key), lowercase
     * hexadecimal, stored directly under cacheFolder/translated-pages.
     */
    private fun fileOf(key: String): File? {
        val folder = folder() ?: return null

        val input = "${host.installStamp}|$key".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-1").digest(input)
        val name = buildString(digest.size * 2) {
            digest.forEach { byte ->
                append(String.format(Locale.US, "%02x", byte.toInt() and 0xff))
            }
        }

        return File(folder, name)
    }

    /**
     * Ascent get(key, privatePage): private/incognito requests never read
     * the persistent translated-page cache. A successful read refreshes
     * lastModified to make trim() operate as LRU.
     */
    fun get(
        key: String,
        privatePage: Boolean,
    ): ByteArray? {
        if (keepsNothing(privatePage)) return null

        return try {
            val file = fileOf(key) ?: return null
            if (!file.isFile) return null

            val bytes = file.readBytes()
            file.setLastModified(System.currentTimeMillis())
            bytes
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Ascent put(): write to .part, rename to final file, then trim every
     * 40 put attempts. The persistent file is not published before the
     * temporary write succeeds.
     */
    fun put(
        key: String,
        bytes: ByteArray,
        privatePage: Boolean,
    ) {
        if (keepsNothing(privatePage)) return

        try {
            val file = fileOf(key) ?: return
            file.parentFile?.mkdirs()

            val partial = File(file.path + ".part")
            partial.writeBytes(bytes)

            if (!partial.renameTo(file)) {
                partial.delete()
            }

            val shouldTrim = synchronized(AscentKeptPages::class.java) {
                putSinceTrim++
                if (putSinceTrim >= TRIM_EVERY) {
                    putSinceTrim = 0
                    true
                } else {
                    false
                }
            }

            if (shouldTrim) trim()
        } catch (_: Throwable) {
            // Ascent's put() is best-effort and swallows persistence failures.
        }
    }

    /**
     * Ascent trim():
     * - remove files older than OLDEST_MS;
     * - if the remainder exceeds 64 MiB, delete oldest files first.
     */
    private fun trim() {
        val files = folder()?.listFiles()
            ?.filter(File::isFile)
            ?: return

        val now = System.currentTimeMillis()
        val retained = ArrayList<File>(files.size)
        var totalBytes = 0L

        for (file in files) {
            if (now - file.lastModified() > OLDEST_MS) {
                file.delete()
            } else {
                retained += file
                totalBytes += file.length()
            }
        }

        if (totalBytes <= MOST_BYTES) return

        retained.sortBy(File::lastModified)

        for (file in retained) {
            totalBytes -= file.length()
            file.delete()

            if (totalBytes <= MOST_BYTES) break
        }
    }

    /**
     * Ascent clear() atomically renames the active folder to a unique
     * translated-pages-let-go-* directory, then deletes that directory on
     * a low-priority background thread. If rename fails, it deletes the
     * active folder's direct children.
     */
    fun clear() {
        try {
            val activeFolder = folder() ?: return
            val parent = activeFolder.parentFile ?: return

            val oldFolder = File(
                parent,
                "translated-pages$ASIDE${System.nanoTime()}",
            )

            if (!activeFolder.renameTo(oldFolder)) {
                activeFolder.listFiles()?.forEach { child ->
                    child.delete()
                }
                return
            }

            Thread(
                {
                    oldFolder.deleteRecursively()
                },
                "ascent-kept-pages-clear",
            ).apply {
                priority = Thread.MIN_PRIORITY
                start()
            }
        } catch (_: Throwable) {
            // Match Ascent's best-effort cleanup behavior.
        }
    }
}
