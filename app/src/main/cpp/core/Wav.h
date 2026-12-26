#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace looper {

struct WavData {
    int32_t sampleRate = 0;
    std::vector<float> samples;  // mono
};

// Writes mono 32-bit float WAV and fsyncs it. Returns false on any I/O error.
bool writeWavFloat(const std::string& path, const float* samples, int64_t frames, int32_t sampleRate);

// Reads 16-bit PCM or 32-bit float WAV, mixing multichannel files to mono.
// Returns an empty error string on success.
std::string readWav(const std::string& path, WavData& out);

}  // namespace looper
