package eu.kanade.tachiyomi.ui.reader.translate.font

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.PreferenceStore
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class ImportedFont(
    val id: String,
    val name: String,
    val fileName: String,
    val sha256: String,
    /** Container the user imported, e.g. "woff". The stored file is always a plain TTF/OTF/TTC. */
    val format: String,
    val sizeBytes: Long,
    val builtIn: Boolean = false,
    val catalogId: String = "",
)

sealed interface FontImportResult {
    data class Success(val font: ImportedFont) : FontImportResult
    data class Duplicate(val existing: ImportedFont) : FontImportResult
    data class Invalid(val reason: Reason) : FontImportResult

    enum class Reason { UNREADABLE, TOO_SMALL, TOO_LARGE, NOT_A_FONT, WOFF2_UNSUPPORTED, CORRUPTED }
}

/** Fonts imported by the user, kept in app storage so they survive restarts. */
class FontStore(
    context: Context,
    preferenceStore: PreferenceStore,
    private val httpClient: OkHttpClient,
) {
    private val appContext = context.applicationContext
    private val dir = File(appContext.filesDir, "translation_fonts")
    private val json = Json { ignoreUnknownKeys = true }
    private val indexPref = preferenceStore.getString("pref_translation_fonts", "[]")
    private val typefaces = ConcurrentHashMap<String, Typeface>()

    init {
        syncBundledFonts()
    }

    fun fonts(): List<ImportedFont> = decode(indexPref.get())

    fun fontsFlow(): Flow<List<ImportedFont>> = indexPref.changes().map(::decode)

    fun file(id: String): File? {
        val font = fonts().firstOrNull { it.id == id } ?: return null
        return File(dir, font.fileName).takeIf { it.isFile }
    }

    fun typeface(id: String?): Typeface? {
        if (id.isNullOrBlank()) return null
        typefaces[id]?.let { return it }
        val file = file(id) ?: return null
        val loaded = loadTypeface(file) ?: return null
        typefaces[id] = loaded
        return loaded
    }

    fun displayNameOf(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    /** Reads, validates and stores a font from the file picker. Never keeps a file that Android cannot load. */
    fun import(uri: Uri): FontImportResult {
        val bytes = try {
            appContext.contentResolver.openInputStream(uri)?.use { it.readNBytes(MAX_BYTES + 1) }
        } catch (e: Exception) {
            null
        } ?: return FontImportResult.Invalid(FontImportResult.Reason.UNREADABLE)
        val name = displayNameOf(uri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Font"
        return importBytes(bytes, name)
    }

    fun importBytes(bytes: ByteArray, displayName: String): FontImportResult {
        if (bytes.size > MAX_BYTES) return FontImportResult.Invalid(FontImportResult.Reason.TOO_LARGE)
        if (bytes.size < MIN_BYTES) return FontImportResult.Invalid(FontImportResult.Reason.TOO_SMALL)
        val format = FontFormats.detect(bytes)
        val sfnt = try {
            when (format) {
                FontFormats.Format.UNKNOWN -> return FontImportResult.Invalid(FontImportResult.Reason.NOT_A_FONT)
                FontFormats.Format.WOFF2 -> return FontImportResult.Invalid(FontImportResult.Reason.WOFF2_UNSUPPORTED)
                FontFormats.Format.WOFF -> FontFormats.woffToSfnt(bytes)
                else -> bytes
            }
        } catch (e: FontFormats.InvalidFontException) {
            return FontImportResult.Invalid(FontImportResult.Reason.CORRUPTED)
        }
        val hash = sha256(sfnt)
        fonts().firstOrNull { it.sha256 == hash }?.let { return FontImportResult.Duplicate(it) }

        val extension = when (FontFormats.detect(sfnt)) {
            FontFormats.Format.OTF -> "otf"
            FontFormats.Format.TTC -> "ttc"
            else -> "ttf"
        }
        dir.mkdirs()
        val id = UUID.randomUUID().toString()
        val file = File(dir, "$id.$extension")
        try {
            file.writeBytes(sfnt)
            // Validate with the same loader used by preview and page rendering.
            if (loadTypeface(file) == null) {
                file.delete()
                return FontImportResult.Invalid(FontImportResult.Reason.CORRUPTED)
            }
        } catch (e: Exception) {
            file.delete()
            return FontImportResult.Invalid(FontImportResult.Reason.CORRUPTED)
        }
        val font = ImportedFont(id, displayName, file.name, hash, format.extension, sfnt.size.toLong())
        indexPref.set(json.encodeToString(fonts() + font))
        return FontImportResult.Success(font)
    }

    /** Download a curated font over HTTPS, validate it, then store it locally for offline use. */
    fun download(entry: FontCatalogEntry): FontImportResult {
        val bytes = try {
            val request = Request.Builder().url(entry.downloadUrl).get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return FontImportResult.Invalid(FontImportResult.Reason.UNREADABLE)
                val body = response.body ?: return FontImportResult.Invalid(FontImportResult.Reason.UNREADABLE)
                if (body.contentLength() > MAX_BYTES) return FontImportResult.Invalid(FontImportResult.Reason.TOO_LARGE)
                body.byteStream().use { input -> input.readNBytes(MAX_BYTES + 1) }
            }
        } catch (_: Exception) {
            return FontImportResult.Invalid(FontImportResult.Reason.UNREADABLE)
        }
        return when (val result = importBytes(bytes, entry.name)) {
            is FontImportResult.Success -> {
                val updated = result.font.copy(catalogId = entry.id)
                indexPref.set(json.encodeToString(fonts().map { if (it.id == updated.id) updated else it }))
                FontImportResult.Success(updated)
            }
            is FontImportResult.Duplicate -> {
                val updated = result.existing.copy(catalogId = entry.id)
                indexPref.set(json.encodeToString(fonts().map { if (it.id == updated.id) updated else it }))
                FontImportResult.Duplicate(updated)
            }
            is FontImportResult.Invalid -> result
        }
    }

    /** Copy APK-bundled font assets into private storage so the renderer can load them by file path. */
    private fun syncBundledFonts() {
        val current = fonts().toMutableList()
        FontCatalog.bundled.forEach { bundled ->
            val assetPath = "translation_fonts/${bundled.assetName}"
            val bytes = runCatching { appContext.assets.open(assetPath).use { it.readBytes() } }.getOrNull()
                ?: return@forEach
            val hash = sha256(bytes)
            val fileName = "${bundled.id}.ttf"
            val file = File(dir, fileName)
            val existing = current.indexOfFirst { it.id == bundled.id }
            val previous = current.getOrNull(existing)
            if (!file.isFile || previous?.sha256 != hash) {
                dir.mkdirs()
                runCatching { file.writeBytes(bytes) }.getOrElse { return@forEach }
                if (loadTypeface(file) == null) {
                    file.delete()
                    return@forEach
                }
            }
            val item = ImportedFont(
                id = bundled.id,
                name = bundled.name,
                fileName = fileName,
                sha256 = hash,
                format = "ttf",
                sizeBytes = bytes.size.toLong(),
                builtIn = true,
                catalogId = bundled.id,
            )
            if (existing >= 0) current[existing] = item else current += item
        }
        indexPref.set(json.encodeToString(current))
    }

    fun rename(id: String, name: String) {
        if (name.isBlank()) return
        indexPref.set(json.encodeToString(fonts().map { if (it.id == id) it.copy(name = name.trim()) else it }))
    }

    fun delete(id: String) {
        val font = fonts().firstOrNull { it.id == id } ?: return
        if (font.builtIn) return
        File(dir, font.fileName).delete()
        typefaces.remove(id)
        indexPref.set(json.encodeToString(fonts().filterNot { it.id == id }))
    }

    private fun loadTypeface(file: File): Typeface? =
        runCatching { Typeface.Builder(file).build() }.getOrNull()
            ?: runCatching { Typeface.createFromFile(file) }.getOrNull()

    private fun decode(raw: String): List<ImportedFont> =
        runCatching { json.decodeFromString<List<ImportedFont>>(raw) }.getOrDefault(emptyList())

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_BYTES = 30 * 1024 * 1024
        const val MIN_BYTES = 256
    }
}
