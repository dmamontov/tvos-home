#include <android/bitmap.h>
#include <jni.h>
#include "graphics/pixels.h"
#include "graphics/cutout.h"
#include "home/panel.h"
#include "media/media.h"
#include "graphics/preview_rgb.h"
#include "graphics/icon.h"
#include "third_party/lz4/lz4.h"

namespace {
// Short-lived locks on private software bitmaps. No global references or
// pointers to Java buffers survive the JNI call.
class BitmapLock {
    JNIEnv* env;
    jobject bitmap;
    void* data = nullptr;
    bool locked = false;

public:
    AndroidBitmapInfo info{};
    BitmapLock(JNIEnv* e, jobject b) : env(e), bitmap(b) {}
    BitmapLock(const BitmapLock&) = delete;
    BitmapLock& operator=(const BitmapLock&) = delete;
    ~BitmapLock() {
        if (locked) AndroidBitmap_unlockPixels(env, bitmap);
    }

    bool acquire(bool allowAlpha = false) {
        if (!bitmap || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS)
            return false;
        bool alpha = allowAlpha && info.format == ANDROID_BITMAP_FORMAT_A_8;
        if (!alpha && info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return false;
        if (!pixels::fits(info.width, info.height, info.stride, alpha ? 1 : 4, SIZE_MAX)) return false;
        locked = AndroidBitmap_lockPixels(env, bitmap, &data) == ANDROID_BITMAP_RESULT_SUCCESS;
        return locked && data;
    }

    uint8_t* bytes() const { return static_cast<uint8_t*>(data); }

    bool raster() {
        return acquire() && info.width <= 16384 && info.height <= 16384;
    }

    artwork::Image image(bool opaque = false) const {
        return {bytes(), static_cast<int>(info.width), static_cast<int>(info.height), info.stride, opaque};
    }

    // Only tight rows, so no uninitialised padding is saved or restored.
    int packedSize() const {
        const uint64_t size = uint64_t(info.stride) * info.height;
        return info.stride == uint64_t(info.width) * 4 && size <= 16 * 1024 * 1024
                ? static_cast<int>(size) : 0;
    }
};

void writeBox(JNIEnv* env, jintArray result, const artwork::Bounds& box) {
    jint coords[] = {box.left, box.top, box.right, box.bottom};
    env->SetIntArrayRegion(result, 0, 4, coords);
}
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_corner0(JNIEnv* env, jclass, jobject src) {
    BitmapLock b(env,src);
    return b.raster() ? int(artwork::roundedCorner(b.image())) : -1;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_launchEdge0(JNIEnv* env, jclass, jobject src, jboolean opaque) {
    BitmapLock b(env,src);
    return b.raster() ? jint(artwork::launchEdge(b.image(opaque))) : 1;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_blank0(JNIEnv* env, jclass, jobject src) {
    BitmapLock b(env, src);
    return b.raster() ? int(artwork::blank(b.image())) : -1;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_accent0(JNIEnv* env, jclass, jobject src,
        jboolean opaque, jboolean banner) {
    BitmapLock b(env, src);
    return b.raster() ? jint(artwork::accent(b.image(opaque), banner)) : 1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dmamontov_tvoshome_NativePixels_panel0(JNIEnv* env, jclass, jobject target) {
    BitmapLock b(env, target);
    return b.raster() && artwork::panel(b.image());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_bounds0(
        JNIEnv* env, jclass, jobject src, jboolean opaque, jboolean flat, jintArray result) {
    BitmapLock b(env, src);
    if (!result || env->GetArrayLength(result) < 4 || !b.raster()) return -1;
    auto image = b.image(opaque);
    artwork::Bounds box(image);
    if (flat) {
        if (!artwork::flatBounds(image, box)) return 0;
    } else {
        box = artwork::trim(image);
        if (box.empty()) return 0;
    }
    writeBox(env, result, box);
    return 1;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_logoBounds0(
        JNIEnv* env, jclass, jobject src, jboolean opaque, jintArray result) {
    BitmapLock b(env, src);
    if (!result || env->GetArrayLength(result) < 4 || !b.raster()) return -1;
    artwork::Bounds box(b.image());
    int peak = artwork::logoBounds(b.image(opaque), box);
    if (peak > 0) writeBox(env, result, box);
    return peak;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dmamontov_tvoshome_NativePixels_logo0(
        JNIEnv* env, jclass, jobject src, jint x, jint y, jobject dst, jint peak, jint ink) {
    if (env->IsSameObject(src, dst)) return false;
    BitmapLock in(env, src), out(env, dst);
    return in.raster() && out.raster() && artwork::logo(in.image(), x, y, out.image(), peak, ink);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_edge0(
        JNIEnv* env, jclass, jobject src, jboolean opaque, jint u, jint v) {
    BitmapLock b(env, src);
    return b.raster() ? static_cast<jint>(artwork::edgeColor(b.image(opaque), u, v)) : 1;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_solid0(
        JNIEnv* env, jclass, jobject src, jint inset, jint size) {
    BitmapLock b(env, src);
    return b.raster() ? artwork::solidCount(b.image(), inset, size) : -1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dmamontov_tvoshome_NativePixels_extract0(
        JNIEnv* env, jclass, jobject src, jint left, jint top, jobject dst, jboolean white) {
    if (env->IsSameObject(src, dst)) return false;
    BitmapLock in(env, src), out(env, dst);
    return in.raster() && out.raster() && artwork::extract(in.image(), left, top, out.image(),
            white ? artwork::Copy::WhiteGlyph : artwork::Copy::FlatMark);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_wordmark0(
        JNIEnv* env, jclass, jobject target, jint top, jint end, jboolean youtube, jintArray result) {
    BitmapLock b(env, target);
    if (!result || env->GetArrayLength(result) < 4 || !b.raster()) return -1;
    artwork::Bounds box(b.image());
    int ink = artwork::wordmark(b.image(), top, end, youtube, box);
    if (ink > 0) writeBox(env, result, box);
    return ink;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dmamontov_tvoshome_NativePixels_visible0(
        JNIEnv* env, jclass, jobject plane, jint start, jint end, jint stride, jint w, jint h) {
    if (!plane || start < 0 || start >= end || stride <= 0 || w < 1 || h < 1 || w > 16384 || h > 16384
            || env->GetDirectBufferCapacity(plane) < end
            || !pixels::fits(w, h, stride, 4, end - start)) return -1;
    auto* src = static_cast<const uint8_t*>(env->GetDirectBufferAddress(plane));
    return src ? static_cast<int>(media::visible(src + start, w, h, stride)) : -1;
}

// Read just the selected entry, one scanline at a time. Do not pin a
// potentially multi-megabyte picker stream while decoding the bitmap.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dmamontov_tvoshome_NativePixels_icon0(
        JNIEnv* env, jclass, jbyteArray bytes, jint offset, jint size, jobject target) {
    if (!bytes || offset < 0 || size < 40 || offset > env->GetArrayLength(bytes) - size) return false;
    auto read = [&](int start, int length, uint8_t* out) {
        env->GetByteArrayRegion(bytes, start, length, reinterpret_cast<jbyte*>(out));
        return !env->ExceptionCheck();
    };
    uint8_t row[2048 * 4], table[256 * 4], mask[256];
    icon::Dib dib{};
    if (!read(offset, 40, row) || !dib.init(row, offset, size)) return false;
    BitmapLock dst(env, target);
    if (!dst.raster() || int(dst.info.width) != dib.width || int(dst.info.height) != dib.height) return false;
    if (dib.colors && !read(dib.palette, dib.colors * 4, table)) return false;
    // Some 32-bit icons use the alpha channel as unused padding.
    bool alpha = false;
    if (dib.depth == 32) {
        for (int y = 0; y < dib.height && !alpha; ++y) {
            if (!read(dib.pixels + y * dib.pitch, dib.pitch, row)) return false;
            for (int x = 3; x < dib.pitch; x += 4) if (row[x]) { alpha = true; break; }
        }
    }
    for (int y = 0; y < dib.height; ++y) {
        int sy = dib.bottomUp ? dib.height - 1 - y : y;
        if (!read(dib.pixels + sy * dib.pitch, dib.pitch, row)) return false;
        if (dib.depth < 32) {
            int remaining = offset + size - dib.mask - sy * dib.maskPitch;
            int length = remaining < dib.maskPitch ? remaining : dib.maskPitch;
            if (length < dib.maskPitch) memset(mask, 0, dib.maskPitch);
            if (length > 0 && !read(dib.mask + sy * dib.maskPitch, length, mask)) return false;
        }
        dib.render(dst.image().pixel(0, y), row, table, mask, alpha);
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dmamontov_tvoshome_NativePixels_blur0(
        JNIEnv* env, jclass, jobject target, jint radius, jint passes) {
    BitmapLock dst(env, target);
    return dst.acquire() && pixels::blur(dst.bytes(), dst.info.width, dst.info.height,
                                         dst.info.stride, radius, passes);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dmamontov_tvoshome_NativePixels_mask0(
        JNIEnv* env, jclass, jobject source, jobject target, jint left, jint top) {
    if (left < 0 || top < 0 || env->IsSameObject(source, target)) return false;
    BitmapLock src(env, source), dst(env, target);
    if (!src.acquire() || !dst.acquire(true) || uint64_t(left) + dst.info.width > src.info.width
            || uint64_t(top) + dst.info.height > src.info.height) return false;
    const uint8_t* first = src.bytes() + size_t(top) * src.info.stride + size_t(left) * 4;
    pixels::mask(first, src.info.stride, dst.bytes(), dst.info.stride,
                 dst.info.width, dst.info.height, dst.info.format == ANDROID_BITMAP_FORMAT_A_8);
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dmamontov_tvoshome_NativePixels_copy0(
        JNIEnv* env, jclass, jobject plane, jint offset, jint limit, jint pitch, jobject target) {
    if (!plane || offset < 0 || limit <= offset || pitch <= 0
            || env->GetDirectBufferCapacity(plane) < limit) return false;
    auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(plane));
    BitmapLock dst(env, target);
    if (!data || !dst.acquire()
            || !pixels::fits(dst.info.width, dst.info.height, pitch, 4, limit - offset)) return false;
    pixels::copyRows(data + offset, pitch, dst.bytes(), dst.info.stride, dst.info.width, dst.info.height);
    return true;
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_dmamontov_tvoshome_SceneCutout_split0(JNIEnv* env, jclass, jobject source) {
    BitmapLock src(env, source);
    if (!src.raster()) return nullptr;
    auto* records = static_cast<jint*>(malloc(cutout::Limit * sizeof(jint)));
    if (!records) return nullptr;
    const int n = cutout::encode(src.bytes(), src.info.width, src.info.height,
                                  src.info.stride, records, cutout::Limit);
    jintArray result = n ? env->NewIntArray(n) : nullptr;
    if (result) {
        env->SetIntArrayRegion(result, 0, n, records);
        if (!env->ExceptionCheck()) cutout::detachFringe(src.bytes(), src.info.stride, records, n);
    }
    free(records);
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dmamontov_tvoshome_SceneCutout_render0(
        JNIEnv* env, jclass, jintArray packed, jobject target, jint left, jint top) {
    if (!packed) return false;
    int n = env->GetArrayLength(packed);
    BitmapLock dst(env, target);
    if (n < cutout::Header || n > cutout::Limit || !dst.acquire(true)
            || dst.info.width > cutout::MaxSide || dst.info.height > cutout::MaxSide) return false;
    jint* data = env->GetIntArrayElements(packed, nullptr);
    if (!data) return false;
    bool ok = cutout::render(data, n, dst.bytes(), dst.info.stride, left, top,
                             dst.info.width, dst.info.height, dst.info.format == ANDROID_BITMAP_FORMAT_A_8);
    env->ReleaseIntArrayElements(packed, data, JNI_ABORT);
    return ok;
}

// Transient local data only. The compressed bytes belong to Java, so clearing
// a session never needs a finalizer, a native handle or a second cache.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_dmamontov_tvoshome_NativePixels_pack0(JNIEnv* env, jclass, jobject source, jboolean preview) {
    BitmapLock src(env, source);
    if (!src.acquire()) return nullptr;
    const int size = src.packedSize();
    if (size < 16384) return nullptr;
    const int budget = size / 2;
    auto* tmp = static_cast<char*>(malloc(budget));
    if (!tmp) return nullptr;
    int n = LZ4_compress_default(reinterpret_cast<const char*>(src.bytes()), tmp, size, budget);
    jbyteArray out = n > 0 ? env->NewByteArray(n) : nullptr;
    if (out) env->SetByteArrayRegion(out, 0, n, reinterpret_cast<const jbyte*>(tmp));
    free(tmp);
    // Photo-heavy captures often miss the 50% LZ4 threshold. Exact RGB
    // uses 75%, an unambiguous size outside the accepted LZ4 range.
    if (n == 0 && preview && preview_rgb::opaque(src.bytes(), size / 4)) {
        out = env->NewByteArray(size / 4 * 3);
        if (out && !preview_rgb::transfer<true>(src.bytes(), size / 4, [&](int at, int len, uint8_t* bytes) {
            env->SetByteArrayRegion(out, at, len, reinterpret_cast<jbyte*>(bytes));
            return !env->ExceptionCheck();
        })) return nullptr;
    }
    return out;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dmamontov_tvoshome_NativePixels_unpack0(
        JNIEnv* env, jclass, jbyteArray packed, jobject target) {
    BitmapLock dst(env, target);
    if (!packed || !dst.acquire()) return false;
    const int size = dst.packedSize();
    const int n = env->GetArrayLength(packed);
    if (size >= 16384 && n == size / 4 * 3) {
        return preview_rgb::transfer<false>(dst.bytes(), size / 4, [&](int at, int len, uint8_t* bytes) {
            env->GetByteArrayRegion(packed, at, len, reinterpret_cast<jbyte*>(bytes));
            return !env->ExceptionCheck();
        });
    }
    if (n < 1 || n > size / 2) return false;
    jbyte* src = env->GetByteArrayElements(packed, nullptr);
    if (!src) return false;
    int written = LZ4_decompress_safe(reinterpret_cast<const char*>(src),
                                     reinterpret_cast<char*>(dst.bytes()), n, size);
    env->ReleaseByteArrayElements(packed, src, JNI_ABORT);
    return written == size;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dmamontov_tvoshome_QrRaster_draw0(JNIEnv* env, jclass, jobject out, jbyteArray bits,
                                               jint count, jint border) {
    if (!bits || count < 1 || count > 177 || env->GetArrayLength(bits) != count * count) return false;
    BitmapLock dst(env, out);
    if (!dst.raster() || dst.info.width != dst.info.height) return false;
    jbyte* data = env->GetByteArrayElements(bits, nullptr);
    if (!data) return false;
    bool ok = pixels::qr(dst.bytes(), dst.info.stride, int(dst.info.width),
                         reinterpret_cast<const uint8_t*>(data), count, border);
    env->ReleaseByteArrayElements(bits, data, JNI_ABORT);
    return ok;
}
