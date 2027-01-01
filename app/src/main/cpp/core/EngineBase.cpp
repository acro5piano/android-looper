#include "EngineBase.h"

#include <algorithm>
#include <cmath>

#include "Wav.h"

namespace looper {

void EngineBase::ensureCoreLocked(int32_t sampleRate) {
    if (!core_) core_ = std::make_unique<LooperCore>(sampleRate);
}

void EngineBase::setRunningLocked(bool running) {
    running_ = running;
    if (!running_ && core_) core_->drainCommands();
    collectLocked();
}

void EngineBase::postLocked(Command c) {
    if (!core_) return;
    c.seq = ++seq_;
    if (!core_->post(c)) {
        // Queue full: only possible if the audio thread is stalled.
        lastError_ = "audio command queue full";
        return;
    }
    if (!running_) core_->drainCommands();
    collectLocked();
}

void EngineBase::collectLocked() {
    if (!core_) return;
    const uint64_t done = core_->status().processedSeq;
    retired_.erase(std::remove_if(retired_.begin(), retired_.end(),
                                  [done](const auto& r) { return r.first <= done; }),
                   retired_.end());
}

std::shared_ptr<AudioBuffer> EngineBase::bufferLocked(int32_t handle) {
    auto it = buffers_.find(handle);
    return it == buffers_.end() ? nullptr : it->second;
}

int32_t EngineBase::sampleRate() {
    std::lock_guard<std::mutex> lock(mu_);
    return core_ ? core_->sampleRate() : 0;
}

std::string EngineBase::lastError() {
    std::lock_guard<std::mutex> lock(mu_);
    return lastError_;
}

int32_t EngineBase::allocateBuffer(int64_t frames) {
    if (frames <= 0) return -1;
    std::shared_ptr<AudioBuffer> buffer;
    try {
        buffer = std::make_shared<AudioBuffer>(frames);
    } catch (const std::bad_alloc&) {
        std::lock_guard<std::mutex> lock(mu_);
        lastError_ = "not enough memory for recording";
        return -1;
    }
    std::lock_guard<std::mutex> lock(mu_);
    const int32_t handle = nextHandle_++;
    buffers_[handle] = std::move(buffer);
    return handle;
}

std::vector<int64_t> EngineBase::loadWav(const std::string& path) {
    WavData wav;
    const std::string err = readWav(path, wav);
    std::lock_guard<std::mutex> lock(mu_);
    if (!err.empty()) {
        lastError_ = err;
        return {-1};
    }
    auto buffer = std::make_shared<AudioBuffer>(int64_t(wav.samples.size()));
    std::copy(wav.samples.begin(), wav.samples.end(), buffer->data.get());
    const int32_t handle = nextHandle_++;
    buffers_[handle] = std::move(buffer);
    return {handle, wav.sampleRate, int64_t(wav.samples.size())};
}

bool EngineBase::addLayer(int32_t handle, int64_t start, int64_t frames, float gain, bool enabled, bool backing,
                          int64_t stride, int64_t phase) {
    std::lock_guard<std::mutex> lock(mu_);
    auto buffer = bufferLocked(handle);
    if (!buffer || !core_) return false;
    Command c;
    c.type = Command::AddLayer;
    c.handle = handle;
    c.buffer = buffer.get();
    c.a = start;
    c.b = frames;
    c.gain = gain;
    c.flags = (enabled ? kLayerEnabled : 0) | (backing ? kLayerBacking : 0);
    c.stride = stride;
    c.phase = phase;
    postLocked(c);
    return true;
}

void EngineBase::removeLayer(int32_t handle) {
    std::lock_guard<std::mutex> lock(mu_);
    auto buffer = bufferLocked(handle);
    if (!buffer) return;
    Command c;
    c.type = Command::RemoveLayer;
    c.handle = handle;
    buffers_.erase(handle);
    // Keep the memory alive until the audio thread has processed the removal.
    retired_.emplace_back(seq_ + 1, buffer);
    postLocked(c);
}

bool EngineBase::finishRecording(int32_t handle, int64_t frames) {
    std::shared_ptr<AudioBuffer> old;
    {
        std::lock_guard<std::mutex> lock(mu_);
        old = bufferLocked(handle);
    }
    if (!old || frames <= 0 || frames > old->capacity) return false;
    // Phone mics without AGC record an instrument far below full scale, so boost each
    // recording towards kRecordingPeak. Never attenuate, and cap the boost so a near-silent
    // recording does not turn into loud noise.
    float peak = 0.0f;
    for (int64_t i = 0; i < frames; ++i) peak = std::max(peak, std::fabs(old->data[i]));
    const float scale = boostRecordings_ && peak > 0.0f ? std::clamp(kRecordingPeak / peak, 1.0f, kMaxRecordingBoost) : 1.0f;
    if (frames == old->capacity && scale == 1.0f) return true;
    std::shared_ptr<AudioBuffer> fresh;
    try {
        fresh = std::make_shared<AudioBuffer>(frames);
    } catch (const std::bad_alloc&) {
        return false;
    }
    for (int64_t i = 0; i < frames; ++i) fresh->data[i] = old->data[i] * scale;
    std::lock_guard<std::mutex> lock(mu_);
    if (bufferLocked(handle) != old) return false;
    Command c;
    c.type = Command::ReplaceBuffer;
    c.handle = handle;
    c.buffer = fresh.get();
    c.gain = scale;
    buffers_[handle] = fresh;
    retired_.emplace_back(seq_ + 1, old);
    postLocked(c);
    return true;
}

bool EngineBase::writeWav(int32_t handle, int64_t frames, const std::string& path) {
    std::shared_ptr<AudioBuffer> buffer;
    int32_t rate = 0;
    {
        std::lock_guard<std::mutex> lock(mu_);
        buffer = bufferLocked(handle);
        rate = core_ ? core_->sampleRate() : 0;
    }
    if (!buffer || rate <= 0 || frames < 0 || frames > buffer->capacity) return false;
    const bool ok = writeWavFloat(path, buffer->data.get(), frames, rate);
    if (!ok) {
        std::lock_guard<std::mutex> lock(mu_);
        lastError_ = "could not write audio file";
    }
    return ok;
}

std::vector<float> EngineBase::waveform(int32_t handle, int64_t frames, int32_t buckets) {
    std::shared_ptr<AudioBuffer> buffer;
    {
        std::lock_guard<std::mutex> lock(mu_);
        buffer = bufferLocked(handle);
    }
    std::vector<float> peaks(size_t(std::max(0, buckets)), 0.0f);
    if (!buffer || buckets <= 0) return peaks;
    frames = std::min(frames, buffer->capacity);
    if (frames <= 0) return peaks;
    for (int32_t b = 0; b < buckets; ++b) {
        const int64_t s = frames * b / buckets;
        const int64_t e = std::max(s + 1, frames * (b + 1) / buckets);
        float m = 0.0f;
        for (int64_t i = s; i < e && i < frames; ++i) m = std::max(m, std::fabs(buffer->data[i]));
        peaks[size_t(b)] = m;
    }
    return peaks;
}

#define LOOPER_SIMPLE_COMMAND(TYPE, ...)   \
    std::lock_guard<std::mutex> lock(mu_); \
    Command c;                             \
    c.type = Command::TYPE;                \
    __VA_ARGS__;                           \
    postLocked(c)

void EngineBase::setEnabled(int32_t handle, bool enabled) {
    LOOPER_SIMPLE_COMMAND(SetEnabled, c.handle = handle, c.flags = enabled ? 1 : 0);
}
void EngineBase::setGain(int32_t handle, float gain) {
    LOOPER_SIMPLE_COMMAND(SetGain, c.handle = handle, c.gain = gain);
}
void EngineBase::setTimeline(int64_t frames) { LOOPER_SIMPLE_COMMAND(SetTimeline, c.a = frames); }
void EngineBase::setRange(int64_t a, int64_t b) { LOOPER_SIMPLE_COMMAND(SetRange, c.a = a, c.b = b); }
void EngineBase::play() { LOOPER_SIMPLE_COMMAND(Play, (void)0); }
void EngineBase::stop() { LOOPER_SIMPLE_COMMAND(Stop, (void)0); }
void EngineBase::seek(int64_t frame) { LOOPER_SIMPLE_COMMAND(Seek, c.a = frame); }
void EngineBase::finishBacking(int64_t extraFrames) { LOOPER_SIMPLE_COMMAND(FinishBacking, c.a = extraFrames); }
void EngineBase::cancelBacking() { LOOPER_SIMPLE_COMMAND(CancelBacking, (void)0); }
void EngineBase::cancelCapture() { LOOPER_SIMPLE_COMMAND(CancelCapture, (void)0); }
void EngineBase::finishCaptureEarly() { LOOPER_SIMPLE_COMMAND(FinishCaptureEarly, (void)0); }
void EngineBase::forceCompleteCapture() { LOOPER_SIMPLE_COMMAND(ForceCompleteCapture, (void)0); }

bool EngineBase::startBacking(int32_t handle) {
    std::lock_guard<std::mutex> lock(mu_);
    auto buffer = bufferLocked(handle);
    if (!buffer || !core_) return false;
    Command c;
    c.type = Command::StartBacking;
    c.handle = handle;
    c.buffer = buffer.get();
    postLocked(c);
    return true;
}

bool EngineBase::armCapture(int32_t handle, int32_t mode, int64_t compensationFrames, bool startNow) {
    std::lock_guard<std::mutex> lock(mu_);
    auto buffer = bufferLocked(handle);
    if (!buffer || !core_) return false;
    Command c;
    c.type = Command::ArmCapture;
    c.handle = handle;
    c.buffer = buffer.get();
    c.a = compensationFrames;
    c.b = mode;
    c.flags = startNow ? kArmStartNow : 0;
    postLocked(c);
    return true;
}

std::vector<int64_t> EngineBase::snapshot() {
    std::lock_guard<std::mutex> lock(mu_);
    collectLocked();
    if (!core_) return {};
    const CoreStatus s = core_->status();
    return {s.playhead,
            s.clock,
            s.loopStart,
            s.loopEnd,
            s.timeline,
            s.backingFrames,
            s.captureFilled,
            s.loops,
            s.playing,
            s.captureState,
            s.backingState,
            int64_t(std::lround(s.inputPeak * 1000.0f)),
            int64_t(std::lround(s.outputPeak * 1000.0f)),
            running_ ? 1 : 0,
            s.cycle,
            s.captureCycle};
}

std::vector<int64_t> EngineBase::pollEvents() {
    std::lock_guard<std::mutex> lock(mu_);
    std::vector<int64_t> out;
    if (!core_) return out;
    Event e;
    while (core_->popEvent(e)) {
        out.push_back(e.type);
        out.push_back(e.handle);
        out.push_back(e.frames);
        out.push_back(e.clock);
        out.push_back(e.extra);
    }
    return out;
}

}  // namespace looper
