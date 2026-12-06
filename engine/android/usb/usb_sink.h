#pragma once
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <memory>
#include <mutex>
#include <vector>

#include "../../funeos/player/audio/src/ratestage.h"
#include "../../funeos/player/audio/src/sink.h"
#include "../sinkgain.h"
#include "../taps.h"
#include "uac_plan.h"
#include "uac_pump.h"
#include "usb_dac.h"

namespace fp {

constexpr int64_t kClockValidMs = 500;
constexpr int64_t kUsbFailMs = 500;

class UsbSink : public fa::Sink {
public:
    explicit UsbSink(DacSlot& slot);
    ~UsbSink() override;
    UsbSink(const UsbSink&) = delete;
    UsbSink& operator=(const UsbSink&) = delete;

    bool open(const fa::PcmFormat& in, fa::SinkInfo& info, const fa::SinkRequest& req = fa::SinkRequest{}) override;
    bool prepare() override { return open_; }
    int write(const void* data, uint32_t frames) override;
    bool position(uint32_t& delay, timespec& ts) override;
    bool flush() override;
    void drain() override;
    void close() override;
    uint32_t xruns() const override { return xruns_.load(); }
    bool stalled() const override { return lost_.load(); }
    bool retune(const fa::PcmFormat& in, fa::SinkInfo& info) override;
    bool open_refused() const override { return refused_; }
    bool refusal() const;

    void abort();
    void set_level(int index);
    void set_balance(int half_db);
    void set_duck(bool on);
    void set_dsp(bool on) { dsp_ = on; }
    void set_taps(Tap* in, Tap* out)
    {
        in_tap_ = in;
        out_tap_ = out;
    }
    const char* error() const { return error_.load(); }
    bool unit_dead() const { return unit_dead_.load(); }
    uint32_t out_rate() const { return shown_rate_.load(); }
    bool resampled() const { return shown_resampled_.load(); }
    int nice_before() const { return nice_before_; }
    uint32_t transfers() const { return uint32_t(outs_.size()); }
    bool holding() const { return mode_.load() == Mode::Hold; }
    uint32_t ahead_ms() const { return ahead_ms_.load(); }

private:
    struct Entered {
        DacSlot& slot;
        DacSlot::Use use;
        bool ok;
        Entered(DacSlot& s, uint64_t gen, bool open = false);
        ~Entered() { slot.leave(use); }
    };
    enum class Mode : uint8_t { Off, Run, Hold };

    bool fail(const char* why, const DacSlot::Use& use, bool alt_set);
    bool set_rate(DacHold& h, const UacPlan& p, bool& refined, bool& absent);
    bool endpoint_rate(DacHold& h, const UacPlan& p, bool& refined, bool& absent);
    bool set_unit(DacHold& h);
    bool check_unit(DacHold& h);
    int unit_index() const;
    bool split() const { return (unit_.volume & 6u) == 6u; }
    int channel_index(int index, uint8_t c) const;
    void gains(int& app, int& left, int& right) const;
    void balance_line(int app, int left, int right) const;
    int16_t unit_value(int index) const;
    void unit_send(DacHold& h, int index);
    void restore_unit();
    void mute_send(DacHold& h, bool on);
    void prefill(UsbXfer& x);
    bool submit_all();
    void quiet(int64_t extra_ms);
    void fade_window(DacHold& h);
    bool restart();
    void release_xfers();
    void forget();
    void renew(DacHold& h);
    void hook(UsbXfer& x);
    void on_iso(UsbXfer& x);
    void on_out(UsbXfer& x, uint64_t tag);
    void on_feedback(UsbXfer& x);
    void on_implicit(UsbXfer& x);
    void service(int64_t now);
    bool push(const uint8_t* p, uint32_t frames);
    static bool put(void* ctx, const uint8_t* bytes, uint32_t frames);
    void lose(const char* why = nullptr);
    uint32_t count_submitted(uint32_t wire);
    void accepted(const UsbXfer& x);
    bool cut_pending();
    uint64_t unsent_frames(std::vector<UsbXfer*> set);
    void restore_nice();
    uint32_t inflight();
    int64_t xfer_ns() const;

    DacSlot& slot_;
    std::atomic<DacHold*> hold_{nullptr};
    uint64_t gen_ = 0;
    std::atomic<uint64_t> stream_{1};
    UacPlan plan_;
    const UacAlt* alt_ = nullptr;
    fa::RateStage stage_;
    UsbRing ring_;
    std::unique_ptr<UsbPump> pump_;
    UsbGeometry geo_;
    std::vector<UsbXfer*> outs_, ins_, fades_;
    UsbXfer* pending_ = nullptr;
    std::vector<UsbXfer*> idle_;
    fa::OutFormat fmt_ = fa::OutFormat::S16;
    uint32_t in_rate_ = 0, num_ = 1, den_ = 1, frame_bytes_ = 4, block_ = 0, in_frame_ = 0, left_ = 0;
    bool open_ = false, dop_ = false, drained_ = false, refused_ = false;
    std::atomic<Mode> mode_{Mode::Off};
    std::atomic<bool> lost_{false}, abort_{false}, fed_{false}, check_feedback_{false}, unit_dead_{false};
    std::atomic<bool> draining_{false};
    struct Guard {
        std::atomic<bool> alive{true};
        std::atomic<int> calls{0};
    };
    std::shared_ptr<Guard> guard_ = std::make_shared<Guard>();
    std::mutex xmu_;
    std::mutex rmu_;
    std::atomic<uint64_t> frames_sent_{0};
    std::atomic<uint64_t> seq_{0};
    std::atomic<uint64_t> taken_{0};
    std::atomic<bool> dsp_{false};
    std::atomic<uint32_t> xruns_{0};
    std::atomic<int64_t> fail_since_{-1};
    std::atomic<int64_t> refused_since_{-1};
    std::atomic<const char*> error_{""};
    std::atomic<uint32_t> shown_rate_{0};
    std::atomic<bool> shown_resampled_{false};
    std::atomic<uint32_t> ahead_ms_{0};

    std::mutex pmu_;
    int64_t handed_ = 0, submitted_ = 0, sent_wire_ = 0, completed_ = 0, old_wire_ = 0;
    int64_t queued_ = 0, queued_wire_ = 0;
    uint32_t old_num_ = 1, old_den_ = 1;
    int64_t rem_ = 0, old_rem_ = 0;
    int64_t last_end_ns_ = 0, last_delay_ = 0;
    int64_t armed_ns_ = 0, moved_ns_ = 0;
    bool based_ = false;

    std::mutex wmu_;
    std::condition_variable wcv_;

    std::mutex lmu_;
    int level_ = kNewDacLevel;
    int bal_ = 0;
    int sent_bal_ = 0;
    bool duck_ = false, unit_dop_ = false;
    UnitRange unit_;
    bool unit_live_ = false;
    Glide uglide_;
    int sent_index_ = -1;
    int64_t tick_at_ = 0;

    int nice_before_ = 0;
    bool niced_ = false;
    Tap* in_tap_ = nullptr;
    Tap* out_tap_ = nullptr;
};

}
