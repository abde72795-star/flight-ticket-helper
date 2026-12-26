// Adapted from nihui/ncnn-android-ppocrv5 (BSD-3-Clause).
#include <android/asset_manager_jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>
#include <opencv2/core/core.hpp>
#include <opencv2/imgproc/imgproc.hpp>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>
#include "ppocrv5.h"
#include "ppocrv5_dict.h"

// KMK -->
#include <platform.h>
#if defined(SHINPO_ENABLE_NCNN_VULKAN) && SHINPO_ENABLE_NCNN_VULKAN
#if !defined(NCNN_VULKAN) || !(NCNN_VULKAN)
#error "Shinpo requires an NCNN build with Vulkan enabled"
#endif
#include <gpu.h>
#define SHINPO_VULKAN 1
#else
#define SHINPO_VULKAN 0
#endif
// KMK <--

static std::unique_ptr<PPOCRv5> g_ocr;
static std::mutex g_mutex;
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "KodomoPP-OCRv5-NCNN", __VA_ARGS__)

// KMK -->
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "KodomoPP-OCRv5-NCNN", __VA_ARGS__)

// Everything below is guarded by g_mutex.
static bool g_gpu_instance_initialized = false;
static bool g_using_vulkan = false;
static std::string g_model_directory;

static long long now_ms()
{
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}

static void release_locked()
{
    g_ocr.reset(); // the nets and their GPU buffers go before the instance
#if SHINPO_VULKAN
    if (g_gpu_instance_initialized) ncnn::destroy_gpu_instance();
#endif
    g_gpu_instance_initialized = false;
    g_using_vulkan = false;
}

static std::unique_ptr<PPOCRv5> load_engine(const std::string& directory, bool use_gpu)
{
    const std::string detParam = directory + "/PP_OCRv5_mobile_det.ncnn.param";
    const std::string detModel = directory + "/PP_OCRv5_mobile_det.ncnn.bin";
    const std::string recParam = directory + "/PP_OCRv5_mobile_rec.ncnn.param";
    const std::string recModel = directory + "/PP_OCRv5_mobile_rec.ncnn.bin";
    const char* backend = use_gpu ? "Vulkan" : "CPU";

    std::unique_ptr<PPOCRv5> candidate(new PPOCRv5());
    // The C++ path-based loader keeps model files outside the APK, in app-private storage. FP32 on both backends.
    const int rc = candidate->load(
        detParam.c_str(), detModel.c_str(),
        recParam.c_str(), recModel.c_str(), false, use_gpu);
    if (rc != 0) { LOGE("model load failed on %s: %d", backend, rc); return nullptr; }
    if (use_gpu && !candidate->using_vulkan()) { LOGE("ncnn did not put both models on Vulkan"); return nullptr; }
    // Strips are read at their own resolution (up to 2048 px), like the ONNX engine.
    candidate->set_target_size(2048);
    return candidate;
}

// Leaves g_ocr empty, and no GPU instance behind, unless both models run on Vulkan.
static void load_vulkan_locked(const std::string& directory)
{
#if SHINPO_VULKAN
    const long long started = now_ms();
    // Set before the call: even a failed creation has to be destroyed before the next attempt.
    g_gpu_instance_initialized = true;
    const int created = ncnn::create_gpu_instance();
    // get_gpu_count() would create an instance by itself, so it is only asked after a successful one.
    const int gpuCount = created == 0 ? ncnn::get_gpu_count() : 0;
    LOGI("Vulkan instance: rc=%d gpuCount=%d time=%lld ms", created, gpuCount, now_ms() - started);
    const bool useGpu = gpuCount > 0;
    if (useGpu) g_ocr = load_engine(directory, true);
    if (g_ocr) { g_using_vulkan = true; return; }
    LOGI("CPU fallback: %s", created != 0 ? "GPU instance creation failed"
        : !useGpu ? "no Vulkan device" : "DET/REC did not load on the GPU");
    release_locked();
#else
    (void)directory;
    LOGI("CPU fallback: built without Vulkan");
#endif
}

static void throw_java(JNIEnv* env, const char* type, const char* message)
{
    jclass exceptionClass = env->FindClass(type);
    if (exceptionClass) env->ThrowNew(exceptionClass, message);
}

// IllegalStateException tells Kotlin that the CPU engine is ready and the page may be read once more.
static void fail_gpu_locked(JNIEnv* env)
{
    LOGE("Vulkan inference failed; reloading the same models on the CPU");
    release_locked();
    g_ocr = load_engine(g_model_directory, false);
    if (g_ocr) throw_java(env, "java/lang/IllegalStateException", "Vulkan inference failed; the CPU engine is loaded");
    else throw_java(env, "java/lang/RuntimeException", "Vulkan inference failed and the CPU engine could not be loaded");
}
// KMK <--

