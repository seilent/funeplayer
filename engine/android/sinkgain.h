#pragma once
#include <cstdint>

#include "../funeos/player/audio/src/sink.h"

namespace fp {

constexpr int kUnityIndex = 255;
constexpr int32_t kUnityQ29 = int32_t(1) << 29;
constexpr uint32_t kDuckMs = 500;
constexpr int32_t kDuckQ29 = int32_t(0.2 * kUnityQ29 + 0.5);
constexpr int kDuckIndex = 28;

int32_t gain_q29(int index);
void log_balance(int left, int right, int unit_left, int unit_right, int app_left, int app_right);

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
    void setup(uint32_t rate, int index, bool duck);
    void restart();
    void aim(int index);
    void duck(bool on) { duck_ = on; }
    void offsets(int left, int right);
    bool unity() const;
    int index() const { return glide_.at(); }
    void run(void* data, fa::OutFormat f, uint32_t frames, uint32_t channels, uint32_t fade = 0, uint32_t fade_at = 0);

private:
    int64_t frame_gain();
    int64_t duck_gain() const;

    Glide glide_;
    int from_ = kUnityIndex;
    int32_t side_[2] = {kUnityQ29, kUnityQ29};
    uint32_t tick_ = 1, tick_at_ = 0;
    uint32_t ramp_ = 1, ramp_at_ = 0;
    bool duck_ = false;
    uint32_t duck_len_ = 1, duck_at_ = 0;
};

}
