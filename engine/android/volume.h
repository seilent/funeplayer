#pragma once
#include <cstdint>
#include <string>
#include <vector>

namespace fp {

enum class Route : uint8_t { System, BitPerfect, Usb };

constexpr int kNewDacLevel = 195;

struct Dac {
    uint16_t vendor = 0;
    uint16_t product = 0;
    std::string serial;
    bool operator==(const Dac& o) const { return vendor == o.vendor && product == o.product && serial == o.serial; }
};

struct UnitRange {
    bool present = false;
    uint8_t id = 0;
    int min = 0;
    int max = 0;
    int res = 256;
    uint32_t volume = 0;
    uint32_t mute = 0;
};

struct DacRecord {
    Dac dac;
    int level = kNewDacLevel;
    bool dop = false;
    bool dop_rates = false;
    UnitRange unit;
    bool unit_live = false;
};

struct FeatureUnit {
    bool present = false;
    int lo = 0;
    int hi = 255;
    int floor = 0;
};

class VolumeOwner {
public:
    void set_route(Route r) { route_ = r; }
    Route route() const { return route_; }
    void attach(const Dac& d, const FeatureUnit& unit);
    void detach() { attached_ = false; }
    void set_ducked(bool on) { ducked_ = on; }
    void stream(int level);
    void end_stream() { stream_ = false; }
    bool streaming() const { return stream_ && route_ == Route::System; }
    bool attached() const { return attached_; }
    const Dac& dac() const { return dac_; }
    bool set_volume(int index);
    bool owned() const { return (route_ == Route::Usb && attached_) || streaming(); }
    int volume() const;
    int app_index() const;
    int unit_index() const;
    bool bit_perfect(bool dsp) const;
    const std::vector<DacRecord>& levels() const { return levels_; }
    void restore(const std::vector<DacRecord>& levels) { levels_ = levels; }
    DacRecord& record(const Dac& d);
    const DacRecord* find(const Dac& d) const;

private:
    int& level_of(const Dac& d);
    int clamp(int index) const;

    Route route_ = Route::System;
    Dac dac_;
    FeatureUnit unit_;
    bool attached_ = false;
    bool ducked_ = false;
    bool stream_ = false;
    int stream_level_ = 255;
    std::vector<DacRecord> levels_;
};

}
