#include "sinkgain.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>

#include "../funeos/player/core/log.h"
#include "sinkramp.h"

namespace fp {

namespace {

struct GainTable {
    int32_t q29[kUnityIndex + 1];
    GainTable()
    {
        for (int i = 0; i <= kUnityIndex; i++)
            q29[i] = int32_t(std::lround(std::pow(10.0, (kUnityIndex - i) / -40.0) * kUnityQ29));
    }
};

const GainTable& table()
{
    static const GainTable t;
    return t;
}

int32_t sat(int64_t v, int64_t lo, int64_t hi)
{
    return int32_t(v < lo ? lo : v > hi ? hi : v);
}

int64_t scaled(int64_t x, int64_t g)
{
    return (x * g + (int64_t(1) << 28)) >> 29;
}

}

int32_t gain_q29(int index)
{
    return table().q29[std::clamp(index, 0, kUnityIndex)];
}

void log_balance(int left, int right, int unit_left, int unit_right, int app_left, int app_right)
{
    fd::log_info("funeplayer: balance l %d r %d half db, unit %d %d, app %d %d\n", left, right, unit_left, unit_right,
                 app_left, app_right);
}

void Glide::reset(int index)
{
    cur_ = target_ = std::clamp(index, 0, kUnityIndex);
    step_ = 1;
}

void Glide::aim(int target)
{
    target = std::clamp(target, 0, kUnityIndex);
    if (target == target_)
        return;
    target_ = target;
    int steps = std::max(1, int(kSinkGainMs / kSinkTickMs));
    int span = std::abs(target_ - cur_);
    step_ = std::max(1, (span + steps - 1) / steps);
}

bool Glide::tick()
{
    if (cur_ == target_)
        return false;
    cur_ = cur_ < target_ ? std::min(target_, cur_ + step_) : std::max(target_, cur_ - step_);
    return true;
}

void Gain::setup(uint32_t rate, int index, bool duck)
{
    glide_.reset(index);
    from_ = glide_.at();
    tick_ = std::max<uint32_t>(1, uint32_t(uint64_t(rate) * kSinkTickMs / 1000));
    ramp_ = std::max<uint32_t>(1, uint32_t(uint64_t(rate) * kSinkRampMs / 1000));
    duck_len_ = std::max<uint32_t>(1, uint32_t(uint64_t(rate) * kDuckMs / 1000));
    duck_ = duck;
    tick_at_ = 0;
    restart();
}

void Gain::restart()
{
    ramp_at_ = 0;
    duck_at_ = duck_ ? duck_len_ : 0;
}

void Gain::aim(int index)
{
    if (index == glide_.target())
        return;
    bool still = from_ == glide_.at() && glide_.settled();
    glide_.aim(index);
    if (still) {
        tick_at_ = 0;
        glide_.tick();
    }
}

void Gain::offsets(int left, int right)
{
    side_[0] = gain_q29(kUnityIndex - left);
    side_[1] = gain_q29(kUnityIndex - right);
}

bool Gain::unity() const
{
    return ramp_at_ >= ramp_ && from_ == kUnityIndex && glide_.at() == kUnityIndex && glide_.settled() &&
           side_[0] == kUnityQ29 && side_[1] == kUnityQ29 && !duck_ && !duck_at_;
}

int64_t Gain::duck_gain() const
{
    if (duck_at_ == duck_len_)
        return kDuckQ29;
    int64_t t = (int64_t(duck_at_) << 29) / duck_len_;
    int64_t t2 = t * t >> 29;
    int64_t t3 = t2 * t >> 29;
    return kUnityQ29 - ((kUnityQ29 - kDuckQ29) * (3 * t2 - 2 * t3) >> 29);
}

int64_t Gain::frame_gain()
{
    int64_t g;
    if (from_ == glide_.at()) {
        g = gain_q29(from_);
    } else {
        int64_t a = gain_q29(from_), b = gain_q29(glide_.at());
        g = a + (b - a) * int64_t(tick_at_) / int64_t(tick_);
        if (++tick_at_ >= tick_) {
            tick_at_ = 0;
            from_ = glide_.at();
            glide_.tick();
        }
    }
    if (ramp_at_ < ramp_)
        g = g * int64_t(ramp_at_++) / int64_t(ramp_);
    if (duck_at_)
        g = scaled(g, duck_gain());
    if (duck_ && duck_at_ < duck_len_)
        duck_at_++;
    else if (!duck_ && duck_at_)
        duck_at_--;
    return g;
}

void Gain::run(void* data, fa::OutFormat f, uint32_t frames, uint32_t channels, uint32_t fade, uint32_t fade_at)
{
    if (!fade && unity())
        return;
    for (uint32_t k = 0; k < frames; k++) {
        int64_t g = frame_gain();
        if (fade)
            g = g * int64_t(fade - 1 - std::min(fade_at + k, fade - 1)) / int64_t(fade);
        int64_t side[2] = {scaled(g, side_[0]), scaled(g, side_[1])};
        if (f == fa::OutFormat::S16) {
            int16_t* s = static_cast<int16_t*>(data) + size_t(k) * channels;
            for (uint32_t c = 0; c < channels; c++)
                s[c] = int16_t(sat(scaled(s[c], c < 2 ? side[c] : g), -32768, 32767));
        } else {
            int32_t* s = static_cast<int32_t*>(data) + size_t(k) * channels;
            bool s24 = f == fa::OutFormat::S24;
            for (uint32_t c = 0; c < channels; c++) {
                int64_t gc = c < 2 ? side[c] : g;
                s[c] = s24 ? sat(scaled(s[c], gc), -(1 << 23), (1 << 23) - 1) : sat(scaled(s[c], gc), INT32_MIN, INT32_MAX);
            }
        }
    }
}

}
