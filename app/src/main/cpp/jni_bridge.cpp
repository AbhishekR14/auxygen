// JNI facade. Maps 1:1 onto com.auxygen.dj.engine.EngineBridge.
#include <jni.h>
#include <time.h>

#include "Engine.h"
#include "Midi.h"

using namespace aux;

namespace {
ToneStream gUsb;       // stream on the controller's sound card
ToneStream gPhone;     // second concurrent stream (phone speaker) for fallback test (b)
MidiIO gMidi;

ToneStream& slot(jint s) { return s == 1 ? gPhone : gUsb; }
}  // namespace

#define FN(name) Java_com_auxygen_dj_engine_EngineBridge_##name

extern "C" {

JNIEXPORT jint JNICALL FN(nativeOpenStream)(JNIEnv*, jobject, jint s, jint deviceId, jint req,
                                            jint sampleRate, jboolean exclusive) {
    return slot(s).open(deviceId, static_cast<ChannelRequest>(req), sampleRate, exclusive);
}

JNIEXPORT void JNICALL FN(nativeCloseStream)(JNIEnv*, jobject, jint s) { slot(s).close(); }

JNIEXPORT void JNICALL FN(nativeSetToneMask)(JNIEnv*, jobject, jint s, jint mask) {
    slot(s).setChannelMask(static_cast<uint32_t>(mask));
}

JNIEXPORT void JNICALL FN(nativeSetLevel)(JNIEnv*, jobject, jint s, jfloat level) {
    slot(s).setLevel(level);
}

JNIEXPORT jlongArray JNICALL FN(nativeStreamStats)(JNIEnv* env, jobject, jint s) {
    int64_t v[kStatCount];
    slot(s).stats(v);
    jlongArray arr = env->NewLongArray(kStatCount);
    env->SetLongArrayRegion(arr, 0, kStatCount, reinterpret_cast<jlong*>(v));
    return arr;
}

JNIEXPORT jint JNICALL FN(nativeMidiOpen)(JNIEnv* env, jobject, jobject device, jint outPort,
                                          jint inPort) {
    return gMidi.open(env, device, outPort, inPort);
}

JNIEXPORT void JNICALL FN(nativeMidiClose)(JNIEnv*, jobject) { gMidi.close(); }

JNIEXPORT jint JNICALL FN(nativeMidiSend)(JNIEnv* env, jobject, jbyteArray bytes) {
    const jsize n = env->GetArrayLength(bytes);
    if (n <= 0 || n > 1024) return -1;
    uint8_t buf[1024];
    env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte*>(buf));
    return gMidi.send(buf, static_cast<size_t>(n));
}

// Returns triples [timestampNanos, packed, resolved] where
//   packed   = len<<24 | status<<16 | d1<<8 | d2
//   resolved = (control+1)<<32 | (value & 0xFFFFFFFF)   (control+1 == 0 => unmapped)
// Only ever called from one Kotlin thread (MidiHub), so the static buffer is safe.
JNIEXPORT jlongArray JNICALL FN(nativeMidiDrain)(JNIEnv* env, jobject, jint max) {
    if (max <= 0) max = 1;
    if (max > 4096) max = 4096;
    static jlong tmp[4096 * 3];
    int n = 0;
    MidiEvent e;
    while (n < max && gMidi.popForLog(e)) {
        const MidiMsg& m = e.msg;
        tmp[n * 3] = m.timestampNanos;
        tmp[n * 3 + 1] = (static_cast<jlong>(m.length) << 24) | (static_cast<jlong>(m.status) << 16) |
                         (static_cast<jlong>(m.data1) << 8) | m.data2;
        tmp[n * 3 + 2] = (static_cast<jlong>(e.control + 1) << 32) |
                         static_cast<jlong>(static_cast<uint32_t>(e.value));
        ++n;
    }
    jlongArray arr = env->NewLongArray(n * 3);
    if (n) env->SetLongArrayRegion(arr, 0, n * 3, tmp);
    return arr;
}

JNIEXPORT void JNICALL FN(nativeMappingLoad)(JNIEnv* env, jobject, jintArray flat) {
    const jsize n = env->GetArrayLength(flat);
    jint* p = env->GetIntArrayElements(flat, nullptr);
    gMidi.mapping().load(reinterpret_cast<const int32_t*>(p), n);
    env->ReleaseIntArrayElements(flat, p, JNI_ABORT);
}

JNIEXPORT jlongArray JNICALL FN(nativeMidiCounters)(JNIEnv* env, jobject) {
    jlong v[3] = {gMidi.isOpen() ? 1 : 0, gMidi.received(), gMidi.dropped()};
    jlongArray arr = env->NewLongArray(3);
    env->SetLongArrayRegion(arr, 0, 3, v);
    return arr;
}

JNIEXPORT jlong JNICALL FN(nativeNowNanos)(JNIEnv*, jobject) {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return static_cast<jlong>(t.tv_sec) * 1000000000LL + t.tv_nsec;
}

}  // extern "C"
