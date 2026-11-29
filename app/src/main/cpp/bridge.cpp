#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <unistd.h>
#include <memory>
#include "decode.h"
#include "imgproc.h"
#include "grade.h"

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "rawgrade", __VA_ARGS__)

struct Session {
    std::vector<uint8_t> file;   // raw file bytes, kept for full-res export
    Proxy proxy;
    std::string meta;
};

static bool read_fd(int fd, std::vector<uint8_t>& out) {
    out.clear();
    off_t end = lseek(fd, 0, SEEK_END);
    if (end > 0) { out.reserve((size_t)end); lseek(fd, 0, SEEK_SET); }
    uint8_t buf[1 << 16];
    for (;;) {
        ssize_t n = read(fd, buf, sizeof buf);
        if (n < 0) return false;
        if (n == 0) break;
        out.insert(out.end(), buf, buf + n);
    }
    return !out.empty();
}

static void throwIO(JNIEnv* env, const std::string& msg) {
    env->ThrowNew(env->FindClass("java/io/IOException"), msg.c_str());
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_app_rawgrade_Native_open(JNIEnv* env, jclass, jint fd, jint maxSide) {
    auto s = std::make_unique<Session>();
    if (!read_fd(fd, s->file)) { throwIO(env, "could not read file"); return 0; }
    Decoded d;
    std::string err = decode_raw(s->file.data(), s->file.size(), true, d);
    if (!err.empty()) { throwIO(env, err); return 0; }
    build_proxy(d.rgb.data(), d.w, d.h, maxSide, s->proxy);
    s->meta = d.metaJson;
    return (jlong)s.release();
}

JNIEXPORT void JNICALL
Java_app_rawgrade_Native_close(JNIEnv*, jclass, jlong h) { delete (Session*)h; }

// [w, h]
JNIEXPORT jintArray JNICALL
Java_app_rawgrade_Native_proxySize(JNIEnv* env, jclass, jlong h) {
    auto* s = (Session*)h;
    jint v[2] = {s->proxy.w, s->proxy.h};
    jintArray a = env->NewIntArray(2);
    env->SetIntArrayRegion(a, 0, 2, v);
    return a;
}

JNIEXPORT jfloat JNICALL
Java_app_rawgrade_Native_autoEv(JNIEnv*, jclass, jlong h) { return ((Session*)h)->proxy.autoEv; }

JNIEXPORT jstring JNICALL
Java_app_rawgrade_Native_meta(JNIEnv* env, jclass, jlong h) { return env->NewStringUTF(((Session*)h)->meta.c_str()); }

// RGBA half-float pixels, valid while the session is open.
JNIEXPORT jobject JNICALL
Java_app_rawgrade_Native_proxyPixels(JNIEnv* env, jclass, jlong h) {
    auto* s = (Session*)h;
    return env->NewDirectByteBuffer(s->proxy.half.data(), (jlong)s->proxy.half.size() * 2);
}

JNIEXPORT void JNICALL
Java_app_rawgrade_Native_histogram(JNIEnv* env, jclass, jlong h, jfloatArray params, jintArray out) {
    float p[P_COUNT];
    env->GetFloatArrayRegion(params, 0, P_COUNT, p);
    int bins[768];
    histogram(((Session*)h)->proxy, p, bins);
    env->SetIntArrayRegion(out, 0, 768, bins);
}

// Full-resolution decode. Returns [w, h] and keeps the pixels in a side buffer
// so Kotlin can allocate a Bitmap of the right size, then call renderFull.
struct Full { Decoded d; };

JNIEXPORT jlong JNICALL
Java_app_rawgrade_Native_decodeFull(JNIEnv* env, jclass, jlong h) {
    auto* s = (Session*)h;
    auto f = std::make_unique<Full>();
    std::string err = decode_raw(s->file.data(), s->file.size(), false, f->d);
    if (!err.empty()) { throwIO(env, err); return 0; }
    return (jlong)f.release();
}

JNIEXPORT jintArray JNICALL
Java_app_rawgrade_Native_fullSize(JNIEnv* env, jclass, jlong fh) {
    auto* f = (Full*)fh;
    jint v[2] = {f->d.w, f->d.h};
    jintArray a = env->NewIntArray(2);
    env->SetIntArrayRegion(a, 0, 2, v);
    return a;
}

JNIEXPORT void JNICALL
Java_app_rawgrade_Native_renderFull(JNIEnv* env, jclass, jlong fh, jfloatArray params, jobject bitmap) {
    auto* f = (Full*)fh;
    float p[P_COUNT];
    env->GetFloatArrayRegion(params, 0, P_COUNT, p);
    AndroidBitmapInfo info;
    void* px = nullptr;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        (int)info.width != f->d.w || (int)info.height != f->d.h) {
        throwIO(env, "bad bitmap"); return;
    }
    if (AndroidBitmap_lockPixels(env, bitmap, &px) != 0) { throwIO(env, "lock failed"); return; }
    render_rgba8(f->d.rgb.data(), f->d.w, f->d.h, p, (uint8_t*)px, (int)info.stride);
    AndroidBitmap_unlockPixels(env, bitmap);
}

JNIEXPORT void JNICALL
Java_app_rawgrade_Native_freeFull(JNIEnv*, jclass, jlong fh) { delete (Full*)fh; }

// Embedded preview for the gallery. Returns JPEG bytes (first 4 bytes = flip, big-endian) or null.
JNIEXPORT jbyteArray JNICALL
Java_app_rawgrade_Native_thumb(JNIEnv* env, jclass, jint fd) {
    std::vector<uint8_t> file;
    if (!read_fd(fd, file)) return nullptr;
    Thumb t;
    std::string err = extract_thumb(file.data(), file.size(), t);
    if (!err.empty() || t.kind != 'J') return nullptr;
    jbyteArray a = env->NewByteArray((jsize)t.data.size() + 4);
    jbyte hdr[4] = {0, 0, 0, (jbyte)t.flip};
    env->SetByteArrayRegion(a, 0, 4, hdr);
    env->SetByteArrayRegion(a, 4, (jsize)t.data.size(), (const jbyte*)t.data.data());
    return a;
}

}  // extern "C"
