package eu.kanade.tachiyomi.ui.reader.ascent

/**
 * Exact model catalogue extracted from Ascent's a9i.smali.
 *
 * Sizes, SHA-256 digests, filenames and immutable Hugging Face revisions are
 * copied from the registry. Script aliases reflect the a9i map entries:
 * Han and Japanese share the same recognition pack.
 */
internal enum class AscentOcrScript {
    LATIN,
    HAN,
    JAPANESE,
    KOREAN,
    CYRILLIC,
    GREEK,
    ARABIC,
    DEVANAGARI,
    THAI,
    TAMIL,
    TELUGU,
}

internal data class AscentModelFile(
    val expectedBytes: Long,
    val sha256: String,
    val fileName: String,
    val downloadUrl: String,
) {
    init {
        require(expectedBytes > 0L)
        require(sha256.matches(Regex("^[0-9a-f]{64}$")))
        require(downloadUrl.startsWith("https://huggingface.co/"))
        require("/resolve/" in downloadUrl) {
            "Ascent model URLs must use immutable revisions"
        }
    }
}

internal data class AscentRecognitionPack(
    val recognition: AscentModelFile,
    val dictionary: AscentModelFile,
)

internal object AscentModelRegistry {

    /** Shared PP-OCRv6 Tiny detector (a9i.a). */
    val detector = AscentModelFile(
        expectedBytes = 0x1B2B6EL,
        sha256 = "193bab7a04fca699a6c82e6abb5b81bdb28177f0abd4062552b04908dafb19f8",
        fileName = "det.onnx",
        downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_det_onnx/resolve/2ba1506c0380b8f0b03dd142459aac66d4421f6c/inference.onnx",
    )

