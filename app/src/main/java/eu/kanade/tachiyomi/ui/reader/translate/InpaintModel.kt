package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/** Ways of rebuilding the art under lettering that can be compared. OpenCV needs no download. */
enum class InpaintModel(
    val id: String,
    val label: String,
    val file: String,
    val url: String,
    val sha256: String,
    val megabytes: Int,
) {
    OPENCV("opencv", "OpenCV", "", "", "", 0),
    LAMA(
        "lama",
        "LaMa الكامل",
        "lama-manga.onnx",
        "https://huggingface.co/mayocream/lama-manga-onnx/resolve/main/lama-manga.onnx",
        "4512adab295ee5a5e02ccd1bdf8d45dccbac88309d9cff1532ffd5de876f02a4",
        207,
    ),
    LAMA_INT8(
        "lama-int8",
        "LaMa int8",
        "lama-manga_int8.onnx",
        "https://huggingface.co/Liiesl/lama-manga-onnx-quant/resolve/" +
            "51d07e18caf9b1258585d3706fec8986ccbb8cfb/lama-manga_int8.onnx",
        "502ce98fbd8d030501040d4505daea0616003266f4eb82b1d27fd4fca5b55f4a",
        60,
    ),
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
