package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * Background restoration engines. The full LaMa model is downloaded on demand inside the app;
 * OpenCV remains the fast local fallback and requires no model download.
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
    MAT(
        "mat",
        "MAT Places512 · تجريبي شخصي",
        "mat-places512.onnx",
        "https://github.com/abde72795-star/flight-ticket-helper/releases/download/shinbo-inpaint-models/mat-places512.onnx",
        "a12b068e31214459b61a0916592ac5a478742ae0154975811cdf7c4ec5104642",
        250,
    ),
    AOT_GAN(
        "aot_gan",
        "AOT-GAN",
        "aot-gan.onnx",
        "https://huggingface.co/qualcomm/AOT-GAN/resolve/33414c3d1d4b5fbafef7f45024be77dbc82885f2/AOT-GAN.onnx",
        "f9215765a621ef5eecbd4626fef064980694436a63669a9852bbd9658b7915eb",
        59,
    ),
    MANGA_LAMA(
        "manga_lama",
        "Manga-LaMa",
        "lama-manga-dynamic.onnx",
        "https://huggingface.co/ogkalu/lama-manga-onnx-dynamic/resolve/9d94974be5c63076323ec7f3a22f487f5f859934/lama-manga-dynamic.onnx",
        "de31ffa5ba26916b8ea35319f6c12151ff9654d4261bccf0583a69bb095315f9",
        197,
    ),
    ;

    /** The next choice in the endless cycle; negative [step] goes back. */
    fun next(step: Int): InpaintModel = entries[(ordinal + step).mod(entries.size)]

    companion object {
        // Existing installs that stored the old Hayai id now select LaMa.
        fun fromId(id: String) = when (id) {
            "hayai" -> LAMA
            else -> entries.firstOrNull { it.id == id } ?: OPENCV
        }
    }
}
// KMK <--
