package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Exact model registry from Ascent a9i.<clinit>().
 *
 * Source: abde72795-star/dex, ascent-diagnostic-experiment,
 * diagnostic-output/reader-source/smali_classes4/a9i.smali
 *
 * Sizes are kept as hexadecimal source literals. URLs pin immutable Hugging Face
 * revisions and SHA-256 values are copied from the original z8i descriptors.
 */
internal object AscentOcrModelRegistry {

    data class ModelFile(
        val fileName: String,
        val expectedBytes: Long,
        val downloadUrl: String,
        val sha256: String,
    ) {
        init {
            require(fileName.isNotBlank() && !fileName.contains('/'))
            require(expectedBytes > 0L)
            require(downloadUrl.startsWith("https://huggingface.co/"))
            require(sha256.matches(SHA_256_PATTERN))
        }
    }

    data class Recognizer(
        val model: ModelFile,
        val dictionary: ModelFile,
        val reverseOutput: Boolean = false,
    )

    enum class Language {
        AUTO,
        LATIN,
        CHINESE,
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

    private val SHA_256_PATTERN = Regex("^[a-f0-9]{64}${'    val detector = ModelFile(
        fileName = "det.onnx",
        expectedBytes = 0x1B2B6EL,
        downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_det_onnx/resolve/2ba1506c0380b8f0b03dd142459aac66d4421f6c/inference.onnx",
        sha256 = "193bab7a04fca699a6c82e6abb5b81bdb28177f0abd4062552b04908dafb19f8",
    )

    val latin = Recognizer(
        model = ModelFile(
            fileName = "latin.onnx",
            expectedBytes = 0x7AB627L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx/resolve/89d3a50e2c27e2e7cceeab0e944c25c807d5db4f/inference.onnx",
            sha256 = "7888113072263cb471b93f66dd5e2ad70548dc526fa1ace760d0d973dd121498",
        ),
        dictionary = ModelFile(
            fileName = "latin.yml",
            expectedBytes = 0x1AA1L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx/resolve/89d3a50e2c27e2e7cceeab0e944c25c807d5db4f/inference.yml",
            sha256 = "0bbe984570f597af3638e50bdf2e8276f3ab26a61966096538b3b0d1849f5c84",
        ),
    )

    val han = Recognizer(
        model = ModelFile(
            fileName = "han.onnx",
            expectedBytes = 0x142DDD2L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx/resolve/b8f84f0b80c529de40b4fbb3544b84fa7233a513/inference.onnx",
            sha256 = "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
        ),
        dictionary = ModelFile(
            fileName = "han.yml",
            expectedBytes = 0x24C33L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx/resolve/b8f84f0b80c529de40b4fbb3544b84fa7233a513/inference.yml",
            sha256 = "ab078671bb49f06228eadccd34f1bb501e157f7a047095ffb943ba81512c77d1",
        ),
    )

    val korean = Recognizer(
        model = ModelFile(
            fileName = "korean.onnx",
            expectedBytes = 0xCCC123L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx/resolve/5c6f574b8e2230adf4287b33e736d71b9fabd28e/inference.onnx",
            sha256 = "92f0b7785e64fc9090106a241cf4c1eb97472824558272751b88a2a4476d3a08",
        ),
        dictionary = ModelFile(
            fileName = "korean.yml",
            expectedBytes = 0x17727L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx/resolve/5c6f574b8e2230adf4287b33e736d71b9fabd28e/inference.yml",
            sha256 = "f757fa1c40e99edcf27e9cce879b93eb2a51fa46f5ef39095689b8c37dd75998",
        ),
    )

    val cyrillic = Recognizer(
        model = ModelFile(
            fileName = "cyrillic.onnx",
            expectedBytes = 0x7AD09FL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx/resolve/2cef88145434beb8afa9dd82d77d799eb1ad7b29/inference.onnx",
            sha256 = "5371ee1ddaa7983cc62d0818d99e982b6804638c85e4f960d59a574094e172e5",
        ),
        dictionary = ModelFile(
            fileName = "cyrillic.yml",
            expectedBytes = 0x1B4FL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx/resolve/2cef88145434beb8afa9dd82d77d799eb1ad7b29/inference.yml",
            sha256 = "5c76cc91fa98410178a09f498db10050d0ec1634a660053d3005ab7be581f501",
        ),
    )

