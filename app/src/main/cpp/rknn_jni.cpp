// Rockchip RKNN Runtime 的 JNI 封装：模型初始化、推理与资源释放。
// 未集成 RKNN runtime（缺少头文件或当前 ABI 的 librknnrt.so）时编译为桩实现。
#include <jni.h>
#include <android/log.h>
#include <cstdint>
#include <cstring>
#include <vector>

#define LOG_TAG "OccupancyRknn"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

#ifdef OCCUPANCY_HAS_RKNN
#include "rknn_api.h"

namespace {
struct RknnSession {
    rknn_context ctx = 0;
    rknn_input_output_num ioNum{};
    rknn_tensor_attr inputAttr{};
    std::vector<rknn_tensor_attr> outputAttrs;
};
}  // namespace
#endif

extern "C" {

// 是否编译进了真实的 RKNN 支持。
JNIEXPORT jboolean JNICALL
Java_cn_vvip_occupancytracker_inference_RknnNative_nativeIsSupported(JNIEnv *, jobject) {
#ifdef OCCUPANCY_HAS_RKNN
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

// 初始化模型。成功返回会话句柄（原生指针，带标记位时为负数）；失败返回负的 RKNN 错误码（或 -1000 表示未集成）。
JNIEXPORT jlong JNICALL
Java_cn_vvip_occupancytracker_inference_RknnNative_nativeInit(JNIEnv *env, jobject, jbyteArray model) {
#ifdef OCCUPANCY_HAS_RKNN
    const jsize size = env->GetArrayLength(model);
    std::vector<uint8_t> data(static_cast<size_t>(size));
    env->GetByteArrayRegion(model, 0, size, reinterpret_cast<jbyte *>(data.data()));

    auto *session = new RknnSession();
    int ret = rknn_init(&session->ctx, data.data(), static_cast<uint32_t>(size), 0, nullptr);
    if (ret != RKNN_SUCC) {
        LOGW("rknn_init failed: %d", ret);
        delete session;
        return ret < 0 ? ret : -1;
    }
    ret = rknn_query(session->ctx, RKNN_QUERY_IN_OUT_NUM, &session->ioNum, sizeof(session->ioNum));
    if (ret == RKNN_SUCC && session->ioNum.n_input == 1) {
        session->inputAttr.index = 0;
        ret = rknn_query(session->ctx, RKNN_QUERY_INPUT_ATTR, &session->inputAttr, sizeof(rknn_tensor_attr));
    } else if (ret == RKNN_SUCC) {
        ret = -2;
    }
    if (ret == RKNN_SUCC) {
        session->outputAttrs.resize(session->ioNum.n_output);
        for (uint32_t i = 0; i < session->ioNum.n_output && ret == RKNN_SUCC; ++i) {
            memset(&session->outputAttrs[i], 0, sizeof(rknn_tensor_attr));
            session->outputAttrs[i].index = i;
            ret = rknn_query(session->ctx, RKNN_QUERY_OUTPUT_ATTR, &session->outputAttrs[i], sizeof(rknn_tensor_attr));
        }
    }
    if (ret != RKNN_SUCC) {
        LOGW("rknn_query failed: %d", ret);
        rknn_destroy(session->ctx);
        delete session;
        return ret < 0 ? ret : -1;
    }
    return reinterpret_cast<jlong>(session);
#else
    (void) env;
    (void) model;
    return -1000;
#endif
}

// 返回张量形状描述：[输入 fmt, 输入 d0..d3, 输出个数, (fmt, 元素数, d0..d3) × 输出个数]。
JNIEXPORT jintArray JNICALL
Java_cn_vvip_occupancytracker_inference_RknnNative_nativeDescribe(JNIEnv *env, jobject, jlong handle) {
#ifdef OCCUPANCY_HAS_RKNN
    auto *session = reinterpret_cast<RknnSession *>(handle);
    if (!session) return nullptr;
    std::vector<jint> out;
    out.push_back(static_cast<jint>(session->inputAttr.fmt));
    for (int d = 0; d < 4; ++d) out.push_back(d < static_cast<int>(session->inputAttr.n_dims) ? session->inputAttr.dims[d] : 1);
    out.push_back(static_cast<jint>(session->outputAttrs.size()));
    for (const auto &attr : session->outputAttrs) {
        out.push_back(static_cast<jint>(attr.fmt));
        out.push_back(static_cast<jint>(attr.n_elems));
        for (int d = 0; d < 4; ++d) out.push_back(d < static_cast<int>(attr.n_dims) ? attr.dims[d] : 1);
    }
    jintArray result = env->NewIntArray(static_cast<jsize>(out.size()));
    if (result) env->SetIntArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
#else
    (void) env;
    (void) handle;
    return nullptr;
#endif
}

// 执行一次推理。rgb 为 NHWC uint8 直接缓冲；outputs 为与各输出元素数等长的 float 数组。
// 返回 0 表示成功，否则为 RKNN 错误码。
JNIEXPORT jint JNICALL
Java_cn_vvip_occupancytracker_inference_RknnNative_nativeRun(JNIEnv *env, jobject, jlong handle, jobject rgb,
                                                             jint rgbBytes, jobjectArray outputs) {
#ifdef OCCUPANCY_HAS_RKNN
    auto *session = reinterpret_cast<RknnSession *>(handle);
    void *buffer = env->GetDirectBufferAddress(rgb);
    if (!session || !buffer || env->GetDirectBufferCapacity(rgb) < rgbBytes) return -3;
    const auto outputCount = static_cast<uint32_t>(session->outputAttrs.size());
    if (static_cast<uint32_t>(env->GetArrayLength(outputs)) != outputCount) return -4;

    rknn_input input{};
    input.index = 0;
    input.type = RKNN_TENSOR_UINT8;
    input.fmt = RKNN_TENSOR_NHWC;
    input.size = static_cast<uint32_t>(rgbBytes);
    input.buf = buffer;
    input.pass_through = 0;
    int ret = rknn_inputs_set(session->ctx, 1, &input);
    if (ret != RKNN_SUCC) return ret;
    ret = rknn_run(session->ctx, nullptr);
    if (ret != RKNN_SUCC) return ret;

    std::vector<rknn_output> outs(outputCount);
    for (uint32_t i = 0; i < outputCount; ++i) {
        memset(&outs[i], 0, sizeof(rknn_output));
        outs[i].index = i;
        outs[i].want_float = 1;
    }
    ret = rknn_outputs_get(session->ctx, outputCount, outs.data(), nullptr);
    if (ret != RKNN_SUCC) return ret;
    for (uint32_t i = 0; i < outputCount; ++i) {
        auto array = static_cast<jfloatArray>(env->GetObjectArrayElement(outputs, static_cast<jsize>(i)));
        const jsize capacity = array ? env->GetArrayLength(array) : 0;
        const auto elements = static_cast<jsize>(outs[i].size / sizeof(float));
        if (array && elements <= capacity) {
            env->SetFloatArrayRegion(array, 0, elements, static_cast<const jfloat *>(outs[i].buf));
        } else {
            ret = -5;
        }
        if (array) env->DeleteLocalRef(array);
    }
    rknn_outputs_release(session->ctx, outputCount, outs.data());
    return ret;
#else
    (void) env;
    (void) handle;
    (void) rgb;
    (void) rgbBytes;
    (void) outputs;
    return -1000;
#endif
}

JNIEXPORT void JNICALL
Java_cn_vvip_occupancytracker_inference_RknnNative_nativeRelease(JNIEnv *, jobject, jlong handle) {
#ifdef OCCUPANCY_HAS_RKNN
    auto *session = reinterpret_cast<RknnSession *>(handle);
    if (!session) return;
    rknn_destroy(session->ctx);
    delete session;
#else
    (void) handle;
#endif
}

}  // extern "C"