extern "C" JNIEXPORT jboolean JNICALL
Java_eu_kanade_tachiyomi_ui_reader_translate_NcnnPaddleOcrEngine_nativeInit(JNIEnv* env, jobject, jstring modelDirectory, jboolean useVulkan)
{
    std::lock_guard<std::mutex> guard(g_mutex);
    if (g_ocr) return JNI_TRUE;
    if (!modelDirectory) return JNI_FALSE;

    const char* rawDirectory = env->GetStringUTFChars(modelDirectory, nullptr);
    if (!rawDirectory) return JNI_FALSE;
    const std::string directory(rawDirectory);
    env->ReleaseStringUTFChars(modelDirectory, rawDirectory);

    // KMK -->
    const long long started = now_ms();
    const bool vulkanRequested = useVulkan == JNI_TRUE;
    if (vulkanRequested) load_vulkan_locked(directory);
    if (!g_ocr) g_ocr = load_engine(directory, false);
    if (!g_ocr) return JNI_FALSE;
    g_model_directory = directory;
    LOGI("engine ready: vulkanRequested=%d vulkanBuilt=%d vulkanEnabled=%d time=%lld ms",
        vulkanRequested ? 1 : 0, SHINPO_VULKAN, g_using_vulkan ? 1 : 0, now_ms() - started);
    // KMK <--
    return JNI_TRUE;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_eu_kanade_tachiyomi_ui_reader_translate_NcnnPaddleOcrEngine_nativeRecognise(JNIEnv* env, jobject, jobject bitmap, jfloat detectorConfidenceThreshold)
{
    std::lock_guard<std::mutex> guard(g_mutex);
    jclass stringClass = env->FindClass("java/lang/String");
    // KMK --> an empty array means "no text"; every failure is thrown
    const auto fail = [env](const char* message) -> jobjectArray {
        LOGE("%s", message);
        throw_java(env, "java/lang/RuntimeException", message);
        return nullptr;
    };
    if (!g_ocr || !bitmap) return fail("NCNN engine is not loaded");
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return fail("Could not read the bitmap info");
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) return fail("Could not lock the bitmap pixels");
    cv::Mat rgb;
    if (info.format == ANDROID_BITMAP_FORMAT_RGBA_8888) {
        cv::Mat rgba(info.height, info.width, CV_8UC4, pixels);
        cv::cvtColor(rgba, rgb, cv::COLOR_RGBA2RGB);
    } else if (info.format == ANDROID_BITMAP_FORMAT_RGB_565) {
        cv::Mat rgb565(info.height, info.width, CV_8UC2, pixels);
        cv::cvtColor(rgb565, rgb, cv::COLOR_BGR5652RGB);
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    if (rgb.empty()) return fail("Unsupported bitmap format");
    std::vector<Object> objects;
    const long long detStarted = now_ms();
    if (g_ocr->detect(rgb, objects, detectorConfidenceThreshold) != 0) {
        if (!g_using_vulkan) return fail("NCNN text detection failed on the CPU");
        fail_gpu_locked(env);
        return nullptr;
    }
    const long long recStarted = now_ms();
    size_t recognitionFailures = 0;
    std::vector<std::string> rows;
    for (Object& object : objects) {
        if (g_ocr->recognize(rgb, object) != 0) {
            if (g_using_vulkan) {
                fail_gpu_locked(env);
                return nullptr;
            }
            ++recognitionFailures;
            continue;
        }
        if (object.text.empty()) continue;
        std::string text;
        float recognition_confidence_sum = 0.f;
        int recognition_confidence_count = 0;
        for (const Character& ch : object.text) {
            if (ch.id >= 0 && ch.id < character_dict_size) text += character_dict[ch.id];
            else if (ch.id == character_dict_size) text += " ";
            if (std::isfinite(ch.prob) && ch.prob >= 0.f && ch.prob <= 1.f) {
                recognition_confidence_sum += ch.prob;
                ++recognition_confidence_count;
            }
        }
        if (text.empty()) continue;
        const float recognition_confidence = recognition_confidence_count > 0
            ? recognition_confidence_sum / recognition_confidence_count
            : object.prob;
        const float combined_confidence = std::min(object.prob, recognition_confidence);
        cv::Rect box = object.rrect.boundingRect() & cv::Rect(0, 0, rgb.cols, rgb.rows);
        if (box.width <= 1 || box.height <= 1) continue;
        std::ostringstream row;
        row << box.x << '\t' << box.y << '\t' << box.x + box.width << '\t'
            << box.y + box.height << '\t' << combined_confidence << '\t' << text;
        rows.push_back(row.str());
    }
    if (!objects.empty() && recognitionFailures == objects.size()) return fail("NCNN text recognition failed on the CPU");
    LOGI("page: det %lld ms, rec %lld ms, boxes=%zu, lines=%zu, backend=%s",
        recStarted - detStarted, now_ms() - recStarted, objects.size(), rows.size(), g_using_vulkan ? "Vulkan" : "CPU");
    // KMK <--
    jobjectArray result = env->NewObjectArray((jsize)rows.size(), stringClass, nullptr);
    for (jsize i = 0; i < (jsize)rows.size(); ++i) {
        jstring value = env->NewStringUTF(rows[i].c_str());
        env->SetObjectArrayElement(result, i, value);
        env->DeleteLocalRef(value);
    }
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_eu_kanade_tachiyomi_ui_reader_translate_NcnnPaddleOcrEngine_nativeClose(JNIEnv*, jobject)
{
    std::lock_guard<std::mutex> guard(g_mutex); // waits for a running recognition
    // KMK -->
    release_locked();
    g_model_directory.clear();
    // KMK <--
}
