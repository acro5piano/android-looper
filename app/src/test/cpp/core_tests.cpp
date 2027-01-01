// Host tests for the real-time looper core. Audio here is synthetic and
// rendered offline; none of these tests use a real microphone or speaker.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <functional>
#include <string>
#include <unistd.h>
#include <utility>
#include <vector>

#include "../../main/cpp/core/Wav.h"
#include "OfflineEngine.h"

using namespace looper;

namespace {

int g_failures = 0;
int g_checks = 0;
std::string g_current;

#define CHECK(cond)                                                                       \
    do {                                                                                  \
        ++g_checks;                                                                       \
        if (!(cond)) {                                                                    \
            ++g_failures;                                                                 \
            std::printf("  FAIL %s:%d [%s] %s\n", __FILE__, __LINE__, g_current.c_str(), #cond); \
        }                                                                                 \
    } while (0)

#define CHECK_NEAR(a, b, tol) CHECK(std::fabs(double(a) - double(b)) <= double(tol))

constexpr int SR = 48000;

struct Snap {
    int64_t playhead, clock, a, b, timeline, backingFrames, filled, loops;
    int64_t playing, capture, backing, cycle, captureCycle;
};

Snap snap(EngineBase& e) {
    auto v = e.snapshot();
    return Snap{v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9], v[10], v[14], v[15]};
}

struct Ev {
    int64_t type, handle, frames, clock, extra;
};

std::vector<Ev> events(EngineBase& e) {
    auto v = e.pollEvents();
    std::vector<Ev> out;
    for (size_t i = 0; i + 4 < v.size(); i += 5) out.push_back(Ev{v[i], v[i + 1], v[i + 2], v[i + 3], v[i + 4]});
    return out;
}

const Ev* findEvent(const std::vector<Ev>& evs, int64_t type) {
    for (const auto& e : evs)
        if (e.type == type) return &e;
    return nullptr;
}

std::string tempPath(const char* name) {
    const char* dir = std::getenv("TMPDIR");
    return std::string(dir ? dir : "/tmp") + "/looper_test_" + std::to_string(getpid()) + "_" + name + ".wav";
}

int loadSignal(EngineBase& e, const std::vector<float>& s, const char* name) {
    const std::string path = tempPath(name);
    writeWavFloat(path, s.data(), int64_t(s.size()), SR);
    auto r = e.loadWav(path);
    std::remove(path.c_str());
    return int(r[0]);
}

int64_t sec(double s) { return int64_t(std::llround(s * SR)); }

double meanAbs(const std::vector<float>& v, int64_t from, int64_t to) {
    double sum = 0;
    for (int64_t i = from; i < to; ++i) sum += std::fabs(v[size_t(i)]);
    return sum / double(std::max<int64_t>(1, to - from));
}

void run(const char* name, const std::function<void()>& fn) {
    g_current = name;
    const int before = g_failures;
    fn();
    std::printf("%s %s\n", g_failures == before ? "PASS" : "FAIL", name);
}

}  // namespace

