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
    OPENCV("opencv", "OpenCV", "", "", "", 0),
    LAMA(
        "lama",
        "LaMa الكامل",
        "lama-manga.onnx",
        "https://huggingface.co/mayocream/lama-manga-onnx/resolve/main/lama-manga.onnx",
        "4512adab295ee5a5e02ccd1bdf8d45dccbac88309d9cff1532ffd5de876f02a4",
        198,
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
