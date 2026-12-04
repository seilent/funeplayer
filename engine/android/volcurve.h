#pragma once
#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>

namespace fp {

constexpr int kVolumeMax = 255;
constexpr int kVolumeFloorDb2 = -141;
constexpr int kVolumeSpan = -kVolumeFloorDb2;
constexpr int kVolumeStepPct = 5;

constexpr std::array<uint8_t, 101> volume_table()
{
    std::array<uint8_t, 101> t{};
    int n = kVolumeMax - kVolumeSpan;
    for (int s = 1; s <= 100; s++) {
        t[size_t(s)] = uint8_t(n);
        n += s <= kVolumeSpan - 99 ? 2 : 1;
    }
    return t;
}

inline constexpr std::array<uint8_t, 101> kVolumeSteps = volume_table();

inline int volume_percent(int control)
{
    int s = 100;
    while (s > 0 && kVolumeSteps[size_t(s)] > control)
        s--;
    return s;
}

inline int percent_volume(int pct)
{
    return kVolumeSteps[size_t(std::clamp(pct, 0, 100))];
}

inline int snap_volume(int n, int dir)
{
    n = std::clamp(n, 0, kVolumeMax);
    int s = volume_percent(n);
    if (kVolumeSteps[size_t(s)] == n)
        return n;
    return kVolumeSteps[size_t(dir > 0 || (dir == 0 && s == 0) ? s + 1 : s)];
}

inline int volume_step(int control, int detents, int pct)
{
    int v = snap_volume(control, detents);
    if (detents != 0 && v != std::clamp(control, 0, kVolumeMax))
        return v;
    int p = std::clamp(volume_percent(control) + detents * pct, 0, 100);
    v = percent_volume(p);
    if (detents > 0 && v <= control)
        v = control + 1;
    if (detents < 0 && v >= control)
        v = control - 1;
    return std::clamp(v, 0, kVolumeMax);
}

}