int main() {
    run("loop_100_cycles_exact_frames_no_drift", [] {
        for (int block : {192, 37, 512}) {
            OfflineEngine e;
            e.openOutput(SR, 0);
            const int64_t T = 96000, A = 1234, L = 44101;  // L % block != 0
            CHECK(L % block != 0);
            std::vector<float> s(size_t(T), 0.0f);
            s[size_t(A + 500)] = 1.0f;
            const int h = loadSignal(e, s, "loop");
            e.addLayer(h, 0, T, 1.0f, true, true);
            e.setTimeline(T);
            e.setRange(A, A + L);
            e.play();
            auto out = e.render(100 * L, block);
            CHECK(int64_t(out.size()) == 100 * L);
            Snap sn = snap(e);
            CHECK(sn.loops == 100);
            CHECK(sn.playhead == A);
            CHECK(sn.clock == 100 * L);
            std::vector<int64_t> hits;
            for (int64_t i = 0; i < int64_t(out.size()); ++i)
                if (out[size_t(i)] > 0.5f) hits.push_back(i);
            CHECK(hits.size() == 100);
            bool exact = hits.size() == 100;
            for (size_t k = 0; k < hits.size(); ++k) exact = exact && hits[k] == int64_t(k) * L + 500;
            CHECK(exact);
        }
    });

    run("take_overlap_full_loop_and_partial_selection", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(30);
        const int back = loadSignal(e, std::vector<float>(size_t(T), 0.0f), "silent");
        std::vector<float> takeData(size_t(sec(4)), 0.5f);
        const int take = loadSignal(e, takeData, "take");
        e.addLayer(back, 0, T, 1.0f, true, true);
        e.addLayer(take, sec(8), sec(4), 1.0f, true, false);
        e.setTimeline(T);
        e.play();
        auto full = e.render(T, 256);
        CHECK(meanAbs(full, 0, sec(8) - 1) < 1e-6);
        CHECK_NEAR(meanAbs(full, sec(8) + 100, sec(12) - 100), 0.5, 1e-3);
        CHECK(meanAbs(full, sec(12) + 1, T) < 1e-6);

        // Select 10-14 s: last two seconds of the take, then two seconds of silence.
        e.stop();
        e.render(1024, 256);
        e.setRange(sec(10), sec(14));
        e.render(256, 256);  // commands apply at the next audio block
        CHECK(snap(e).playhead == sec(10));
        e.play();
        auto part = e.render(sec(8), 256);
        for (int cycle = 0; cycle < 2; ++cycle) {
            const int64_t o = cycle * sec(4);
            CHECK_NEAR(meanAbs(part, o + 300, o + sec(2) - 100), 0.5, 1e-3);
            CHECK(meanAbs(part, o + sec(2) + 1, o + sec(4)) < 1e-6);
        }
        // The recording itself is untouched by range edits.
        const std::string path = tempPath("check");
        CHECK(e.writeWav(take, sec(4), path));
        WavData wd;
        CHECK(readWav(path, wd).empty());
        std::remove(path.c_str());
        CHECK(wd.samples == takeData);
    });

    run("finish_recording_boosts_quiet_audio_without_a_jump", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(2);
        std::vector<float> quiet(static_cast<size_t>(T));
        for (int64_t i = 0; i < T; ++i) quiet[size_t(i)] = 0.05f * float(std::sin(2.0 * M_PI * 220.0 * double(i) / SR));
        const int back = loadSignal(e, quiet, "quiet");
        e.addLayer(back, 0, T, 1.0f, true, true);
        e.setTimeline(T);
        e.play();
        auto before = e.render(sec(0.5), 256);
        CHECK(e.finishRecording(back, T));
        auto after = e.render(sec(1), 256);
        // Continuous across the buffer swap, then at the target level.
        float maxStep = 0.0f;
        for (size_t i = 1; i < after.size(); ++i) maxStep = std::max(maxStep, std::fabs(after[i] - after[i - 1]));
        CHECK(std::fabs(after[0] - before.back()) < 0.05f);
        CHECK(maxStep < 0.05f);
        float peak = 0.0f;
        for (int64_t i = sec(0.1); i < sec(1); ++i) peak = std::max(peak, std::fabs(after[size_t(i)]));
        CHECK_NEAR(peak, EngineBase::kRecordingPeak, 0.01);
        const std::string path = tempPath("boosted");
        CHECK(e.writeWav(back, T, path));
        WavData wd;
        CHECK(readWav(path, wd).empty());
        std::remove(path.c_str());
        float filePeak = 0.0f;
        for (float v : wd.samples) filePeak = std::max(filePeak, std::fabs(v));
        CHECK_NEAR(filePeak, EngineBase::kRecordingPeak, 1e-4);

        // Loud recordings stay as they are; near-silence is boosted at most kMaxRecordingBoost.
        std::vector<float> loud(size_t(sec(1)), 0.9f);
        const int l = loadSignal(e, loud, "loud");
        CHECK(e.finishRecording(l, sec(1)));
        std::vector<float> hiss(size_t(sec(1)), 0.001f);
        const int h = loadSignal(e, hiss, "hiss");
        CHECK(e.finishRecording(h, sec(1)));
        for (auto [handle, expected] : {std::pair{l, 0.9f}, std::pair{h, 0.001f * EngineBase::kMaxRecordingBoost}}) {
            CHECK(e.writeWav(handle, sec(1), path));
            CHECK(readWav(path, wd).empty());
            std::remove(path.c_str());
            CHECK_NEAR(wd.samples[0], expected, 1e-6);
        }
    });

    run("record_take_latency_compensation_and_mute_previous_takes", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(2), D = 2400;  // simulated 50 ms round trip
        std::vector<float> s(size_t(T), 0.0f);
        s[size_t(sec(0.25))] = 0.8f;
        s[size_t(sec(1.25))] = 0.6f;
        const int back = loadSignal(e, s, "clicks");
        const int old = loadSignal(e, std::vector<float>(size_t(T), 0.3f), "old");
        e.addLayer(back, 0, T, 1.0f, true, true);
        e.addLayer(old, 0, T, 1.0f, true, false);
        e.setTimeline(T);
        e.openInput(0, false);
        e.setLoopback(D, 1.0f);
        const int cap = e.allocateBuffer(T);
        e.addLayer(cap, 0, 0, 1.0f, false, false);
        e.armCapture(cap, int(CaptureMode::Take), D, true);
        auto pass = e.render(T, 192);
        auto ev = events(e);
        CHECK(findEvent(ev, kEvCaptureStarted) != nullptr);
        CHECK(findEvent(ev, kEvCapturePassEnded) != nullptr);
        // Previous take muted during capture (after the 10 ms gain ramp).
        CHECK(meanAbs(pass, sec(0.05), sec(0.2)) < 1e-4);
        auto tail = e.render(sec(0.2), 192);
        ev = events(e);
        const Ev* done = findEvent(ev, kEvCaptureCompleted);
        CHECK(done && done->frames == T);
        // The click recorded through the delayed loopback lands at its musical position.
        const std::string path = tempPath("cap");
        CHECK(e.writeWav(cap, T, path));
        WavData wd;
        CHECK(readWav(path, wd).empty());
        std::remove(path.c_str());
        int64_t argmax = 0;
        for (int64_t i = 0; i < int64_t(wd.samples.size()); ++i)
            if (std::fabs(wd.samples[size_t(i)]) > std::fabs(wd.samples[size_t(argmax)])) argmax = i;
        CHECK(argmax == sec(0.25));
        // After capture: backing + new take only; the old take stays off.
        CHECK(meanAbs(tail, sec(0.05), sec(0.2)) < 1e-4);
    });

    run("overdub_keeps_previous_mix_audible", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(1);
        const int back = loadSignal(e, std::vector<float>(size_t(T), 0.0f), "b");
        const int old = loadSignal(e, std::vector<float>(size_t(T), 0.3f), "o");
        e.addLayer(back, 0, T, 1.0f, true, true);
        e.addLayer(old, 0, T, 1.0f, true, false);
        e.setTimeline(T);
        e.openInput(0, false);
        e.setInputSignal(std::vector<float>(size_t(sec(3)), 0.2f), 0);
        const int cap = e.allocateBuffer(T);
        e.addLayer(cap, 0, 0, 1.0f, false, false);
        e.armCapture(cap, int(CaptureMode::Overdub), 0, true);
        auto during = e.render(T, 192);
        CHECK_NEAR(meanAbs(during, sec(0.1), sec(0.9)), 0.3, 1e-3);
        auto after = e.render(T, 192);
        CHECK_NEAR(meanAbs(after, sec(0.1), sec(0.9)), 0.5, 1e-3);
        auto ev = events(e);
        CHECK(findEvent(ev, kEvCaptureCompleted) != nullptr);
    });

    run("two_overdubs_toggle_independently_and_keep_playhead", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(4);
        const int back = loadSignal(e, std::vector<float>(size_t(T), 0.0f), "b");
        const int l1 = loadSignal(e, std::vector<float>(size_t(T), 0.1f), "l1");
        const int l2 = loadSignal(e, std::vector<float>(size_t(T), 0.2f), "l2");
        e.addLayer(back, 0, T, 1.0f, true, true);
        e.addLayer(l1, 0, T, 1.0f, true, false);
        e.addLayer(l2, 0, T, 1.0f, true, false);
        e.setTimeline(T);
        e.play();
        auto o = e.render(sec(0.5), 192);
        CHECK_NEAR(o.back(), 0.3, 1e-4);
        const int64_t p0 = snap(e).playhead;
        e.setEnabled(l1, false);
        o = e.render(sec(0.1), 192);
        CHECK_NEAR(o.back(), 0.2, 1e-4);
        CHECK(snap(e).playhead == p0 + sec(0.1));
        e.setEnabled(l1, true);
        e.setEnabled(l2, false);
        o = e.render(sec(0.1), 192);
        CHECK_NEAR(o.back(), 0.1, 1e-4);
        CHECK(snap(e).playhead == p0 + sec(0.2));
        e.setEnabled(l2, true);
        o = e.render(sec(0.1), 192);
        CHECK_NEAR(o.back(), 0.3, 1e-4);
        e.setGain(l2, 0.5f);
        o = e.render(sec(0.1), 192);
        CHECK_NEAR(o.back(), 0.2, 1e-4);
        CHECK(snap(e).playhead == p0 + sec(0.4));
    });

    run("stop_and_finish_early_save_partial_takes", [] {
        for (int mode = 0; mode < 3; ++mode) {
            OfflineEngine e;
            e.openOutput(SR, 0);
            const int64_t T = sec(2), D = 960;
            const int back = loadSignal(e, std::vector<float>(size_t(T), 0.0f), "b");
            e.addLayer(back, 0, T, 1.0f, true, true);
            e.setTimeline(T);
            e.openInput(0, false);
            e.setInputSignal(std::vector<float>(size_t(sec(5)), 0.25f), 0);
            const int cap = e.allocateBuffer(T);
            e.addLayer(cap, 0, 0, 1.0f, false, false);
            e.armCapture(cap, 0, D, true);
            e.render(sec(mode == 2 ? 0.05 : 0.6), 192);
            if (mode == 1) e.finishCaptureEarly();
            else e.stop();
            e.render(sec(0.1), 192);
            auto ev = events(e);
            if (mode == 2) {
                const Ev* c = findEvent(ev, kEvCaptureCancelled);
                CHECK(c && c->frames == 1);  // too short, discarded
                continue;
            }
            const Ev* pe = findEvent(ev, kEvCapturePassEnded);
            const Ev* done = findEvent(ev, kEvCaptureCompleted);
            CHECK(pe && done);
            if (pe && done) {
                CHECK(done->frames == pe->frames);
                CHECK(std::llabs(done->frames - sec(0.6)) <= 192);
            }
            CHECK(snap(e).playing == (mode == 1 ? 1 : 0));
        }
    });

    run("overdub_spans_passes_until_done_and_short_layers_repeat", [] {
        for (double doneAt : {2.5, 2.05}) {
            OfflineEngine e;
            e.openOutput(SR, 0);
            const int64_t T = sec(1);
            const int back = loadSignal(e, std::vector<float>(size_t(T), 0.1f), "b");
            e.addLayer(back, 0, T, 1.0f, true, true);
            e.setTimeline(T);
            e.openInput(0, false);
            // A different level in each pass, so the output shows which pass plays.
            std::vector<float> sig(size_t(sec(4)));
            for (size_t i = 0; i < sig.size(); ++i) sig[i] = 0.2f * float(1 + int64_t(i) / T);
            e.setInputSignal(sig, 0);
            const int cap = e.allocateBuffer(sec(10));
            e.addLayer(cap, 0, 0, 1.0f, false, false);
            e.armCapture(cap, int(CaptureMode::Overdub), 0, true);
            auto during = e.render(sec(doneAt), 192);
            // Not audible while still recording.
            CHECK_NEAR(meanAbs(during, sec(1.1), sec(1.9)), 0.1, 1e-3);
            CHECK(snap(e).capture == int(CaptureState::Capturing));
            e.finishCaptureEarly();
            e.render(sec(3) - sec(doneAt), 192);  // to the next loop start
            auto ev = events(e);
            const Ev* done = findEvent(ev, kEvCaptureCompleted);
            // 0.5 s into the third pass keeps it; 50 ms in means the second pass was the last.
            const int64_t expected = doneAt > 2.2 ? sec(2.5) : sec(2);
            CHECK(done && std::llabs(done->frames - expected) <= 192);
            CHECK(snap(e).cycle == 3);
            auto song = e.render(sec(3), 192);
            if (doneAt > 2.2) {
                // Three passes (the last one partial), so cycle 3 is the top again.
                CHECK_NEAR(meanAbs(song, sec(0.1), sec(0.9)), 0.3, 1e-3);
                CHECK_NEAR(meanAbs(song, sec(1.1), sec(1.9)), 0.5, 1e-3);
                CHECK_NEAR(meanAbs(song, sec(2.1), sec(2.4)), 0.7, 1e-3);
                CHECK_NEAR(meanAbs(song, sec(2.6), sec(2.9)), 0.1, 1e-3);
            } else {
                // Two passes: cycles 3, 4, 5 play passes 2, 1, 2.
                CHECK_NEAR(meanAbs(song, sec(0.1), sec(0.9)), 0.5, 1e-3);
                CHECK_NEAR(meanAbs(song, sec(1.1), sec(1.9)), 0.3, 1e-3);
                CHECK_NEAR(meanAbs(song, sec(2.1), sec(2.9)), 0.5, 1e-3);
            }
            // Stopping returns to the top of the song.
            e.stop();
            e.render(sec(0.1), 192);
            Snap st = snap(e);
            CHECK(st.playing == 0 && st.playhead == 0 && st.cycle == 0);
            e.play();
            CHECK_NEAR(meanAbs(e.render(sec(0.5), 192), sec(0.1), sec(0.5)), 0.3, 1e-3);
        }
    });

    run("long_overdub_over_a_plain_loop_starts_the_song_and_ends_when_full", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(1);
        const int back = loadSignal(e, std::vector<float>(size_t(T), 0.0f), "b");
        e.addLayer(back, 0, T, 1.0f, true, true);
        e.setTimeline(T);
        e.play();
        e.render(sec(1.5), 192);
        e.openInput(0, false);
        std::vector<float> sig(size_t(sec(6)));
        for (size_t i = 0; i < sig.size(); ++i) sig[i] = 0.1f * float(int64_t(i) / T);  // 0.1 k during cycle k
        e.setInputSignal(sig, 0);
        const int cap = e.allocateBuffer(sec(3));  // room for three passes
        e.addLayer(cap, 0, 0, 1.0f, false, false);
        e.armCapture(cap, int(CaptureMode::Overdub), 0, false);
        e.render(sec(3.5), 192);  // starts at cycle 2, fills at the cycle 5 wrap
        auto ev = events(e);
        const Ev* started = findEvent(ev, kEvCaptureStarted);
        CHECK(started && started->extra == 2);
        const Ev* done = findEvent(ev, kEvCaptureCompleted);
        CHECK(done && done->frames == sec(3) && done->extra == 0);
        // Its first pass is now the top of the song, and it keeps playing seamlessly.
        CHECK(snap(e).cycle == 3);
        auto song = e.render(sec(3), 192);
        CHECK_NEAR(meanAbs(song, sec(0.1), sec(0.9)), 0.2, 1e-3);
        CHECK_NEAR(meanAbs(song, sec(1.1), sec(1.9)), 0.3, 1e-3);
        CHECK_NEAR(meanAbs(song, sec(2.1), sec(2.9)), 0.4, 1e-3);
        e.stop();
        e.render(sec(0.1), 192);
        e.play();
        CHECK_NEAR(meanAbs(e.render(sec(1), 192), sec(0.1), sec(0.9)), 0.2, 1e-3);
    });

    run("long_overdub_keeps_existing_long_layers_in_place", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(1);
        const int back = loadSignal(e, std::vector<float>(size_t(T), 0.0f), "b");
        // An earlier two-pass layer: 0.01 in its first pass, 0.02 in its second.
        std::vector<float> two(size_t(2 * T));
        for (size_t i = 0; i < two.size(); ++i) two[i] = int64_t(i) < T ? 0.01f : 0.02f;
        const int old = loadSignal(e, two, "two");
        e.addLayer(back, 0, T, 1.0f, true, true);
        e.addLayer(old, 0, 2 * T, 1.0f, true, false, T, 0);
        e.setTimeline(T);
        e.play();
        e.render(sec(2.5), 192);
        e.openInput(0, false);
        std::vector<float> sig(size_t(sec(8)));
        for (size_t i = 0; i < sig.size(); ++i) sig[i] = 0.1f * float(int64_t(i) / T);
        e.setInputSignal(sig, 0);
        const int cap = e.allocateBuffer(sec(3));
        e.addLayer(cap, 0, 0, 1.0f, false, false);
        e.armCapture(cap, int(CaptureMode::Overdub), 0, false);
        e.render(sec(3.5), 192);  // cycles 3, 4, 5; the song top may only move by 2 passes
        auto ev = events(e);
        const Ev* done = findEvent(ev, kEvCaptureCompleted);
        CHECK(done && done->frames == sec(3) && done->extra == 1);
        e.stop();
        e.render(sec(0.1), 192);
        e.play();
        // Top of the song: the old layer's first pass with the new layer's last (0.5, from cycle 5).
        auto top = e.render(sec(2), 192);
        CHECK_NEAR(meanAbs(top, sec(0.1), sec(0.9)), 0.51, 1e-3);
        CHECK_NEAR(meanAbs(top, sec(1.1), sec(1.9)), 0.32, 1e-3);
    });

    run("cancel_armed_restores_and_markers_locked", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(2);
        const int back = loadSignal(e, std::vector<float>(size_t(T), 0.0f), "b");
        const int old = loadSignal(e, std::vector<float>(size_t(T), 0.3f), "o");
        e.addLayer(back, 0, T, 1.0f, true, true);
        e.addLayer(old, 0, T, 1.0f, true, false);
        e.setTimeline(T);
        e.play();
        e.render(sec(0.5), 192);
        e.openInput(0, false);
        const int cap = e.allocateBuffer(T);
        e.addLayer(cap, 0, 0, 1.0f, false, false);
        e.armCapture(cap, 0, 0, false);
        e.render(192, 192);
        CHECK(snap(e).capture == int(CaptureState::Armed));
        e.setRange(sec(0.5), sec(1.5));
        e.seek(sec(1.9));
        e.render(192, 192);
        Snap s = snap(e);
        CHECK(s.a == 0 && s.b == T);
        CHECK(std::llabs(s.playhead - (sec(0.5) + 384)) <= 192);
        e.cancelCapture();
        auto o = e.render(sec(0.1), 192);
        auto ev = events(e);
        const Ev* c = findEvent(ev, kEvCaptureCancelled);
        CHECK(c && c->frames == 0);
        CHECK(snap(e).capture == int(CaptureState::Idle));
        CHECK_NEAR(o.back(), 0.3, 1e-4);
        CHECK(snap(e).playing == 1);
    });

    run("range_edit_preserves_or_resumes_at_a", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(2);
        const int back = loadSignal(e, std::vector<float>(size_t(T), 0.1f), "b");
        e.addLayer(back, 0, T, 1.0f, true, true);
        e.setTimeline(T);
        e.play();
        e.render(sec(1.0), 100);
        e.setRange(sec(0.5), sec(1.8));
        e.render(sec(0.1), 100);
        CHECK(snap(e).playhead == sec(1.1));
        e.setRange(sec(1.4), sec(1.95));
        e.render(sec(0.1), 100);
        CHECK(std::llabs(snap(e).playhead - (sec(1.4) + sec(0.1))) <= sec(0.004));
        // Reject a loop shorter than 500 ms.
        e.setRange(sec(1.0), sec(1.4));
        e.render(100, 100);
        CHECK(snap(e).a == sec(1.4));
    });

    run("backing_capture_closes_loop_or_rejects_short", [] {
        {
            OfflineEngine e;
            e.openOutput(SR, 0);
            e.openInput(0, false);
            std::vector<float> sig(size_t(sec(3)));
            for (size_t i = 0; i < sig.size(); ++i) sig[i] = 0.5f * std::sin(float(i) * 0.05f);
            e.setInputSignal(sig, 0);
            const int h = e.allocateBuffer(sec(10));
            CHECK(e.startBacking(h));
            e.render(sec(1.5), 192);
            CHECK(snap(e).backingFrames == sec(1.5));
            e.finishBacking(480);
            e.render(sec(0.1), 192);
            auto ev = events(e);
            const Ev* done = findEvent(ev, kEvBackingCompleted);
            CHECK(done && done->frames == sec(1.5) + 480);
            Snap s = snap(e);
            CHECK(s.playing == 1 && s.timeline == sec(1.5) + 480 && s.a == 0 && s.b == s.timeline);
        }
        {
            OfflineEngine e;
            e.openOutput(SR, 0);
            e.openInput(0, false);
            const int h = e.allocateBuffer(sec(10));
            e.startBacking(h);
            e.render(sec(0.3), 192);
            e.finishBacking(0);
            e.render(192, 192);
            auto ev = events(e);
            CHECK(findEvent(ev, kEvBackingTooShort) != nullptr);
            CHECK(snap(e).playing == 0);
        }
    });

    run("output_peak_protection", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(1);
        const int b = loadSignal(e, std::vector<float>(size_t(T), 0.9f), "b");
        const int t = loadSignal(e, std::vector<float>(size_t(T), 0.9f), "t");
        e.addLayer(b, 0, T, 1.0f, true, true);
        e.addLayer(t, 0, T, 1.0f, true, false);
        e.setTimeline(T);
        e.play();
        auto o = e.render(T * 2, 192);
        float peak = 0;
        for (float v : o) peak = std::max(peak, std::fabs(v));
        CHECK(peak <= 0.9501f);
        CHECK(peak > 0.9f);
    });

    run("offline_force_complete_after_disconnect", [] {
        OfflineEngine e;
        e.openOutput(SR, 0);
        const int64_t T = sec(2);
        const int back = loadSignal(e, std::vector<float>(size_t(T), 0.0f), "b");
        e.addLayer(back, 0, T, 1.0f, true, true);
        e.setTimeline(T);
        e.openInput(0, false);
        e.setInputSignal(std::vector<float>(size_t(sec(5)), 0.25f), 0);
        const int cap = e.allocateBuffer(T);
        e.addLayer(cap, 0, 0, 1.0f, false, false);
        e.armCapture(cap, 0, 480, true);
        e.render(sec(1.0), 192);
        e.closeOutput();  // stream gone: commands now apply immediately
        e.forceCompleteCapture();
        auto ev = events(e);
        const Ev* done = findEvent(ev, kEvCaptureCompleted);
        CHECK(done != nullptr);
        if (done) CHECK(done->frames == sec(1.0) - 480);
    });

    run("wav_roundtrip_and_truncated_file", [] {
        std::vector<float> s = {0.0f, 0.5f, -0.25f, 1.0f, -1.0f, 0.125f};
        const std::string p = tempPath("rt");
        CHECK(writeWavFloat(p, s.data(), int64_t(s.size()), 44100));
        WavData d;
        CHECK(readWav(p, d).empty());
        CHECK(d.sampleRate == 44100 && d.samples == s);
        // Simulate an interrupted write: data chunk shorter than declared.
        CHECK(truncate(p.c_str(), 58 + 4 * 3) == 0);
        WavData t;
        CHECK(readWav(p, t).empty());
        CHECK(t.samples.size() == 3);
        std::remove(p.c_str());
    });

    std::printf("\n%d checks, %d failures\n", g_checks, g_failures);
    return g_failures == 0 ? 0 : 1;
}
