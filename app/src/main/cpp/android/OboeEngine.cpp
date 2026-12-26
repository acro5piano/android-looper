#include "OboeEngine.h"

#include <android/log.h>

#include <algorithm>
#include <chrono>
#include <thread>

#define LOG_TAG "LooperEngine"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace looper {

OboeEngine::~OboeEngine() {
    std::lock_guard<std::mutex> lock(mu_);
    closeInputLocked();
    closeOutputLocked();
}

int32_t OboeEngine::openOutput(int32_t sampleRate, int32_t deviceId) {
    {
        std::lock_guard<std::mutex> lock(mu_);
        closeOutputLocked();
        disconnected_ = false;
        if (core_) sampleRate = core_->sampleRate();
    }

    // Opening and starting a stream can take a few hundred ms, so mu_ is not held meanwhile
    // (loadWav and waveform can run). Stream open/close calls are serialized by the caller,
    // and the data callback never takes mu_.
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    if (sampleRate > 0) {
        builder.setSampleRate(sampleRate)
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium);
    }
    if (deviceId > 0) builder.setDeviceId(deviceId);

    std::shared_ptr<oboe::AudioStream> stream;
    oboe::Result r = builder.openStream(stream);
    if (r != oboe::Result::OK) {
        LOGW("openStream(output) failed: %s", oboe::convertToText(r));
        return -1;
    }
    {
        std::lock_guard<std::mutex> lock(mu_);
        out_ = stream;
        channels_ = out_->getChannelCount();
        const int32_t burst = std::max(1, out_->getFramesPerBurst());
        out_->setBufferSizeInFrames(burst * 2);
        chunk_ = std::max<int32_t>(4096, out_->getBufferCapacityInFrames());
        mono_.assign(size_t(chunk_), 0.0f);
        input_.assign(size_t(chunk_), 0.0f);
        ensureCoreLocked(out_->getSampleRate());
        running_ = true;
    }

    r = stream->requestStart();
    std::lock_guard<std::mutex> lock(mu_);
    if (r != oboe::Result::OK) {
        LOGW("requestStart(output) failed: %s", oboe::convertToText(r));
        closeOutputLocked();
        return -2;
    }
    return core_->sampleRate();
}

void OboeEngine::closeOutputLocked() {
    closeInputLocked();
    if (out_) {
        out_->stop();
        out_->close();
        out_.reset();
    }
    setRunningLocked(false);
}

void OboeEngine::closeOutput() {
    std::lock_guard<std::mutex> lock(mu_);
    closeOutputLocked();
}

int32_t OboeEngine::openInput(int32_t deviceId, bool allocateSession) {
    std::lock_guard<std::mutex> lock(mu_);
    closeInputLocked();
    if (!out_ || !core_) return -10;

    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Input)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Mono)
        ->setSampleRate(core_->sampleRate())
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setInputPreset(oboe::InputPreset::VoicePerformance);
    if (allocateSession) builder.setSessionId(oboe::SessionId::Allocate);
    if (deviceId > 0) builder.setDeviceId(deviceId);

    oboe::Result r = builder.openStream(in_);
    if (r != oboe::Result::OK) {
        LOGW("openStream(input) failed: %s", oboe::convertToText(r));
        in_.reset();
        return -11;
    }
    r = in_->requestStart();
    if (r != oboe::Result::OK) {
        LOGW("requestStart(input) failed: %s", oboe::convertToText(r));
        in_->close();
        in_.reset();
        return -12;
    }
    needPrime_ = true;
    inRaw_.store(in_.get());
    return 0;
}

void OboeEngine::closeInputLocked() {
    inRaw_.store(nullptr);
    // Wait for any callback that may still hold the old pointer.
    for (int i = 0; i < 200 && inCallback_.load() != 0; ++i) {
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    if (in_) {
        in_->stop();
        in_->close();
        in_.reset();
    }
}

void OboeEngine::closeInput() {
    std::lock_guard<std::mutex> lock(mu_);
    closeInputLocked();
}

std::vector<int32_t> OboeEngine::streamInfo() {
    std::lock_guard<std::mutex> lock(mu_);
    std::vector<int32_t> v(12, 0);
    v[0] = core_ ? core_->sampleRate() : 0;
    if (out_) {
        v[1] = out_->getDeviceId();
        v[4] = out_->getFramesPerBurst();
        v[5] = out_->getBufferSizeInFrames();
        v[8] = 1;
        v[10] = out_->getSharingMode() == oboe::SharingMode::Exclusive ? 1 : 0;
    }
    if (in_) {
        v[2] = in_->getDeviceId();
        v[3] = in_->getSessionId();
        v[6] = in_->getFramesPerBurst();
        v[7] = in_->getBufferSizeInFrames();
        v[9] = 1;
        v[11] = in_->getSharingMode() == oboe::SharingMode::Exclusive ? 1 : 0;
    }
    return v;
}

std::vector<double> OboeEngine::latencyMs() {
    std::lock_guard<std::mutex> lock(mu_);
    std::vector<double> v{-1.0, -1.0};
    if (out_) {
        auto r = out_->calculateLatencyMillis();
        if (r) v[0] = r.value();
    }
    if (in_) {
        auto r = in_->calculateLatencyMillis();
        if (r) v[1] = r.value();
    }
    return v;
}

oboe::DataCallbackResult OboeEngine::onAudioReady(oboe::AudioStream*, void* audioData, int32_t numFrames) {
    inCallback_.store(1);
    auto* out = static_cast<float*>(audioData);
    oboe::AudioStream* in = inRaw_.load();
    if (in && needPrime_.load()) {
        // Drop stale input so input and output start in step.
        for (int i = 0; i < 32; ++i) {
            auto r = in->read(input_.data(), chunk_, 0);
            if (!r || r.value() <= 0) break;
        }
        needPrime_ = false;
    }
    int32_t done = 0;
    while (done < numFrames) {
        const int32_t n = std::min(chunk_, numFrames - done);
        const float* inPtr = nullptr;
        if (in) {
            int32_t got = 0;
            auto r = in->read(input_.data(), n, 0);
            if (r) got = std::max(0, r.value());
            std::fill(input_.begin() + got, input_.begin() + n, 0.0f);
            inPtr = input_.data();
        }
        core_->process(mono_.data(), inPtr, n);
        float* dst = out + size_t(done) * channels_;
        for (int32_t i = 0; i < n; ++i) {
            for (int32_t ch = 0; ch < channels_; ++ch) dst[i * channels_ + ch] = mono_[i];
        }
        done += n;
    }
    inCallback_.store(0);
    return oboe::DataCallbackResult::Continue;
}

void OboeEngine::onErrorAfterClose(oboe::AudioStream*, oboe::Result error) {
    LOGW("stream closed after error: %s", oboe::convertToText(error));
    disconnected_ = true;
}

EngineBase* createPlatformEngine() { return new OboeEngine(); }

}  // namespace looper