    val greek = Recognizer(
        model = ModelFile(
            fileName = "greek.onnx",
            expectedBytes = 0x7726DFL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx/resolve/8152b89d2ee0e1d4c92decab75fe75e5e3d836b6/inference.onnx",
            sha256 = "2acf17fcaea2bc81b878e311e6263b8885f48bb03796f75f9f30ed3242bbaa6d",
        ),
        dictionary = ModelFile(
            fileName = "greek.yml",
            expectedBytes = 0xCF5L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx/resolve/8152b89d2ee0e1d4c92decab75fe75e5e3d836b6/inference.yml",
            sha256 = "17d85b2fe2d2f24cd4ab07bcbc33e0c126859b956ced36e281dc65e2d0c1f0bf",
        ),
    )

    val arabic = Recognizer(
        model = ModelFile(
            fileName = "arabic.onnx",
            expectedBytes = 0x7A0DE3L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx/resolve/14aaedcd75825982689ecf5cd64ab33ee083215a/inference.onnx",
            sha256 = "799113ebf267fbe742deb99eb36e8d42c9ddc5291ceacf92add41b4d52a59110",
        ),
        dictionary = ModelFile(
            fileName = "arabic.yml",
            expectedBytes = 0x1815L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx/resolve/14aaedcd75825982689ecf5cd64ab33ee083215a/inference.yml",
            sha256 = "21368419e6c016c31db55d316d59e11c128e1913e6e6fe10287084710043d3a6",
        ),
        reverseOutput = true,
    )

    val devanagari = Recognizer(
        model = ModelFile(
            fileName = "devanagari.onnx",
            expectedBytes = 0x78BB77L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx/resolve/251aec19e36739540d35e2cc943f6aa7503b98e5/inference.onnx",
            sha256 = "cb789212ce96c69d3e74728ae4309d179281d68cb3945d0616b67cafab41c986",
        ),
        dictionary = ModelFile(
            fileName = "devanagari.yml",
            expectedBytes = 0x13A3L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx/resolve/251aec19e36739540d35e2cc943f6aa7503b98e5/inference.yml",
            sha256 = "9bd172dd26440c8ce94d1cde5d5baea6aefdc7cf3c5c8492e0beedef656d4e54",
        ),
    )

    val thai = Recognizer(
        model = ModelFile(
            fileName = "thai.onnx",
            expectedBytes = 0x786847L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx/resolve/1d4adbbafb1034a2fd6618498575b81ea7b69f69/inference.onnx",
            sha256 = "27618be66018f8598ac0a526a593f9f1cebf794e7eded93428e8fb016e537f5f",
        ),
        dictionary = ModelFile(
            fileName = "thai.yml",
            expectedBytes = 0x123BL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx/resolve/1d4adbbafb1034a2fd6618498575b81ea7b69f69/inference.yml",
            sha256 = "f6ba7fefc38ca1ff398ddafa75d67d16e0b3757c4e6c833adffee98a981766c9",
        ),
    )

    val tamil = Recognizer(
        model = ModelFile(
            fileName = "tamil.onnx",
            expectedBytes = 0x78537BL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx/resolve/0db89798af0d5218fad9ea7ace0557526e9077f1/inference.onnx",
            sha256 = "c6d2b682d2a0ea4cb1fccdba295976f93fd439964d16cdc666cadef531accbee",
        ),
        dictionary = ModelFile(
            fileName = "tamil.yml",
            expectedBytes = 0x11E3L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx/resolve/0db89798af0d5218fad9ea7ace0557526e9077f1/inference.yml",
            sha256 = "88a28f5a1bb30cabe38a0985cb5e6619fa4f0c7c78e57a08274674228c5219a6",
        ),
    )

