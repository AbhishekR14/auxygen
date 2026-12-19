#pragma once
// MIDI I/O through the NDK AMidi API. Kotlin opens the device with MidiManager and
// hands the android.media.midi.MidiDevice to native; a native thread then polls the
// controller's output port and pushes parsed messages into a lock-free queue.
#include <amidi/AMidi.h>
#include <atomic>
#include <cstdint>
#include <jni.h>
#include <mutex>
#include <thread>

#include "Mapping.h"
#include "MidiParser.h"
#include "SpscQueue.h"

namespace aux {

// One incoming message plus what the mapping made of it.
struct MidiEvent {
    MidiMsg msg;
    int16_t control;  // -1 = unmapped
    int32_t value;    // decoded value (14-bit combined, relative delta, ...)
};

class MidiIO {
public:
    // Returns 0 on success, negative errno-style code on failure.
    int32_t open(JNIEnv* env, jobject midiDevice, int32_t outPortIndex, int32_t inPortIndex);
    void close();
    bool isOpen() const { return running_.load(); }

    // Send raw bytes to the controller (LEDs). Call from any non-audio thread.
    int32_t send(const uint8_t* data, size_t len);

    // Drain parsed messages for the UI log (single consumer).
    bool popForLog(MidiEvent& e) { return logQueue_.pop(e); }

    Mapping& mapping() { return mapping_; }

    // Mapped controls also go straight to the engine from the MIDI thread (set once at start-up).
    using ControlSink = void (*)(void* ctx, int32_t control, int32_t value);
    void setControlSink(ControlSink fn, void* ctx) { sinkCtx_ = ctx; sink_ = fn; }

    int64_t received() const { return received_.load(); }
    int64_t dropped() const { return dropped_.load(); }

private:
    void readLoop();

    AMidiDevice* device_ = nullptr;
    AMidiOutputPort* outPort_ = nullptr;  // controller -> us
    AMidiInputPort* inPort_ = nullptr;    // us -> controller
    std::thread thread_;
    std::atomic<bool> running_{false};
    std::mutex sendLock_;
    std::atomic<int64_t> received_{0};
    std::atomic<int64_t> dropped_{0};
    ControlSink sink_ = nullptr;
    void* sinkCtx_ = nullptr;
    MidiParser parser_;
    Mapping mapping_;
    SpscQueue<MidiEvent, 8192> logQueue_;
};

}  // namespace aux
