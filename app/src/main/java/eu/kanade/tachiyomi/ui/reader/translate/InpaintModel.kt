package eu.kanade.tachiyomi.ui.reader.translate

/**
 * The only supported background restoration backends.
 * LaMa is the optional neural inpainting model; OpenCV is the built-in local fallback.
 */
enum class InpaintModel(
    val id: String,
    val label: String,
    val file: String,
    val url: String,
    val sha256: String,
    val megabytes: Int,
) {
    LAMA(
        "lama",
        "LaMa الكامل",
        "lama-manga.onnx",
        "https://huggingface.co/mayocream/lama-manga-onnx/resolve/main/lama-manga.onnx",
        "4512adab295ee5a5e02ccd1bdf8d45dccbac88309d9cff1532ffd5de876f02a4",
        198,
    ),
    OPENCV("opencv", "OpenCV", "", "", "", 0),
    ;

    /** The next available backend in the two-engine cycle. */
    fun next(step: Int): InpaintModel = entries[(ordinal + step).mod(entries.size)]

    companion object {
        /** Old experimental model selections safely migrate to the retained LaMa backend. */
        fun fromId(id: String) = when (id) {
            "hayai", "mat", "aot_gan", "manga_lama" -> LAMA
            else -> entries.firstOrNull { it.id == id } ?: OPENCV
        }
    }
}