    val telugu = Recognizer(
        model = ModelFile(
            fileName = "telugu.onnx",
            expectedBytes = 0x788687L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx/resolve/f1197c83430241c58c64b0952b3a80366d04eeba/inference.onnx",
            sha256 = "8238bfc46d4cffe720ed6706e3842802467343497428693ff2bfb4e6b3caa36b",
        ),
        dictionary = ModelFile(
            fileName = "telugu.yml",
            expectedBytes = 0x12BBL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx/resolve/f1197c83430241c58c64b0952b3a80366d04eeba/inference.yml",
            sha256 = "acebbe53f1831bf28ddfed75aedf58225d7aa5d09100c1d5a9140a2a53b137ce",
        ),
    )

    val quick = Recognizer(
        model = ModelFile(
            fileName = "quick.onnx",
            expectedBytes = 0x44182FL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx/resolve/2612ab37152ae0a677521bae4e1e3d4fb4cf7c30/inference.onnx",
            sha256 = "9ef676d6ed3c88256a2d92c640c44f25b0c40947e111b14b8be8f594091563e6",
        ),
        dictionary = ModelFile(
            fileName = "quick.yml",
            expectedBytes = 0xD913L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx/resolve/2612ab37152ae0a677521bae4e1e3d4fb4cf7c30/inference.yml",
            sha256 = "66170210bad538e83fff3c4a3867e547d6bf20b50d64b20347c4b913f3034ea1",
        ),
    )

    /**
     * a9i.c maps the source enum ordinals as follows:
     * e=Latin, f/g=Han (Chinese/Japanese share the exact same descriptor),
     * h=Korean, i=Cyrillic, j=Greek, k=Arabic, l=Devanagari,
     * m=Thai, n=Tamil, o=Telugu.
     *
     * AUTO is deliberately absent: znh resolves AUTO before selecting a recognizer.
     */
    val recognizers: Map<Language, Recognizer> = mapOf(
        Language.LATIN to latin,
        Language.CHINESE to han,
        Language.JAPANESE to han,
        Language.KOREAN to korean,
        Language.CYRILLIC to cyrillic,
        Language.GREEK to greek,
        Language.ARABIC to arabic,
        Language.DEVANAGARI to devanagari,
        Language.THAI to thai,
        Language.TAMIL to tamil,
        Language.TELUGU to telugu,
    )

    val allFiles: List<ModelFile> = buildList {
        add(detector)
        recognizers.values.distinct().forEach {
            add(it.model)
            add(it.dictionary)
        }
        add(quick.model)
        add(quick.dictionary)
    }

