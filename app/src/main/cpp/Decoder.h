#pragma once
// Decodes a whole audio file (MP3/AAC/FLAC/WAV/...) to RAM with the NDK MediaExtractor +
// MediaCodec, then resamples it to the engine rate. Runs on a background thread.
#include <atomic>
#include <cstdint>

#include "Track.h"

namespace aux {

enum DecodeError : int32_t {
    kDecodeOk = 0,
    kDecodeNoSource = -1,     // setDataSource failed (bad fd / unsupported container)
    kDecodeNoAudio = -2,      // no audio track in the file
    kDecodeNoCodec = -3,      // no decoder for the format
    kDecodeCodecFailed = -4,  // configure/start/dequeue error
    kDecodeEmpty = -5,        // decoded zero frames
    kDecodeCancelled = -6,
};

// Returns a new Track (caller owns it) or nullptr with *err set.
// progress goes 0..0.9 while decoding and 0.9..1 while resampling.
Track* decodeToTrack(int fd, int64_t offset, int64_t length, int32_t targetRate,
                     std::atomic<float>* progress, const std::atomic<bool>* cancel, int32_t* err);

}  // namespace aux
