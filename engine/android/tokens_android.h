#pragma once
#include <cstdint>

namespace fd::tok {

inline constexpr int32_t history_rows = 100 << 16;
inline constexpr int32_t eq_preampMin = -(24 << 16);
inline constexpr int32_t eq_preampMax = 0;
inline constexpr int32_t eq_gainMin = -(24 << 16);
inline constexpr int32_t eq_gainMax = 12 << 16;
inline constexpr int32_t eq_qMin = 6554;
inline constexpr int32_t eq_qMax = 10 << 16;
inline constexpr int32_t eq_freqMin = 20 << 16;
inline constexpr int32_t eq_freqMax = 20000 << 16;
inline constexpr int32_t eq_profilesMax = 200 << 16;
inline constexpr int32_t eq_fileMaxKib = 64 << 16;
inline constexpr int32_t eq_importMs = 2500 << 16;
inline constexpr int32_t settings_writeDelay = 500 << 16;
inline constexpr int32_t settings_clockYearMin = 2025 << 16;

}
