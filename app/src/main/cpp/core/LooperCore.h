#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <vector>

#include "AudioBuffer.h"
#include "SpscQueue.h"

namespace looper {

enum class CaptureMode : int32_t { Take = 0, Overdub = 1 };
enum class CaptureState : int32_t { Idle = 0, Armed = 1, Capturing = 2, Tail = 3 };
enum class BackingState : int32_t { Idle = 0, Recording = 1, Finishing = 2 };

struct Command {
    enum Type : int32_t {
        AddLayer,
        RemoveLayer,
        ReplaceBuffer,
        SetEnabled,
        SetGain,
        SetTimeline,
        SetRange,
        Play,
        Stop,
        Seek,
        StartBacking,
        FinishBacking,
        CancelBacking,
        ArmCapture,
        CancelCapture,
        FinishCaptureEarly,
        ForceCompleteCapture,
    };
    Type type = AddLayer;
    int32_t handle = 0;
    int64_t a = 0;
    int64_t b = 0;
    float gain = 1.0f;
    int32_t flags = 0;
    AudioBuffer* buffer = nullptr;
    int64_t stride = 0;  // AddLayer: frames per pass of a multi-pass layer (0 = one pass)
    int64_t phase = 0;   // AddLayer: song cycle at which the layer's first pass plays
    uint64_t seq = 0;
};

// AddLayer flags
constexpr int32_t kLayerEnabled = 1;
constexpr int32_t kLayerBacking = 2;
// ArmCapture flags
constexpr int32_t kArmStartNow = 1;

// A capture records pass after pass until it is finished (or its buffer is full). Its
// length is a whole number of passes, except that finishing mid-pass keeps the partial
// pass with silence for the rest. Shorter layers repeat under longer ones.
enum EventType : int32_t {
    kEvCaptureStarted = 1,    // frames = timeline start frame of the take, extra = song cycle
    kEvCapturePassEnded = 2,  // frames = musical length, extra = phase; the take is now audible
    kEvCaptureCompleted = 3,  // frames = final length, extra = phase; buffer is complete and immutable
    kEvCaptureCancelled = 4,  // frames = 1 when discarded for being too short
    kEvBackingCompleted = 5,  // frames = backing length; playback started at 0
    kEvBackingTooShort = 6,   // frames = recorded length
    kEvBackingCancelled = 7,
    kEvBackingLimitReached = 8,
};

struct Event {
    int32_t type = 0;
    int32_t handle = 0;
    int64_t frames = 0;
    int64_t clock = 0;
    int64_t extra = 0;
};

// Values published by the audio thread for the UI.
struct CoreStatus {
    int64_t playhead;
    int64_t clock;
    int64_t loopStart;
    int64_t loopEnd;
    int64_t timeline;
    int64_t backingFrames;
    int64_t captureFilled;
    int64_t loops;
    int64_t cycle;
    int64_t captureCycle;
    int32_t playing;
    int32_t captureState;
    int32_t backingState;
    float inputPeak;
    float outputPeak;
    uint64_t processedSeq;
};

// The real-time looper. All state below is owned by whichever thread calls
// process() (the audio callback). Other threads talk to it only via post()
// and read it via status()/popEvent(). No allocation, locks or I/O happen in
// process().
class LooperCore {
public:
    static constexpr int kMaxLayers = 64;
    static constexpr int kRingBits = 18;  // ~5.4 s of input history at 48 kHz
    static constexpr int64_t kRingSize = int64_t(1) << kRingBits;

    explicit LooperCore(int32_t sampleRate);

    int32_t sampleRate() const { return sampleRate_; }
    int64_t minLoopFrames() const { return minLoopFrames_; }
    int64_t minTakeFrames() const { return minTakeFrames_; }

    // Control thread.
    bool post(const Command& c) { return commands_.push(c); }
    bool popEvent(Event& e) { return events_.pop(e); }
    CoreStatus status() const;

