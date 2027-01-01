#pragma once

#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "AudioBuffer.h"
#include "LooperCore.h"

namespace looper {

// Control-thread side of the engine: owns audio buffers, forwards commands
// to the real-time core and releases buffers only after the audio thread has
// acknowledged it no longer references them. Platform subclasses provide the
// actual audio streams (Oboe on Android, an offline renderer on the host).
class EngineBase {
public:
    static constexpr float kRecordingPeak = 0.7f;       // about -3 dBFS; the output limiter catches stacked peaks
    static constexpr float kMaxRecordingBoost = 16.0f;  // +24 dB
    virtual ~EngineBase() = default;

    // Platform stream management.
    virtual int32_t openOutput(int32_t sampleRate, int32_t deviceId) = 0;  // sample rate or < 0
    virtual void closeOutput() = 0;
    virtual int32_t openInput(int32_t deviceId, bool allocateSession) = 0;  // 0 or < 0
    virtual void closeInput() = 0;
    virtual bool isDisconnected() = 0;
    // [sampleRate, outDeviceId, inDeviceId, inSessionId, outBurst, outBuffer, inBurst, inBuffer, outOpen, inOpen,
    //  outExclusive, inExclusive]
    virtual std::vector<int32_t> streamInfo() = 0;
    virtual std::vector<double> latencyMs() = 0;  // [output, input], -1 when unknown

    int32_t sampleRate();
    int32_t allocateBuffer(int64_t frames);
    std::vector<int64_t> loadWav(const std::string& path);  // [handle, sampleRate, frames] or [-1]
    std::string lastError();

    // stride = frames per pass for a layer that spans several passes of the loop (0 = one pass);
    // phase = song cycle at which its first pass plays.
    bool addLayer(int32_t handle, int64_t start, int64_t frames, float gain, bool enabled, bool backing,
                  int64_t stride = 0, int64_t phase = 0);
    void removeLayer(int32_t handle);
    // Trims a completed recording to [frames] and boosts quiet recordings towards
    // kRecordingPeak. Call before writeWav and waveform.
    bool finishRecording(int32_t handle, int64_t frames);
    bool writeWav(int32_t handle, int64_t frames, const std::string& path);
    std::vector<float> waveform(int32_t handle, int64_t frames, int32_t buckets);

    void setEnabled(int32_t handle, bool enabled);
    void setGain(int32_t handle, float gain);
    void setTimeline(int64_t frames);
    void setRange(int64_t a, int64_t b);
    void play();
    void stop();
    void seek(int64_t frame);
    bool startBacking(int32_t handle);
    void finishBacking(int64_t extraFrames);
    void cancelBacking();
    bool armCapture(int32_t handle, int32_t mode, int64_t compensationFrames, bool startNow);
    void cancelCapture();
    void finishCaptureEarly();
    void forceCompleteCapture();

    std::vector<int64_t> snapshot();
    std::vector<int64_t> pollEvents();

protected:
    // Callers hold mu_.
    void ensureCoreLocked(int32_t sampleRate);
    void setRunningLocked(bool running);
    void postLocked(Command c);
    void collectLocked();

    std::mutex mu_;
    std::unique_ptr<LooperCore> core_;
    bool running_ = false;
    bool boostRecordings_ = true;

private:
    std::shared_ptr<AudioBuffer> bufferLocked(int32_t handle);

    std::unordered_map<int32_t, std::shared_ptr<AudioBuffer>> buffers_;
    std::vector<std::pair<uint64_t, std::shared_ptr<AudioBuffer>>> retired_;
    uint64_t seq_ = 0;
    int32_t nextHandle_ = 1;
    std::string lastError_;
};

}  // namespace looper
