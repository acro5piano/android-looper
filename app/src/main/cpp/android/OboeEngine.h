#pragma once

#include <oboe/Oboe.h>

#include <atomic>
#include <memory>
#include <vector>

#include "../core/EngineBase.h"

namespace looper {

// Full-duplex Oboe engine. The output stream's callback drives the shared
// frame clock; the input stream is read non-blocking inside that callback so
// captured frames and played frames share one timeline.
class OboeEngine : public EngineBase,
                   public oboe::AudioStreamDataCallback,
                   public oboe::AudioStreamErrorCallback {
public:
    ~OboeEngine() override;

    int32_t openOutput(int32_t sampleRate, int32_t deviceId) override;
    void closeOutput() override;
    int32_t openInput(int32_t deviceId, bool allocateSession) override;
    void closeInput() override;
    bool isDisconnected() override { return disconnected_.load(); }
    std::vector<int32_t> streamInfo() override;
    std::vector<double> latencyMs() override;

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    void closeInputLocked();
    void closeOutputLocked();

    std::shared_ptr<oboe::AudioStream> out_;
    std::shared_ptr<oboe::AudioStream> in_;
    std::atomic<oboe::AudioStream*> inRaw_{nullptr};
    std::atomic<bool> needPrime_{false};
    std::atomic<int32_t> inCallback_{0};
    std::atomic<bool> disconnected_{false};
    std::vector<float> mono_;
    std::vector<float> input_;
    int32_t channels_ = 2;
    int32_t chunk_ = 0;
};

}  // namespace looper
