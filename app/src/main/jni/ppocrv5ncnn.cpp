// Adapted from nihui/ncnn-android-ppocrv5 (BSD-3-Clause).
#include <android/asset_manager_jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>
#include <opencv2/core/core.hpp>
#include <opencv2/imgproc/imgproc.hpp>
#include <algorithm>
#include <cmath>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>
#include "ppocrv5.h"
#include "ppocrv5_dict.h"

static std::unique_ptr<PPOCRv5> g_ocr;
static std::mutex g_mutex;
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "KodomoPP-OCRv5-NCNN", __VA_ARGS__)

extern "C" JNIEXPORT jboolean JNICALL
Java_eu_kanade_tachiyomi_ui_reader_translate_NcnnPaddleOcrEngine_nativeInit(JNIEnv* env, jobject, jstring modelDirectory)
{
    std::lock_guard<std::mutex> guard(g_mutex);
    if (g_ocr) return JNI_TRUE;
    if (!modelDirectory) return JNI_FALSE;

    const char* rawDirectory = env->GetStringUTFChars(modelDirectory, nullptr);
    if (!rawDirectory) return JNI_FALSE;
    const std::string directory(rawDirectory);
    env->ReleaseStringUTFChars(modelDirectory, rawDirectory);

    const std::string detParam = directory + "/PP_OCRv5_mobile_det.ncnn.param";
    const std::string detModel = directory + "/PP_OCRv5_mobile_det.ncnn.bin";
    const std::string recParam = directory + "/PP_OCRv5_mobile_rec.ncnn.param";
    const std::string recModel = directory + "/PP_OCRv5_mobile_rec.ncnn.bin";

    std::unique_ptr<PPOCRv5> candidate(new PPOCRv5());
    // The C++ path-based loader keeps model files outside the APK, in app-private storage.
    int rc = candidate->load(
        detParam.c_str(), detModel.c_str(),
        recParam.c_str(), recModel.c_str(), false, false);
    if (rc != 0) { LOGE("model load failed: %d", rc); return JNI_FALSE; }
    // KMK: strips are read at their own resolution (up to 2048 px), like the ONNX engine.
    candidate->set_target_size(2048);
    g_ocr = std::move(candidate);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_eu_kanade_tachiyomi_ui_reader_translate_NcnnPaddleOcrEngine_nativeRecognise(JNIEnv* env, jobject, jobject bitmap, jfloat detectorConfidenceThreshold)
{
    std::lock_guard<std::mutex> guard(g_mutex);
    jclass stringClass = env->FindClass("java/lang/String");
    if (!g_ocr || !bitmap) return env->NewObjectArray(0, stringClass, nullptr);
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return env->NewObjectArray(0, stringClass, nullptr);
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) return env->NewObjectArray(0, stringClass, nullptr);
    cv::Mat rgb;
    if (info.format == ANDROID_BITMAP_FORMAT_RGBA_8888) {
        cv::Mat rgba(info.height, info.width, CV_8UC4, pixels);
        cv::cvtColor(rgba, rgb, cv::COLOR_RGBA2RGB);
    } else if (info.format == ANDROID_BITMAP_FORMAT_RGB_565) {
        cv::Mat rgb565(info.height, info.width, CV_8UC2, pixels);
        cv::cvtColor(rgb565, rgb, cv::COLOR_BGR5652RGB);
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    if (rgb.empty()) return env->NewObjectArray(0, stringClass, nullptr);
    std::vector<Object> objects;
    if (g_ocr->detect(rgb, objects, detectorConfidenceThreshold) != 0) return env->NewObjectArray(0, stringClass, nullptr);
    std::vector<std::string> rows;
    for (Object& object : objects) {
        if (g_ocr->recognize(rgb, object) != 0 || object.text.empty()) continue;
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
    std::lock_guard<std::mutex> guard(g_mutex);
    g_ocr.reset();
}
