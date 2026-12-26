#include "Wav.h"

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <unistd.h>

namespace looper {
namespace {

void put32(uint8_t* p, uint32_t v) {
    p[0] = v & 0xff; p[1] = (v >> 8) & 0xff; p[2] = (v >> 16) & 0xff; p[3] = (v >> 24) & 0xff;
}
void put16(uint8_t* p, uint16_t v) {
    p[0] = v & 0xff; p[1] = (v >> 8) & 0xff;
}
uint32_t get32(const uint8_t* p) {
    return uint32_t(p[0]) | (uint32_t(p[1]) << 8) | (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
}
uint16_t get16(const uint8_t* p) {
    return uint16_t(p[0] | (p[1] << 8));
}

}  // namespace

bool writeWavFloat(const std::string& path, const float* samples, int64_t frames, int32_t sampleRate) {
    if (frames < 0 || frames > (int64_t(0xFFFFFFFF) - 64) / 4) return false;
    FILE* f = std::fopen(path.c_str(), "wb");
    if (!f) return false;
    const uint32_t dataBytes = uint32_t(frames * 4);
    uint8_t header[58];
    std::memcpy(header, "RIFF", 4);
    put32(header + 4, 50 + dataBytes);
    std::memcpy(header + 8, "WAVE", 4);
    std::memcpy(header + 12, "fmt ", 4);
    put32(header + 16, 18);
    put16(header + 20, 3);  // IEEE float
    put16(header + 22, 1);  // mono
    put32(header + 24, uint32_t(sampleRate));
    put32(header + 28, uint32_t(sampleRate) * 4);
    put16(header + 32, 4);
    put16(header + 34, 32);
    put16(header + 36, 0);
    std::memcpy(header + 38, "fact", 4);
    put32(header + 42, 4);
    put32(header + 46, uint32_t(frames));
    std::memcpy(header + 50, "data", 4);
    put32(header + 54, dataBytes);

    bool ok = std::fwrite(header, 1, sizeof(header), f) == sizeof(header);
    // Little-endian hosts only (all Android ABIs and the test host).
    if (ok && frames > 0) ok = std::fwrite(samples, sizeof(float), size_t(frames), f) == size_t(frames);
    if (ok) ok = std::fflush(f) == 0;
    if (ok) ok = fsync(fileno(f)) == 0;
    if (std::fclose(f) != 0) ok = false;
    return ok;
}

std::string readWav(const std::string& path, WavData& out) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return "file not found";
    std::vector<uint8_t> bytes;
    {
        std::fseek(f, 0, SEEK_END);
        long size = std::ftell(f);
        std::fseek(f, 0, SEEK_SET);
        if (size < 12) { std::fclose(f); return "file too small"; }
        bytes.resize(size_t(size));
        size_t got = std::fread(bytes.data(), 1, bytes.size(), f);
        std::fclose(f);
        if (got != bytes.size()) return "read error";
    }
    if (std::memcmp(bytes.data(), "RIFF", 4) != 0 || std::memcmp(bytes.data() + 8, "WAVE", 4) != 0) {
        return "not a WAV file";
    }
    uint16_t format = 0, channels = 0, bits = 0;
    uint32_t rate = 0;
    const uint8_t* data = nullptr;
    uint32_t dataSize = 0;
    size_t pos = 12;
    while (pos + 8 <= bytes.size()) {
        const uint8_t* chunk = bytes.data() + pos;
        uint32_t size = get32(chunk + 4);
        size_t bodyStart = pos + 8;
        size_t available = bytes.size() - bodyStart;
        if (std::memcmp(chunk, "fmt ", 4) == 0 && size >= 16 && available >= 16) {
            format = get16(chunk + 8);
            channels = get16(chunk + 10);
            rate = get32(chunk + 12);
            bits = get16(chunk + 22);
            if (format == 0xFFFE && size >= 40 && available >= 40) format = get16(chunk + 32);
        } else if (std::memcmp(chunk, "data", 4) == 0) {
            data = chunk + 8;
            // Tolerate a truncated final chunk (interrupted write).
            dataSize = uint32_t(std::min<size_t>(size, available));
            break;
        }
        pos = bodyStart + size + (size & 1);
    }
    if (!data || channels == 0 || rate == 0) return "missing fmt or data chunk";
    const bool isFloat = format == 3 && bits == 32;
    const bool isPcm16 = format == 1 && bits == 16;
    if (!isFloat && !isPcm16) return "unsupported WAV encoding";
    const uint32_t bytesPerFrame = channels * (bits / 8);
    const uint32_t frames = dataSize / bytesPerFrame;
    out.sampleRate = int32_t(rate);
    out.samples.assign(frames, 0.0f);
    for (uint32_t i = 0; i < frames; ++i) {
        float sum = 0.0f;
        for (uint16_t c = 0; c < channels; ++c) {
            const uint8_t* s = data + size_t(i) * bytesPerFrame + c * (bits / 8);
            if (isFloat) {
                float v;
                std::memcpy(&v, s, 4);
                sum += v;
            } else {
                sum += float(int16_t(get16(s))) / 32768.0f;
            }
        }
        out.samples[i] = sum / float(channels);
    }
    return {};
}

}  // namespace looper
