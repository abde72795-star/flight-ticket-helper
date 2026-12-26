package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The model files the app may download, each pinned to one revision and one SHA-256 (see assets). */
internal class OcrModelManifest(private val models: List<Model>) {

    @Serializable
    data class Model(
        val repository: String,
        val revision: String,
        val file: String,
        val sha256: String,
        val host: String = "huggingface",
    ) {
        val url: String
            get() = if (host == "github") {
                "https://raw.githubusercontent.com/$repository/$revision/$file"
            } else {
                PaddleOcrMath.modelUrl(repository, revision, file)
            }
    }

    @Serializable
    private data class Root(val models: List<Model>)

    val all: List<Model> get() = models

    /** The pinned entry, or an error: an unlisted or unpinned file is never downloaded. */
    fun require(repository: String, file: String): Model {
        val model = models.firstOrNull { it.repository == repository && it.file == file }
            ?: error("OCR model $repository/$file is not in the manifest")
        check(model.revision.isNotBlank() && model.sha256.isNotBlank()) { "OCR model $repository/$file is not pinned" }
        return model
    }

    companion object {
        const val ASSET = "ocr-model-manifest.json"
        private val json = Json { ignoreUnknownKeys = true }

        @Volatile private var cached: OcrModelManifest? = null

        fun parse(text: String) = OcrModelManifest(json.decodeFromString<Root>(text).models)

        fun get(context: Context): OcrModelManifest = cached ?: synchronized(this) {
            cached ?: parse(context.assets.open(ASSET).bufferedReader().use { it.readText() }).also { cached = it }
        }
    }
}
// KMK <--
