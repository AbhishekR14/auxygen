// JNI facade. Maps 1:1 onto com.auxygen.dj.engine.EngineBridge.
#include <jni.h>
#include <time.h>

#include <android/log.h>
#include <unistd.h>

#include <atomic>

#include "Decoder.h"
#include "DjEngine.h"
#include "Engine.h"
#include "Midi.h"

using namespace aux;

namespace {
ToneStream gUsb;       // stream on the controller's sound card
ToneStream gPhone;     // second concurrent stream (phone speaker) for fallback test (b)
MidiIO gMidi;

ToneStream& slot(jint s) { return s == 1 ? gPhone : gUsb; }

DjEngine& dj() {
    static DjEngine* e = [] {
        auto* x = new DjEngine();  // lives for the whole process
        gMidi.setControlSink([](void* ctx, int32_t c, int32_t v) { static_cast<EngineCore*>(ctx)->onMidiControl(c, v); },
                             &x->core());
        return x;
    }();
    return *e;
}

constexpr int kDecodeSlots = 4;
std::atomic<float> gDecodeProgress[kDecodeSlots];
std::atomic<bool> gDecodeCancel[kDecodeSlots];
std::atomic<int32_t> gDecodeError[kDecodeSlots];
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

// ---------------------------------------------------------------- DJ engine (Phase 2)

JNIEXPORT jint JNICALL FN(nativeEngineOpenMain)(JNIEnv*, jobject, jint deviceId, jint sampleRate, jint channels,
                                                jboolean exclusive, jint bursts) {
    return dj().openMain(deviceId, sampleRate, channels, exclusive, bursts);
}

JNIEXPORT void JNICALL FN(nativeEngineCloseMain)(JNIEnv*, jobject) { dj().closeMain(); }

JNIEXPORT jint JNICALL FN(nativeEngineOpenSpeaker)(JNIEnv*, jobject, jint deviceId) {
    return dj().openSpeaker(deviceId);
}

JNIEXPORT void JNICALL FN(nativeEngineCloseSpeaker)(JNIEnv*, jobject) { dj().closeSpeaker(); }

JNIEXPORT void JNICALL FN(nativeEngineSetRoute)(JNIEnv*, jobject, jboolean toSpeaker) {
    dj().setRouteToSpeaker(toSpeaker);
}

JNIEXPORT void JNICALL FN(nativeEngineSetCueOffsetMs)(JNIEnv*, jobject, jfloat ms) { dj().setCueOffsetMs(ms); }

JNIEXPORT jlongArray JNICALL FN(nativeEngineStats)(JNIEnv* env, jobject) {
    int64_t v[kEsCount];
    dj().stats(v);
    jlongArray arr = env->NewLongArray(kEsCount);
    env->SetLongArrayRegion(arr, 0, kEsCount, reinterpret_cast<jlong*>(v));
    return arr;
}

JNIEXPORT void JNICALL FN(nativeSetParam)(JNIEnv*, jobject, jint id, jint deck, jfloat v) {
    dj().core().setParam(id, deck, v);
}

JNIEXPORT jfloat JNICALL FN(nativeGetParam)(JNIEnv*, jobject, jint id, jint deck) {
    return dj().core().param(id, deck);
}

JNIEXPORT jboolean JNICALL FN(nativeDeckCommand)(JNIEnv*, jobject, jint type, jint deck, jint i, jint kind, jdouble d) {
    Cmd c{};
    c.type = static_cast<CmdType>(type);
    if (c.type == CmdType::Load) return JNI_FALSE;  // use nativeDeckLoad
    c.deck = static_cast<uint8_t>(deck);
    c.i = i;
    c.kind = kind;
    c.d = d;
    return dj().core().command(c) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL FN(nativeSetActionTable)(JNIEnv* env, jobject, jintArray flat) {
    const jsize n = env->GetArrayLength(flat);
    jint* p = env->GetIntArrayElements(flat, nullptr);
    dj().core().setActionTable(reinterpret_cast<const int32_t*>(p), n);
    env->ReleaseIntArrayElements(flat, p, JNI_ABORT);
}

// Blocking: call from a background thread. Takes a dup of fd. Returns a Track handle or 0.
JNIEXPORT jlong JNICALL FN(nativeDecode)(JNIEnv*, jobject, jint slot, jint fd, jlong offset, jlong length,
                                         jint targetRate) {
    if (slot < 0 || slot >= kDecodeSlots) return 0;
    gDecodeCancel[slot].store(false);
    gDecodeProgress[slot].store(0.f);
    int32_t err = 0;
    Track* t = decodeToTrack(fd, offset, length, targetRate, &gDecodeProgress[slot], &gDecodeCancel[slot], &err);
    gDecodeError[slot].store(err);
    return reinterpret_cast<jlong>(t);
}

JNIEXPORT jfloat JNICALL FN(nativeDecodeProgress)(JNIEnv*, jobject, jint slot) {
    return (slot >= 0 && slot < kDecodeSlots) ? gDecodeProgress[slot].load() : 0.f;
}

JNIEXPORT void JNICALL FN(nativeDecodeCancel)(JNIEnv*, jobject, jint slot) {
    if (slot >= 0 && slot < kDecodeSlots) gDecodeCancel[slot].store(true);
}

JNIEXPORT jint JNICALL FN(nativeDecodeError)(JNIEnv*, jobject, jint slot) {
    return (slot >= 0 && slot < kDecodeSlots) ? gDecodeError[slot].load() : 0;
}

// [frames, sampleRate]
JNIEXPORT jlongArray JNICALL FN(nativeTrackInfo)(JNIEnv* env, jobject, jlong handle) {
    auto* t = reinterpret_cast<Track*>(handle);
    jlong v[2] = {t ? t->frames : 0, t ? t->sampleRate : 0};
    jlongArray arr = env->NewLongArray(2);
    env->SetLongArrayRegion(arr, 0, 2, v);
    return arr;
}

JNIEXPORT jbyteArray JNICALL FN(nativeTrackWave)(JNIEnv* env, jobject, jlong handle) {
    auto* t = reinterpret_cast<Track*>(handle);
    const jsize n = t ? static_cast<jsize>(t->wave.size()) : 0;
    jbyteArray arr = env->NewByteArray(n);
    if (n) env->SetByteArrayRegion(arr, 0, n, reinterpret_cast<const jbyte*>(t->wave.data()));
    return arr;
}

JNIEXPORT void JNICALL FN(nativeTrackFree)(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Track*>(handle);
}

// Hands the track to the deck (ownership moves to the engine). handle 0 ejects.
JNIEXPORT jboolean JNICALL FN(nativeDeckLoad)(JNIEnv*, jobject, jint deck, jlong handle, jlong id) {
    Cmd c{};
    c.type = CmdType::Load;
    c.deck = static_cast<uint8_t>(deck);
    c.track = reinterpret_cast<Track*>(handle);
    c.id = id;
    return dj().core().command(c) ? JNI_TRUE : JNI_FALSE;
}

// Frees tracks the decks have let go of. Call regularly from a non-audio thread.
JNIEXPORT jint JNICALL FN(nativeCollectGarbage)(JNIEnv*, jobject) {
    int n = 0;
    while (Track* t = dj().core().popRetired()) { delete t; ++n; }
    return n;
}

// Per deck (kDeckFields each): pos, cue, frames, rate, trackRate, playing, previewing, scratching,
// keyLockActive, trackId, peak, tempoRate; then masterPeak, cuePeak, limiterGain, midiActions.
// Peaks are reset by reading.
JNIEXPORT jdoubleArray JNICALL FN(nativeEngineState)(JNIEnv* env, jobject) {
    constexpr int kDeckFields = 12;
    EngineCore& e = dj().core();
    double v[EngineCore::kDecks * kDeckFields + 4];
    for (int d = 0; d < EngineCore::kDecks; ++d) {
        const DeckState& s = e.deck[d];
        double* o = v + d * kDeckFields;
        o[0] = s.posFrames.load();
        o[1] = s.cueFrames.load();
        o[2] = static_cast<double>(s.trackFrames.load());
        o[3] = s.rate.load();
        o[4] = s.trackRate.load();
        o[5] = s.playing.load() ? 1 : 0;
        o[6] = s.previewing.load() ? 1 : 0;
        o[7] = s.scratching.load() ? 1 : 0;
        o[8] = s.keyLockActive.load() ? 1 : 0;
        o[9] = static_cast<double>(s.trackId.load());
        o[10] = e.deckPeak[d].exchange(0.f);
        o[11] = e.tempoRate(d);
    }
    double* g = v + EngineCore::kDecks * kDeckFields;
    g[0] = e.masterPeak.exchange(0.f);
    g[1] = e.cuePeak.exchange(0.f);
    g[2] = e.limiterGain.load();
    g[3] = e.midiActions.load();
    const jsize n = static_cast<jsize>(sizeof(v) / sizeof(v[0]));
    jdoubleArray arr = env->NewDoubleArray(n);
    env->SetDoubleArrayRegion(arr, 0, n, v);
    return arr;
}

JNIEXPORT jlong JNICALL FN(nativeNowNanos)(JNIEnv*, jobject) {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return static_cast<jlong>(t.tv_sec) * 1000000000LL + t.tv_nsec;
}

}  // extern "C"
