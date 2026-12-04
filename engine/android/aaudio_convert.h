#pragma once
#include <cstdint>
#include <cstring>

#include "../funeos/player/audio/src/sink.h"

namespace fp {

enum class Enc : uint8_t { I16, I32, Float, I24Packed };

inline uint32_t enc_bytes(Enc e)
{
    return e == Enc::I16 ? 2 : e == Enc::I24Packed ? 3 : 4;
}

inline fa::OutFormat enc_source(Enc e)
{
    return e == Enc::I16 ? fa::OutFormat::S16 : e == Enc::I32 ? fa::OutFormat::S32 : fa::OutFormat::S24;
}

inline bool enc_copies(Enc e)
{
    return e == Enc::I16 || e == Enc::I32;
}

inline int32_t sample_at(const void* src, fa::OutFormat f, uint32_t i)
{
    if (f == fa::OutFormat::S16)
        return static_cast<const int16_t*>(src)[i];
    return static_cast<const int32_t*>(src)[i];
}

inline int32_t as_s32(int32_t v, fa::OutFormat f)
{
    return f == fa::OutFormat::S16 ? int32_t(uint32_t(v) << 16) : f == fa::OutFormat::S24 ? int32_t(uint32_t(v) << 8) : v;
}

inline void to_enc(const void* src, fa::OutFormat f, uint32_t samples, Enc e, void* dst)
{
    if (f == enc_source(e) && enc_copies(e)) {
        memcpy(dst, src, size_t(samples) * enc_bytes(e));
        return;
    }
    for (uint32_t i = 0; i < samples; i++) {
        int32_t v = as_s32(sample_at(src, f, i), f);
        if (e == Enc::I16) {
            static_cast<int16_t*>(dst)[i] = int16_t(v >> 16);
        } else if (e == Enc::I32) {
            static_cast<int32_t*>(dst)[i] = v;
        } else if (e == Enc::Float) {
            static_cast<float*>(dst)[i] = float(double(v) / 2147483648.0);
        } else {
            uint32_t u = uint32_t(v) >> 8;
            uint8_t* o = static_cast<uint8_t*>(dst) + size_t(i) * 3;
            o[0] = uint8_t(u);
            o[1] = uint8_t(u >> 8);
            o[2] = uint8_t(u >> 16);
        }
    }
}

inline void from_enc(const void* src, Enc e, uint32_t samples, fa::OutFormat f, void* dst)
{
    for (uint32_t i = 0; i < samples; i++) {
        int32_t v;
        if (e == Enc::I16) {
            v = int32_t(uint32_t(static_cast<const int16_t*>(src)[i]) << 16);
        } else if (e == Enc::I32) {
            v = static_cast<const int32_t*>(src)[i];
        } else if (e == Enc::Float) {
            double d = double(static_cast<const float*>(src)[i]) * 2147483648.0;
            v = d >= 2147483647.0 ? INT32_MAX : d <= -2147483648.0 ? INT32_MIN : int32_t(d);
        } else {
            const uint8_t* p = static_cast<const uint8_t*>(src) + size_t(i) * 3;
            v = int32_t(uint32_t(p[0]) << 8 | uint32_t(p[1]) << 16 | uint32_t(p[2]) << 24);
        }
        if (f == fa::OutFormat::S16)
            static_cast<int16_t*>(dst)[i] = int16_t(v >> 16);
        else
            static_cast<int32_t*>(dst)[i] = f == fa::OutFormat::S24 ? v >> 8 : v;
    }
}

}
