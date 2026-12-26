// JNI hooks used only by JVM unit tests (app.looper.audio.HostAudio).
#include <jni.h>

#include "OfflineEngine.h"

using looper::OfflineEngine;

namespace {
OfflineEngine* H(jlong p) { return static_cast<OfflineEngine*>(reinterpret_cast<looper::EngineBase*>(p)); }
}

#define HFN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_app_looper_audio_HostAudio_##name

HFN(jfloatArray, render)(JNIEnv* env, jobject, jlong p, jlong frames, jint block) {
    auto v = H(p)->render(frames, block);
    jfloatArray a = env->NewFloatArray(jsize(v.size()));
    env->SetFloatArrayRegion(a, 0, jsize(v.size()), v.data());
    return a;
}
HFN(void, setInputSignal)(JNIEnv* env, jobject, jlong p, jfloatArray signal, jlong start) {
    const jsize n = env->GetArrayLength(signal);
    std::vector<float> v(static_cast<size_t>(n));
    env->GetFloatArrayRegion(signal, 0, n, v.data());
    H(p)->setInputSignal(std::move(v), start);
}
HFN(void, setLoopback)(JNIEnv*, jobject, jlong p, jlong delay, jfloat gain) { H(p)->setLoopback(delay, gain); }
HFN(void, setReportedLatency)(JNIEnv*, jobject, jlong p, jdouble out, jdouble in) {
    H(p)->setReportedLatency(out, in);
}
HFN(void, simulateDisconnect)(JNIEnv*, jobject, jlong p) { H(p)->simulateDisconnect(); }
HFN(void, setRecordingBoost)(JNIEnv*, jobject, jlong p, jboolean on) { H(p)->setRecordingBoost(on); }
