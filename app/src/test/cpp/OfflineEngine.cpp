#include "OfflineEngine.h"

#include <algorithm>

namespace looper {

EngineBase* createPlatformEngine() { return new OfflineEngine(); }

int32_t OfflineEngine::openOutput(int32_t sampleRate, int32_t) {
    std::lock_guard<std::mutex> lock(mu_);
    ensureCoreLocked(sampleRate > 0 ? sampleRate : 48000);
    outputOpen_ = true;
    disconnected_ = false;
    // Commands are applied at the next render() block, as with a live callback.
    running_ = true;
    return core_->sampleRate();
}

void OfflineEngine::closeOutput() {
    std::lock_guard<std::mutex> lock(mu_);
    outputOpen_ = false;
    inputOpen_ = false;
    setRunningLocked(false);
}

int32_t OfflineEngine::openInput(int32_t, bool) {
    std::lock_guard<std::mutex> lock(mu_);
    if (!outputOpen_) return -10;
    inputOpen_ = true;
    return 0;
}

void OfflineEngine::closeInput() {
    std::lock_guard<std::mutex> lock(mu_);
    inputOpen_ = false;
}

std::vector<int32_t> OfflineEngine::streamInfo() {
    std::lock_guard<std::mutex> lock(mu_);
    std::vector<int32_t> v(12, 0);
    v[0] = core_ ? core_->sampleRate() : 0;
    v[1] = outputOpen_ ? 1 : 0;
    v[2] = inputOpen_ ? 2 : 0;
    v[4] = 192;
    v[5] = 384;
    v[6] = 192;
    v[7] = 384;
    v[8] = outputOpen_ ? 1 : 0;
    v[9] = inputOpen_ ? 1 : 0;
    return v;
}

std::vector<double> OfflineEngine::latencyMs() {
    std::lock_guard<std::mutex> lock(mu_);
    return {outputOpen_ ? outLatency_ : -1.0, inputOpen_ ? inLatency_ : -1.0};
}

std::vector<float> OfflineEngine::render(int64_t frames, int32_t block) {
    std::lock_guard<std::mutex> lock(mu_);
    std::vector<float> out(size_t(std::max<int64_t>(0, frames)), 0.0f);
    if (!core_ || !outputOpen_ || frames <= 0) return out;
    block = std::max(1, block);
    std::vector<float> in(size_t(block), 0.0f);
    int64_t done = 0;
    while (done < frames) {
        const int32_t n = int32_t(std::min<int64_t>(block, frames - done));
        for (int32_t i = 0; i < n; ++i) {
            const int64_t c = clock_ + i;
            float v = 0.0f;
            const int64_t si = c - signalStart_;
            if (si >= 0 && si < int64_t(signal_.size())) v += signal_[size_t(si)];
            const int64_t li = c - loopbackDelay_;
            if (loopbackGain_ != 0.0f && li >= 0 && li < int64_t(history_.size())) {
                v += loopbackGain_ * history_[size_t(li)];
            }
            in[size_t(i)] = v;
        }
        core_->process(out.data() + done, inputOpen_ ? in.data() : nullptr, n);
        history_.insert(history_.end(), out.begin() + done, out.begin() + done + n);
        clock_ += n;
        done += n;
    }
    collectLocked();
    return out;
}

void OfflineEngine::setInputSignal(std::vector<float> signal, int64_t startClock) {
    std::lock_guard<std::mutex> lock(mu_);
    signal_ = std::move(signal);
    signalStart_ = startClock;
}

void OfflineEngine::setLoopback(int64_t delayFrames, float gain) {
    std::lock_guard<std::mutex> lock(mu_);
    loopbackDelay_ = delayFrames;
    loopbackGain_ = gain;
}

void OfflineEngine::setReportedLatency(double outMs, double inMs) {
    std::lock_guard<std::mutex> lock(mu_);
    outLatency_ = outMs;
    inLatency_ = inMs;
}

void OfflineEngine::simulateDisconnect() {
    std::lock_guard<std::mutex> lock(mu_);
    disconnected_ = true;
}

}  // namespace looper