    fun recognizer(language: Language): Recognizer? = recognizers[language]

}
}")

    val detector = ModelFile(
        fileName = "det.onnx",
        expectedBytes = 0x1B2B6EL,
        downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_det_onnx/resolve/2ba1506c0380b8f0b03dd142459aac66d4421f6c/inference.onnx",
        sha256 = "193bab7a04fca699a6c82e6abb5b81bdb28177f0abd4062552b04908dafb19f8",
    )

    val latin = Recognizer(
        model = ModelFile(
            fileName = "latin.onnx",
            expectedBytes = 0x7AB627L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx/resolve/89d3a50e2c27e2e7cceeab0e944c25c807d5db4f/inference.onnx",
            sha256 = "7888113072263cb471b93f66dd5e2ad70548dc526fa1ace760d0d973dd121498",
        ),
        dictionary = ModelFile(
            fileName = "latin.yml",
            expectedBytes = 0x1AA1L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx/resolve/89d3a50e2c27e2e7cceeab0e944c25c807d5db4f/inference.yml",
            sha256 = "0bbe984570f597af3638e50bdf2e8276f3ab26a61966096538b3b0d1849f5c84",
        ),
    )

    val han = Recognizer(
        model = ModelFile(
            fileName = "han.onnx",
            expectedBytes = 0x142DDD2L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx/resolve/b8f84f0b80c529de40b4fbb3544b84fa7233a513/inference.onnx",
            sha256 = "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
        ),
        dictionary = ModelFile(
            fileName = "han.yml",
            expectedBytes = 0x24C33L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx/resolve/b8f84f0b80c529de40b4fbb3544b84fa7233a513/inference.yml",
            sha256 = "ab078671bb49f06228eadccd34f1bb501e157f7a047095ffb943ba81512c77d1",
        ),
    )

    val korean = Recognizer(
        model = ModelFile(
            fileName = "korean.onnx",
            expectedBytes = 0xCCC123L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx/resolve/5c6f574b8e2230adf4287b33e736d71b9fabd28e/inference.onnx",
            sha256 = "92f0b7785e64fc9090106a241cf4c1eb97472824558272751b88a2a4476d3a08",
        ),
        dictionary = ModelFile(
            fileName = "korean.yml",
            expectedBytes = 0x17727L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx/resolve/5c6f574b8e2230adf4287b33e736d71b9fabd28e/inference.yml",
            sha256 = "f757fa1c40e99edcf27e9cce879b93eb2a51fa46f5ef39095689b8c37dd75998",
        ),
    )

    val cyrillic = Recognizer(
        model = ModelFile(
            fileName = "cyrillic.onnx",
            expectedBytes = 0x7AD09FL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx/resolve/2cef88145434beb8afa9dd82d77d799eb1ad7b29/inference.onnx",
            sha256 = "5371ee1ddaa7983cc62d0818d99e982b6804638c85e4f960d59a574094e172e5",
        ),
        dictionary = ModelFile(
            fileName = "cyrillic.yml",
            expectedBytes = 0x1B4FL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx/resolve/2cef88145434beb8afa9dd82d77d799eb1ad7b29/inference.yml",
            sha256 = "5c76cc91fa98410178a09f498db10050d0ec1634a660053d3005ab7be581f501",
        ),
    )

    val greek = Recognizer(
        model = ModelFile(
            fileName = "greek.onnx",
            expectedBytes = 0x7726DFL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx/resolve/8152b89d2ee0e1d4c92decab75fe75e5e3d836b6/inference.onnx",
            sha256 = "2acf17fcaea2bc81b878e311e6263b8885f48bb03796f75f9f30ed3242bbaa6d",
        ),
        dictionary = ModelFile(
            fileName = "greek.yml",
            expectedBytes = 0xCF5L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx/resolve/8152b89d2ee0e1d4c92decab75fe75e5e3d836b6/inference.yml",
            sha256 = "17d85b2fe2d2f24cd4ab07bcbc33e0c126859b956ced36e281dc65e2d0c1f0bf",
        ),
    )

    val arabic = Recognizer(
        model = ModelFile(
            fileName = "arabic.onnx",
            expectedBytes = 0x7A0DE3L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx/resolve/14aaedcd75825982689ecf5cd64ab33ee083215a/inference.onnx",
            sha256 = "799113ebf267fbe742deb99eb36e8d42c9ddc5291ceacf92add41b4d52a59110",
        ),
        dictionary = ModelFile(
            fileName = "arabic.yml",
            expectedBytes = 0x1815L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx/resolve/14aaedcd75825982689ecf5cd64ab33ee083215a/inference.yml",
            sha256 = "21368419e6c016c31db55d316d59e11c128e1913e6e6fe10287084710043d3a6",
        ),
        reverseOutput = true,
    )

    val devanagari = Recognizer(
        model = ModelFile(
            fileName = "devanagari.onnx",
            expectedBytes = 0x78BB77L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx/resolve/251aec19e36739540d35e2cc943f6aa7503b98e5/inference.onnx",
            sha256 = "cb789212ce96c69d3e74728ae4309d179281d68cb3945d0616b67cafab41c986",
        ),
        dictionary = ModelFile(
            fileName = "devanagari.yml",
            expectedBytes = 0x13A3L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx/resolve/251aec19e36739540d35e2cc943f6aa7503b98e5/inference.yml",
            sha256 = "9bd172dd26440c8ce94d1cde5d5baea6aefdc7cf3c5c8492e0beedef656d4e54",
        ),
    )

    val thai = Recognizer(
        model = ModelFile(
            fileName = "thai.onnx",
            expectedBytes = 0x786847L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx/resolve/1d4adbbafb1034a2fd6618498575b81ea7b69f69/inference.onnx",
            sha256 = "27618be66018f8598ac0a526a593f9f1cebf794e7eded93428e8fb016e537f5f",
        ),
        dictionary = ModelFile(
            fileName = "thai.yml",
            expectedBytes = 0x123BL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx/resolve/1d4adbbafb1034a2fd6618498575b81ea7b69f69/inference.yml",
            sha256 = "f6ba7fefc38ca1ff398ddafa75d67d16e0b3757c4e6c833adffee98a981766c9",
        ),
    )

    val tamil = Recognizer(
        model = ModelFile(
            fileName = "tamil.onnx",
            expectedBytes = 0x78537BL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx/resolve/0db89798af0d5218fad9ea7ace0557526e9077f1/inference.onnx",
            sha256 = "c6d2b682d2a0ea4cb1fccdba295976f93fd439964d16cdc666cadef531accbee",
        ),
        dictionary = ModelFile(
            fileName = "tamil.yml",
            expectedBytes = 0x11E3L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx/resolve/0db89798af0d5218fad9ea7ace0557526e9077f1/inference.yml",
            sha256 = "88a28f5a1bb30cabe38a0985cb5e6619fa4f0c7c78e57a08274674228c5219a6",
        ),
    )

    val telugu = Recognizer(
        model = ModelFile(
            fileName = "telugu.onnx",
            expectedBytes = 0x788687L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx/resolve/f1197c83430241c58c64b0952b3a80366d04eeba/inference.onnx",
            sha256 = "8238bfc46d4cffe720ed6706e3842802467343497428693ff2bfb4e6b3caa36b",
        ),
        dictionary = ModelFile(
            fileName = "telugu.yml",
            expectedBytes = 0x12BBL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx/resolve/f1197c83430241c58c64b0952b3a80366d04eeba/inference.yml",
            sha256 = "acebbe53f1831bf28ddfed75aedf58225d7aa5d09100c1d5a9140a2a53b137ce",
        ),
    )

    val quick = Recognizer(
        model = ModelFile(
            fileName = "quick.onnx",
            expectedBytes = 0x44182FL,
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx/resolve/2612ab37152ae0a677521bae4e1e3d4fb4cf7c30/inference.onnx",
            sha256 = "9ef676d6ed3c88256a2d92c640c44f25b0c40947e111b14b8be8f594091563e6",
        ),
        dictionary = ModelFile(
            fileName = "quick.yml",
            expectedBytes = 0xD913L,
            downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx/resolve/2612ab37152ae0a677521bae4e1e3d4fb4cf7c30/inference.yml",
            sha256 = "66170210bad538e83fff3c4a3867e547d6bf20b50d64b20347c4b913f3034ea1",
        ),
    )

    /**
     * a9i.c maps the source enum ordinals as follows:
     * e=Latin, f/g=Han (Chinese/Japanese share the exact same descriptor),
     * h=Korean, i=Cyrillic, j=Greek, k=Arabic, l=Devanagari,
     * m=Thai, n=Tamil, o=Telugu.
     *
     * AUTO is deliberately absent: znh resolves AUTO before selecting a recognizer.
     */
    val recognizers: Map<Language, Recognizer> = mapOf(
        Language.LATIN to latin,
        Language.CHINESE to han,
        Language.JAPANESE to han,
        Language.KOREAN to korean,
        Language.CYRILLIC to cyrillic,
        Language.GREEK to greek,
        Language.ARABIC to arabic,
        Language.DEVANAGARI to devanagari,
        Language.THAI to thai,
        Language.TAMIL to tamil,
        Language.TELUGU to telugu,
    )

    val allFiles: List<ModelFile> = buildList {
        add(detector)
        recognizers.values.distinct().forEach {
            add(it.model)
            add(it.dictionary)
        }
        add(quick.model)
        add(quick.dictionary)
    }

    fun recognizer(language: Language): Recognizer? = recognizers[language]

}
