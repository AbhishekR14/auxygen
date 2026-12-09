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

#include "MidiParser.h"
#include "SpscQueue.h"

namespace aux {

class MidiIO {
public:
    // Returns 0 on success, negative errno-style code on failure.
    int32_t open(JNIEnv* env, jobject midiDevice, int32_t outPortIndex, int32_t inPortIndex);
    void close();
    bool isOpen() const { return running_.load(); }

    // Send raw bytes to the controller (LEDs). Call from any non-audio thread.
    int32_t send(const uint8_t* data, size_t len);

    // Drain parsed messages for the UI log (single consumer).
    bool popForLog(MidiMsg& m) { return logQueue_.pop(m); }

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
    MidiParser parser_;
    SpscQueue<MidiMsg, 8192> logQueue_;
};

}  // namespace aux
