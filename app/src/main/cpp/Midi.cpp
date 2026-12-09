#include "Midi.h"

#include <android/log.h>
#include <pthread.h>
#include <sys/resource.h>
#include <time.h>

#define LOG_TAG "AuxMidi"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace aux {

int32_t MidiIO::open(JNIEnv* env, jobject midiDevice, int32_t outPortIndex, int32_t inPortIndex) {
    close();
    media_status_t st = AMidiDevice_fromJava(env, midiDevice, &device_);
    if (st != AMEDIA_OK || !device_) {
        LOGW("AMidiDevice_fromJava failed: %d", st);
        device_ = nullptr;
        return -1;
    }
    if (outPortIndex >= 0) {
        st = AMidiOutputPort_open(device_, outPortIndex, &outPort_);
        if (st != AMEDIA_OK) {
            LOGW("AMidiOutputPort_open(%d) failed: %d", outPortIndex, st);
            outPort_ = nullptr;
        }
    }
    if (inPortIndex >= 0) {
        st = AMidiInputPort_open(device_, inPortIndex, &inPort_);
        if (st != AMEDIA_OK) {
            LOGW("AMidiInputPort_open(%d) failed: %d", inPortIndex, st);
            inPort_ = nullptr;
        }
    }
    if (!outPort_ && !inPort_) {
        AMidiDevice_release(device_);
        device_ = nullptr;
        return -2;
    }
    running_.store(true);
    if (outPort_) thread_ = std::thread(&MidiIO::readLoop, this);
    LOGI("MIDI open: out=%p in=%p", (void*)outPort_, (void*)inPort_);
    return 0;
}

void MidiIO::close() {
    running_.store(false);
    if (thread_.joinable()) thread_.join();
    {
        std::lock_guard<std::mutex> g(sendLock_);
        if (inPort_) { AMidiInputPort_close(inPort_); inPort_ = nullptr; }
    }
    if (outPort_) { AMidiOutputPort_close(outPort_); outPort_ = nullptr; }
    if (device_) { AMidiDevice_release(device_); device_ = nullptr; }
}

int32_t MidiIO::send(const uint8_t* data, size_t len) {
    std::lock_guard<std::mutex> g(sendLock_);
    if (!inPort_) return -1;
    ssize_t n = AMidiInputPort_send(inPort_, data, len);
    return static_cast<int32_t>(n);
}

void MidiIO::readLoop() {
    // Higher priority than UI, below the audio thread.
    setpriority(PRIO_PROCESS, 0, -16);
    pthread_setname_np(pthread_self(), "AuxMidiIn");

    uint8_t buf[1024];  // Android MIDI packets carry at most 1015 data bytes
    while (running_.load(std::memory_order_relaxed)) {
        int32_t opcode = 0;
        size_t numBytes = 0;
        int64_t ts = 0;
        ssize_t packets = AMidiOutputPort_receive(outPort_, &opcode, buf, sizeof(buf), &numBytes, &ts);
        if (packets > 0 && opcode == AMIDI_OPCODE_DATA && numBytes > 0) {
            parser_.feed(buf, numBytes, ts, [this](const MidiMsg& m) {
                received_.fetch_add(1, std::memory_order_relaxed);
                Resolved r;
                if (!mapping_.resolve(m, r)) return;  // first half of a 14-bit pair
                // Phase 2: mapped events also go to the engine's command queue here.
                if (!logQueue_.push(MidiEvent{m, r.control, r.value})) {
                    dropped_.fetch_add(1, std::memory_order_relaxed);
                }
            });
            continue;  // drain everything queued before sleeping
        }
        if (packets < 0) {
            LOGW("AMidiOutputPort_receive error %zd", packets);
        }
        // AMidi has no blocking receive; 1 ms polling keeps input latency < 1 ms.
        timespec t{0, 1000000};
        nanosleep(&t, nullptr);
    }
}

}  // namespace aux
