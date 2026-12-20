// YUV_420_888 帧转换：供 AI 推理（RGB888 letterbox）与预览（RGBA 位图）使用。
// 采用最近邻缩放，BT.601 limited range 整数运算；所有访问都做边界检查。
#include <jni.h>
#include <android/bitmap.h>
#include <cstdint>
#include <cstring>
#include <vector>

namespace {

struct YuvSource {
    const uint8_t *y = nullptr;
    const uint8_t *u = nullptr;
    const uint8_t *v = nullptr;
    jlong yCap = 0, uCap = 0, vCap = 0;
    int yRowStride = 0, uvRowStride = 0, uvPixelStride = 0;
    int cropLeft = 0, cropTop = 0, width = 0, height = 0;
};

inline uint8_t clamp8(int v) { return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v)); }

bool loadSource(JNIEnv *env, jobject yBuf, jobject uBuf, jobject vBuf, jint yRowStride, jint uvRowStride,
                jint uvPixelStride, jint cropLeft, jint cropTop, jint width, jint height, YuvSource *out) {
    out->y = static_cast<const uint8_t *>(env->GetDirectBufferAddress(yBuf));
    out->u = static_cast<const uint8_t *>(env->GetDirectBufferAddress(uBuf));
    out->v = static_cast<const uint8_t *>(env->GetDirectBufferAddress(vBuf));
    if (!out->y || !out->u || !out->v) return false;
    out->yCap = env->GetDirectBufferCapacity(yBuf);
    out->uCap = env->GetDirectBufferCapacity(uBuf);
    out->vCap = env->GetDirectBufferCapacity(vBuf);
    out->yRowStride = yRowStride;
    out->uvRowStride = uvRowStride;
    out->uvPixelStride = uvPixelStride;
    out->cropLeft = cropLeft;
    out->cropTop = cropTop;
    out->width = width;
    out->height = height;
    if (width <= 0 || height <= 0 || cropLeft < 0 || cropTop < 0 || yRowStride <= 0 || uvRowStride <= 0 ||
        uvPixelStride <= 0) {
        return false;
    }
    // 校验最后一个像素的访问不会越界
    const jlong lastY = static_cast<jlong>(cropTop + height - 1) * yRowStride + (cropLeft + width - 1);
    const jlong lastUv = static_cast<jlong>((cropTop + height - 1) / 2) * uvRowStride +
                         static_cast<jlong>((cropLeft + width - 1) / 2) * uvPixelStride;
    return lastY < out->yCap && lastUv < out->uCap && lastUv < out->vCap;
}

// 预先计算每个目标列对应的源列，避免在内层循环做除法。
void buildColumnMap(int dstWidth, int srcWidth, std::vector<int> *map) {
    map->resize(dstWidth);
    for (int x = 0; x < dstWidth; ++x) {
        int sx = static_cast<int>((static_cast<int64_t>(x) * srcWidth) / dstWidth);
        (*map)[x] = sx >= srcWidth ? srcWidth - 1 : sx;
    }
}

// 把源图像缩放到 dstWidth×dstHeight 并写入 dst（每像素 channels 字节，R,G,B[,A]）。
void convertScaled(const YuvSource &src, uint8_t *dst, int dstStride, int dstWidth, int dstHeight, int channels) {
    std::vector<int> columns;
    buildColumnMap(dstWidth, src.width, &columns);
    for (int dy = 0; dy < dstHeight; ++dy) {
        int sy = static_cast<int>((static_cast<int64_t>(dy) * src.height) / dstHeight);
        if (sy >= src.height) sy = src.height - 1;
        const int py = src.cropTop + sy;
        const uint8_t *yRow = src.y + static_cast<size_t>(py) * src.yRowStride;
        const uint8_t *uRow = src.u + static_cast<size_t>(py / 2) * src.uvRowStride;
        const uint8_t *vRow = src.v + static_cast<size_t>(py / 2) * src.uvRowStride;
        uint8_t *out = dst + static_cast<size_t>(dy) * dstStride;
        for (int dx = 0; dx < dstWidth; ++dx) {
            const int px = src.cropLeft + columns[dx];
            const int c = static_cast<int>(yRow[px]) - 16;
            const int uvIndex = (px / 2) * src.uvPixelStride;
            const int d = static_cast<int>(uRow[uvIndex]) - 128;
            const int e = static_cast<int>(vRow[uvIndex]) - 128;
            const int base = 298 * c + 128;
            out[0] = clamp8((base + 409 * e) >> 8);
            out[1] = clamp8((base - 100 * d - 208 * e) >> 8);
            out[2] = clamp8((base + 516 * d) >> 8);
            if (channels == 4) out[3] = 255;
            out += channels;
        }
    }
}

}  // namespace

extern "C" {

// 输出 dstWidth×dstHeight 的 RGB888：画面等比缩放到 scaledW×scaledH，居中放置，其余区域填充灰色 114。
JNIEXPORT jboolean JNICALL
Java_cn_vvip_occupancytracker_inference_FrameConverter_nativeToRgbLetterbox(
        JNIEnv *env, jobject, jobject yBuf, jobject uBuf, jobject vBuf, jint yRowStride, jint uvRowStride,
        jint uvPixelStride, jint cropLeft, jint cropTop, jint width, jint height, jobject dstBuf, jint dstWidth,
        jint dstHeight, jint scaledW, jint scaledH, jint padX, jint padY) {
    YuvSource src;
    if (!loadSource(env, yBuf, uBuf, vBuf, yRowStride, uvRowStride, uvPixelStride, cropLeft, cropTop, width, height,
                    &src)) {
        return JNI_FALSE;
    }
    auto *dst = static_cast<uint8_t *>(env->GetDirectBufferAddress(dstBuf));
    const jlong dstCap = env->GetDirectBufferCapacity(dstBuf);
    if (!dst || dstWidth <= 0 || dstHeight <= 0 || dstCap < static_cast<jlong>(dstWidth) * dstHeight * 3) {
        return JNI_FALSE;
    }
    if (scaledW <= 0 || scaledH <= 0 || padX < 0 || padY < 0 || padX + scaledW > dstWidth ||
        padY + scaledH > dstHeight) {
        return JNI_FALSE;
    }
    memset(dst, 114, static_cast<size_t>(dstWidth) * dstHeight * 3);
    const int stride = dstWidth * 3;
    convertScaled(src, dst + static_cast<size_t>(padY) * stride + static_cast<size_t>(padX) * 3, stride, scaledW,
                  scaledH, 3);
    return JNI_TRUE;
}

// 把画面缩放到位图尺寸并写入 ARGB_8888 位图（内存字节序 R,G,B,A）。
JNIEXPORT jboolean JNICALL
Java_cn_vvip_occupancytracker_inference_FrameConverter_nativeToBitmap(
        JNIEnv *env, jobject, jobject yBuf, jobject uBuf, jobject vBuf, jint yRowStride, jint uvRowStride,
        jint uvPixelStride, jint cropLeft, jint cropTop, jint width, jint height, jobject bitmap) {
    YuvSource src;
    if (!loadSource(env, yBuf, uBuf, vBuf, yRowStride, uvRowStride, uvPixelStride, cropLeft, cropTop, width, height,
                    &src)) {
        return JNI_FALSE;
    }
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width == 0 || info.height == 0) return JNI_FALSE;
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) return JNI_FALSE;
    convertScaled(src, static_cast<uint8_t *>(pixels), static_cast<int>(info.stride), static_cast<int>(info.width),
                  static_cast<int>(info.height), 4);
    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}

}  // extern "C"
