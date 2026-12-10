package eu.kanade.tachiyomi.ui.reader.translate

/**
 * Supported background restoration backends.
 * Hayai Nano is the optional manga-specialised ONNX model; OpenCV remains the built-in fallback.
 */
enum class InpaintModel(
    val id: String,
    val label: String,
    val file: String,
    val url: String,
    val sha256: String,
    val megabytes: Int,
) {
    HAYAI_NANO(
        "hayai-nano",
        "Hayai Nano",
        "hayai_inpaint_nano_512.onnx",
        "https://huggingface.co/JustANormalTinkerer/hayai-inpaint-nano/resolve/main/hayai_inpaint_nano_512.onnx",
        "",
        10,
    ),
    OPENCV("opencv", "OpenCV", "", "", "", 0),
    ;

    /** The next available backend in the two-engine cycle. */
    fun next(step: Int): InpaintModel = entries[(ordinal + step).mod(entries.size)]

    companion object {
        /** Migrate previous saved backend identifiers to the selected Hayai Nano engine. */
        fun fromId(id: String) = when (id) {
            "lama", "hayai", "mat", "aot_gan", "manga_lama", "hayai-nano" -> HAYAI_NANO
            else -> entries.firstOrNull { it.id == id } ?: OPENCV
        }
    }
}
