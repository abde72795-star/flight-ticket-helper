package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * Ways of rebuilding the art under lettering. OpenCV needs no download.
 * LaMa (full and int8) were measured on a phone and removed: 14-15 s per text, hot phone, no better than Hayai.
 */
enum class InpaintModel(
    val id: String,
    val label: String,
    val file: String,
    val url: String,
    val sha256: String,
    val megabytes: Int,
) {
    OPENCV("opencv", "OpenCV", "", "", "", 0),
    HAYAI(
        "hayai",
        "Hayai Nano",
        "hayai_inpaint_nano_512.onnx",
        "https://huggingface.co/JustANormalTinkerer/hayai-inpaint-nano/resolve/" +
            "85164ed9a23febf7d17ac8a303b89acf78262764/hayai_inpaint_nano_512.onnx",
        "77780a305b84485df69eac2405fff715efd3ba36bef94ccec552dcda44197f4e",
        9,
    ),
    ;

    /** The next choice in the endless cycle; negative [step] goes back. */
    fun next(step: Int): InpaintModel = entries[(ordinal + step).mod(entries.size)]

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id } ?: OPENCV
    }
}
// KMK <--
