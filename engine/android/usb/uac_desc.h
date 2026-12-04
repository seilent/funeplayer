#pragma once
#include <cstddef>
#include <cstdint>
#include <vector>

namespace fp {

enum class UsbSpeed : uint8_t;

enum class UacSync : uint8_t { None, Async, Adaptive, Sync };

enum class UacUsage : uint8_t { Data, Feedback, Implicit };

struct UacEndpoint {
    uint8_t address = 0;
    UacSync sync = UacSync::None;
    UacUsage usage = UacUsage::Data;
    uint32_t max_packet = 0;
    uint8_t interval = 0;
    uint8_t sync_address = 0;
    bool freq_control = false;
    uint32_t ss_bytes = 0;
    bool ssp_follows = false;
    uint32_t ssp_bytes = 0;
    bool in() const { return address & 0x80; }
    uint32_t bytes(UsbSpeed speed) const;
};

struct UacAlt {
    uint8_t iface = 0;
    uint8_t alt = 0;
    uint8_t terminal = 0;
    uint8_t clock = 0;
    bool pcm = false;
    uint8_t channels = 0;
    uint8_t subslot = 0;
    uint8_t bits = 0;
    std::vector<uint32_t> rates;
    uint32_t rate_lo = 0;
    uint32_t rate_hi = 0;
    UacEndpoint data;
    bool has_feedback = false;
    UacEndpoint feedback;
    bool out() const { return !data.in(); }
    bool plannable() const
    {
        return out() && pcm && (subslot == 2 || subslot == 3 || subslot == 4) && data.usage != UacUsage::Feedback;
    }
    bool offers(uint32_t rate, const std::vector<uint32_t>& clock) const;
};

struct UacIface {
    uint8_t number = 0;
    uint8_t subclass = 0;
    uint8_t protocol = 0;
    bool in_function = false;
    bool capture = false;
    bool midi = false;
};

struct UacUnit {
    bool present = false;
    uint8_t id = 0;
    uint8_t channels = 0;
    uint32_t volume = 0;
    uint32_t mute = 0;
};

struct UacClock {
    uint8_t terminal = 0;
    uint8_t source = 0;
    uint8_t controls = 0;
    uint8_t selector = 0;
    std::vector<uint8_t> path;
    std::vector<uint8_t> choices;
};

struct UacDevice {
    uint16_t bcd_adc = 0;
    uint8_t protocol = 0;
    uint8_t config = 0;
    uint8_t control_iface = 0;
    uint8_t first_iface = 0;
    uint8_t iface_count = 0;
    std::vector<UacIface> ifaces;
    std::vector<UacAlt> alts;
    uint8_t streaming_terminal = 0;
    std::vector<uint8_t> path;
    UacUnit unit;
    UacClock clock;
    bool uac2() const { return protocol == 0x20; }
    const UacAlt* implicit_for(const UacAlt& out) const;
};

bool uac_parse(const uint8_t* bytes, size_t n, int config, UacDevice& dev, const char*& why);

}
