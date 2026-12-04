#pragma once
#include <cstdint>

namespace fp {

struct AscInfo {
    uint32_t aot = 0;
    uint32_t rate = 0;
    uint32_t channels = 0;
    uint32_t frame_length = 0;
};

class AscBits {
public:
    AscBits(const uint8_t* p, uint32_t n) : p_(p), bits_(n * 8) {}

    bool take(uint32_t count, uint32_t& v)
    {
        v = 0;
        for (uint32_t i = 0; i < count; i++, at_++) {
            if (at_ >= bits_)
                return false;
            v = v << 1 | ((p_[at_ >> 3] >> (7 - (at_ & 7))) & 1);
        }
        return true;
    }

private:
    const uint8_t* p_;
    uint32_t bits_;
    uint32_t at_ = 0;
};

inline bool ga_aot(uint32_t aot)
{
    return (aot >= 1 && aot <= 4) || aot == 6 || aot == 7 || aot == 17 || (aot >= 19 && aot <= 23);
}

inline bool asc_aot(AscBits& b, uint32_t& aot)
{
    uint32_t ext = 0;
    if (!b.take(5, aot))
        return false;
    if (aot == 31) {
        if (!b.take(6, ext))
            return false;
        aot = 32 + ext;
    }
    return true;
}

inline bool asc_rate(AscBits& b, uint32_t& rate)
{
    static constexpr uint32_t kRates[] = {96000, 88200, 64000, 48000, 44100, 32000, 24000,
                                          22050, 16000, 12000, 11025, 8000,  7350};
    uint32_t sfi = 0;
    if (!b.take(4, sfi))
        return false;
    if (sfi == 15)
        return b.take(24, rate) && rate;
    if (sfi >= 13)
        return false;
    rate = kRates[sfi];
    return true;
}

inline bool pce_channels(AscBits& b, uint32_t& channels)
{
    uint32_t v = 0, front = 0, side = 0, back = 0, lfe = 0;
    if (!b.take(4, v) || !b.take(2, v) || !b.take(4, v) || !b.take(4, front) || !b.take(4, side) ||
        !b.take(4, back) || !b.take(2, lfe) || !b.take(3, v) || !b.take(4, v))
        return false;
    for (uint32_t k = 0; k < 3; k++) {
        if (!b.take(1, v))
            return false;
        if (v && !b.take(k < 2 ? 4 : 3, v))
            return false;
    }
    channels = lfe;
    for (uint32_t i = 0; i < front + side + back; i++) {
        uint32_t cpe = 0;
        if (!b.take(1, cpe) || !b.take(4, v))
            return false;
        channels += cpe ? 2 : 1;
    }
    return channels > 0;
}

inline bool asc_info(const uint8_t* asc, uint32_t n, AscInfo& out)
{
    static constexpr uint32_t kChannels[] = {0, 1, 2, 3, 4, 5, 6, 8, 0, 0, 0, 7, 8, 0, 8, 0};
    AscBits b(asc, n);
    uint32_t aot = 0, rate = 0, ext_rate = 0, chan = 0, flag = 0, v = 0;
    if (!asc_aot(b, aot) || !asc_rate(b, rate) || !b.take(4, chan))
        return false;
    if (aot == 5 || aot == 29) {
        if (!asc_rate(b, ext_rate) || !asc_aot(b, aot) || (aot == 22 && !b.take(4, v)))
            return false;
    }
    if (chan && !kChannels[chan])
        return false;
    out.aot = aot;
    out.rate = rate;
    out.channels = kChannels[chan];
    out.frame_length = 0;
    if (!ga_aot(aot))
        return chan != 0;
    if (!b.take(1, flag))
        return false;
    out.frame_length = flag ? 960 : 1024;
    if (chan)
        return true;
    uint32_t core = 0;
    return b.take(1, core) && (!core || b.take(14, v)) && b.take(1, v) && pce_channels(b, out.channels);
}

}
