#pragma once
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "../volume.h"
#include "uac_desc.h"
#include "uac_plan.h"
#include "usb_io.h"

namespace fp {

constexpr int64_t kCtlMs = 500;
constexpr int64_t kAltCloseMs = 500;
constexpr int64_t kGoneWaitMs = 100;
constexpr int64_t kReapMs = 1000;
constexpr int64_t kUpcallLateMs = 500;
constexpr int64_t kTeardownMs = kAltCloseMs + kReapMs + kUpcallLateMs;
constexpr int64_t kHoldWaitMs = 4000;
constexpr int64_t kDacIdleMs = 60000;
constexpr int64_t kUsbTickMs = 20;

constexpr char kNoDac[] = "no dac";
constexpr char kNoPermission[] = "no permission";
constexpr char kDacError[] = "dac error";
constexpr char kDopChanged[] = "dop changed";
constexpr char kUnitDead[] = "unit dead";
constexpr char kNoAnswer[] = "output did not answer";
constexpr char kNotOffered[] = "usb direct not offered";

enum class DacState : uint8_t { None, Holding, Held, Releasing, Leaked };

struct DacProbe {
    std::string why;
    std::string name;
    Dac dac;
    std::vector<uint8_t> desc;
};

struct DacGrant {
    std::string why;
    std::string name;
    Dac dac;
    int fd = -1;
    std::vector<uint8_t> desc;
    std::vector<uint8_t> ifaces;
};

bool decode_probe(const std::vector<uint8_t>& b, DacProbe& out);
bool decode_grant(const std::vector<uint8_t>& b, DacGrant& out);

class DacHost {
public:
    virtual ~DacHost() = default;
    virtual void probe(const std::string& name, DacProbe& out) = 0;
    virtual void hold(const std::string& name, DacGrant& out, const std::vector<std::string>& refused) = 0;
    virtual int32_t release(const std::string& name) = 0;
    virtual void closed(const std::string& name) = 0;
    virtual void leaked(const std::string& name) = 0;
    virtual std::string reattach(int32_t& out) = 0;
};

struct UsbConfig {
    DacHost* host = nullptr;
    std::function<std::unique_ptr<UsbIo>(int fd)> wrap;
};

struct DacNote {
    enum Kind : uint8_t { Probed, Held, Failed, Released, Gone, Reattached } kind = Probed;
    std::string why;
    std::string name;
    Dac dac;
    UnitRange unit;
    bool unit_read = false;
    bool dop_rates = false;
    bool rates_read = false;
    uint64_t gen = 0;
    int32_t out = -1;
    bool claimed = false;
};

struct DacPend {
    UsbXfer x;
    std::mutex mu;
    std::condition_variable cv;
    bool done = false;
    std::atomic<bool> owned{false};
    std::atomic<bool> reaped{true};
};

struct DacHold {
    uint64_t gen = 0;
    std::string name;
    Dac dac;
    int fd = -1;
    std::unique_ptr<UsbIo> io;
    UacDevice dev;
    UsbSpeed speed = UsbSpeed::Unknown;
    std::vector<uint32_t> rates;
    UnitRange unit;
    std::vector<uint8_t> ifaces;
    std::thread pump;
    std::atomic<bool> quit{false}, exited{false};
    std::atomic<bool> io_ok{false}, lost{false}, hurry{false};
    bool alt_open = false;
    int users = 0;

    std::mutex pmu;
    std::deque<std::unique_ptr<DacPend>> pends;
    std::deque<std::unique_ptr<UsbXfer>> isos;

    std::mutex tmu;
    std::function<void(int64_t)> service;

    std::mutex emu;
    std::condition_variable ecv;

    UsbErr control(const UsbSetup& s, uint8_t* data, uint16_t len, uint32_t* got, const std::atomic<bool>* stop,
                   int64_t ms = kCtlMs);
    void send(const UsbSetup& s, const uint8_t* data, uint16_t len);
    UsbXfer* iso();
    void cancel_all();
    bool reaped();
    void run_pump();

private:
    DacPend* pend();
};

class DacSlot {
public:
    enum class Wait { Queued, Running, Ready, Failed };
    struct Use {
        uint64_t gen = 0;
        DacHold* hold = nullptr;
        bool ok() const { return hold != nullptr; }
    };

    DacSlot(UsbConfig cfg, std::function<void(std::function<void()>)> lane, std::function<void(DacNote)> note,
            std::function<int64_t()> now_ms);
    ~DacSlot();
    DacSlot(const DacSlot&) = delete;
    DacSlot& operator=(const DacSlot&) = delete;

    bool usable() const { return cfg_.host && cfg_.wrap; }
    void use(const std::string& name);
    void probe();
    uint64_t hold();
    void release();
    void reattach();
    void gone(const std::string& name);
    void ready(uint64_t gen);
    Wait poll(uint64_t id, int64_t& started, std::string& why);
    bool wait_for(const std::function<bool()>& done, int64_t timeout_ns);
    void signal();
    DacState state() const;
    std::string device_name() const;
    bool held_ready() const;
    bool stuck(int64_t ms) const;
    int64_t landed_ms() const;
    void shutdown();

    Use enter(bool open = false);
    void leave(const Use& u);
    void alt_closed(const Use& u);

    std::function<void(int)> pop_hook;
    int leaks() const;
    int free_leaks();
    bool refused(const std::string& name) const;
    bool queued_release() const;

private:
    enum class Job : uint8_t { Probe, Hold, Release, Gone, Reattach };
    struct Queued {
        Job job = Job::Probe;
        uint64_t id = 0;
        std::string name;
    };

    void post(Job j, std::unique_lock<std::mutex>& l, uint64_t id = 0, const std::string& name = std::string());
    bool queued(Job j) const;
    void failed(uint64_t id, const char* why);
    void run_next();
    void do_probe();
    void do_hold(uint64_t id);
    void hold_failed(const std::string& name, const std::string& why, bool claimed);
    void do_release();
    void do_gone(const std::string& name);
    bool end_hold(bool closed, int64_t wait_ms);
    void teardown(std::unique_ptr<DacHold> h, bool closed, bool slot_owned);
    bool reap(DacHold& h, int64_t until);
    void stop_pump(DacHold& h);
    void to_none();
    bool gone_now(const std::string& name);
    bool read_unit(DacHold& h);
    bool read_rates(DacHold& h);

    UsbConfig cfg_;
    std::function<void(std::function<void()>)> lane_;
    std::function<void(DacNote)> note_;
    std::function<int64_t()> now_ms_;

    mutable std::mutex mu_;
    std::condition_variable cv_;
    std::mutex wmu_;
    std::condition_variable wcv_;
    DacState state_ = DacState::None;
    std::deque<Queued> jobs_;
    int64_t busy_since_ = -1;
    int64_t hold_start_ms_ = -1;
    std::string name_;
    std::string use_;
    std::vector<std::string> refused_;
    std::unique_ptr<DacHold> hold_;
    std::vector<std::unique_ptr<DacHold>> leaked_;
    uint64_t gen_ = 1, next_id_ = 1;
    uint64_t hold_id_ = 0, hold_done_ = 0;
    bool hold_ok_ = false;
    std::string hold_why_;
    bool ready_ = false;
    int64_t landed_ms_ = -1;
    std::vector<std::string> gone_;
    int32_t released_out_ = -1;
};

}
