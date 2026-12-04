#pragma once
#include <cstdint>

#include "../funeos/player/audio/src/sink.h"

namespace fp {

constexpr int kUnityIndex = 255;
constexpr int32_t kUnityQ29 = int32_t(1) << 29;

int32_t gain_q29(int index);

class Glide {
public:
    void reset(int index);
    void aim(int target);
    bool tick();
    int at() const { return cur_; }
    int target() const { return target_; }
    bool settled() const { return cur_ == target_; }

private:
    int cur_ = kUnityIndex, target_ = kUnityIndex, step_ = 1;
};

class Gain {
public:
    void setup(uint32_t rate, int index);
    void restart() { ramp_at_ = 0; }
    void aim(int index);
    bool unity() const;
    int index() const { return glide_.at(); }
    void run(void* data, fa::OutFormat f, uint32_t frames, uint32_t channels, uint32_t fade = 0, uint32_t fade_at = 0);

private:
    int64_t frame_gain();

    Glide glide_;
    int from_ = kUnityIndex;
    uint32_t tick_ = 1, tick_at_ = 0;
    uint32_t ramp_ = 1, ramp_at_ = 0;
};

}
