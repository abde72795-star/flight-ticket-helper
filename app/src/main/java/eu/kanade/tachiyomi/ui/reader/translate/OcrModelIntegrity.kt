package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** A downloaded model is used only when its SHA-256 is the one the manifest pins. */
internal object OcrModelIntegrity {
    private val SHA256 = Regex("^[a-fA-F0-9]{64}$")

    /** Files already hashed by this process, so a large model is not read again for every session. */
    private val verified = ConcurrentHashMap<String, String>()

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun verify(file: File, expectedSha256: String) {
        require(expectedSha256.matches(SHA256)) { "Invalid SHA-256 manifest entry" }
        check(file.isFile) { "Model file does not exist: ${file.name}" }
        check(sha256(file).equals(expectedSha256, ignoreCase = true)) { "OCR model SHA-256 mismatch: ${file.name}" }
    }

    /** Whether the installed [file] is the pinned one. A wrong file is deleted so that it is never opened. */
    fun isTrusted(file: File, expectedSha256: String): Boolean {
        if (!file.isFile) return false
        val stamp = "${file.length()}:${file.lastModified()}:$expectedSha256"
        if (verified[file.absolutePath] == stamp) return true
        return try {
            verify(file, expectedSha256)
            verified[file.absolutePath] = stamp
            true
        } catch (_: IllegalStateException) {
            verified.remove(file.absolutePath)
            file.delete()
            false
        }
    }

    /** Publishes a finished download: verified first, then renamed. A wrong download leaves nothing behind. */
    fun publish(temporary: File, target: File, expectedSha256: String) {
        try {
            verify(temporary, expectedSha256)
            if (target.exists()) check(target.delete()) { "Could not replace damaged model ${target.name}" }
            check(temporary.renameTo(target)) { "Could not publish model ${target.name}" }
        } finally {
            temporary.delete()
        }
    }
}
// KMK <--
