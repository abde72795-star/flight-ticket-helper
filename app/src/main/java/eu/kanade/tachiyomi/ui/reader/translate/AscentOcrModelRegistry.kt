package eu.kanade.tachiyomi.ui.reader.translate

import java.io.File
import java.security.MessageDigest

/**
 * Exact model descriptors transcribed from Ascent a9i's registry.
 *
 * The revision, remote path, expected byte length and SHA-256 below are the
 * values embedded by Ascent. Local filenames remain the names consumed by
 * Shinpo's current ONNX adapter; they do not alter the downloaded bytes.
 */
internal object AscentOcrModelRegistry {

    data class Asset(
        val repository: String,
        val localFileName: String,
        val revision: String,
        val remoteFileName: String,
        val expectedBytes: Long,
        val sha256: String,
    ) {
        val url: String
            get() = "https://huggingface.co/$repository/resolve/$revision/$remoteFileName"
    }

    private fun asset(
        repository: String,
        localFileName: String,
        revision: String,
        expectedBytes: Long,
        sha256: String,
    ) = Asset(
        repository = repository,
        localFileName = localFileName,
        revision = revision,
        remoteFileName = if (localFileName == "inference.yml") "inference.yml" else "inference.onnx",
        expectedBytes = expectedBytes,
        sha256 = sha256,
    )

    val detector = asset(
        repository = "PaddlePaddle/PP-OCRv6_tiny_det_onnx",
        localFileName = "inference.onnx",
        revision = "2ba1506c0380b8f0b03dd142459aac66d4421f6c",
        expectedBytes = 1_780_590L,
        sha256 = "193bab7a04fca699a6c82e6abb5b81bdb28177f0abd4062552b04908dafb19f8",
    )

