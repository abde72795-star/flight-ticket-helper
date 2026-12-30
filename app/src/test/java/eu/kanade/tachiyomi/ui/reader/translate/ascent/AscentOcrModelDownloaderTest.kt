package eu.kanade.tachiyomi.ui.reader.translate.ascent

import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrModelRegistry.Language
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AscentOcrModelDownloaderTest {

    @TempDir
    lateinit var directory: File

    private class FakeConnection(
        url: URL,
        private val status: Int,
        private val body: ByteArray,
        private val headers: Map<String, String> = emptyMap(),
    ) : HttpURLConnection(url) {
        val requestedHeaders = linkedMapOf<String, String>()
        var disconnected = false

        override fun connect() = Unit
        override fun disconnect() {
            disconnected = true
        }
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = status
        override fun getHeaderField(name: String?): String? = headers[name]
        override fun getInputStream(): InputStream = ByteArrayInputStream(body)
        override fun setRequestProperty(key: String?, value: String?) {
            if (key != null && value != null) requestedHeaders[key] = value
        }
    }

    private class ManualExecutor : AbstractExecutorService() {
        private val tasks = ArrayDeque<Runnable>()
        private var stopped = false

        override fun execute(command: Runnable) {
            check(!stopped)
            tasks.addLast(command)
        }

        fun runNext() {
            tasks.removeFirst().run()
        }

        fun queuedTasks(): Int = tasks.size

        override fun shutdown() {
            stopped = true
        }

        override fun shutdownNow(): MutableList<Runnable> {
            stopped = true
            return tasks.toMutableList().also { tasks.clear() }
        }

        override fun isShutdown(): Boolean = stopped
        override fun isTerminated(): Boolean = stopped && tasks.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = isTerminated()
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it.toInt() and 0xFF)
        }

    private fun model(bytes: ByteArray, name: String = "latin.onnx") =
        AscentOcrModelRegistry.ModelFile(
            fileName = name,
            expectedBytes = bytes.size.toLong(),
            downloadUrl = "https://huggingface.co/example/model/resolve/pinned/" + name,
            sha256 = sha(bytes),
        )

    private fun downloader(
        connection: (URL) -> HttpURLConnection,
        clock: () -> Long = { 0L },
        network: () -> String? = { "wifi" },
        executor: ManualExecutor = ManualExecutor(),
        space: (File) -> Long = { 2_000_000_000L },
    ) = AscentOcrModelDownloader(
        modelDirectory = directory,
        connectionFactory = connection,
        elapsedRealtime = clock,
        activeNetworkIdentity = network,
        usableSpace = space,
        executor = executor,
    ) to executor

    @Test
    fun downloadsFullFileVerifiesShaAndPublishesOnlyTheFinalFile() {
        val body = "ascent-model-binary".toByteArray()
        val connection = FakeConnection(
            URL("https://huggingface.co/example/model"),
            HttpURLConnection.HTTP_OK,
            body,
        )
        val (store) = downloader({ connection })
        val descriptor = model(body)

        val result = store.downloadFileNow(descriptor)

        result.ready shouldBe true
        result.downloadedBytes shouldBe body.size.toLong()
        store.targetFile(descriptor).readBytes().toList() shouldBe body.toList()
        File(directory, descriptor.fileName + AscentOcrModelDownloader.PART_SUFFIX).exists() shouldBe false
        connection.disconnected shouldBe true
        store.close()
    }

    @Test
    fun resumesPartialFileUsingValidatedContentRange() {
        val body = "abcdef".toByteArray()
        val descriptor = model(body)
        val part = File(directory, descriptor.fileName + AscentOcrModelDownloader.PART_SUFFIX)
        directory.mkdirs()
        part.writeBytes(body.copyOfRange(0, 2))

        val connection = FakeConnection(
            URL(descriptor.downloadUrl),
            HttpURLConnection.HTTP_PARTIAL,
            body.copyOfRange(2, body.size),
            mapOf("Content-Range" to "bytes 2-5/6"),
        )
        val (store) = downloader({ connection })

        val result = store.downloadFileNow(descriptor)

        result.ready shouldBe true
        connection.requestedHeaders["Range"] shouldBe "bytes=2-"
        store.targetFile(descriptor).readBytes().toList() shouldBe body.toList()
        store.close()
    }

    @Test
    fun restartsWhenServerIgnoresRangeAndReturnsWholeFile() {
        val body = "full-response".toByteArray()
        val descriptor = model(body)
        val part = File(directory, descriptor.fileName + AscentOcrModelDownloader.PART_SUFFIX)
        directory.mkdirs()
        part.writeBytes("old".toByteArray())

        val connection = FakeConnection(
            URL(descriptor.downloadUrl),
            HttpURLConnection.HTTP_OK,
            body,
        )
        val (store) = downloader({ connection })

        val result = store.downloadFileNow(descriptor)

        result.ready shouldBe true
        connection.requestedHeaders["Range"] shouldBe "bytes=3-"
        store.targetFile(descriptor).readBytes().toList() shouldBe body.toList()
        store.close()
    }

    @Test
    fun invalidContentRangeDeletesTheUntrustedPartialFile() {
        val body = "abcdef".toByteArray()
        val descriptor = model(body)
        val part = File(directory, descriptor.fileName + AscentOcrModelDownloader.PART_SUFFIX)
        directory.mkdirs()
        part.writeBytes(body.copyOfRange(0, 2))

        val connection = FakeConnection(
            URL(descriptor.downloadUrl),
            HttpURLConnection.HTTP_PARTIAL,
            body.copyOfRange(2, body.size),
            mapOf("Content-Range" to "bytes 1-5/6"),
        )
        val (store) = downloader({ connection })

        val result = store.downloadFileNow(descriptor)

        result.ready shouldBe false
        result.downloadedBytes shouldBe 0L
        part.exists() shouldBe false
        store.close()
    }

    @Test
    fun checksumMismatchDeletesPartAndDoesNotPublishTheModel() {
        val body = "wrong-checksum".toByteArray()
        val descriptor = model(body).copy(sha256 = "0".repeat(64))
        val connection = FakeConnection(URL(descriptor.downloadUrl), HttpURLConnection.HTTP_OK, body)
        val (store) = downloader({ connection })

        val result = store.downloadFileNow(descriptor)

        result.ready shouldBe false
        result.failure shouldBe "Downloaded model SHA-256 mismatch"
        store.targetFile(descriptor).exists() shouldBe false
        File(directory, descriptor.fileName + AscentOcrModelDownloader.PART_SUFFIX).exists() shouldBe false
        store.close()
    }

    @Test
    fun shortResponsePreservesPartialBytesForTheNextRangeRequest() {
        val expected = "abcdef".toByteArray()
        val descriptor = model(expected)
        val response = "abc".toByteArray()
        val connection = FakeConnection(URL(descriptor.downloadUrl), HttpURLConnection.HTTP_OK, response)
        val (store) = downloader({ connection })

        val result = store.downloadFileNow(descriptor)

        result.ready shouldBe false
        result.downloadedBytes shouldBe 3L
        File(directory, descriptor.fileName + AscentOcrModelDownloader.PART_SUFFIX).readBytes().toList() shouldBe response.toList()
        store.close()
    }

    @Test
    fun rangeValidatorMatchesAscentStartEndAndTotalRules() {
        AscentOcrModelDownloader.isValidContentRange(10, 100, "bytes 10-99/100") shouldBe true
        AscentOcrModelDownloader.isValidContentRange(10, 100, "bytes 10-99/*") shouldBe true
        AscentOcrModelDownloader.isValidContentRange(10, 100, "bytes 9-99/100") shouldBe false
        AscentOcrModelDownloader.isValidContentRange(10, 100, "bytes 10-100/100") shouldBe false
        AscentOcrModelDownloader.isValidContentRange(10, 100, "bytes 10-99/99") shouldBe false
        AscentOcrModelDownloader.isValidContentRange(10, 100, "bytes 10-9/100") shouldBe false
    }

    @Test
    fun singleFileBackoffStartsAtOneMinuteAndNetworkChangeBypassesWait() {
        val body = "retry".toByteArray()
        val descriptor = model(body)
        val responses = ArrayDeque<HttpURLConnection>()
        responses.add(FakeConnection(URL(descriptor.downloadUrl), 503, byteArrayOf()))
        responses.add(FakeConnection(URL(descriptor.downloadUrl), 503, byteArrayOf()))
        var now = 50_000L
        var activeNetwork = "wifi"
        val executor = ManualExecutor()
        val (store) = downloader(
            connection = { responses.removeFirst() },
            clock = { now },
            network = { activeNetwork },
            executor = executor,
        )

        store.requestFile(descriptor) shouldBe null
        executor.queuedTasks() shouldBe 1
        executor.runNext()
        store.retryDelayForFile(descriptor.fileName) shouldBe 60_000L

        now += 59_999L
        store.requestFile(descriptor) shouldBe null
        executor.queuedTasks() shouldBe 0

        activeNetwork = "mobile"
        store.requestFile(descriptor) shouldBe null
        executor.queuedTasks() shouldBe 1
        executor.runNext()
        store.retryDelayForFile(descriptor.fileName) shouldBe 120_000L
        store.close()
    }

    @Test
    fun modelGroupRequiresTheOriginalTwentyMiBDiskReserveAndAllThreeFiles() {
        val lang = AscentOcrModelRegistry.Language.LATIN
        val executor = ManualExecutor()
        val requestedConnection = AtomicBoolean(false)
        val (blocked) = downloader(
            connection = {
                requestedConnection.set(true)
                FakeConnection(it, HttpURLConnection.HTTP_OK, byteArrayOf())
            },
            executor = executor,
            space = { AscentOcrModelDownloader.MINIMUM_FREE_SPACE_BYTES },
        )

        blocked.requestLanguage(lang) shouldBe false
        executor.queuedTasks() shouldBe 0
        requestedConnection.get() shouldBe false
        blocked.close()
    }
}