    // Audio thread (or the control thread while no stream is running).
    void process(float* out, const float* in, int32_t frames);
    void drainCommands();

private:
    struct Layer {
        int32_t handle = 0;
        AudioBuffer* buffer = nullptr;
        int64_t start = 0;
        int64_t frames = 0;  // playable frames
        int64_t stride = 0;  // frames per pass
        int64_t passes = 1;
        int64_t phase = 0;
        float gain = 1.0f;
        float smoothed = 0.0f;
        bool enabled = false;
        bool backing = false;
    };

    struct Capture {
        CaptureState state = CaptureState::Idle;
        CaptureMode mode = CaptureMode::Take;
        int32_t handle = 0;
        AudioBuffer* buffer = nullptr;
        int64_t start = 0;         // timeline frame of index 0
        int64_t length = 0;        // one pass
        int64_t cycle0 = 0;        // song cycle of the first pass
        int64_t passesDone = 0;
        int64_t compensation = 0;  // frames; positive = recording arrives late
        int64_t r0 = 0;            // render clock at which the pass started
        int64_t musicalEnd = -1;
        int64_t filled = 0;
    };

    struct Backing {
        BackingState state = BackingState::Idle;
        int32_t handle = 0;
        AudioBuffer* buffer = nullptr;
        int64_t count = 0;
        int64_t target = 0;
    };

    void apply(const Command& c);
    Layer* find(int32_t handle);
    void emit(int32_t type, int32_t handle, int64_t frames, int64_t clock, int64_t extra = 0);
    void onWrap(int64_t clockNext);
    void beginCapture(int64_t clock);
    void endCapturePass(int64_t musicalEnd);
    void cancelCapture(bool tooShort);
    void stopCaptureAtPlayhead();
    void captureBacking(const float* in, int32_t frames);
    void completeBacking();
    void fillCapture(int64_t clockEnd);
    void startTransportRamp();
    void jumpTo(int64_t frame);
    float loopFade(int64_t p) const;
    void publish();

    const int32_t sampleRate_;
    const int64_t minLoopFrames_;
    const int64_t minTakeFrames_;
    const int64_t loopFadeFrames_;
    const int64_t edgeFadeFrames_;
    const float gainStep_;
    const float transportStep_;
    const float limiterRelease_;

    SpscQueue<Command, 1024> commands_;
    SpscQueue<Event, 256> events_;

    std::array<Layer, kMaxLayers> layers_{};
    int numLayers_ = 0;

    int64_t timeline_ = 0;
    int64_t a_ = 0;
    int64_t b_ = 0;
    int64_t playhead_ = 0;
    bool playing_ = false;
    float transportGain_ = 0.0f;
    int transportDir_ = 0;     // +1 fading in, -1 fading out
    int64_t pendingJump_ = -1; // jump target applied once faded out
    int64_t clock_ = 0;
    int64_t loops_ = 0;
    int64_t cycle_ = 0;  // passes since playback started at the top of the song
    float limiterEnv_ = 0.0f;

    Capture cap_;
    Backing back_;

    std::vector<float> ring_;

    std::atomic<int64_t> sPlayhead_{0};
    std::atomic<int64_t> sClock_{0};
    std::atomic<int64_t> sA_{0};
    std::atomic<int64_t> sB_{0};
    std::atomic<int64_t> sTimeline_{0};
    std::atomic<int64_t> sBackingFrames_{0};
    std::atomic<int64_t> sFilled_{0};
    std::atomic<int64_t> sLoops_{0};
    std::atomic<int64_t> sCycle_{0};
    std::atomic<int64_t> sCaptureCycle_{0};
    std::atomic<int32_t> sPlaying_{0};
    std::atomic<int32_t> sCapture_{0};
    std::atomic<int32_t> sBacking_{0};
    std::atomic<float> sInPeak_{0.0f};
    std::atomic<float> sOutPeak_{0.0f};
    std::atomic<uint64_t> sSeq_{0};
};

}  // namespace looper
