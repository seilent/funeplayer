#pragma once
#include <cstdint>
#include <vector>

#include "../aaudio_convert.h"
#include "uac_desc.h"

namespace fp {

enum class UsbSpeed : uint8_t { Unknown, Full, High, Super, SuperPlus };

constexpr bool uac_high_timing(UsbSpeed speed)
{
    return speed == UsbSpeed::High || speed == UsbSpeed::Super || speed == UsbSpeed::SuperPlus;
}

enum class UacFeedback : uint8_t { None, Explicit, Implicit };

struct UacPlan {
    const char* why = nullptr;
    uint8_t iface = 0;
    uint8_t alt = 0;
    uint8_t endpoint = 0;
    uint8_t subslot = 0;
    uint8_t bits = 0;
    fa::OutFormat format = fa::OutFormat::S16;
    Enc enc = Enc::I16;
    uint32_t channels = 0;
    uint32_t rate = 0;
    bool staged = false;
    uint32_t frame_bytes = 0;
    uint32_t max_packet = 0;
    UsbSpeed speed = UsbSpeed::Unknown;
    uint32_t service_hz = 0;
    UacFeedback feedback = UacFeedback::None;
    uint8_t feedback_endpoint = 0;
    uint8_t feedback_iface = 0;
    uint8_t feedback_alt = 0;
    uint32_t feedback_bytes = 0;
    uint8_t feedback_interval = 0;
    bool ok() const { return !why; }
};

uint32_t uac_service_hz(UsbSpeed speed, uint8_t interval);

UacPlan uac_plan(const UacDevice& dev, UsbSpeed speed, const fa::PcmFormat& in, const std::vector<uint32_t>& rates,
                 bool dsp);

bool uac_dop_rates(const UacDevice& dev, UsbSpeed speed, const std::vector<uint32_t>& rates);

}
