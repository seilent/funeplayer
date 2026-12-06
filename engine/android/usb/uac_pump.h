#pragma once
#include <algorithm>
#include <cstdint>
#include <deque>
#include <mutex>
#include <vector>

#include "../../funeos/player/audio/src/thread.h"
#include "../aaudio_convert.h"
#include "../sinkgain.h"
#include "uac_plan.h"

namespace fp {

constexpr uint32_t kUsbTotalMs = 200;
constexpr uint32_t kUsbTransfers = 3;
constexpr uint32_t kUsbTransferMs = 8;
constexpr uint32_t kUsbTransferShare = 6;
constexpr uint32_t kUsbMaxPackets = 128;
constexpr uint32_t kUsbFeedbackPackets = 8;
constexpr uint32_t kUsbCapMax = (fa::kHistFrames - 2 * fa::kMaxBlock) / kUsbTransfers;
constexpr int kFeedbackShiftMin = -4;
constexpr int kFeedbackShiftMax = 4;
constexpr int kNoShift = kFeedbackShiftMax + 1;

struct UsbGeometry {
    uint32_t total = 0;
    uint32_t packets = 0;
    uint32_t transfers = 0;
    uint32_t in_flight = 0;
    uint32_t worst = 0;
    uint32_t ring = 0;
    uint32_t period = 0;
};

constexpr uint32_t usb_in_flight(uint32_t transfers, uint32_t packets, uint32_t in_rate, uint32_t service_hz)
{
    return service_hz ? uint32_t((uint64_t(transfers) * packets * in_rate + service_hz - 1) / service_hz) : 0;
}

constexpr UsbGeometry usb_geometry(uint32_t in_rate, uint32_t service_hz, uint32_t block, uint32_t cap = 0)
{
    UsbGeometry g;
    if (!in_rate || !service_hz)
        return g;
    uint64_t room = fa::kHistFrames - fa::kMaxBlock;
    g.total = uint32_t(std::min<uint64_t>(uint64_t(in_rate) * kUsbTotalMs / 1000, room));
    uint64_t share = uint64_t(g.total) * service_hz / (uint64_t(kUsbTransferShare) * in_rate);
    uint64_t most = uint64_t(service_hz) * kUsbTransferMs / 1000;
    uint64_t fit = cap ? g.total / (2 * uint64_t(kUsbTransfers) * cap) : kUsbMaxPackets;
    g.packets = uint32_t(std::max<uint64_t>(1, std::min<uint64_t>({share, most, fit, kUsbMaxPackets})));
    g.transfers = kUsbTransfers;
    g.in_flight = usb_in_flight(g.transfers, g.packets, in_rate, service_hz);
    g.worst = std::max(g.in_flight, g.transfers * g.packets * cap);
    g.period = block;
    g.ring = std::max(g.total > g.worst ? g.total - g.worst : 0, block);
    return g;
}

constexpr bool usb_budget(uint32_t in_rate, uint32_t service_hz, uint32_t cap)
{
    UsbGeometry g = usb_geometry(in_rate, service_hz, fa::kMaxBlock, cap);
    return g.ring + g.worst + fa::kMaxBlock <= fa::kHistFrames;
}

constexpr bool usb_budgets(uint32_t cap)
{
    return usb_budget(44100, 8000, cap) && usb_budget(352800, 8000, cap) && usb_budget(384000, 8000, cap) &&
           usb_budget(705600, 8000, cap) && usb_budget(768000, 8000, cap) && usb_budget(44100, 1000, cap) &&
           usb_budget(768000, 1000, cap);
}

static_assert(usb_budgets(0) && usb_budgets(25) && usb_budgets(128) && usb_budgets(3072) && usb_budgets(kUsbCapMax),
              "usb ring, the most frames transfers in flight can hold and one engine block fit the engine history");

constexpr uint32_t usb_cap_in(uint32_t cap, uint32_t in_rate, uint32_t wire_rate)
{
    return wire_rate ? uint32_t((uint64_t(cap) * in_rate + wire_rate - 1) / wire_rate) : cap;
}

constexpr bool usb_kept_fits(uint32_t ring_wire, uint32_t num, uint32_t den, uint32_t transfers, uint32_t packets,
                             uint32_t cap_in)
{
    return den &&
           uint64_t(ring_wire) * num / den + uint64_t(transfers) * packets * cap_in + fa::kMaxBlock <= fa::kHistFrames;
}

uint32_t usb_block(uint32_t in_rate, const fa::SinkRequest& req = fa::SinkRequest{});

class UsbPump {
public:
    UsbPump(uint32_t service_hz, uint32_t rate, uint32_t frame_bytes, uint32_t max_packet, UsbSpeed speed,
            UacFeedback kind);
    uint32_t next();
    void feedback(const uint8_t* p, uint32_t n);
    void feedback_stalled();
    void implicit(uint32_t frames);
    uint32_t cap() const { return cap_; }
    uint32_t nominal16() const { return uint32_t((nominal20_ + 8) >> 4); }
    uint32_t current16() const { return use_ ? uint32_t((current20_ + 8) >> 4) : 0; }
    uint64_t current20() const { return use_ ? current20_ : 0; }
    bool locked() const { return locked_; }
    int shift() const { return shift_; }
    uint32_t ignored() const { return ignored_; }
    bool stalled() const { return stalled_; }
    bool missing() const { return missing_; }

private:
    void take(uint64_t v20);

    uint32_t hz_, rate_, cap_, bus_hz_;
    UacFeedback kind_;
    uint64_t nominal20_;
    uint64_t unit_;
    uint64_t acc_ = 0;
    bool use_ = false, locked_ = false, stalled_ = false, missing_ = false;
    int shift_ = 0;
    int logged_ = kNoShift;
    uint64_t current20_ = 0;
    uint32_t run_[kFeedbackShiftMax - kFeedbackShiftMin + 1] = {};
    uint32_t bad_ = 0, ignored_ = 0, last_in_ = 0;
    uint64_t sent_ = 0;
    std::deque<uint32_t> in_;
};

class UsbRing {
public:
    void open(fa::OutFormat f, uint32_t channels, uint32_t rate, uint32_t capacity, Enc enc, bool dop, int index);
    uint32_t room();
    uint32_t level();
    uint32_t capacity();
    uint32_t write(const void* data, uint32_t frames);
    uint32_t cut(uint32_t frames, uint8_t* out);
    uint32_t fade(uint32_t frames, uint32_t total, uint32_t at, uint8_t* out);
    void flush();
    void skip(uint64_t frames);
    void aim(int index);
    void duck(bool on);
    void offsets(int left, int right);
    uint32_t wire_bytes() const { return channels_ * enc_bytes(enc_); }

private:
    void put(uint8_t* at, uint32_t frames, const void* data);
    void stamp(uint8_t* at, uint32_t frames);
    void fill(uint8_t* out, uint32_t frames);

    std::mutex mu_;
    fa::OutFormat format_ = fa::OutFormat::S16;
    Enc enc_ = Enc::I16;
    uint32_t channels_ = 2, frame_ = 4, cap_ = 0, head_ = 0, count_ = 0;
    bool dop_ = false, duck_ = false;
    uint8_t mark_ = 0x05;
    std::vector<uint8_t> buf_;
    std::vector<int32_t> idle_;
    std::vector<uint8_t> work_;
    Gain gain_;
};

}
