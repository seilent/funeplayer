#pragma once
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "usb/usb_io.h"

namespace fp {

enum class SimFeed : uint8_t { Clock, Steered, Implicit, None, Stall };

struct SimDacSpec {
    uint32_t rate = 48000;
    uint32_t service_hz = 8000;
    bool high_speed = true;
    double ratio = 1.0;
    double ratio_end = 0;
    double sweep_s = 0;
    SimFeed feed = SimFeed::Clock;
    uint32_t feedback_every = 128;
    int fb_log2 = 0;
    uint32_t garbage = 0;
    uint32_t fifo_ms = 4;
};

class SimDac {
public:
    explicit SimDac(const SimDacSpec& spec);
    void receive(uint32_t frames);
    bool step();
    bool feedback(uint8_t out[4], uint32_t& n);
    uint32_t captured() const { return captured_; }
    bool stalls() const { return spec_.feed == SimFeed::Stall; }
    int64_t fill() const { return fill_; }
    int64_t capacity() const { return cap_; }
    uint64_t received() const { return received_; }
    uint64_t consumed() const { return consumed_; }
    bool underflow() const { return under_; }
    bool overflow() const { return over_; }
    double seconds() const { return double(steps_) / spec_.service_hz; }

private:
    double ratio_now() const;

    SimDacSpec spec_;
    int64_t cap_, fill_;
    double acc_ = 0;
    uint64_t steps_ = 0, received_ = 0, consumed_ = 0;
    uint32_t captured_ = 0, sent_ = 0;
    bool under_ = false, over_ = false;
};

struct SimBus {
    std::mutex mu;
    std::condition_variable cv;
    bool uac2 = true;
    UsbSpeed speed = UsbSpeed::High;
    uint32_t service_hz = 8000;
    std::vector<uint32_t> rates = {44100, 48000, 88200, 96000, 176400, 192000};
    uint8_t clock_id = 0x10;
    uint8_t unit_id = 2;
    uint8_t ac = 0;
    uint8_t feedback_ep = 0x81;
    int16_t vol_min = -12800;
    int16_t vol_max = 0;
    int16_t vol_res = 256;
    double ratio = 1.0;
    uint32_t refuse_rate = 0;
    bool never_valid = false;
    bool stall_clock = false;
    bool stall_unit_get = false;
    bool reset_unit_at_alt = false;
    bool unit_stuck = false;
    bool zero_readback = false;
    uint8_t ep_iface = 1;
    bool unplug_at_freq = false;
    int hang = 0;
    bool stick = false;
    int64_t unplug_at = -1;
    int64_t late_from = -1;
    int64_t late_until = -1;
    int fail_submits = 0;
    bool virtual_time = false;
    int64_t now = 0;

    uint32_t rate = 0;
    int16_t vol = 0;
    bool muted = false;
    std::map<uint8_t, uint8_t> alts;
    bool closed = false;
    int fd = -1;
    std::vector<std::string> log;
    std::vector<uint8_t> wire;
    uint32_t biggest = 0;
    uint64_t calls = 0;
    uint64_t out_submits = 0;
    uint64_t submit_fails = 0;
    uint64_t busy_submits = 0;
    uint64_t out_done = 0;
    std::vector<const uint8_t*> out_order;
    std::function<void(const UsbXfer&)> on_submit;
    std::function<bool(const UsbXfer&)> refuse;
    std::function<void(const UsbXfer&)> before_done;
    std::function<bool(const UsbXfer&, size_t)> miss;
    uint32_t frame_bytes = 8;
    std::vector<uint64_t> unsent;
    std::vector<uint64_t> kept;
    std::map<UsbXfer*, uint32_t> cut_at;
    std::deque<UsbXfer*> ctl, iso;
    std::map<UsbXfer*, int64_t> due;
    std::map<uint8_t, int64_t> ep_end;
    int delivering = 0;
    bool interrupted = false;

    void note(const std::string& s);
    std::vector<std::string> calls_seen();
    bool advance(int64_t ns);
    uint32_t sent_by(UsbXfer* x, int64_t at);
};

class SimUsb : public UsbIo {
public:
    explicit SimUsb(std::shared_ptr<SimBus> bus) : bus_(std::move(bus)) {}
    ~SimUsb() override;
    UsbErr claim(uint8_t iface) override;
    UsbErr set_alt(uint8_t iface, uint8_t alt) override;
    UsbErr submit(UsbXfer& x) override;
    void cancel(UsbXfer& x) override;
    void events(int64_t timeout_ns) override;
    void interrupt() override;
    int config() override;
    UsbSpeed speed() const override { return bus_->speed; }
    int64_t now_ns() const override;

private:
    int64_t clock() const;
    void answer(UsbXfer& x);
    void finish(UsbXfer& x);

    std::shared_ptr<SimBus> bus_;
};

std::vector<uint8_t> sim_uac2_desc(bool unit, uint16_t max_packet = 1024, bool feedback = true, uint16_t ss = 0);
std::vector<uint8_t> sim_uac1_desc(bool unit);

}
