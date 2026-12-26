#pragma once

#include <cstdint>
#include <memory>

namespace looper {

// Mono float PCM owned by the control thread. The audio thread only ever
// sees a raw pointer, handed over through the command queue.
struct AudioBuffer {
    explicit AudioBuffer(int64_t frames) : data(new float[frames > 0 ? frames : 1]()), capacity(frames) {}

    std::unique_ptr<float[]> data;
    int64_t capacity;
};

}  // namespace looper
