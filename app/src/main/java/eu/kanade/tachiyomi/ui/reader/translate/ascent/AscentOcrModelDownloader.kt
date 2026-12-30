package eu.kanade.tachiyomi.ui.reader.translate.ascent

import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrModelRegistry.Language
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Source-faithful model downloader and file coordinator from Ascent u9i/iqi.
 *
 * Model descriptors (name, byte count, immutable URL and SHA-256) remain owned by
 * [AscentOcrModelRegistry]. This class ports the separate u9i scheduling/storage layer
 * and iqi resumable HTTP transfer; it does not create or cache ONNX sessions.
 */
internal class AscentOcrModelDownloader(
    private val modelDirectory: File,
    private val connectionFactory: (URL) -> HttpURLConnection = {
        it.openConnection() as HttpURLConnection
    },
    private val elapsedRealtime: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val activeNetworkIdentity: () -> String? = { null },
    private val usableSpace: (File) -> Long = { it.usableSpace },
    private val executor: ExecutorService = Executors.newCachedThreadPool { task ->
        Thread(task, THREAD_NAME).apply { isDaemon = true }
    },
) : Closeable {

    data class TransferResult(
        val ready: Boolean,
        val downloadedBytes: Long,
        val failure: String? = null,
    )

    private data class Retry(
        val attempt: Int,
        val retryAt: Long,
        val networkIdentity: String?,
    )

    private val stateLock = Any()
    private val downloadLock = Any()
    private val activeFiles = HashSet<String>()
    private val activeLanguages = HashSet<Language>()
    private val fileRetries = HashMap<String, Retry>()
    private val languageRetries = HashMap<Language, Retry>()

    @Volatile
    private var closed = false

    /**
     * Mirrors u9i.m36503b(): returns the installed exact-size model, or schedules a
     * background single-file download and returns null while it is not ready.
     */
    fun requestFile(model: AscentOcrModelRegistry.ModelFile): File? {
        val target = targetFile(model)
        if (isReady(model)) return target

        val network = safeNetworkIdentity()
        synchronized(stateLock) {
            check(!closed) { "Ascent OCR model downloader is closed" }
            if (model.fileName in activeFiles) return null
            if (isWaiting(fileRetries[model.fileName], network)) return null

            val missing = listOf(model).filterNot(::isReady)
            if (!hasStorageFor(missing)) {
                recordFileFailure(model.fileName, network)
                return null
            }
            activeFiles += model.fileName
        }

        try {
            executor.execute {
                val result = synchronized(downloadLock) {
                    if (isReady(model)) {
                        TransferResult(ready = true, downloadedBytes = 0L)
                    } else {
                        downloadFileNow(model)
                    }
                }
                synchronized(stateLock) {
                    activeFiles.remove(model.fileName)
                    if (result.ready || result.downloadedBytes > 0L) {
                        fileRetries.remove(model.fileName)
                    } else {
                        recordFileFailure(model.fileName, safeNetworkIdentity())
                    }
                }
            }
        } catch (error: RuntimeException) {
            synchronized(stateLock) {
                activeFiles.remove(model.fileName)
                recordFileFailure(model.fileName, network)
            }
            throw error
        }
        return null
    }

    /**
     * Mirrors u9i.m36505d()/m36508g(): schedules the detector, recognizer and dictionary
     * as one language group. Chinese and Japanese share the same registry descriptor;
     * separate requests are safe because each file is checked again under the global
     * download lock before transfer.
     */
    fun requestLanguage(language: Language): Boolean {
        val recognizer = AscentOcrModelRegistry.recognizer(language) ?: return false
        val required = listOf(
            AscentOcrModelRegistry.detector,
            recognizer.model,
            recognizer.dictionary,
        )
        if (required.all(::isReady)) return true

        val network = safeNetworkIdentity()
        synchronized(stateLock) {
            check(!closed) { "Ascent OCR model downloader is closed" }
            if (language in activeLanguages) return false
            if (isWaiting(languageRetries[language], network)) return false

            val missing = required.filterNot(::isReady)
            if (!hasStorageFor(missing)) {
                recordLanguageFailure(language, network)
                return false
            }
            activeLanguages += language
        }

        try {
            executor.execute {
                var downloaded = 0L
                var success = false
                try {
                    modelDirectory.mkdirs()
                    success = required.all { model ->
                        if (isReady(model)) {
                            true
                        } else {
                            val result = synchronized(downloadLock) {
                                if (isReady(model)) {
                                    TransferResult(ready = true, downloadedBytes = 0L)
                                } else {
                                    downloadFileNow(model)
                                }
                            }
                            downloaded += result.downloadedBytes
                            result.ready
                        }
                    }
                } catch (_: Throwable) {
                    success = false
                } finally {
                    synchronized(stateLock) {
                        activeLanguages.remove(language)
                        if (success || downloaded > 0L) {
                            languageRetries.remove(language)
                        } else {
                            recordLanguageFailure(language, safeNetworkIdentity())
                        }
                    }
                }
            }
        } catch (error: RuntimeException) {
            synchronized(stateLock) {
                activeLanguages.remove(language)
                recordLanguageFailure(language, network)
            }
            throw error
        }

        return false
    }

    /** True only when every original file for this language matches its source byte length. */
    fun isLanguageReady(language: Language): Boolean {
        val recognizer = AscentOcrModelRegistry.recognizer(language) ?: return false
        return listOf(
            AscentOcrModelRegistry.detector,
            recognizer.model,
            recognizer.dictionary,
        ).all(::isReady)
    }

    fun isReady(model: AscentOcrModelRegistry.ModelFile): Boolean {
        val file = targetFile(model)
        return file.isFile && file.length() == model.expectedBytes
    }

    fun targetFile(model: AscentOcrModelRegistry.ModelFile): File {
        require(File(model.fileName).name == model.fileName) {
            "Ascent model filenames must not contain a path"
        }
        return File(modelDirectory, model.fileName)
    }

    internal fun retryDelayForFile(fileName: String): Long? =
        synchronized(stateLock) { fileRetries[fileName]?.let { (it.retryAt - elapsedRealtime()).coerceAtLeast(0L) } }

    internal fun retryDelayForLanguage(language: Language): Long? =
        synchronized(stateLock) { languageRetries[language]?.let { (it.retryAt - elapsedRealtime()).coerceAtLeast(0L) } }

    /** u9i retry state used by n9i.l(): FAILED begins at the third recorded attempt. */
    internal fun languageRetryAttempts(language: Language): Int =
        synchronized(stateLock) { languageRetries[language]?.attempt ?: 0 }

    internal fun isFileDownloadActive(fileName: String): Boolean =
        synchronized(stateLock) { fileName in activeFiles }

    internal fun isLanguageDownloadActive(language: Language): Boolean =
        synchronized(stateLock) { language in activeLanguages }

    /**
     * Ports iqi.m25658a(): resumable HTTP download to <name>.part, incremental SHA-256,
     * Content-Range validation and atomic publication by rename.
     *
     * Exposed internally for deterministic tests. Normal reader code should use
     * [requestFile] or [requestLanguage], which apply u9i's background scheduling.
     */
    internal fun downloadFileNow(
        model: AscentOcrModelRegistry.ModelFile,
        onProgress: ((downloaded: Long, expected: Long) -> Unit)? = null,
    ): TransferResult {
        if (isReady(model)) return TransferResult(ready = true, downloadedBytes = 0L)
        if (!modelDirectory.exists() && !modelDirectory.mkdirs()) {
            return TransferResult(false, 0L, "Could not create the OCR model directory")
        }

        val part = File(modelDirectory, model.fileName + PART_SUFFIX)
        val target = targetFile(model)
        var offset = if (part.isFile) part.length() else 0L
        if (offset >= model.expectedBytes) {
            part.delete()
            offset = 0L
        }

        val digest = MessageDigest.getInstance(SHA_256)
        if (offset > 0L) {
            try {
                FileInputStream(part).use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var remaining = offset
                    while (remaining > 0L) {
                        val count = input.read(buffer, 0, min(buffer.size.toLong(), remaining).toInt())
                        if (count < 0) {
                            throw IOException("Partial model ended before its recorded length")
                        }
                        digest.update(buffer, 0, count)
                        remaining -= count.toLong()
                    }
                }
            } catch (_: IOException) {
                part.delete()
                offset = 0L
                digest.reset()
            }
        }

        var downloaded = 0L
        var currentLength = offset
        var append = false
        var connection: HttpURLConnection? = null

        try {
            connection = connectionFactory(URL(model.downloadUrl)).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                if (offset > 0L) setRequestProperty("Range", "bytes=$offset-")
            }

            val responseCode = connection.responseCode
            when {
                offset > 0L && responseCode == HttpURLConnection.HTTP_PARTIAL -> {
                    val contentRange = connection.getHeaderField("Content-Range")
                    if (!isValidContentRange(offset, model.expectedBytes, contentRange)) {
                        part.delete()
                        return TransferResult(
                            ready = false,
                            downloadedBytes = 0L,
                            failure = "Server returned an unexpected Content-Range",
                        )
                    }
                    append = true
                }
                responseCode == HttpURLConnection.HTTP_OK -> {
                    // Some servers ignore Range and send the complete file. Restart the
                    // digest and truncate the partial exactly as Ascent does.
                    if (offset > 0L) {
                        digest.reset()
                        currentLength = 0L
                    }
                    append = false
                }
                responseCode == 416 -> {
                    part.delete()
                    return TransferResult(false, 0L, "Server rejected the requested range")
                }
                else -> {
                    return TransferResult(false, 0L, "Unexpected HTTP response: " + responseCode)
                }
            }

            val body = connection.inputStream
            body.use { input ->
                FileOutputStream(part, append).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (currentLength + count.toLong() > model.expectedBytes) {
                            part.delete()
                            return TransferResult(
                                false,
                                downloaded,
                                "Downloaded model exceeds its declared byte size",
                            )
                        }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        currentLength += count.toLong()
                        downloaded += count.toLong()
                        runCatching { onProgress?.invoke(currentLength, model.expectedBytes) }
                    }
                    output.fd.sync()
                }
            }

            if (currentLength < model.expectedBytes) {
                return TransferResult(
                    false,
                    downloaded,
                    "Download stopped at " + currentLength + " of " + model.expectedBytes + " bytes",
                )
            }

            val actualSha256 = digest.digest().toHex()
            if (!actualSha256.equals(model.sha256, ignoreCase = true)) {
                part.delete()
                return TransferResult(false, downloaded, "Downloaded model SHA-256 mismatch")
            }

            if (target.exists() && !target.delete()) {
                return TransferResult(false, downloaded, "Could not replace the old OCR model file")
            }
            if (!part.renameTo(target)) {
                return TransferResult(false, downloaded, "Could not publish the verified OCR model")
            }

            return TransferResult(true, downloaded)
        } catch (error: IOException) {
            return TransferResult(
                ready = false,
                downloadedBytes = downloaded,
                failure = error.message ?: error.javaClass.simpleName,
            )
        } catch (error: RuntimeException) {
            return TransferResult(
                ready = false,
                downloadedBytes = downloaded,
                failure = error.message ?: error.javaClass.simpleName,
            )
        } finally {
            connection?.disconnect()
        }
    }

    internal fun hasStorageFor(models: List<AscentOcrModelRegistry.ModelFile>): Boolean {
        val requiredBytes = models.sumOf { it.expectedBytes }
        if (requiredBytes == 0L) return true
        return usableSpace(modelDirectory) >= MINIMUM_FREE_SPACE_BYTES + requiredBytes
    }

    private fun isWaiting(retry: Retry?, network: String?): Boolean =
        retry != null &&
            retry.networkIdentity == network &&
            elapsedRealtime() < retry.retryAt

    private fun recordFileFailure(fileName: String, network: String?) {
        fileRetries[fileName] = nextRetry(fileRetries[fileName], network)
    }

    private fun recordLanguageFailure(language: Language, network: String?) {
        languageRetries[language] = nextRetry(languageRetries[language], network)
    }

    private fun nextRetry(previous: Retry?, network: String?): Retry {
        val previousAttempt = previous?.attempt ?: 0
        val delay = min(
            INITIAL_RETRY_MS shl previousAttempt.coerceAtMost(5),
            MAX_RETRY_MS,
        )
        return Retry(
            attempt = previousAttempt + 1,
            retryAt = elapsedRealtime() + delay,
            networkIdentity = network,
        )
    }

    private fun safeNetworkIdentity(): String? =
        runCatching(activeNetworkIdentity).getOrNull()

    override fun close() {
        synchronized(stateLock) {
            if (closed) return
            closed = true
        }
        executor.shutdownNow()
    }

    companion object {
        const val MINIMUM_FREE_SPACE_BYTES = 20_971_520L // ServiceProvider.HTTP_CACHE_DISK_SIZE
        const val INITIAL_RETRY_MS = 60_000L
        const val MAX_RETRY_MS = 1_800_000L
        const val CONNECT_TIMEOUT_MS = 20_000
        const val READ_TIMEOUT_MS = 30_000
        const val BUFFER_SIZE = 65_536
        const val PART_SUFFIX = ".part"

        private const val SHA_256 = "SHA-256"
        private const val THREAD_NAME = "ascent-ocr-models"

        internal fun isValidContentRange(
            requestedOffset: Long,
            expectedLength: Long,
            contentRange: String?,
        ): Boolean {
            val match = CONTENT_RANGE_REGEX.matchEntire(contentRange?.trim().orEmpty()) ?: return false
            val start = match.groupValues[1].toLongOrNull() ?: return false
            val end = match.groupValues[2].toLongOrNull() ?: return false
            val totalText = match.groupValues[3]

            if (start != requestedOffset || end < start || end >= expectedLength) return false
            return totalText == "*" || totalText.toLongOrNull() == expectedLength
        }

        private val CONTENT_RANGE_REGEX =
            Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

        private fun ByteArray.toHex(): String = joinToString("") {
            "%02x".format(it.toInt() and 0xFF)
        }
    }
}
