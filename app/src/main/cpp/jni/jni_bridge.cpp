// JNI surface for app.looper.audio.NativeEngine. Compiled into both the
// Android library (Oboe streams) and the host test library (offline streams).
#include <jni.h>

#include <string>
#include <vector>

#include "../core/EngineBase.h"

namespace looper {
EngineBase* createPlatformEngine();
}

using looper::EngineBase;

namespace {

EngineBase* E(jlong ptr) { return reinterpret_cast<EngineBase*>(ptr); }

std::string str(JNIEnv* env, jstring s) {
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

jlongArray longs(JNIEnv* env, const std::vector<int64_t>& v) {
    jlongArray a = env->NewLongArray(jsize(v.size()));
    if (!v.empty()) env->SetLongArrayRegion(a, 0, jsize(v.size()), reinterpret_cast<const jlong*>(v.data()));
    return a;
}

}  // namespace

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_app_looper_audio_NativeEngine_##name

FN(jlong, create)(JNIEnv*, jobject) { return reinterpret_cast<jlong>(looper::createPlatformEngine()); }
FN(void, destroy)(JNIEnv*, jobject, jlong p) { delete E(p); }

FN(jint, openOutput)(JNIEnv*, jobject, jlong p, jint rate, jint device) { return E(p)->openOutput(rate, device); }
FN(void, closeOutput)(JNIEnv*, jobject, jlong p) { E(p)->closeOutput(); }
FN(jint, openInput)(JNIEnv*, jobject, jlong p, jint device, jboolean session) {
    return E(p)->openInput(device, session);
}
FN(void, closeInput)(JNIEnv*, jobject, jlong p) { E(p)->closeInput(); }
FN(jboolean, isDisconnected)(JNIEnv*, jobject, jlong p) { return E(p)->isDisconnected(); }

FN(jintArray, streamInfo)(JNIEnv* env, jobject, jlong p) {
    auto v = E(p)->streamInfo();
    jintArray a = env->NewIntArray(jsize(v.size()));
    env->SetIntArrayRegion(a, 0, jsize(v.size()), v.data());
    return a;
}
FN(jdoubleArray, latencyMs)(JNIEnv* env, jobject, jlong p) {
    auto v = E(p)->latencyMs();
    jdoubleArray a = env->NewDoubleArray(jsize(v.size()));
    env->SetDoubleArrayRegion(a, 0, jsize(v.size()), v.data());
    return a;
}

FN(jint, sampleRate)(JNIEnv*, jobject, jlong p) { return E(p)->sampleRate(); }
FN(jint, allocateBuffer)(JNIEnv*, jobject, jlong p, jlong frames) { return E(p)->allocateBuffer(frames); }
FN(jlongArray, loadWav)(JNIEnv* env, jobject, jlong p, jstring path) {
    return longs(env, E(p)->loadWav(str(env, path)));
}
FN(jstring, lastError)(JNIEnv* env, jobject, jlong p) { return env->NewStringUTF(E(p)->lastError().c_str()); }

FN(jboolean, addLayer)(JNIEnv*, jobject, jlong p, jint h, jlong start, jlong frames, jfloat gain, jboolean on,
                       jboolean backing, jlong stride, jlong phase) {
    return E(p)->addLayer(h, start, frames, gain, on, backing, stride, phase);
}
FN(void, removeLayer)(JNIEnv*, jobject, jlong p, jint h) { E(p)->removeLayer(h); }
FN(jboolean, finishRecording)(JNIEnv*, jobject, jlong p, jint h, jlong frames) { return E(p)->finishRecording(h, frames); }
FN(jboolean, writeWav)(JNIEnv* env, jobject, jlong p, jint h, jlong frames, jstring path) {
    return E(p)->writeWav(h, frames, str(env, path));
}
FN(jfloatArray, waveform)(JNIEnv* env, jobject, jlong p, jint h, jlong frames, jint buckets) {
    auto v = E(p)->waveform(h, frames, buckets);
    jfloatArray a = env->NewFloatArray(jsize(v.size()));
    env->SetFloatArrayRegion(a, 0, jsize(v.size()), v.data());
    return a;
}

FN(void, setEnabled)(JNIEnv*, jobject, jlong p, jint h, jboolean on) { E(p)->setEnabled(h, on); }
FN(void, setGain)(JNIEnv*, jobject, jlong p, jint h, jfloat g) { E(p)->setGain(h, g); }
FN(void, setTimeline)(JNIEnv*, jobject, jlong p, jlong frames) { E(p)->setTimeline(frames); }
FN(void, setRange)(JNIEnv*, jobject, jlong p, jlong a, jlong b) { E(p)->setRange(a, b); }
FN(void, play)(JNIEnv*, jobject, jlong p) { E(p)->play(); }
FN(void, stop)(JNIEnv*, jobject, jlong p) { E(p)->stop(); }
FN(void, seek)(JNIEnv*, jobject, jlong p, jlong f) { E(p)->seek(f); }
FN(jboolean, startBacking)(JNIEnv*, jobject, jlong p, jint h) { return E(p)->startBacking(h); }
FN(void, finishBacking)(JNIEnv*, jobject, jlong p, jlong extra) { E(p)->finishBacking(extra); }
FN(void, cancelBacking)(JNIEnv*, jobject, jlong p) { E(p)->cancelBacking(); }
FN(jboolean, armCapture)(JNIEnv*, jobject, jlong p, jint h, jint mode, jlong comp, jboolean now) {
    return E(p)->armCapture(h, mode, comp, now);
}
FN(void, cancelCapture)(JNIEnv*, jobject, jlong p) { E(p)->cancelCapture(); }
FN(void, finishCaptureEarly)(JNIEnv*, jobject, jlong p) { E(p)->finishCaptureEarly(); }
FN(void, forceCompleteCapture)(JNIEnv*, jobject, jlong p) { E(p)->forceCompleteCapture(); }

FN(jlongArray, snapshot)(JNIEnv* env, jobject, jlong p) { return longs(env, E(p)->snapshot()); }
FN(jlongArray, pollEvents)(JNIEnv* env, jobject, jlong p) { return longs(env, E(p)->pollEvents()); }
