#pragma once

#include <vector>

#include "../../main/cpp/core/EngineBase.h"

namespace looper {

// Host stand-in for the Oboe engine: no device, rendering is driven by the
// test. Input can be a scripted signal and/or a delayed copy of the output
// (an idealised "speaker to microphone" loopback). These are simulations,
// not microphone measurements.
class OfflineEngine : public EngineBase {
public:
    int32_t openOutput(int32_t sampleRate, int32_t deviceId) override;
    void closeOutput() override;
    int32_t openInput(int32_t deviceId, bool allocateSession) override;
    void closeInput() override;
    bool isDisconnected() override { return disconnected_; }
    std::vector<int32_t> streamInfo() override;
    std::vector<double> latencyMs() override;

    // Test hooks.
    std::vector<float> render(int64_t frames, int32_t block);
    void setInputSignal(std::vector<float> signal, int64_t startClock);
    void setLoopback(int64_t delayFrames, float gain);
    void setReportedLatency(double outMs, double inMs);
    void simulateDisconnect();
    void setRecordingBoost(bool on) { boostRecordings_ = on; }

private:
    bool outputOpen_ = false;
    bool inputOpen_ = false;
    bool disconnected_ = false;
    int64_t clock_ = 0;
    std::vector<float> signal_;
    int64_t signalStart_ = 0;
    int64_t loopbackDelay_ = 0;
    float loopbackGain_ = 0.0f;
    std::vector<float> history_;  // everything rendered so far
    double outLatency_ = -1.0;
    double inLatency_ = -1.0;
};

}  // namespace looper