    val recognisers: Map<String, List<Asset>> = listOf(
        asset(
            "PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx",
            "inference.onnx",
            "89d3a50e2c27e2e7cceeab0e944c25c807d5db4f",
            8_042_023L,
            "7888113072263cb471b93f66dd5e2ad70548dc526fa1ace760d0d973dd121498",
        ),
        asset(
            "PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx",
            "inference.yml",
            "89d3a50e2c27e2e7cceeab0e944c25c807d5db4f",
            6_817L,
            "0bbe984570f597af3638e50bdf2e8276f3ab26a61966096538b3b0d1849f5c84",
        ),
        asset(
            "PaddlePaddle/PP-OCRv6_small_rec_onnx",
            "inference.onnx",
            "b8f84f0b80c529de40b4fbb3544b84fa7233a513",
            21_159_378L,
            "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
        ),
        asset(
            "PaddlePaddle/PP-OCRv6_small_rec_onnx",
            "inference.yml",
            "b8f84f0b80c529de40b4fbb3544b84fa7233a513",
            150_579L,
            "ab078671bb49f06228eadccd34f1bb501e157f7a047095ffb943ba81512c77d1",
        ),
        asset(
            "PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx",
            "inference.onnx",
            "5c6f574b8e2230adf4287b33e736d71b9fabd28e",
            13_418_787L,
            "92f0b7785e64fc9090106a241cf4c1eb97472824558272751b88a2a4476d3a08",
        ),
        asset(
            "PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx",
            "inference.yml",
            "5c6f574b8e2230adf4287b33e736d71b9fabd28e",
            96_039L,
            "f757fa1c40e99edcf27e9cce879b93eb2a51fa46f5ef39095689b8c37dd75998",
        ),
        asset(
            "PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx",
            "inference.onnx",
            "2cef88145434beb8afa9dd82d77d799eb1ad7b29",
            8_048_799L,
            "5371ee1ddaa7983cc62d0818d99e982b6804638c85e4f960d59a574094e172e5",
        ),
        asset(
            "PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx",
            "inference.yml",
            "2cef88145434beb8afa9dd82d77d799eb1ad7b29",
            6_991L,
            "5c76cc91fa98410178a09f498db10050d0ec1634a660053d3005ab7be581f501",
        ),
        asset(
            "PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx",
            "inference.onnx",
            "8152b89d2ee0e1d4c92decab75fe75e5e3d836b6",
            7_808_735L,
            "2acf17fcaea2bc81b878e311e6263b8885f48bb03796f75f9f30ed3242bbaa6d",
        ),
        asset(
            "PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx",
            "inference.yml",
            "8152b89d2ee0e1d4c92decab75fe75e5e3d836b6",
            3_317L,
            "17d85b2fe2d2f24cd4ab07bcbc33e0c126859b956ced36e281dc65e2d0c1f0bf",
        ),
        asset(
            "PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx",
            "inference.onnx",
            "14aaedcd75825982689ecf5cd64ab33ee083215a",
            7_998_947L,
            "799113ebf267fbe742deb99eb36e8d42c9ddc5291ceacf92add41b4d52a59110",
        ),
        asset(
            "PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx",
            "inference.yml",
            "14aaedcd75825982689ecf5cd64ab33ee083215a",
            6_165L,
            "21368419e6c016c31db55d316d59e11c128e1913e6e6fe10287084710043d3a6",
        ),
        asset(
            "PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx",
            "inference.onnx",
            "251aec19e36739540d35e2cc943f6aa7503b98e5",
            7_912_311L,
            "cb789212ce96c69d3e74728ae4309d179281d68cb3945d0616b67cafab41c986",
        ),
        asset(
            "PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx",
            "inference.yml",
            "251aec19e36739540d35e2cc943f6aa7503b98e5",
            5_027L,
            "9bd172dd26440c8ce94d1cde5d5baea6aefdc7cf3c5c8492e0beedef656d4e54",
        ),
        asset(
            "PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx",
            "inference.onnx",
            "1d4adbbafb1034a2fd6618498575b81ea7b69f69",
            7_891_015L,
            "27618be66018f8598ac0a526a593f9f1cebf794e7eded93428e8fb016e537f5f",
        ),
        asset(
            "PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx",
            "inference.yml",
            "1d4adbbafb1034a2fd6618498575b81ea7b69f69",
            4_667L,
            "f6ba7fefc38ca1ff398ddafa75d67d16e0b3757c4e6c833adffee98a981766c9",
        ),
        asset(
            "PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx",
            "inference.onnx",
            "0db89798af0d5218fad9ea7ace0557526e9077f1",
            7_885_691L,
            "c6d2b682d2a0ea4cb1fccdba295976f93fd439964d16cdc666cadef531accbee",
        ),
        asset(
            "PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx",
            "inference.yml",
            "0db89798af0d5218fad9ea7ace0557526e9077f1",
            4_579L,
            "88a28f5a1bb30cabe38a0985cb5e6619fa4f0c7c78e57a08274674228c5219a6",
        ),
        asset(
            "PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx",
            "inference.onnx",
            "f1197c83430241c58c64b0952b3a80366d04eeba",
            7_898_759L,
            "8238bfc46d4cffe720ed6706e3842802467343497428693ff2bfb4e6b3caa36b",
        ),
        asset(
            "PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx",
            "inference.yml",
            "f1197c83430241c58c64b0952b3a80366d04eeba",
            4_795L,
            "acebbe53f1831bf28ddfed75aedf58225d7aa5d09100c1d5a9140a2a53b137ce",
        ),
    ).associateBy { "${it.repository}/${it.localFileName}" }

    val quickRecognizer = listOf(
        asset(
            "PaddlePaddle/PP-OCRv6_tiny_rec_onnx",
            "inference.onnx",
            "2612ab37152ae0a677521bae4e1e3d4fb4cf7c30",
            4_462_639L,
            "9ef676d6ed3c88256a2d92c640c44f25b0c40947e111b14b8be8f594091563e6",
        ),
        asset(
            "PaddlePaddle/PP-OCRv6_tiny_rec_onnx",
            "inference.yml",
            "2612ab37152ae0a677521bae4e1e3d4fb4cf7c30",
            55_571L,
            "66170210bad538e83fff3c4a3867e547d6bf20b50d64b20347c4b913f3034ea1",
        ),
    ).associateBy { "${it.repository}/${it.localFileName}" }

    private val allAssets = buildMap {
        put("${detector.repository}/${detector.localFileName}", detector)
        putAll(recognisers)
        putAll(quickRecognizer)
    }

    fun find(repository: String, fileName: String): Asset? =
        allAssets["$repository/$fileName"]

    fun verify(file: File, asset: Asset) {
        check(file.isFile) { "Ascent OCR asset is missing: ${file.name}" }
        check(file.length() == asset.expectedBytes) {
            "Ascent OCR asset size mismatch for ${file.name}: expected ${asset.expectedBytes}, got ${file.length()}"
        }
        val actual = sha256(file)
        check(actual.equals(asset.sha256, ignoreCase = true)) {
            "Ascent OCR asset SHA-256 mismatch for ${file.name}"
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
