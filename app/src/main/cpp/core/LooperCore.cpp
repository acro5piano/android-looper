#include "LooperCore.h"

#include <algorithm>
#include <cmath>

namespace looper {

namespace {
constexpr float kLimiterThreshold = 0.95f;

int64_t floorMod(int64_t a, int64_t n) {
    const int64_t r = a % n;
    return r < 0 ? r + n : r;
}

int64_t passesFor(int64_t frames, int64_t stride) {
    return stride > 0 ? std::max<int64_t>(1, (frames + stride - 1) / stride) : 1;
}

constexpr int64_t kMaxSongPasses = int64_t(1) << 40;

int64_t lcm(int64_t a, int64_t b) {
    int64_t x = a, y = b;
    while (y != 0) {
        const int64_t t = x % y;
        x = y;
        y = t;
    }
    const int64_t r = a / x;
    return r > kMaxSongPasses / b ? kMaxSongPasses : r * b;
}
}  // namespace

LooperCore::LooperCore(int32_t sampleRate)
    : sampleRate_(sampleRate),
      minLoopFrames_(sampleRate / 2),
      minTakeFrames_(sampleRate / 10),
      loopFadeFrames_(std::max<int64_t>(1, std::lround(0.002 * sampleRate))),
      edgeFadeFrames_(std::max<int64_t>(1, sampleRate / 1000)),
      gainStep_(1.0f / std::max(1.0f, 0.010f * float(sampleRate))),
      transportStep_(1.0f / std::max(1.0f, 0.003f * float(sampleRate))),
      limiterRelease_(std::exp(-1.0f / (0.150f * float(sampleRate)))),
      ring_(size_t(kRingSize), 0.0f) {}

CoreStatus LooperCore::status() const {
    CoreStatus s{};
    s.playhead = sPlayhead_.load(std::memory_order_relaxed);
    s.clock = sClock_.load(std::memory_order_relaxed);
    s.loopStart = sA_.load(std::memory_order_relaxed);
    s.loopEnd = sB_.load(std::memory_order_relaxed);
    s.timeline = sTimeline_.load(std::memory_order_relaxed);
    s.backingFrames = sBackingFrames_.load(std::memory_order_relaxed);
    s.captureFilled = sFilled_.load(std::memory_order_relaxed);
    s.loops = sLoops_.load(std::memory_order_relaxed);
    s.cycle = sCycle_.load(std::memory_order_relaxed);
    s.captureCycle = sCaptureCycle_.load(std::memory_order_relaxed);
    s.playing = sPlaying_.load(std::memory_order_relaxed);
    s.captureState = sCapture_.load(std::memory_order_relaxed);
    s.backingState = sBacking_.load(std::memory_order_relaxed);
    s.inputPeak = sInPeak_.load(std::memory_order_relaxed);
    s.outputPeak = sOutPeak_.load(std::memory_order_relaxed);
    s.processedSeq = sSeq_.load(std::memory_order_acquire);
    return s;
}

void LooperCore::drainCommands() {
    Command c;
    bool any = false;
    while (commands_.pop(c)) {
        apply(c);
        sSeq_.store(c.seq, std::memory_order_release);
        any = true;
    }
    if (any) publish();
}

LooperCore::Layer* LooperCore::find(int32_t handle) {
    for (int i = 0; i < numLayers_; ++i) {
        if (layers_[i].handle == handle) return &layers_[i];
    }
    return nullptr;
}

void LooperCore::emit(int32_t type, int32_t handle, int64_t frames, int64_t clock, int64_t extra) {
    events_.push(Event{type, handle, frames, clock, extra});
}

void LooperCore::apply(const Command& c) {
    const bool captureLocked = cap_.state == CaptureState::Armed || cap_.state == CaptureState::Capturing;
    const bool backingActive = back_.state != BackingState::Idle;
    switch (c.type) {
        case Command::AddLayer: {
            if (numLayers_ >= kMaxLayers || find(c.handle) || !c.buffer) break;
            Layer& l = layers_[numLayers_++];
            l = Layer{};
            l.handle = c.handle;
            l.buffer = c.buffer;
            l.start = c.a;
            l.frames = std::clamp<int64_t>(c.b, 0, c.buffer->capacity);
            l.stride = std::max<int64_t>(0, c.stride);
            l.passes = passesFor(l.frames, l.stride);
            l.phase = c.phase;
            l.gain = c.gain;
            l.enabled = (c.flags & kLayerEnabled) != 0;
            l.backing = (c.flags & kLayerBacking) != 0;
            l.smoothed = (l.enabled && !playing_) ? l.gain : 0.0f;
            break;
        }
        case Command::RemoveLayer: {
            if (cap_.state != CaptureState::Idle && cap_.handle == c.handle) {
                cap_.state = CaptureState::Idle;
                emit(kEvCaptureCancelled, c.handle, 0, clock_);
            }
            if (backingActive && back_.handle == c.handle) {
                back_.state = BackingState::Idle;
                emit(kEvBackingCancelled, c.handle, 0, clock_);
            }
            for (int i = 0; i < numLayers_; ++i) {
                if (layers_[i].handle == c.handle) {
                    layers_[i] = layers_[numLayers_ - 1];
                    --numLayers_;
                    break;
                }
            }
            break;
        }
        case Command::ReplaceBuffer: {
            Layer* l = find(c.handle);
            if (!l || !c.buffer) break;
            if (cap_.state != CaptureState::Idle && cap_.handle == c.handle) break;
            if (backingActive && back_.handle == c.handle) break;
            l->buffer = c.buffer;
            l->frames = std::min(l->frames, c.buffer->capacity);
            // gain = how much louder the new buffer is; ramp up to it instead of jumping.
            if (c.gain > 0.0f) l->smoothed /= c.gain;
            break;
        }
        case Command::SetEnabled: {
            if (Layer* l = find(c.handle)) l->enabled = c.flags != 0;
            break;
        }
        case Command::SetGain: {
            if (Layer* l = find(c.handle)) l->gain = std::clamp(c.gain, 0.0f, 4.0f);
            break;
        }
        case Command::SetTimeline: {
            if (captureLocked || backingActive) break;
            timeline_ = std::max<int64_t>(0, c.a);
            a_ = 0;
            b_ = timeline_;
            playhead_ = 0;
            break;
        }
        case Command::SetRange: {
            if (captureLocked || backingActive) break;
            if (c.a < 0 || c.b > timeline_ || c.b - c.a < minLoopFrames_) break;
            a_ = c.a;
            b_ = c.b;
            if (playhead_ < a_ || playhead_ >= b_) {
                if (playing_) jumpTo(a_);
                else playhead_ = a_;
            }
            break;
        }
        case Command::Play: {
            if (timeline_ < minLoopFrames_ || backingActive) break;
            if (!playing_) {
                playing_ = true;
                pendingJump_ = -1;
                cycle_ = 0;
                if (playhead_ < a_ || playhead_ >= b_) playhead_ = a_;
                for (int i = 0; i < numLayers_; ++i) {
                    layers_[i].smoothed = layers_[i].enabled ? layers_[i].gain : 0.0f;
                }
                startTransportRamp();
            } else if (transportDir_ < 0 && pendingJump_ < 0) {
                transportDir_ = 1;
            }
            break;
        }
        case Command::Stop: {
            stopCaptureAtPlayhead();
            if (playing_) {
                pendingJump_ = -1;
                transportDir_ = -1;
            }
            break;
        }
        case Command::Seek: {
            if (captureLocked || backingActive || timeline_ <= 0) break;
            const int64_t f = std::clamp<int64_t>(c.a, a_, b_ - 1);
            if (playing_) jumpTo(f);
            else playhead_ = f;
            break;
        }
        case Command::StartBacking: {
            if (backingActive || cap_.state != CaptureState::Idle || !c.buffer) break;
            if (numLayers_ >= kMaxLayers || find(c.handle)) break;
            playing_ = false;
            transportDir_ = 0;
            transportGain_ = 0.0f;
            pendingJump_ = -1;
            Layer& l = layers_[numLayers_++];
            l = Layer{};
            l.handle = c.handle;
            l.buffer = c.buffer;
            l.backing = true;
            l.enabled = true;
            l.gain = 1.0f;
            l.smoothed = 1.0f;
            back_ = Backing{BackingState::Recording, c.handle, c.buffer, 0, 0};
            timeline_ = 0;
            a_ = b_ = playhead_ = 0;
            break;
        }
        case Command::FinishBacking: {
            if (back_.state != BackingState::Recording) break;
            back_.target = std::min(back_.buffer->capacity, back_.count + std::max<int64_t>(0, c.a));
            back_.state = BackingState::Finishing;
            if (back_.count >= back_.target) completeBacking();
            break;
        }
        case Command::CancelBacking: {
            if (!backingActive) break;
            back_.state = BackingState::Idle;
            if (Layer* l = find(back_.handle)) l->frames = 0;
            emit(kEvBackingCancelled, back_.handle, 0, clock_);
            break;
        }
        case Command::ArmCapture: {
            Layer* l = find(c.handle);
            const int64_t len = b_ - a_;
            if (cap_.state != CaptureState::Idle || backingActive || timeline_ < minLoopFrames_ || !l ||
                !c.buffer || c.buffer->capacity < len) {
                emit(kEvCaptureCancelled, c.handle, 2, clock_);
                break;
            }
            l->buffer = c.buffer;
            l->frames = 0;
            l->enabled = false;
            cap_ = Capture{};
            cap_.state = CaptureState::Armed;
            cap_.mode = c.b == int64_t(CaptureMode::Overdub) ? CaptureMode::Overdub : CaptureMode::Take;
            cap_.handle = c.handle;
            cap_.buffer = c.buffer;
            cap_.compensation = c.a;
            cap_.length = len;
            const bool fadingOut = playing_ && transportDir_ < 0 && pendingJump_ < 0;
            if ((c.flags & kArmStartNow) || !playing_ || fadingOut) {
                // Stopped: start capture at A together with playback.
                if (!playing_) {
                    for (int i = 0; i < numLayers_; ++i) {
                        layers_[i].smoothed = layers_[i].enabled ? layers_[i].gain : 0.0f;
                    }
                }
                playing_ = true;
                pendingJump_ = -1;
                playhead_ = a_;
                cycle_ = 0;
                startTransportRamp();
                beginCapture(clock_);
            }
            break;
        }
        case Command::CancelCapture: {
            if (captureLocked) cancelCapture(false);
            break;
        }
        case Command::FinishCaptureEarly: {
            if (cap_.state == CaptureState::Capturing) stopCaptureAtPlayhead();
            break;
        }
        case Command::ForceCompleteCapture: {
            stopCaptureAtPlayhead();
            if (cap_.state == CaptureState::Tail) {
                const int64_t end = std::min(cap_.musicalEnd, cap_.filled);
                Layer* l = find(cap_.handle);
                if (end < minTakeFrames_) {
                    cancelCapture(true);
                } else {
                    cap_.musicalEnd = end;
                    if (l) {
                        l->frames = end;
                        l->passes = passesFor(end, l->stride);
                        l->phase = floorMod(cap_.cycle0, l->passes);
                    }
                    cap_.state = CaptureState::Idle;
                    emit(kEvCaptureCompleted, cap_.handle, end, clock_, l ? l->phase : 0);
                }
            }
            if (back_.state != BackingState::Idle) {
                back_.target = back_.count;
                back_.state = BackingState::Finishing;
                completeBacking();
            }
            break;
        }
    }
}

void LooperCore::startTransportRamp() {
    transportGain_ = 0.0f;
    transportDir_ = 1;
}

void LooperCore::jumpTo(int64_t frame) {
    pendingJump_ = frame;
    if (transportGain_ <= 0.0f) {
        playhead_ = frame;
        pendingJump_ = -1;
        transportDir_ = 1;
    } else {
        transportDir_ = -1;
    }
}

void LooperCore::beginCapture(int64_t clock) {
    cap_.state = CaptureState::Capturing;
    cap_.r0 = clock;
    cap_.start = a_;
    cap_.length = b_ - a_;
    cap_.filled = 0;
    cap_.musicalEnd = -1;
    cap_.cycle0 = cycle_;
    cap_.passesDone = 0;
    if (Layer* l = find(cap_.handle)) {
        l->start = a_;
        l->stride = cap_.length;
        l->frames = 0;
        l->enabled = false;
        l->smoothed = 0.0f;
    }
    if (cap_.mode == CaptureMode::Take) {
        // Record Take: previous takes are muted while the player improvises.
        for (int i = 0; i < numLayers_; ++i) {
            Layer& l = layers_[i];
            if (!l.backing && l.handle != cap_.handle) l.enabled = false;
        }
    }
    emit(kEvCaptureStarted, cap_.handle, a_, clock, cycle_);
}

void LooperCore::endCapturePass(int64_t musicalEnd) {
    cap_.musicalEnd = musicalEnd;
    cap_.state = CaptureState::Tail;
    const int64_t passes = passesFor(musicalEnd, cap_.length);
    if (passes > 1) {
        // Move the top of the song to where this layer began, in steps of the other layers'
        // song length so none of them shifts. Over a plain loop the new layer then starts the song.
        int64_t song = 1;
        for (int i = 0; i < numLayers_; ++i) {
            if (layers_[i].handle != cap_.handle && layers_[i].frames > 0) song = lcm(song, layers_[i].passes);
        }
        const int64_t shift = cap_.cycle0 - floorMod(cap_.cycle0, song);
        cap_.cycle0 -= shift;
        cycle_ -= shift;
    }
    const int64_t phase = floorMod(cap_.cycle0, passes);
    if (Layer* l = find(cap_.handle)) {
        l->frames = musicalEnd;
        l->passes = passes;
        l->phase = phase;
        l->enabled = true;
        // A one-pass take is past its end here; a longer one may start mid-pass, so ramp in.
        l->smoothed = passes > 1 ? 0.0f : l->gain;
    }
    emit(kEvCapturePassEnded, cap_.handle, musicalEnd, clock_, phase);
}

void LooperCore::cancelCapture(bool tooShort) {
    if (Layer* l = find(cap_.handle)) {
        l->frames = 0;
        l->enabled = false;
        l->smoothed = 0.0f;
    }
    cap_.state = CaptureState::Idle;
    emit(kEvCaptureCancelled, cap_.handle, tooShort ? 1 : 0, clock_);
}

void LooperCore::stopCaptureAtPlayhead() {
    if (cap_.state == CaptureState::Armed) {
        cancelCapture(false);
    } else if (cap_.state == CaptureState::Capturing) {
        const int64_t m = std::clamp<int64_t>(playhead_ - cap_.start, 0, cap_.length);
        const int64_t whole = cap_.passesDone * cap_.length;
        if (cap_.passesDone == 0) {
            if (m < minTakeFrames_) cancelCapture(true);
            else endCapturePass(m);
        } else {
            // Tapping Done just after a loop start means "that was the last pass".
            const int64_t grace = std::min<int64_t>(sampleRate_, cap_.length / 4);
            endCapturePass(m < grace ? whole : whole + m);
        }
    }
}

void LooperCore::onWrap(int64_t clockNext) {
    ++loops_;
    ++cycle_;
    if (cap_.state == CaptureState::Armed) {
        beginCapture(clockNext);
    } else if (cap_.state == CaptureState::Capturing) {
        ++cap_.passesDone;
        const int64_t whole = cap_.passesDone * cap_.length;
        if (whole + cap_.length > cap_.buffer->capacity) endCapturePass(whole);
    }
}

void LooperCore::captureBacking(const float* in, int32_t frames) {
    int64_t room = back_.buffer->capacity - back_.count;
    if (back_.state == BackingState::Finishing) room = std::min(room, back_.target - back_.count);
    const int64_t n = std::clamp<int64_t>(frames, 0, std::max<int64_t>(0, room));
    float* dst = back_.buffer->data.get() + back_.count;
    for (int64_t i = 0; i < n; ++i) dst[i] = in ? in[i] : 0.0f;
    back_.count += n;
    if (back_.state == BackingState::Recording && back_.count >= back_.buffer->capacity) {
        back_.target = back_.count;
        back_.state = BackingState::Finishing;
        emit(kEvBackingLimitReached, back_.handle, back_.count, clock_);
    }
    if (back_.state == BackingState::Finishing && back_.count >= back_.target) completeBacking();
}

void LooperCore::completeBacking() {
    const int64_t frames = back_.count;
    back_.state = BackingState::Idle;
    Layer* l = find(back_.handle);
    if (frames < minLoopFrames_) {
        if (l) l->frames = 0;
        emit(kEvBackingTooShort, back_.handle, frames, clock_);
        return;
    }
    if (l) l->frames = frames;
    timeline_ = frames;
    a_ = 0;
    b_ = frames;
    // Close the loop and start repeating it immediately.
    playhead_ = 0;
    cycle_ = 0;
    playing_ = true;
    pendingJump_ = -1;
    for (int i = 0; i < numLayers_; ++i) {
        layers_[i].smoothed = layers_[i].enabled ? layers_[i].gain : 0.0f;
    }
    startTransportRamp();
    emit(kEvBackingCompleted, back_.handle, frames, clock_);
}

void LooperCore::fillCapture(int64_t clockEnd) {
    if (cap_.state != CaptureState::Capturing && cap_.state != CaptureState::Tail) return;
    const int64_t limit = cap_.state == CaptureState::Tail ? cap_.musicalEnd : cap_.buffer->capacity;
    const int64_t src0 = cap_.r0 + cap_.compensation;
    const int64_t oldest = clockEnd - kRingSize;
    float* dst = cap_.buffer->data.get();
    const uint64_t mask = uint64_t(kRingSize - 1);
    while (cap_.filled < limit) {
        const int64_t src = src0 + cap_.filled;
        if (src >= clockEnd) break;
        dst[cap_.filled] = (src < 0 || src < oldest) ? 0.0f : ring_[uint64_t(src) & mask];
        ++cap_.filled;
    }
    if (cap_.state == CaptureState::Tail && cap_.filled >= cap_.musicalEnd) {
        cap_.state = CaptureState::Idle;
        const Layer* l = find(cap_.handle);
        emit(kEvCaptureCompleted, cap_.handle, cap_.musicalEnd, clockEnd, l ? l->phase : 0);
    }
}

float LooperCore::loopFade(int64_t p) const {
    const int64_t f = std::min(loopFadeFrames_, (b_ - a_) / 4);
    if (f <= 0) return 1.0f;
    float g = 1.0f;
    const int64_t d0 = p - a_;
    if (d0 >= 0 && d0 < f) g = (float(d0) + 0.5f) / float(f);
    const int64_t d1 = b_ - p;
    if (d1 > 0 && d1 <= f) g = std::min(g, (float(d1) - 0.5f) / float(f));
    return g;
}

void LooperCore::process(float* out, const float* in, int32_t frames) {
    drainCommands();

    const uint64_t mask = uint64_t(kRingSize - 1);
    float inPeak = 0.0f;
    for (int32_t i = 0; i < frames; ++i) {
        const float v = in ? in[i] : 0.0f;
        ring_[uint64_t(clock_ + i) & mask] = v;
        inPeak = std::max(inPeak, std::fabs(v));
    }

    if (back_.state != BackingState::Idle) captureBacking(in, frames);

    if (!playing_) {
        for (int l = 0; l < numLayers_; ++l) {
            layers_[l].smoothed = layers_[l].enabled ? layers_[l].gain : 0.0f;
        }
    }

    float outPeak = 0.0f;
    for (int32_t i = 0; i < frames; ++i) {
        float s = 0.0f;
        if (playing_) {
            const int64_t p = playhead_;
            for (int l = 0; l < numLayers_; ++l) {
                Layer& layer = layers_[l];
                const float target = layer.enabled ? layer.gain : 0.0f;
                if (layer.smoothed != target) {
                    const float d = target - layer.smoothed;
                    layer.smoothed += std::clamp(d, -gainStep_, gainStep_);
                }
                if (layer.smoothed <= 0.0f) continue;
                int64_t j = p - layer.start;
                if (layer.passes > 1) {
                    if (j < 0 || j >= layer.stride) continue;
                    j += floorMod(cycle_ - layer.phase, layer.passes) * layer.stride;
                }
                if (j < 0 || j >= layer.frames) continue;
                float e = 1.0f;
                if (!layer.backing) {
                    if (j < edgeFadeFrames_) e = (float(j) + 0.5f) / float(edgeFadeFrames_);
                    const int64_t r = layer.frames - j;
                    if (r <= edgeFadeFrames_) e = std::min(e, (float(r) - 0.5f) / float(edgeFadeFrames_));
                }
                s += layer.buffer->data[j] * layer.smoothed * e;
            }
            s *= loopFade(p) * transportGain_;

            int64_t next = p + 1;
            const bool wrapped = next >= b_;
            if (wrapped) next = a_;
            playhead_ = next;
            if (wrapped) onWrap(clock_ + i + 1);

            if (transportDir_ > 0) {
                transportGain_ += transportStep_;
                if (transportGain_ >= 1.0f) {
                    transportGain_ = 1.0f;
                    transportDir_ = 0;
                }
            } else if (transportDir_ < 0) {
                transportGain_ -= transportStep_;
                if (transportGain_ <= 0.0f) {
                    transportGain_ = 0.0f;
                    if (pendingJump_ >= 0) {
                        playhead_ = pendingJump_;
                        pendingJump_ = -1;
                        transportDir_ = 1;
                    } else {
                        // Stopped: the next Play starts at the top of the song.
                        playing_ = false;
                        transportDir_ = 0;
                        playhead_ = a_;
                        cycle_ = 0;
                    }
                }
            }
        }
        // Output peak protection: instant-attack limiter plus a hard ceiling.
        const float ax = std::fabs(s);
        limiterEnv_ = std::max(ax, limiterEnv_ * limiterRelease_);
        if (limiterEnv_ > kLimiterThreshold) s *= kLimiterThreshold / limiterEnv_;
        s = std::clamp(s, -1.0f, 1.0f);
        out[i] = s;
        outPeak = std::max(outPeak, std::fabs(s));
    }

    fillCapture(clock_ + frames);
    clock_ += frames;

    sInPeak_.store(inPeak, std::memory_order_relaxed);
    sOutPeak_.store(outPeak, std::memory_order_relaxed);
    publish();
}

void LooperCore::publish() {
    sPlayhead_.store(playhead_, std::memory_order_relaxed);
    sClock_.store(clock_, std::memory_order_relaxed);
    sA_.store(a_, std::memory_order_relaxed);
    sB_.store(b_, std::memory_order_relaxed);
    sTimeline_.store(timeline_, std::memory_order_relaxed);
    sBackingFrames_.store(back_.state != BackingState::Idle ? back_.count : 0, std::memory_order_relaxed);
    sFilled_.store(cap_.filled, std::memory_order_relaxed);
    sLoops_.store(loops_, std::memory_order_relaxed);
    sCycle_.store(cycle_, std::memory_order_relaxed);
    sCaptureCycle_.store(cap_.cycle0, std::memory_order_relaxed);
    sPlaying_.store((playing_ && !(transportDir_ < 0 && pendingJump_ < 0)) ? 1 : 0, std::memory_order_relaxed);
    sCapture_.store(int32_t(cap_.state), std::memory_order_relaxed);
    sBacking_.store(int32_t(back_.state), std::memory_order_relaxed);
}

}  // namespace looper