    /** PP-OCRv5 Mobile Latin. */
    private val latin = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0x7AB627L,
            sha256 = "7888113072263cb471b93f66dd5e2ad70548dc526fa1ace760d0d973dd121498",
            fileName = "latin.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx/resolve/89d3a50e2c27e2e7cceeab0e944c25c807d5db4f/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0x1AA1L,
            sha256 = "0bbe984570f597af3638e50bdf2e8276f3ab26a61966096538b3b0d1849f5c84",
            fileName = "latin.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx/resolve/89d3a50e2c27e2e7cceeab0e944c25c807d5db4f/inference.yml",
        ),
    )

    /** PP-OCRv6 Small Han recognition; Ascent maps both Han and Japanese to it. */
    private val han = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0x142DDD2L,
            sha256 = "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
            fileName = "han.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx/resolve/b8f84f0b80c529de40b4fbb3544b84fa7233a513/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0x24C33L,
            sha256 = "ab078671bb49f06228eadccd34f1bb501e157f7a047095ffb943ba81512c77d1",
            fileName = "han.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx/resolve/b8f84f0b80c529de40b4fbb3544b84fa7233a513/inference.yml",
        ),
    )

    private val korean = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0xCCC123L,
            sha256 = "92f0b7785e64fc9090106a241cf4c1eb97472824558272751b88a2a4476d3a08",
            fileName = "korean.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx/resolve/5c6f574b8e2230adf4287b33e736d71b9fabd28e/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0x17727L,
            sha256 = "f757fa1c40e99edcf27e9cce879b93eb2a51fa46f5ef39095689b8c37dd75998",
            fileName = "korean.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx/resolve/5c6f574b8e2230adf4287b33e736d71b9fabd28e/inference.yml",
        ),
    )

    private val cyrillic = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0x7AD09FL,
            sha256 = "5371ee1ddaa7983cc62d0818d99e982b6804638c85e4f960d59a574094e172e5",
            fileName = "cyrillic.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx/resolve/2cef88145434beb8afa9dd82d77d799eb1ad7b29/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0x1B4FL,
            sha256 = "5c76cc91fa98410178a09f498db10050d0ec1634a660053d3005ab7be581f501",
            fileName = "cyrillic.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx/resolve/2cef88145434beb8afa9dd82d77d799eb1ad7b29/inference.yml",
        ),
    )

    private val greek = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0x7726DFL,
            sha256 = "2acf17fcaea2bc81b878e311e6263b8885f48bb03796f75f9f30ed3242bbaa6d",
            fileName = "greek.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx/resolve/8152b89d2ee0e1d4c92decab75fe75e5e3d836b6/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0xCF5L,
            sha256 = "17d85b2fe2d2f24cd4ab07bcbc33e0c126859b956ced36e281dc65e2d0c1f0bf",
            fileName = "greek.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx/resolve/8152b89d2ee0e1d4c92decab75fe75e5e3d836b6/inference.yml",
        ),
    )

    private val arabic = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0x7A0DE3L,
            sha256 = "799113ebf267fbe742deb99eb36e8d42c9ddc5291ceacf92add41b4d52a59110",
            fileName = "arabic.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx/resolve/14aaedcd75825982689ecf5cd64ab33ee083215a/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0x1815L,
            sha256 = "21368419e6c016c31db55d316d59e11c128e1913e6e6fe10287084710043d3a6",
            fileName = "arabic.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx/resolve/14aaedcd75825982689ecf5cd64ab33ee083215a/inference.yml",
        ),
    )

    private val devanagari = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0x78BB77L,
            sha256 = "cb789212ce96c69d3e74728ae4309d179281d68cb3945d0616b67cafab41c986",
            fileName = "devanagari.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx/resolve/251aec19e36739540d35e2cc943f6aa7503b98e5/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0x13A3L,
            sha256 = "9bd172dd26440c8ce94d1cde5d5baea6aefdc7cf3c5c8492e0beedef656d4e54",
            fileName = "devanagari.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx/resolve/251aec19e36739540d35e2cc943f6aa7503b98e5/inference.yml",
        ),
    )

    private val thai = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0x786847L,
            sha256 = "27618be66018f8598ac0a526a593f9f1cebf794e7eded93428e8fb016e537f5f",
            fileName = "thai.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx/resolve/1d4adbbafb1034a2fd6618498575b81ea7b69f69/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0x123BL,
            sha256 = "f6ba7fefc38ca1ff398ddafa75d67d16e0b3757c4e6c833adffee98a981766c9",
            fileName = "thai.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx/resolve/1d4adbbafb1034a2fd6618498575b81ea7b69f69/inference.yml",
        ),
    )

    private val tamil = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0x78537BL,
            sha256 = "c6d2b682d2a0ea4cb1fccdba295976f93fd439964d16cdc666cadef531accbee",
            fileName = "tamil.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx/resolve/0db89798af0d5218fad9ea7ace0557526e9077f1/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0x11E3L,
            sha256 = "88a28f5a1bb30cabe38a0985cb5e6619fa4f0c7c78e57a08274674228c5219a6",
            fileName = "tamil.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx/resolve/0db89798af0d5218fad9ea7ace0557526e9077f1/inference.yml",
        ),
    )

    private val telugu = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0x788687L,
            sha256 = "8238bfc46d4cffe720ed6706e3842802467343497428693ff2bfb4e6b3caa36b",
            fileName = "telugu.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx/resolve/f1197c83430241c58c64b0952b3a80366d04eeba/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0x12BBL,
            sha256 = "acebbe53f1831bf28ddfed75aedf58225d7aa5d09100c1d5a9140a2a53b137ce",
            fileName = "telugu.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx/resolve/f1197c83430241c58c64b0952b3a80366d04eeba/inference.yml",
        ),
    )

    /** PP-OCRv6 Tiny quick-recognition model used by Ascent's quick Latin route. */
    val quickLatin = AscentRecognitionPack(
        recognition = AscentModelFile(
            expectedBytes = 0x44182FL,
            sha256 = "9ef676d6ed3c88256a2d92c640c44f25b0c40947e111b14b8be8f594091563e6",
            fileName = "quick.onnx",
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx/resolve/2612ab37152ae0a677521bae4e1e3d4fb4cf7c30/inference.onnx",
        ),
        dictionary = AscentModelFile(
            expectedBytes = 0xD913L,
            sha256 = "66170210bad538e83fff3c4a3867e547d6bf20b50d64b20347c4b913f3034ea1",
            fileName = "quick.yml",
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx/resolve/2612ab37152ae0a677521bae4e1e3d4fb4cf7c30/inference.yml",
        ),
    )

    val byScript: Map<AscentOcrScript, AscentRecognitionPack> = mapOf(
        AscentOcrScript.LATIN to latin,
        AscentOcrScript.HAN to han,
        AscentOcrScript.JAPANESE to han,
        AscentOcrScript.KOREAN to korean,
        AscentOcrScript.CYRILLIC to cyrillic,
        AscentOcrScript.GREEK to greek,
        AscentOcrScript.ARABIC to arabic,
        AscentOcrScript.DEVANAGARI to devanagari,
        AscentOcrScript.THAI to thai,
        AscentOcrScript.TAMIL to tamil,
        AscentOcrScript.TELUGU to telugu,
    )

    val allFiles: List<AscentModelFile> =
        listOf(detector) +
            byScript.values.distinct().flatMap {
                listOf(it.recognition, it.dictionary)
            } +
            listOf(quickLatin.recognition, quickLatin.dictionary)

    fun pack(script: AscentOcrScript): AscentRecognitionPack =
        byScript.getValue(script)
}
