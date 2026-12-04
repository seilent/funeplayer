#include <algorithm>
#include <cerrno>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <ftw.h>
#include <functional>
#include <map>
#include <mutex>
#include <new>
#include <set>
#include <stdexcept>
#include <pthread.h>
#include <string>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <thread>
#include <unistd.h>
#include <vector>

#include "../funeos/player/core/log.h"
#include "core.h"
#include "eqgate.h"
#include "state.h"
#include "saf_source.h"
#include "sim_dac.h"
#include "tokens_android.h"
#include "volcurve.h"

namespace w = fp::w;

namespace {

int failed = 0;

void fail(const std::string& what)
{
    printf("core: FAIL %s\n", what.c_str());
    failed = 1;
}

void expect(bool ok, const std::string& what)
{
    if (!ok)
        fail(what);
}

int64_t mono_ms()
{
    return fa::mono_ns() / 1000000;
}

std::atomic<int64_t> g_skew{0};

int64_t boot_ns()
{
    timespec ts;
    clock_gettime(CLOCK_BOOTTIME, &ts);
    return int64_t(ts.tv_sec) * 1000000000 + ts.tv_nsec + g_skew.load();
}

bool wait_until(const std::function<bool()>& p, int64_t ms)
{
    int64_t until = mono_ms() + ms;
    while (!p()) {
        if (mono_ms() >= until)
            return false;
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
    return true;
}

class RealStream : public fp::OutStream {
public:
    std::atomic<bool> stuck{false};
    std::atomic<int> opens{0};
    std::atomic<bool> lose{false};
    std::atomic<int32_t> dev{1};
    std::atomic<uint32_t> max_rate{0};
    std::atomic<int> fail_opens{0};
    std::atomic<int> hold_at{0};
    std::atomic<int64_t> latency{0};
    std::atomic<int64_t> shut_at{-1};
    std::atomic<bool> lose_refuses{false};
    std::atomic<int> refused{0};
    std::atomic<bool> legacy{false};
    std::atomic<bool> frozen{false};
    mutable std::atomic<int> touched{0};
    std::atomic<int> closes{0};
    std::atomic<int64_t> held_ms{-1};

    bool open(const fp::StreamConfig& c, std::shared_ptr<std::atomic<bool>> gone) override
    {
        touch();
        int n = ++opens;
        held();
        if (n == hold_at) {
            int64_t t0 = mono_ms();
            std::unique_lock<std::mutex> l(hold_mu_);
            hold_cv_.wait(l, [this]() { return let_; });
            held_ms = mono_ms() - t0;
        }
        if (fail_opens > 0) {
            fail_opens--;
            return false;
        }
        cfg_ = c;
        gone_ = std::move(gone);
        open_ = true;
        started_ = false;
        w_ = r_ = base_ = 0;
        buf_ = burst() * 2;
        return true;
    }
    void close() override
    {
        touch();
        held();
        if (open_) {
            shut_at = read() - latency;
            closes++;
        }
        open_ = false;
    }
    bool is_open() const { return open_; }
    uint32_t rate() const override
    {
        touch();
        uint32_t m = max_rate;
        return m && cfg_.rate > m ? m : cfg_.rate;
    }
    int32_t device() const override
    {
        touch();
        return dev;
    }
    uint32_t burst() const override
    {
        touch();
        return 192;
    }
    uint32_t capacity() const override
    {
        touch();
        return 32768;
    }
    uint32_t set_buffer(uint32_t frames) override
    {
        touch();
        buf_ = std::clamp(frames, burst(), capacity());
        return buf_;
    }
    int32_t write(const void*, uint32_t frames, int64_t timeout_ns) override
    {
        touch();
        if (lose.exchange(false) && gone_) {
            gone_->store(true);
            if (lose_refuses) {
                refused++;
                return -1;
            }
        }
        if (stuck || frozen) {
            if (legacy && timeout_ns > 0) {
                while (stuck || frozen)
                    std::this_thread::sleep_for(std::chrono::milliseconds(1));
            } else if (timeout_ns > 0) {
                std::this_thread::sleep_for(std::chrono::nanoseconds(timeout_ns));
            }
            return 0;
        }
        int64_t room = int64_t(buf_) - (w_ - read());
        if (room <= 0 && timeout_ns > 0 && started_) {
            std::this_thread::sleep_for(std::chrono::nanoseconds(std::min<int64_t>(timeout_ns, 2000000)));
            room = int64_t(buf_) - (w_ - read());
        }
        int64_t m = std::min<int64_t>(std::max<int64_t>(room, 0), frames);
        w_ += m;
        return int32_t(m);
    }
    bool start() override
    {
        touch();
        held();
        started_ = true;
        start_ns_ = now_ns();
        base_ = r_;
        return true;
    }
    bool pause(int64_t, const std::atomic<bool>*) override
    {
        touch();
        held();
        r_ = read();
        started_ = false;
        return true;
    }
    bool flush(int64_t, const std::atomic<bool>*) override
    {
        touch();
        held();
        r_ = base_ = w_;
        start_ns_ = now_ns();
        return true;
    }
    bool stop(int64_t, const std::atomic<bool>*) override
    {
        touch();
        held();
        r_ = base_ = w_;
        started_ = false;
        return true;
    }
    int64_t written() const override
    {
        touch();
        return w_;
    }
    int64_t read() const override
    {
        touch();
        if (!started_ || stuck || frozen)
            return r_;
        int64_t at = base_ + (now_ns() - start_ns_) * int64_t(cfg_.rate) / 1000000000;
        r_ = std::min(w_, std::max(r_, at));
        return r_;
    }
    bool timestamp(int64_t& frame, int64_t& ns) const override
    {
        touch();
        if (!started_)
            return false;
        frame = read() - latency;
        ns = now_ns();
        return frame > 0;
    }
    uint32_t xruns() const override
    {
        touch();
        return 0;
    }
    bool has_i32() const override { return true; }
    std::shared_ptr<fp::StreamClock> clock() const override { return clock_; }
    int64_t now_ns() const { return fa::mono_ns(); }
    void let_go()
    {
        {
            std::lock_guard<std::mutex> l(hold_mu_);
            let_ = true;
        }
        hold_cv_.notify_all();
    }

private:
    void touch() const
    {
        if (inside_ > 0)
            touched++;
    }
    void held()
    {
        if (!frozen)
            return;
        int64_t cap = mono_ms() + 10000;
        inside_++;
        while (frozen && mono_ms() < cap)
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        inside_--;
    }

    std::mutex hold_mu_;
    std::condition_variable hold_cv_;
    bool let_ = false;
    std::shared_ptr<fp::StreamClock> clock_ = fp::mono_clock();
    std::atomic<int> inside_{0};
    fp::StreamConfig cfg_;
    std::shared_ptr<std::atomic<bool>> gone_;
    std::atomic<bool> open_{false};
    bool started_ = false;
    uint32_t buf_ = 384;
    int64_t w_ = 0, base_ = 0, start_ns_ = 0;
    mutable int64_t r_ = 0;
};

class TestHost : public fp::CoreHost {
public:
    enum Mode { Grant, Refuse, Hang, Late, HeldRefuse };
    std::atomic<int> mode{Grant};
    std::atomic<int> asked{0};
    std::atomic<int> cleared{0};
    std::atomic<int> ask_ms{0}, clear_ms{0};
    std::atomic<bool> echo{false};
    std::atomic<bool> clear_hangs{false};
    std::atomic<RealStream*> stream{nullptr};
    std::atomic<int> cleared_open{0}, cleared_off_lane{0};
    std::vector<std::pair<int, int>> script;

    void route(const fp::RouteReq& r, w::RouteAnswer& a) override
    {
        int n = asked++;
        a = w::RouteAnswer{};
        int m = mode;
        int wait = ask_ms;
        if (!script.empty()) {
            std::pair<int, int> step = script[std::min(size_t(n), script.size() - 1)];
            m = step.first;
            if (step.second)
                std::this_thread::sleep_for(std::chrono::milliseconds(step.second));
            wait = 0;
        }
        if (m == HeldRefuse) {
            std::unique_lock<std::mutex> l(mu_);
            cv_.wait(l, [this]() { return released_; });
            l.unlock();
            m = Refuse;
        }
        if (m == Refuse) {
            note("refuse");
            return;
        }
        if (m == Late)
            std::this_thread::sleep_for(std::chrono::milliseconds(50));
        if (wait)
            std::this_thread::sleep_for(std::chrono::milliseconds(wait));
        std::unique_lock<std::mutex> l(mu_);
        if (m == Hang)
            cv_.wait(l, [this]() { return released_; });
        a = answer_;
        if (echo) {
            a.fmt.rate = int32_t(r.fmt.rate);
            a.fmt.channels = int32_t(r.fmt.channels);
        }
        log_.push_back(a.enc == w::RouteEnc::None ? "mixer" : "set");
    }
    void clear_route() override
    {
        cleared++;
        RealStream* open = stream;
        if (open && open->is_open())
            cleared_open++;
        char name[16] = {};
        pthread_getname_np(pthread_self(), name, sizeof name);
        if (std::string(name) != "fp-route")
            cleared_off_lane++;
        int wait = clear_ms;
        if (wait)
            std::this_thread::sleep_for(std::chrono::milliseconds(wait));
        if (clear_hangs) {
            std::unique_lock<std::mutex> l(mu_);
            cv_.wait(l, [this]() { return released_; });
        }
        note("clear");
    }
    int open(const std::string& path) override { return ::open(path.c_str(), O_RDONLY | O_CLOEXEC); }
    fp::Scaled scale(int, int64_t, int64_t, int, std::vector<uint8_t>&) override { return fp::Scaled::Fits; }
    void answer(const w::RouteAnswer& a)
    {
        std::lock_guard<std::mutex> l(mu_);
        answer_ = a;
    }
    std::vector<std::string> calls()
    {
        std::lock_guard<std::mutex> l(mu_);
        return log_;
    }
    void release()
    {
        {
            std::lock_guard<std::mutex> l(mu_);
            released_ = true;
        }
        cv_.notify_all();
    }

private:
    void note(const char* what)
    {
        std::lock_guard<std::mutex> l(mu_);
        log_.push_back(what);
    }

    std::mutex mu_;
    std::condition_variable cv_;
    bool released_ = false;
    w::RouteAnswer answer_ = mixer();
    std::vector<std::string> log_;

    static w::RouteAnswer mixer()
    {
        w::RouteAnswer a;
        a.ok = true;
        return a;
    }
};

w::RouteAnswer packed(int32_t device, int32_t rate, int32_t channels = 2)
{
    w::RouteAnswer a;
    a.ok = true;
    a.enc = w::RouteEnc::I24Packed;
    a.device = device;
    a.fmt = w::RouteFmt{w::RouteEnc::I24Packed, rate, channels};
    return a;
}

const fa::PcmFormat kFormat{44100, 2, 2, 16, 0};

class Absent : public fa::Sink {
public:
    bool open(const fa::PcmFormat&, fa::SinkInfo&, const fa::SinkRequest& = fa::SinkRequest{}) override { return false; }
    bool prepare() override { return false; }
    int write(const void*, uint32_t) override { return -1; }
    bool position(uint32_t& delay, timespec& ts) override
    {
        delay = 0;
        ts = timespec{};
        return false;
    }
    bool flush() override { return true; }
    void drain() override {}
    void close() override {}
    uint32_t xruns() const override { return 0; }
};

struct GateRig {
    RealStream* stream = new RealStream();
    fp::AAudioSink sink{std::unique_ptr<fp::OutStream>(stream)};
    Absent absent;
    fa::RouteSink route{&sink, &absent};
    TestHost host;
    fp::Router router{&host, sink, []() { return mono_ms(); }};
    fp::Gate gate{route, sink, router};

    GateRig()
    {
        router.start();
        sink.set_copy_ramp(true);
        gate.set_route(fp::Route::BitPerfect);
    }
    ~GateRig()
    {
        host.release();
        gate.abort();
        router.stop();
    }
};

void route_answer_opens_the_sink()
{
    GateRig g;
    g.host.mode = TestHost::Late;
    fa::SinkInfo info;
    int64_t t0 = mono_ms();
    bool ok = g.gate.open(kFormat, info);
    int64_t took = mono_ms() - t0;
    expect(ok, "answered request opens");
    expect(took >= 50 && took < fp::kRouteTimeoutMs, "answered request waits for fp-route, took " + std::to_string(took));
    expect(g.router.asks() == 1 && g.host.asked == 1, "one request through fp-route");
    expect(g.stream->opens >= 1, "the stream opened after the answer");
    fp::FailRecord f;
    expect(!g.gate.pop(kFormat, f) && g.gate.failed() == 0, "no failure record");
    g.gate.close();
}

void route_timeout_fails_the_open()
{
    GateRig g;
    g.host.mode = TestHost::Hang;
    fa::SinkInfo info;
    int64_t t0 = mono_ms();
    bool ok = g.gate.open(kFormat, info);
    int64_t took = mono_ms() - t0;
    expect(!ok, "unanswered request fails the open");
    expect(took >= fp::kRouteTimeoutMs && took < fp::kRouteTimeoutMs + 500, "timeout ends the wait, took " + std::to_string(took));
    fp::FailRecord f;
    expect(g.gate.pop(kFormat, f) && f.timed && g.gate.failed() == 1, "timeout recorded");
    expect(g.stream->opens == 0, "no stream opened");
}

void route_abort_ends_the_wait()
{
    GateRig g;
    g.host.mode = TestHost::Hang;
    std::thread t([&]() {
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        g.gate.abort();
    });
    fa::SinkInfo info;
    int64_t t0 = mono_ms();
    bool ok = g.gate.open(kFormat, info);
    int64_t took = mono_ms() - t0;
    t.join();
    expect(!ok, "aborted request fails the open");
    expect(took >= 100 && took < 400, "abort ends the wait, took " + std::to_string(took));
    fp::FailRecord f;
    expect(g.gate.pop(kFormat, f) && !f.timed, "abort is no timeout");
    expect(!g.gate.open(kFormat, info), "an aborted gate opens nothing");
}

void route_engine_stop_ends_the_wait()
{
    GateRig g;
    g.host.mode = TestHost::Hang;
    std::atomic<bool> quit{false};
    g.gate.bind_quit(&quit);
    std::thread t([&]() {
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        quit = true;
    });
    fa::SinkInfo info;
    int64_t t0 = mono_ms();
    bool ok = g.gate.open(kFormat, info);
    int64_t took = mono_ms() - t0;
    t.join();
    expect(!ok, "stopped engine fails the open");
    expect(took >= 100 && took < 400, "engine stop ends the wait, took " + std::to_string(took));
    fp::FailRecord f;
    expect(g.gate.pop(kFormat, f) && !f.timed, "stop is no timeout");
}

void route_refusal_fails_the_open()
{
    GateRig g;
    g.host.mode = TestHost::Refuse;
    fa::SinkInfo info;
    expect(!g.gate.open(kFormat, info), "refused request fails the open");
    fp::FailRecord f;
    expect(g.gate.pop(kFormat, f) && !f.timed && !f.sink && !g.gate.open_refused(), "refusal recorded as the gate's own");
    expect(!g.gate.pop(kFormat, f), "one record per failed open");
}

void system_route_asks_nothing()
{
    GateRig g;
    g.gate.set_route(fp::Route::System);
    g.sink.set_copy_ramp(false);
    fa::SinkInfo info;
    expect(g.gate.open(kFormat, info), "system route opens");
    expect(g.router.asks() == 0 && g.host.asked == 0, "system route asks fp-route nothing");
    g.gate.close();
}

void bit_perfect_shows_only_on_the_answered_device_and_format()
{
    const fa::PcmFormat f96{96000, 2, 4, 24, 0};
    GateRig g;
    g.host.answer(packed(7, 96000));
    g.stream->dev = 7;
    fa::SinkInfo info;
    expect(g.gate.open(f96, info) && g.sink.encoding() == fp::Enc::I24Packed && g.gate.bit_perfect(),
           "device 7 at the answered format opens I24Packed and shows bit perfect");
    g.gate.close();
    expect(g.gate.open(f96, info) && g.host.asked == 1 && g.gate.bit_perfect(), "two opens of one format, one upcall");
    g.gate.close();
    g.stream->dev = 3;
    expect(g.gate.open(f96, info) && g.sink.encoding() == fp::Enc::I24Packed && !g.gate.bit_perfect(),
           "on device 3 it shows the system route");
    g.gate.close();
    expect(g.gate.open(f96, info) && g.host.asked == 2, "after a miss the next open of that format asks again");
    g.gate.close();

    const fa::PcmFormat f48{48000, 2, 4, 24, 0};
    GateRig h;
    h.host.answer(packed(7, 96000));
    h.stream->dev = 7;
    expect(h.gate.open(f48, info) && h.sink.out_rate() == 48000 && !h.gate.bit_perfect(),
           "a read back rate of 48000 against 96000 shows the system route");
    h.gate.close();
    expect(h.gate.open(f48, info) && h.host.asked == 2, "after a rate miss the next open asks again");
    h.gate.close();
}

void an_answer_with_no_encoding_takes_the_system_rules()
{
    GateRig g;
    g.stream->max_rate = 96000;
    fa::SinkInfo info;
    const fa::PcmFormat f{192000, 2, 4, 24, 0};
    expect(g.gate.open(f, info) && g.host.asked == 1, "a mixer answer opens");
    expect(g.stream->opens > 2 && g.sink.out_rate() == 96000 && g.sink.resampled() && !g.gate.bit_perfect(),
           "a mixer answer probes the ceiling and stages above it, opens " + std::to_string(g.stream->opens.load()));
    g.gate.close();
}

void a_late_set_is_cleared_ahead_of_the_next_ask()
{
    GateRig g;
    g.host.answer(packed(1, 44100));
    g.host.ask_ms = int(fp::kRouteTimeoutMs) + 1500;
    fa::SinkInfo info;
    fp::FailRecord f;
    expect(!g.gate.open(kFormat, info) && g.gate.pop(kFormat, f) && f.timed,
           "an answer after kRouteTimeoutMs times the open out");
    g.host.ask_ms = 0;
    expect(g.gate.open(kFormat, info), "an open queued behind the late set opens");
    std::vector<std::string> calls = g.host.calls();
    expect(calls == std::vector<std::string>{"set", "clear", "set"},
           "exactly one clear after the late set, ahead of the queued ask, " + std::to_string(calls.size()) + " calls");
    expect(g.router.clears() == 1, "the dropped set queued one clear");
    g.gate.close();
}

void a_deadline_counts_from_the_job_start()
{
    GateRig g;
    g.host.answer(packed(1, 44100));
    fa::SinkInfo info;
    expect(g.gate.open(kFormat, info), "a preference held");
    g.gate.close();
    g.host.clear_ms = 1500;
    g.host.ask_ms = 1000;
    g.router.clear();
    const fa::PcmFormat f48{48000, 2, 2, 16, 0};
    int64_t t0 = mono_ms();
    bool ok = g.gate.open(f48, info);
    int64_t took = mono_ms() - t0;
    expect(ok && took >= 2400, "an ask queued behind a 1.5 s clear opens, took " + std::to_string(took));
    g.gate.close();
}

void a_stuck_host_call_fails_new_asks_at_once()
{
    GateRig g;
    g.host.mode = TestHost::Hang;
    fa::SinkInfo info;
    int64_t t0 = mono_ms();
    fp::FailRecord f;
    expect(!g.gate.open(kFormat, info) && g.gate.pop(kFormat, f) && f.timed, "an unanswered ask times out");
    expect(wait_until([&]() { return g.router.stuck(); }, fp::kHostCallMs + 1000) &&
               mono_ms() - t0 >= fp::kHostCallMs,
           "the lane reads stuck once the host call passes kHostCallMs");
    int64_t t1 = mono_ms();
    expect(!g.gate.open(kFormat, info) && g.gate.pop(kFormat, f) && f.timed,
           "a stuck lane answers a new ask with a timeout");
    expect(mono_ms() - t1 < 100 && g.host.asked == 1, "at once and with no host call");
    g.host.mode = TestHost::Grant;
    g.host.release();
    expect(wait_until([&]() { return !g.router.stuck(); }, 1000), "the late answer clears the mark");
    expect(g.gate.open(kFormat, info) && g.host.asked == 2, "the lane runs again");
    g.gate.close();
}

void an_ask_queued_behind_a_hung_clear_times_out_at_the_cap()
{
    GateRig g;
    g.host.answer(packed(1, 44100));
    fa::SinkInfo info;
    expect(g.gate.open(kFormat, info), "a preference held");
    g.gate.close();
    g.host.clear_hangs = true;
    g.router.clear();
    expect(wait_until([&]() { return g.host.cleared == 1; }, 1000), "the clear hangs in its host call");
    const fa::PcmFormat f48{48000, 2, 2, 16, 0};
    int64_t t0 = mono_ms();
    bool ok = g.gate.open(f48, info);
    int64_t took = mono_ms() - t0;
    fp::FailRecord f;
    expect(!ok && g.gate.pop(f48, f) && f.timed, "an ask that never starts times out");
    expect(took >= fp::kRouteCapMs && took < fp::kRouteCapMs + 500,
           "kRouteCapMs after the post, took " + std::to_string(took));
    expect(g.host.asked == 1, "the queued ask never reached the host");
}

void a_dropped_ask_leaves_a_queued_clear()
{
    GateRig g;
    g.host.answer(packed(1, 44100));
    fa::SinkInfo info;
    expect(g.gate.open(kFormat, info), "a preference held");
    g.gate.close();
    g.host.mode = TestHost::Hang;
    fp::RouteReq r;
    r.route = fp::Route::BitPerfect;
    r.fmt = fa::PcmFormat{48000, 2, 2, 16, 0};
    uint64_t busy = g.router.ask(r);
    expect(wait_until([&]() { return g.host.asked == 2; }, 1000), "a hanging ask runs");
    g.router.clear();
    uint64_t t = g.router.ask(r);
    g.router.drop(t);
    g.host.release();
    expect(wait_until([&]() { return g.host.calls().size() == 3; }, 2000), "the lane drains");
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    expect(g.host.calls() == std::vector<std::string>{"set", "set", "clear"} && g.host.asked == 2,
           "the dropped ask is gone and the queued clear ran");
    g.router.drop(busy);
}

void outbox_conflates_state_and_keeps_replies()
{
    fp::Outbox box;
    w::Out s1;
    s1.tag = w::Out::Stated;
    s1.state.queue_size = 1;
    box.put(s1);
    w::Out r;
    r.tag = w::Out::Replied;
    r.id = 4;
    box.put(r);
    w::Out s2 = s1;
    s2.state.queue_size = 2;
    box.put(s2);
    for (int i = 0; i < 300; i++) {
        w::Out e;
        e.tag = w::Out::Evented;
        e.event.tag = w::Event::Xruns;
        e.event.count = i;
        box.put(e);
    }
    w::Out m;
    expect(box.take(m) && m.tag == w::Out::Stated && m.state.queue_size == 2, "newer state in the older place");
    expect(box.take(m) && m.tag == w::Out::Replied && m.id == 4, "reply kept after the state");
    int events = 0;
    int64_t first = -1;
    int32_t gap = 0, later = 0;
    while (box.size()) {
        box.take(m);
        if (first < 0) {
            first = m.event.count;
            gap = m.skipped;
        } else {
            later += m.skipped;
        }
        events++;
    }
    expect(events == int(fp::kEventsKept) && first == 300 - int64_t(fp::kEventsKept), "events capped, oldest dropped");
    expect(gap == 300 - int32_t(fp::kEventsKept) && later == 0, "the oldest kept event carries the dropped count");
    box.close();
    expect(!box.take(m), "closed box ends take");
}

void volume_curve_follows_the_pb_board()
{
    expect(fp::percent_volume(0) == 0 && fp::percent_volume(1) == 114 && fp::percent_volume(42) == 196 &&
               fp::percent_volume(43) == 198 && fp::percent_volume(100) == 255,
           "pb table");
    expect(fp::volume_percent(195) == 41 && fp::volume_percent(196) == 42, "percent of a level");
    expect(fp::volume_step(195, 1, 5) == 196 && fp::volume_step(196, 1, 5) == 202 && fp::volume_step(202, -1, 5) == 196 &&
               fp::volume_step(196, -1, 5) == 186,
           "detent steps");
    expect(fp::volume_step(255, 1, 5) == 255 && fp::volume_step(0, 1, 5) == 122, "ends");
}

std::string g_fixtures;

bool copy_file(const std::string& from, const std::string& to)
{
    FILE* in = fopen(from.c_str(), "rb");
    if (!in)
        return false;
    FILE* out = fopen(to.c_str(), "wb");
    if (!out) {
        fclose(in);
        return false;
    }
    char buf[65536];
    size_t n;
    while ((n = fread(buf, 1, sizeof buf, in)) > 0)
        fwrite(buf, 1, n, out);
    fclose(in);
    return fclose(out) == 0;
}

int remove_one(const char* path, const struct stat*, int, struct FTW*)
{
    return ::remove(path);
}

struct Dirs {
    std::string root, files, cache, tree;

    Dirs()
    {
        const char* tmp = getenv("TMPDIR");
        std::string t = std::string(tmp && *tmp ? tmp : "/tmp") + "/core.XXXXXX";
        std::vector<char> name(t.begin(), t.end());
        name.push_back(0);
        root = mkdtemp(name.data()) ? name.data() : "";
        files = root + "/files";
        cache = root + "/cache";
        tree = root + "/tree";
        for (const std::string& d : {files, cache, tree, tree + "/r0", tree + "/r0/Tones"})
            mkdir(d.c_str(), 0755);
        copy_file(g_fixtures + "/m44.mp3", tree + "/r0/Tones/01 a.mp3");
        copy_file(g_fixtures + "/s48v.mp3", tree + "/r0/Tones/02 b.mp3");
    }
    ~Dirs()
    {
        if (!root.empty())
            nftw(root.c_str(), remove_one, 16, FTW_DEPTH | FTW_PHYS);
    }
};

struct Seen {
    std::mutex mu;
    std::condition_variable cv;
    std::vector<w::Event> events;
    std::map<int64_t, w::Reply> replies;
    std::thread th;
    std::atomic<int64_t> hold_until{0};
    std::atomic<int32_t> skipped{0};

    void run(fp::Core& core)
    {
        th = std::thread([this, &core]() {
            w::Out m;
            for (;;) {
                while (mono_ms() < hold_until.load())
                    std::this_thread::sleep_for(std::chrono::milliseconds(5));
                if (!core.take(m))
                    break;
                std::lock_guard<std::mutex> l(mu);
                if (m.tag == w::Out::Evented) {
                    events.push_back(m.event);
                    skipped = std::max(skipped.load(), m.skipped);
                }
                if (m.tag == w::Out::Replied)
                    replies[m.id] = m.reply;
                cv.notify_all();
            }
        });
    }
    void join()
    {
        if (th.joinable())
            th.join();
    }
    size_t count(w::Event::Tag t)
    {
        std::lock_guard<std::mutex> l(mu);
        return size_t(std::count_if(events.begin(), events.end(), [t](const w::Event& e) { return e.tag == t; }));
    }
    bool saw(w::Event::Tag t)
    {
        std::lock_guard<std::mutex> l(mu);
        return std::any_of(events.begin(), events.end(), [t](const w::Event& e) { return e.tag == t; });
    }
    bool reply(int64_t id, w::Reply& out, int64_t ms)
    {
        std::unique_lock<std::mutex> l(mu);
        bool got = cv.wait_for(l, std::chrono::milliseconds(ms), [&]() { return replies.count(id) > 0; });
        if (got)
            out = replies[id];
        return got;
    }
};

class TestDac : public fp::DacHost {
public:
    std::mutex mu;
    std::vector<uint8_t> desc;
    std::string name = "/dev/bus/usb/001/004";
    fp::Dac dac{0x0001, 0x0002, ""};
    std::string probe_why, hold_why, reattach_name;
    std::vector<std::string> hold_script;
    std::atomic<int> hold_ms{0}, release_ms{0}, probe_ms{0};
    std::atomic<int> probes{0}, holds{0}, releases{0}, closes{0}, reattaches{0};
    std::atomic<int32_t> out_id{-1};
    std::atomic<int64_t> released_at{0};
    std::vector<std::string> order;
    int fd = -1;

    TestDac() { fd = ::open("/dev/null", O_RDONLY | O_CLOEXEC); }
    ~TestDac() override
    {
        if (fd >= 0)
            ::close(fd);
    }
    void note(const char* what)
    {
        std::lock_guard<std::mutex> l(mu);
        order.push_back(what);
    }
    std::vector<std::string> calls()
    {
        std::lock_guard<std::mutex> l(mu);
        return order;
    }
    void probe(fp::DacProbe& out) override
    {
        probes++;
        note("probe");
        int ms = probe_ms;
        if (ms)
            std::this_thread::sleep_for(std::chrono::milliseconds(ms));
        std::lock_guard<std::mutex> l(mu);
        out.why = probe_why;
        out.name = name;
        out.dac = dac;
        out.desc = desc;
    }
    void hold(fp::DacGrant& out, const std::vector<std::string>&) override
    {
        int n = holds++;
        note("hold");
        int ms = hold_ms;
        if (ms)
            std::this_thread::sleep_for(std::chrono::milliseconds(ms));
        std::lock_guard<std::mutex> l(mu);
        out.why = hold_script.empty() ? hold_why : hold_script[std::min(size_t(n), hold_script.size() - 1)];
        out.name = name;
        out.dac = dac;
        out.fd = fd;
        out.desc = desc;
        out.ifaces = {0, 1};
    }
    int32_t release(const std::string&) override
    {
        int ms = release_ms;
        if (ms)
            std::this_thread::sleep_for(std::chrono::milliseconds(ms));
        released_at = mono_ms();
        releases++;
        note("release");
        return out_id;
    }
    void closed(const std::string&) override
    {
        closes++;
        note("closed");
    }
    void leaked(const std::string&) override { note("leaked"); }
    std::string reattach() override
    {
        reattaches++;
        note("reattach");
        std::lock_guard<std::mutex> l(mu);
        return reattach_name;
    }
};

struct CoreRig {
    Dirs& dirs;
    TestHost host;
    EqGate fits, scans;
    RealStream* stream = nullptr;
    std::unique_ptr<fp::Core> core;
    Seen seen;
    int64_t next = 1;
    std::shared_ptr<fp::SimBus> bus = std::make_shared<fp::SimBus>();
    std::function<void(const fa::EngineEvent&)> hook;
    std::function<void()> before;

    explicit CoreRig(Dirs& d, const fd::TreeFs* fs = nullptr, fp::RootTable* roots = nullptr, TestDac* dac = nullptr,
                     std::string boot = {}, const fp::Remover* remover = nullptr, int64_t lease = 60000,
                     uint8_t offers = fp::kOffersAll)
        : dirs(d)
    {
        fp::CoreConfig c;
        c.files = dirs.files;
        c.cache = dirs.cache;
        c.tree = dirs.tree;
        c.boot = std::move(boot);
        c.fs = fs;
        c.remover = remover;
        c.roots = roots;
        c.lease_ms = lease;
        c.offers = offers;
        c.stream = [this]() {
            auto s = std::make_unique<RealStream>();
            stream = s.get();
            return std::unique_ptr<fp::OutStream>(std::move(s));
        };
        c.clock = boot_ns;
        c.host = &host;
        c.on_event = [this](const fa::EngineEvent& ev) {
            if (hook)
                hook(ev);
        };
        c.before_cmds = [this]() {
            if (before)
                before();
        };
        c.eq_fit = [this](const std::string& text, const std::atomic<bool>* cancel) {
            fits.pass(cancel);
            return fp::eq_import(text, cancel);
        };
        c.eq_scan = [this](const fa::EqProfile& set, bool two, fa::EqPeaks& out) {
            scans.pass();
            fa::eq_scan_peaks(set, two, out);
        };
        if (dac) {
            c.usb.host = dac;
            c.usb.wrap = [this](int) { return std::unique_ptr<fp::UsbIo>(new fp::SimUsb(bus)); };
        }
        core = std::make_unique<fp::Core>(std::move(c));
        host.stream = stream;
    }
    ~CoreRig()
    {
        fits.open();
        scans.open();
        host.release();
        if (stream)
            stream->let_go();
        core->stop();
        seen.join();
    }
    bool start()
    {
        if (!core->start())
            return false;
        seen.run(*core);
        return true;
    }
    w::Reply call(w::Call c)
    {
        int64_t id = next++;
        core->post(id, std::move(c));
        w::Reply r;
        if (!seen.reply(id, r, 5000))
            fail("no reply to call " + std::to_string(id));
        return r;
    }
    int64_t generation() { return core->items()[0].value; }
    bool scan(int32_t songs = 2)
    {
        w::Call c;
        c.tag = w::Call::AddRoot;
        c.uri = "content://tree/primary%3AMusic%2FTones";
        return call(c).tag == w::Reply::Done && loaded(songs);
    }
    bool loaded(int32_t songs)
    {
        return wait_until(
            [this, songs]() {
                w::Query q;
                q.tag = w::Query::Rows;
                q.listing.tag = w::Listing::Songs;
                q.count = 10;
                w::Answer a;
                return core->query(uint32_t(generation()), q, a) && a.page.on && a.page.v.total == songs;
            },
            10000);
    }
    void repeat_all()
    {
        w::Call c;
        c.tag = w::Call::SetRepeat;
        c.mode = w::Repeat::All;
        call(c);
    }
    bool play(w::Output route = w::Output::System)
    {
        if (route != w::Output::System) {
            w::Call u;
            u.tag = w::Call::Update;
            u.sound.output = route;
            call(u);
        }
        w::Call c;
        c.tag = w::Call::PlayListing;
        c.listing.tag = w::Listing::Songs;
        c.generation = generation();
        return call(c).tag == w::Reply::Done;
    }
    bool playing(int64_t ms)
    {
        return wait_until(
            [this]() {
                w::State s = core->state();
                return s.playing && s.input.on && s.anchor.running;
            },
            ms);
    }
};

void plays_a_scanned_track_and_pauses()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start(), "core starts");
    expect(r.scan(), "two songs scanned");
    w::Query q;
    q.tag = w::Query::Info;
    w::Query rows;
    rows.tag = w::Query::Rows;
    rows.listing.tag = w::Listing::Songs;
    rows.count = 10;
    w::Answer a;
    expect(r.core->query(uint32_t(r.generation()), rows, a) && a.page.v.rows.size() == 2, "song rows");
    q.id = a.page.on && !a.page.v.rows.empty() ? a.page.v.rows[0].id : 0;
    w::Answer info;
    expect(r.core->query(uint32_t(r.generation()), q, info) && info.info.on && !info.info.v.lines.empty(),
           "track info lines");
    expect(info.info.on && info.info.v.path.find("Tones/01 a.mp3") != std::string::npos, "track info path " +
                                                                                            info.info.v.path);
    expect(r.play(), "play answers");
    expect(r.playing(5000), "playing");
    w::State s = r.core->state();
    expect(s.queue_size == 2 && s.index == 0 && s.track.on && s.track.v == q.id, "queue of the songs");
    expect(s.input.on && s.input.v.rate == 44100 && s.input.v.channels == 1, "mono input");
    expect(s.output.on && s.output.v.channels == 2, "mono lifted to two channels");
    expect(wait_until(
               [&r]() {
                   return r.seen.saw(w::Event::Started) && r.seen.saw(w::Event::QueueChanged) &&
                          r.seen.saw(w::Event::FormatChanged);
               },
               5000),
           "started, queue and format events");
    w::Call p;
    p.tag = w::Call::Pause;
    r.call(p);
    s = r.core->state();
    expect(!s.playing && !s.anchor.running, "paused with the anchor frozen");
    w::Query qr;
    qr.tag = w::Query::Rows;
    qr.listing.tag = w::Listing::Queue;
    qr.count = 10;
    w::Answer qa;
    expect(r.core->query(uint32_t(r.generation()), qr, qa) && qa.page.on && qa.page.v.rows.size() == 2 &&
               qa.page.v.revision == s.queue_revision,
           "queue rows at the queue revision");
    w::Call m;
    m.tag = w::Call::Move;
    m.from = 0;
    m.to = 1;
    m.revision = s.queue_revision + 5;
    expect(r.call(m).tag == w::Reply::Stale, "a move at an old revision is stale");
    r.core->refuse(900, "call bytes");
    w::Reply bad;
    expect(r.seen.reply(900, bad, 2000) && bad.tag == w::Reply::Failed && bad.fault == w::Fault::Argument &&
               bad.message == "call bytes",
           "call bytes that do not decode answer failed");
}

void stop_ends_a_blocked_write()
{
    for (bool frozen : {false, true}) {
        const std::string tag = frozen ? "frozen server: " : "stuck stream: ";
        Dirs d;
        CoreRig r(d);
        expect(r.start() && r.scan() && r.play(), tag + "plays");
        expect(r.playing(5000), tag + "playing before the stall");
        if (frozen)
            r.stream->frozen = true;
        else
            r.stream->stuck = true;
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        int64_t t0 = mono_ms();
        r.core->stop();
        int64_t took = mono_ms() - t0;
        expect(took < 1000, tag + "stop ends a blocked write, took " + std::to_string(took));
        r.stream->frozen = false;
    }
}

void lost_output_pauses_and_a_tagged_reroute_resumes()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), "scans");
    r.repeat_all();
    expect(r.play(), "plays");
    expect(r.playing(5000), "playing before the loss");
    r.core->added_output();
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    int opens = r.stream->opens;
    r.stream->lose = true;
    expect(wait_until([&]() { return r.stream->opens > opens; }, 3000), "a rerouted stream opens again");
    expect(r.playing(3000), "still playing after the reroute");
    expect(!r.seen.saw(w::Event::OutputLost), "no output lost inside the tag");
    std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 200));
    r.stream->lose = true;
    expect(wait_until([&]() { return r.seen.saw(w::Event::OutputLost); }, 3000), "output lost outside the tag");
    w::State s = r.core->state();
    expect(!s.playing && !s.anchor.running, "lost output pauses with the position frozen");
}

void bit_perfect_asks_fp_route_and_a_timeout_pauses()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan() && r.play(w::Output::BitPerfect), "plays on bit perfect");
    expect(r.playing(5000), "playing on bit perfect");
    expect(r.host.asked >= 1, "bit perfect asked fp-route");
    expect(r.core->state().route == w::Output::System, "bit perfect reports the system route, the mixer still runs");
    r.host.mode = TestHost::Hang;
    w::Call n;
    n.tag = w::Call::Next;
    r.call(n);
    w::State before = r.core->state();
    expect(before.index == 1, "next track");
    expect(wait_until([&]() { return r.seen.saw(w::Event::RouteTimeout); }, fp::kRouteTimeoutMs + 3000),
           "route timeout event");
    expect(!r.core->state().playing, "a route timeout pauses");
}

void a_matched_bit_perfect_open_shows_on_the_state_and_a_refusal_pauses()
{
    {
        Dirs d;
        CoreRig r(d);
        r.host.answer(packed(1, 44100));
        r.host.echo = true;
        expect(r.start() && r.scan() && r.play(w::Output::BitPerfect), "plays on bit perfect");
        expect(r.playing(5000), "playing on the held preference");
        expect(wait_until([&]() { return r.core->state().route == w::Output::BitPerfect; }, 2000),
               "an open on the answered device and format shows bit perfect");
        r.host.mode = TestHost::Refuse;
        w::Call n;
        n.tag = w::Call::Next;
        r.call(n);
        expect(wait_until([&]() { return r.seen.saw(w::Event::OutputLost); }, 3000), "a refused reopen is a lost output");
        expect(wait_until([&]() { return r.core->state().route == w::Output::System; }, 1000),
               "after the refusal the state shows the system route");
        auto last_shown = [&]() {
            std::lock_guard<std::mutex> l(r.seen.mu);
            auto last = std::find_if(r.seen.events.rbegin(), r.seen.events.rend(),
                                     [](const w::Event& e) { return e.tag == w::Event::RouteChanged; });
            return last != r.seen.events.rend() && last->route == w::Output::System;
        };
        expect(wait_until(last_shown, 1000), "the last route change names the system route");
    }
    Dirs d;
    CoreRig r(d);
    r.host.mode = TestHost::Refuse;
    expect(r.start() && r.scan() && r.play(w::Output::BitPerfect), "play answers on a refused route");
    expect(wait_until([&]() { return r.seen.saw(w::Event::OutputLost); }, 3000), "a refusal is a lost output");
    expect(!r.core->state().playing && r.core->state().route == w::Output::System, "paused, shown on the system route");
}

void a_play_after_a_lost_output_plays()
{
    const std::string tag = "play after loss: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), tag + "scans");
    std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 200));
    r.repeat_all();
    expect(r.play() && r.playing(5000), tag + "playing on the system route");
    r.stream->lose = true;
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 3000),
           tag + "a loss outside the tag is a lost output");
    expect(!r.core->state().playing, tag + "premise: the loss paused");
    expect(r.play(), tag + "a new play answers");
    expect(r.playing(5000), tag + "playing again");
}

void a_stalled_system_stream_says_no_audio_output_until_a_frame_is_heard()
{
    for (bool legacy : {false, true}) {
        const std::string tag = legacy ? "stalled legacy stream: " : "stalled stream: ";
        Dirs d;
        CoreRig r(d);
        r.stream->legacy = legacy;
        expect(r.start() && r.scan(), tag + "scans");
        std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 200));
        r.repeat_all();
        expect(r.play() && r.playing(5000), tag + "playing on the system route");
        expect(!r.core->state().no_output, tag + "premise: no words while playing");
        r.stream->stuck = true;
        expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 4000),
               tag + "a stall is a lost output");
        expect(r.core->state().no_output, tag + "a stalled stream says no audio output");
        r.stream->stuck = false;
        expect(r.play() && r.playing(5000), tag + "playing again");
        expect(wait_until([&]() { return !r.core->state().no_output; }, 3000), tag + "a heard frame clears the words");
    }
}

void a_frozen_audio_server_pauses_with_no_audio_output_while_frozen()
{
    const std::string tag = "frozen server: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), tag + "scans");
    std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 200));
    r.repeat_all();
    expect(r.play() && r.playing(5000), tag + "playing on the system route");
    r.stream->frozen = true;
    bool lost = wait_until(
        [&]() {
            w::State s = r.core->state();
            return r.seen.count(w::Event::OutputLost) == 1 && !s.playing && s.no_output;
        },
        4000);
    expect(lost, tag + "a lost output, paused, with no audio output within 4 s while frozen");
    expect(r.stream->touched == 0,
           tag + "no stream call while a job holds the stream, " + std::to_string(r.stream->touched.load()));
    r.stream->frozen = false;
    expect(r.play() && r.playing(5000), tag + "thawed, a play plays");
    expect(wait_until([&]() { return !r.core->state().no_output; }, 3000), tag + "a heard frame clears the words");
}

void a_play_into_a_frozen_server_says_no_audio_output()
{
    const std::string tag = "play into a frozen server: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), tag + "scans");
    std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 200));
    r.repeat_all();
    expect(r.play() && r.playing(5000), tag + "playing on the system route");
    w::Call pause;
    pause.tag = w::Call::Pause;
    r.call(pause);
    expect(wait_until([&]() { return !r.stream->is_open(); }, 3000), tag + "premise: paused with the stream closed");
    int opens = r.stream->opens;
    int closes = r.stream->closes;
    r.stream->frozen = true;
    w::Call resume;
    resume.tag = w::Call::Resume;
    r.call(resume);
    bool timed = wait_until(
        [&]() {
            w::State s = r.core->state();
            return r.seen.count(w::Event::RouteTimeout) == 1 && !s.playing && s.no_output;
        },
        6000);
    expect(timed, tag + "a route timeout, paused, with no audio output within 6 s");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.seen.count(w::Event::RouteTimeout) == 1 && r.stream->opens == opens + 1,
           tag + "one route timeout, the engine's retries refused at once, " +
               std::to_string(r.stream->opens.load() - opens) + " opens");
    r.stream->frozen = false;
    expect(wait_until([&]() { return r.stream->closes > closes; }, 2000), tag + "thawed, the late open is closed");
    std::this_thread::sleep_for(std::chrono::milliseconds(200));
    expect(r.stream->opens == opens + 1,
           tag + "the stub counted that one open, " + std::to_string(r.stream->opens.load() - opens));
    r.call(resume);
    expect(r.playing(5000) && r.stream->opens == opens + 2, tag + "the next play's open plays");
    expect(wait_until([&]() { return !r.core->state().no_output; }, 3000), tag + "a heard frame clears the words");
}

void a_system_disconnect_pauses_without_no_audio_output()
{
    for (bool refuses : {false, true}) {
        const std::string tag = refuses ? "refused disconnect: " : "disconnect: ";
        Dirs d;
        CoreRig r(d);
        expect(r.start() && r.scan(), tag + "scans");
        std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 200));
        r.repeat_all();
        expect(r.play() && r.playing(5000), tag + "playing on the system route");
        r.stream->lose_refuses = refuses;
        r.stream->lose = true;
        expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 3000),
               tag + "a disconnect is a lost output");
        w::State s = r.core->state();
        expect(!s.playing && !s.no_output, tag + "paused, with no audio output words");
    }
}

void a_toggle_after_a_lost_output_plays()
{
    const std::string tag = "toggle after loss: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), tag + "scans");
    std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 200));
    r.repeat_all();
    expect(r.play() && r.playing(5000), tag + "playing on the system route");
    r.stream->lose = true;
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 3000),
           tag + "a loss outside the tag is a lost output");
    expect(!r.core->state().playing, tag + "premise: the loss paused");
    w::Call toggle;
    toggle.tag = w::Call::Toggle;
    expect(r.call(toggle).tag == w::Reply::Done, tag + "the toggle answers");
    expect(r.playing(5000), tag + "playing again");
}

void only_routing_jobs_tag()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), "scans");
    std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 200));
    r.repeat_all();
    expect(r.play() && r.playing(5000), "playing on the system route");
    int cleared = r.host.cleared;
    r.core->router().clear();
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    expect(r.host.cleared == cleared, "a clear with no preference held makes no host call");
    r.stream->lose = true;
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 3000),
           "a loss after that clear is a lost output, no tag");
    w::Call resume;
    resume.tag = w::Call::Resume;
    r.call(resume);
    expect(r.playing(5000), "playing again");
    std::atomic<bool> ran{false};
    r.core->router().dac([&ran]() {
        std::this_thread::sleep_for(std::chrono::milliseconds(3000));
        ran = true;
    });
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    r.stream->lose = true;
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 2; }, 2500) && !ran,
           "a real loss during a usb lane job pauses with a lost output");
    expect(!r.core->state().playing, "paused");
    expect(wait_until([&]() { return ran.load(); }, 4000), "the usb lane job ends");
}

void a_pause_clears_before_the_resume_asks()
{
    Dirs d;
    CoreRig r(d);
    r.host.answer(packed(1, 44100));
    r.host.echo = true;
    expect(r.start(), "core starts");
    expect(r.core->router().clears() == 1 &&
               wait_until([&]() { return r.host.calls() == std::vector<std::string>{"clear"}; }, 1000),
           "the start clear calls the host with nothing held");
    expect(r.scan(), "scans");
    w::Call u;
    u.tag = w::Call::Update;
    u.sound.output = w::Output::BitPerfect;
    r.call(u);
    w::Call one;
    one.tag = w::Call::SetRepeat;
    one.mode = w::Repeat::One;
    r.call(one);
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Songs;
    q.count = 10;
    w::Answer a;
    expect(r.core->query(uint32_t(r.generation()), q, a) && a.page.on && !a.page.v.rows.empty(), "song rows");
    if (!a.page.on || a.page.v.rows.empty())
        return;
    w::Call play;
    play.tag = w::Call::Play;
    play.ids = {a.page.v.rows[0].id};
    expect(r.call(play).tag == w::Reply::Done && r.playing(5000), "one song playing on bit perfect");
    expect(wait_until([&]() { return r.host.calls().size() == 2; }, 2000) && r.host.calls()[1] == "set",
           "one ask set the preference");
    uint32_t clears = r.core->router().clears();
    w::Call pause;
    pause.tag = w::Call::Pause;
    w::Call resume;
    resume.tag = w::Call::Resume;
    r.core->post(1000, pause);
    r.core->post(1001, resume);
    w::Reply x;
    expect(r.seen.reply(1000, x, 5000) && r.seen.reply(1001, x, 5000) && r.playing(5000), "paused and resumed");
    expect(wait_until([&]() { return r.host.calls().size() >= 4; }, 3000), "the clear and the ask reached the host");
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    std::vector<std::string> c = r.host.calls();
    expect(c == std::vector<std::string>{"clear", "set", "clear", "set"},
           "a pause then a resume give one clear then one ask, in that order, " + std::to_string(c.size()) + " calls");
    expect(r.core->router().clears() == clears + 1, "the pause posted one clear");
    expect(r.host.cleared_open == 0, "the pause clear reached the host with the stream closed");
    expect(r.host.cleared_off_lane == 0, "every clear ran on fp-route");
    r.call(pause);
    expect(wait_until([&]() { return r.core->router().clears() == clears + 2; }, 2000), "a pause posts one clear");
    expect(wait_until([&]() { return r.host.calls().size() == 5; }, 2000) && r.host.calls()[4] == "clear" &&
               r.host.cleared_open == 0,
           "the second pause clear reached the host after the close");
    w::Call sys;
    sys.tag = w::Call::Update;
    sys.sound.output = w::Output::System;
    r.call(sys);
    expect(r.core->router().clears() == clears + 3, "leaving bit perfect posts one clear");
    r.core->clear_preference();
    expect(r.core->router().clears() == clears + 4, "a clear from the player process posts one clear");
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    expect(r.core->router().clears() == clears + 4 && r.host.cleared_off_lane == 0, "no other clear, all on fp-route");
}

void restores_paused_after_a_death()
{
    Dirs d;
    int pipefd[2];
    if (pipe(pipefd) != 0) {
        fail("pipe");
        return;
    }
    pid_t pid = fork();
    if (pid == 0) {
        close(pipefd[0]);
        CoreRig r(d);
        bool ok = r.start() && r.scan() && r.play() && r.playing(5000);
        std::this_thread::sleep_for(std::chrono::milliseconds(300));
        w::Call p;
        p.tag = w::Call::Pause;
        r.call(p);
        w::State s = r.core->state();
        std::string state = d.files + "/state.json";
        ok = ok && wait_until(
                       [&]() {
                           std::vector<uint8_t> b;
                           return fd::read_file(state, b, 4096) &&
                                  std::string(b.begin(), b.end()).find("\"paused\"") != std::string::npos &&
                                  access((d.files + "/queue.ids").c_str(), F_OK) == 0;
                       },
                       3000);
        w::Query qr;
        qr.tag = w::Query::Rows;
        qr.listing.tag = w::Listing::Queue;
        qr.count = 10;
        w::Answer qa;
        ok = ok && r.core->query(uint32_t(r.generation()), qr, qa) && qa.page.on && qa.page.v.rows.size() == 2;
        int64_t out[5] = {ok ? 1 : 0, s.anchor.frame, s.track.v, ok ? qa.page.v.rows[0].id : 0,
                          ok ? qa.page.v.rows[1].id : 0};
        ssize_t n = write(pipefd[1], out, sizeof out);
        (void)n;
        raise(SIGKILL);
        _exit(1);
    }
    close(pipefd[1]);
    int64_t got[5] = {0, 0, 0, 0, 0};
    ssize_t n = read(pipefd[0], got, sizeof got);
    close(pipefd[0]);
    int status = 0;
    waitpid(pid, &status, 0);
    expect(n == sizeof got && got[0] == 1, "the first core played, paused and saved");
    expect(WIFSIGNALED(status) && WTERMSIG(status) == SIGKILL, "the first core died");
    std::vector<uint8_t> b;
    fd::read_file(d.files + "/state.json", b, 4096);
    std::string text(b.begin(), b.end());
    size_t at = text.find("\"position\":");
    int64_t saved = at == std::string::npos ? -1 : std::stoll(text.substr(at + 11));
    CoreRig r(d);
    expect(r.start(), "the second core starts");
    w::State s = r.core->state();
    expect(s.queue_size == 2 && s.track.on && s.track.v == got[2], "the queue and track come back");
    expect(!s.playing && s.anchor.frame == saved && saved > 0, "restored paused at the saved position");
    expect(std::abs(saved - got[1]) < 44100 / 2, "the saved position is where the first core paused");
    w::Query qr;
    qr.tag = w::Query::Rows;
    qr.listing.tag = w::Listing::Queue;
    qr.count = 10;
    w::Answer qa;
    expect(r.core->query(uint32_t(r.generation()), qr, qa) && qa.page.on && qa.page.v.rows.size() == 2 &&
               qa.page.v.rows[0].id == got[3] && qa.page.v.rows[1].id == got[4] && got[3] != got[4] &&
               qa.page.v.revision == s.queue_revision,
           "the queue page holds the saved tracks at the restored revision");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(!r.core->state().playing && !r.seen.saw(w::Event::Started), "never resumes by itself");
}

bool root_shown(CoreRig& r, bool available)
{
    std::vector<w::Item> it = r.core->items();
    return it.size() > 1 && it[1].roots.size() == 1 && it[1].roots[0].available == available;
}

int32_t song_total(CoreRig& r)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Songs;
    q.count = 10;
    w::Answer a;
    return r.core->query(uint32_t(r.generation()), q, a) && a.page.on ? a.page.v.total : -1;
}

void an_eject_pauses_keeps_the_index_and_a_mount_rescans()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan() && r.play(), "plays");
    expect(r.playing(5000), "playing before the eject");
    std::string out = d.tree + "/r0.out";
    expect(rename((d.tree + "/r0").c_str(), out.c_str()) == 0, "the root goes away");
    r.core->ejected({0});
    expect(wait_until([&r]() { return !r.core->state().playing && root_shown(r, false); }, 2000),
           "paused and the root shown unavailable");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    w::State s = r.core->state();
    expect(!s.playing && s.queue_size == 2 && song_total(r) == 2, "still paused, the queue and the index kept");
    size_t failed_seen = r.seen.count(w::Event::Failed);
    w::Call resume;
    resume.tag = w::Call::Resume;
    r.call(resume);
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(!r.core->state().playing && r.seen.count(w::Event::Failed) == failed_seen,
           "a resume while the root is out stays paused and fails nothing");
    expect(rename(out.c_str(), (d.tree + "/r0").c_str()) == 0, "the root comes back");
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/03 c.mp3");
    r.core->mounted({0});
    expect(wait_until([&r]() { return root_shown(r, true) && song_total(r) == 3; }, 10000),
           "the root shown available and the mount rescanned");
    expect(!r.core->state().playing, "a mount resumes nothing");
    w::Call c;
    c.tag = w::Call::Resume;
    r.call(c);
    expect(r.playing(5000), "a resume plays again after the mount");
}

void an_eject_of_another_root_leaves_playback_on()
{
    Dirs d;
    mkdir((d.tree + "/r1").c_str(), 0755);
    mkdir((d.tree + "/r1/More").c_str(), 0755);
    copy_file(g_fixtures + "/m22.mp3", d.tree + "/r1/More/03 c.mp3");
    CoreRig r(d);
    expect(r.start() && r.scan(), "two songs scanned on r0");
    w::Call add;
    add.tag = w::Call::AddRoot;
    add.uri = "content://tree/primary%3AMusic%2FMore";
    expect(r.call(add).tag == w::Reply::Done && wait_until([&r]() { return song_total(r) == 3; }, 10000),
           "a third song scanned on r1");
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Songs;
    q.count = 10;
    w::Answer a;
    w::Call play;
    play.tag = w::Call::Play;
    if (r.core->query(uint32_t(r.generation()), q, a) && a.page.on)
        for (const w::Row& row : a.page.v.rows) {
            w::Query info;
            info.tag = w::Query::Info;
            info.id = row.id;
            w::Answer ia;
            if (r.core->query(uint32_t(r.generation()), info, ia) && ia.info.on &&
                ia.info.v.path.find("03 c.mp3") == std::string::npos)
                play.ids.push_back(row.id);
        }
    expect(play.ids.size() == 2, "the two r0 songs");
    r.repeat_all();
    expect(r.call(play).tag == w::Reply::Done && r.playing(5000), "playing r0's songs");
    std::string out = d.tree + "/r1.out";
    expect(rename((d.tree + "/r1").c_str(), out.c_str()) == 0, "r1 goes away");
    r.core->ejected({1});
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(r.core->state().playing, "an eject of a root with no queued row plays on");
}

class SlowFs : public fp::RootFs {
public:
    SlowFs(std::string tree, const fp::RootTable& roots, const std::string& gone = "r0")
        : fp::RootFs(tree, roots), tree_(std::move(tree)), gone_(tree_ + "/" + gone)
    {
    }
    fd::TreeRes root(const std::string& path) const override
    {
        if (path == tree_)
            probe();
        return out_.load() && under(path, gone_) ? fd::TreeRes{fd::TreeErr::Keep, ENOMEDIUM} : fp::RootFs::root(path);
    }
    fd::TreeRes list(const std::string& dir, std::vector<fd::TreeEnt>& out) const override
    {
        if (dir == tree_)
            walks_++;
        if (gate_.load() && under(dir, tree_ + "/r0")) {
            std::unique_lock<std::mutex> l(mu_);
            waiting_ = true;
            cv_.notify_all();
            cv_.wait(l, [this]() { return !gate_.load(); });
        }
        if (out_.load() && under(dir, gone_)) {
            out.clear();
            std::lock_guard<std::mutex> l(mu_);
            if (hold_at_out_) {
                hold_at_out_ = false;
                held_ = probes_ + 1;
            }
            return fd::TreeRes{fd::TreeErr::Keep, ENOMEDIUM};
        }
        return fp::RootFs::list(dir, out);
    }
    void close_gate()
    {
        std::lock_guard<std::mutex> l(mu_);
        waiting_ = false;
        gate_ = true;
    }
    bool wait_blocked(int64_t ms)
    {
        std::unique_lock<std::mutex> l(mu_);
        return cv_.wait_for(l, std::chrono::milliseconds(ms), [this]() { return waiting_; });
    }
    void eject_and_open()
    {
        out_ = true;
        open_gate();
    }
    void open_gate()
    {
        std::lock_guard<std::mutex> l(mu_);
        gate_ = false;
        cv_.notify_all();
    }
    void go_out() { out_ = true; }
    void back() { out_ = false; }
    int walks() const { return walks_.load(); }
    int probes() const
    {
        std::lock_guard<std::mutex> l(mu_);
        return probes_;
    }
    void hold_probe(int k)
    {
        std::lock_guard<std::mutex> l(mu_);
        held_ = k;
    }
    void hold_next_probe()
    {
        std::lock_guard<std::mutex> l(mu_);
        held_ = probes_ + 1;
    }
    void hold_probe_at_out()
    {
        std::lock_guard<std::mutex> l(mu_);
        hold_at_out_ = true;
    }
    bool wait_probe(int64_t ms)
    {
        std::unique_lock<std::mutex> l(mu_);
        return cv_.wait_for(l, std::chrono::milliseconds(ms), [this]() { return held_ && parked_ == held_; });
    }
    void let_probe(int next = 0)
    {
        std::lock_guard<std::mutex> l(mu_);
        held_ = next;
        hold_at_out_ = false;
        cv_.notify_all();
    }

private:
    static bool under(const std::string& p, const std::string& at)
    {
        return p == at || p.compare(0, at.size() + 1, at + "/") == 0;
    }
    void probe() const
    {
        std::unique_lock<std::mutex> l(mu_);
        int k = ++probes_;
        if (k != held_)
            return;
        parked_ = k;
        cv_.notify_all();
        cv_.wait(l, [this, k]() { return held_ != k; });
    }
    std::string tree_, gone_;
    mutable std::mutex mu_;
    mutable std::condition_variable cv_;
    mutable bool waiting_ = false, hold_at_out_ = false;
    mutable int probes_ = 0, held_ = 0, parked_ = 0;
    std::atomic<bool> gate_{false}, out_{false};
    mutable std::atomic<int> walks_{0};
};

void an_eject_during_a_scan_ends_done_with_the_records_kept()
{
    Dirs d;
    {
        CoreRig first(d);
        expect(first.start() && first.scan(), "two songs scanned");
    }
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    fs.close_gate();
    CoreRig r(d, &fs, &roots);
    expect(r.start(), "core starts over the slow tree");
    expect(fs.wait_blocked(10000), "the start scan is inside r0");
    int walks = fs.walks();
    r.core->ejected({0});
    w::Call pause;
    pause.tag = w::Call::Pause;
    r.call(pause);
    fs.eject_and_open();
    expect(wait_until(
               [&]() {
                   std::vector<w::Item> it = r.core->items();
                   return fs.walks() > walks && !it[2].scan.running;
               },
               10000),
           "the scan cancelled by the eject ran again");
    std::vector<w::Item> it = r.core->items();
    expect(!it[2].scan.failed && song_total(r) == 2, "the scan ended done with r0's records kept");
}

bool ready(CoreRig& r)
{
    return r.core->items()[0].ready;
}

w::Call favorite_of(int64_t id)
{
    w::Call c;
    c.tag = w::Call::ToggleFavorite;
    c.id = id;
    return c;
}

bool loading(const w::Reply& r)
{
    return r.tag == w::Reply::Failed && r.fault == w::Fault::Busy && r.message == "library loading";
}

void an_eject_during_the_start_scan_turns_ready_after_the_rerun()
{
    Dirs d;
    {
        CoreRig first(d);
        expect(first.start() && first.scan(), "two songs scanned");
    }
    expect(unlink((d.files + "/lib/library.bin").c_str()) == 0, "the index removed");
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    fs.close_gate();
    CoreRig r(d, &fs, &roots);
    expect(r.start(), "core starts over the slow tree");
    expect(fs.wait_blocked(10000), "the start scan is inside r0");
    expect(!ready(r), "not ready while the start scan runs");
    r.core->ejected({0});
    fs.eject_and_open();
    expect(wait_until([&]() { return ready(r); }, 10000), "ready after the rerun the eject asked for");
}

void a_rescan_during_the_start_scan_walks_once_more()
{
    Dirs d;
    {
        CoreRig first(d);
        expect(first.start() && first.scan(), "two songs scanned");
    }
    expect(unlink((d.files + "/lib/library.bin").c_str()) == 0, "the index removed");
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    fs.close_gate();
    CoreRig r(d, &fs, &roots);
    expect(r.start(), "core starts over the slow tree");
    expect(fs.wait_blocked(10000), "the start scan is inside r0");
    int walks = fs.walks();
    w::Call c;
    c.tag = w::Call::Rescan;
    w::Reply x = r.call(c);
    expect(x.tag == w::Reply::Id && x.value == int64_t(r.core->shelf().scans_asked()),
           "a rescan passes while loading with the number it asked");
    fs.open_gate();
    expect(wait_until(
               [&]() {
                   return fs.walks() >= walks + 1 && !r.core->shelf().scanning() && !r.core->shelf().scan_queued() &&
                          ready(r);
               },
               10000),
           "the start scan and the rescan answered, nothing queued, then ready");
    expect(fs.walks() == walks + 1 && song_total(r) == 2, "the rescan folded into one walk");
}

void library_calls_wait_for_the_library_and_transport_passes()
{
    Dirs d;
    std::vector<int64_t> saved;
    {
        CoreRig first(d);
        bool ok = first.start() && first.scan() && first.play() && first.playing(5000);
        w::Call p;
        p.tag = w::Call::Pause;
        first.call(p);
        w::Query q;
        q.tag = w::Query::Rows;
        q.listing.tag = w::Listing::Queue;
        q.count = 10;
        w::Answer a;
        if (first.core->query(uint32_t(first.generation()), q, a) && a.page.on)
            for (const w::Row& row : a.page.v.rows)
                saved.push_back(row.id);
        ok = ok && saved.size() == 2 && first.call(favorite_of(saved[0])).tag == w::Reply::Flag;
        ok = ok && wait_until(
                       [&]() {
                           std::vector<uint8_t> b;
                           return fd::read_file(d.files + "/state.json", b, 4096) &&
                                  std::string(b.begin(), b.end()).find("\"paused\"") != std::string::npos &&
                                  access((d.files + "/queue.ids").c_str(), F_OK) == 0;
                       },
                       3000);
        expect(ok, "the first core played, paused, saved and took a favorite");
    }
    if (saved.size() != 2)
        return;
    expect(unlink((d.files + "/lib/library.bin").c_str()) == 0, "the index removed");
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    fs.close_gate();
    CoreRig r(d, &fs, &roots);
    expect(r.start(), "core starts over the slow tree");
    expect(fs.wait_blocked(10000), "the start scan is inside r0");
    expect(!ready(r) && r.core->state().queue_size == 2, "not ready, the queue restored");
    w::Call play;
    play.tag = w::Call::Play;
    play.ids = saved;
    expect(loading(r.call(play)), "a play of known ids waits for the library");
    expect(loading(r.call(favorite_of(saved[0]))), "a favorite toggle waits for the library");
    w::Call create;
    create.tag = w::Call::CreatePlaylist;
    create.ids = saved;
    expect(loading(r.call(create)), "a playlist create waits for the library");
    w::Call add = create;
    add.tag = w::Call::PlaylistAdd;
    add.id = 1;
    expect(loading(r.call(add)), "a playlist add waits for the library");
    w::Call favs = create;
    favs.tag = w::Call::FavoritesAdd;
    expect(loading(r.call(favs)), "a favorites add waits for the library");
    w::Call drop;
    drop.tag = w::Call::FavoritesRemove;
    expect(loading(r.call(drop)), "a favorites remove waits for the library");
    w::Call shift;
    shift.tag = w::Call::FavoritesMove;
    shift.to = 1;
    expect(loading(r.call(shift)), "a favorites move waits for the library");
    w::Call listing;
    listing.tag = w::Call::PlayListing;
    listing.listing.tag = w::Listing::Songs;
    listing.generation = r.generation();
    expect(loading(r.call(listing)), "a listing play waits for the library");
    expect(r.core->state().queue_size == 2, "the restored queue kept");
    w::Call seek;
    seek.tag = w::Call::Seek;
    seek.pos_ms = 100;
    w::Call toggle;
    toggle.tag = w::Call::Toggle;
    expect(r.call(seek).tag == w::Reply::Done && r.call(toggle).tag == w::Reply::Done, "a seek and a toggle pass");
    w::Call pause;
    pause.tag = w::Call::Pause;
    r.call(pause);
    fs.open_gate();
    expect(wait_until([&]() { return ready(r) && song_total(r) == 2; }, 10000), "ready once the start scan took");
    w::Query fav;
    fav.tag = w::Query::Favorite;
    fav.id = saved[0];
    w::Answer a;
    expect(r.core->query(uint32_t(r.generation()), fav, a) && a.flag, "the favorite kept");
    expect(r.call(play).tag == w::Reply::Done && r.playing(5000), "after the take the play plays");
}

void a_failed_first_scan_with_no_index_turns_ready()
{
    Dirs d;
    {
        CoreRig first(d);
        expect(first.start() && first.scan(), "two songs scanned");
    }
    std::string lib = d.files + "/lib";
    expect(unlink((lib + "/library.bin").c_str()) == 0, "the index removed");
    chmod(lib.c_str(), 0555);
    {
        CoreRig r(d);
        expect(r.start(), "core starts with a library dir it cannot write");
        expect(wait_until([&]() { return ready(r); }, 5000), "ready at the failed scan's answer with no call posted");
        std::vector<w::Item> it = r.core->items();
        expect(it[0].value == 1 && it[2].scan.failed, "the failed scan published nothing");
    }
    chmod(lib.c_str(), 0755);
}

std::vector<int64_t> queue_ids(CoreRig& r)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Queue;
    q.count = 10;
    w::Answer a;
    std::vector<int64_t> out;
    if (r.core->query(uint32_t(r.generation()), q, a) && a.page.on)
        for (const w::Row& row : a.page.v.rows)
            out.push_back(row.id);
    return out;
}

void restored_rows_resolve_by_path_without_saved_ids()
{
    Dirs d;
    std::vector<int64_t> saved;
    {
        CoreRig r(d);
        bool ok = r.start() && r.scan() && r.play() && r.playing(5000);
        w::Call p;
        p.tag = w::Call::Pause;
        r.call(p);
        ok = ok && wait_until(
                       [&]() {
                           std::vector<uint8_t> b;
                           return fd::read_file(d.files + "/state.json", b, 4096) &&
                                  std::string(b.begin(), b.end()).find("\"paused\"") != std::string::npos &&
                                  access((d.files + "/queue.ids").c_str(), F_OK) == 0;
                       },
                       3000);
        saved = queue_ids(r);
        expect(ok && saved.size() == 2 && saved[0] && saved[1], "the first core played, paused and saved");
    }
    expect(unlink((d.files + "/queue.ids").c_str()) == 0, "the saved ids removed");
    CoreRig r(d);
    expect(r.start(), "the second core starts");
    expect(wait_until([&]() { return queue_ids(r) == saved; }, 10000),
           "each restored row resolves by its path in the first snapshot");
    expect(!r.core->state().playing, "still paused");
}

}

std::vector<uint8_t> file_bytes(const std::string& path)
{
    std::vector<uint8_t> b;
    FILE* f = fopen(path.c_str(), "rb");
    if (!f)
        return b;
    uint8_t buf[4096];
    size_t n;
    while ((n = fread(buf, 1, sizeof buf, f)) > 0)
        b.insert(b.end(), buf, buf + n);
    fclose(f);
    return b;
}

void le_put(std::vector<uint8_t>& b, uint64_t v, int n)
{
    for (int i = 0; i < n; i++)
        b.push_back(uint8_t(v >> (8 * i)));
}

bool write_dsf(const std::string& path)
{
    const uint32_t rate = 2822400, block = 4096, blocks = 88;
    uint64_t samples = uint64_t(blocks) * block * 8;
    uint64_t data = uint64_t(blocks) * block * 2;
    std::vector<uint8_t> b;
    b.insert(b.end(), {'D', 'S', 'D', ' '});
    le_put(b, 28, 8);
    le_put(b, 92 + data, 8);
    le_put(b, 0, 8);
    b.insert(b.end(), {'f', 'm', 't', ' '});
    le_put(b, 52, 8);
    le_put(b, 1, 4);
    le_put(b, 0, 4);
    le_put(b, 2, 4);
    le_put(b, 2, 4);
    le_put(b, rate, 4);
    le_put(b, 1, 4);
    le_put(b, samples, 8);
    le_put(b, block, 4);
    le_put(b, 0, 4);
    b.insert(b.end(), {'d', 'a', 't', 'a'});
    le_put(b, 12 + data, 8);
    b.resize(b.size() + data, 0x69);
    FILE* f = fopen(path.c_str(), "wb");
    if (!f)
        return false;
    fwrite(b.data(), 1, b.size(), f);
    return fclose(f) == 0;
}

int sound_volume(CoreRig& r)
{
    for (const w::Item& i : r.core->items())
        if (i.tag == w::Item::SoundState)
            return i.sound.volume.on ? i.sound.volume.v : -1;
    return -1;
}

w::Sound sound_item(CoreRig& r)
{
    for (const w::Item& i : r.core->items())
        if (i.tag == w::Item::SoundState)
            return i.sound;
    return {};
}

w::Output sound_output(CoreRig& r)
{
    return sound_item(r).output;
}

int32_t input_rate(CoreRig& r)
{
    w::State s = r.core->state();
    return s.playing && s.input.on ? s.input.v.rate : 0;
}

void to_output(CoreRig& r, w::Output o)
{
    w::Call u;
    u.tag = w::Call::Update;
    u.sound.output = o;
    r.call(u);
}

bool play_at(CoreRig& r, int32_t index)
{
    w::Call c;
    c.tag = w::Call::PlayListing;
    c.listing.tag = w::Listing::Songs;
    c.generation = r.generation();
    c.index = index;
    return r.call(c).tag == w::Reply::Done;
}

void pause_play(CoreRig& r)
{
    w::Call p;
    p.tag = w::Call::Pause;
    r.call(p);
}

size_t bus_seen(CoreRig& r, const std::string& what)
{
    std::vector<std::string> l = r.bus->calls_seen();
    return size_t(std::count(l.begin(), l.end(), what));
}

void dop_dac(CoreRig& r, TestDac& dac)
{
    dac.desc = fp::sim_uac2_desc(true);
    r.bus->rates = {44100, 48000, 88200, 96000, 176400, 192000, 352800};
}

void usb_with_no_dac_or_permission_is_lost()
{
    Dirs d;
    TestDac dac;
    dac.desc = file_bytes(g_fixtures + "/usb/uac2-async-fb.desc");
    dac.hold_why = fp::kNoDac;
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "usb scans");
    expect(r.play(w::Output::Usb), "usb play answers");
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 5000) && !r.core->state().playing,
           "usb with no dac attached pauses with a lost output");
    expect(r.core->usb_word() == fp::kNoDac, "the word is no dac");
    w::Call resume;
    resume.tag = w::Call::Resume;
    r.call(resume);
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 2; }, 5000), "again on resume");
    {
        std::lock_guard<std::mutex> l(dac.mu);
        dac.hold_why = fp::kNoPermission;
    }
    r.call(resume);
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 3; }, 5000) &&
               r.core->usb_word() == fp::kNoPermission,
           "without permission a lost output with no permission, not no dac");
}

void a_usb_dac_that_will_not_open_says_no_audio_output()
{
    for (const char* why : {fp::kNoDac, fp::kDacError, fp::kNoPermission}) {
        const std::string tag = std::string(why) + ": ";
        Dirs d;
        TestDac dac;
        dac.desc = file_bytes(g_fixtures + "/usb/uac2-async-fb.desc");
        dac.hold_why = why;
        CoreRig r(d, nullptr, nullptr, &dac);
        expect(r.start() && r.scan(), tag + "usb scans");
        expect(r.play(w::Output::Usb), tag + "usb play answers");
        expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 5000), tag + "a lost output");
        bool words = strcmp(why, fp::kNoPermission) != 0;
        expect(r.core->state().no_output == words,
               tag + (words ? "a dac that will not open says no audio output" : "no permission says no words"));
    }
}

void usb_probes_at_the_change_and_holds_at_the_first_play()
{
    Dirs d;
    TestDac dac;
    dac.desc = file_bytes(g_fixtures + "/usb/uac2-async-fb.desc");
    expect(!dac.desc.empty(), "the captured descriptors read");
    {
        CoreRig r(d, nullptr, nullptr, &dac);
        r.bus->clock_id = 0x29;
        expect(r.start() && r.scan(), "capture scans");
        expect(sound_volume(r) == -1, "before the first probe Android owns the volume");
        to_output(r, w::Output::Usb);
        expect(wait_until([&]() { return sound_volume(r) == fp::kNewDacLevel; }, 3000),
               "the probe sets the volume of a new dac to 195");
        expect(dac.probes == 1 && dac.holds == 0, "a probe and no claim at the change");
        expect(r.play(w::Output::Usb) && r.playing(5000), "the first play holds and plays on the dac");
        expect(dac.holds == 1, "one hold");
        std::vector<std::string> c = dac.calls();
        expect(c.size() >= 3 && c[0] == "reattach" && c[1] == "probe" && c[2] == "hold", "reattach, probe, then hold");
        expect(bus_seen(r, "set freq 44100") >= 1 && r.core->state().output.on &&
                   r.core->state().output.v.rate == 44100,
               "the clock set to the track rate and the output shows it");
        w::Call v;
        v.tag = w::Call::SetVolume;
        v.value = 120;
        r.call(v);
        expect(sound_volume(r) == 120, "the level moves on the dac");
        w::Call again;
        again.tag = w::Call::PlayListing;
        again.listing.tag = w::Listing::Songs;
        again.generation = r.generation();
        r.call(again);
        expect(r.playing(5000) && dac.holds == 1, "a second open while held makes no upcall");
    }
    CoreRig r(d, nullptr, nullptr, &dac);
    r.bus->clock_id = 0x29;
    expect(r.start(), "restarts on usb");
    expect(wait_until([&]() { return sound_volume(r) == 120; }, 3000), "a known dac keeps its level");
}

void dop_needs_a_live_unit()
{
    Dirs d;
    write_dsf(d.tree + "/r0/Tones/03 c.dsf");
    TestDac dac;
    {
        CoreRig r(d, nullptr, nullptr, &dac);
        dop_dac(r, dac);
        expect(r.start() && r.scan(3), "dsd scans");
        to_output(r, w::Output::Usb);
        expect(wait_until([&]() { return sound_volume(r) == fp::kNewDacLevel; }, 3000), "dsd probed");
        r.core->choose_dop(true);
        expect(play_at(r, 2), "dsd plays");
        expect(wait_until([&]() { return input_rate(r) == 176400; }, 8000),
               "after the unit read back at the first open the dsd64 track plays as dop");
        expect(!r.seen.saw(w::Event::OutputLost), "no lost output on the way");
        pause_play(r);
    }
    {
        TestDac dac2;
        dac2.desc = fp::sim_uac2_desc(true);
        CoreRig r(d, nullptr, nullptr, &dac2);
        r.bus->rates = {44100, 48000, 88200, 96000, 176400, 192000, 352800};
        expect(r.start() && r.loaded(3), "dop restarts");
        expect(play_at(r, 2), "dop plays at start");
        expect(wait_until([&]() { return input_rate(r) == 176400; }, 8000), "the record from sound.bin plays as dop");
        expect(bus_seen(r, "alt 1 1") == 1 && bus_seen(r, "set freq 352800") == 0,
               "one alt open, as dop, with no pcm write");
        std::vector<std::string> c = dac2.calls();
        expect(c.size() >= 3 && c[0] == "reattach" && c[1] == "probe" && c[2] == "hold",
               "a play at start queues its hold after the reattach and the probe");
        pause_play(r);
    }
    TestDac dac3;
    dac3.desc = fp::sim_uac2_desc(false);
    dac3.probe_ms = 2000;
    CoreRig r(d, nullptr, nullptr, &dac3);
    r.bus->rates = {44100, 48000, 88200, 96000, 176400, 192000, 352800};
    expect(r.start() && r.loaded(3), "changed dac restarts");
    expect(play_at(r, 2), "plays at start against a changed dac");
    expect(wait_until([&]() { return input_rate(r) == 352800; }, 8000),
           "a dac with no unit plays dsd64 as pcm even with dop on");
    expect(!r.seen.saw(w::Event::OutputLost) && bus_seen(r, "alt 1 1") == 1,
           "the open behind the probe failed quietly, the re-play is the only alt open");
}

w::Item dac_item(CoreRig& r)
{
    for (const w::Item& i : r.core->items())
        if (i.tag == w::Item::DacState)
            return i;
    return w::Item{};
}

void dop_is_chosen_through_set_dop()
{
    Dirs d;
    write_dsf(d.tree + "/r0/Tones/03 c.dsf");
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    dop_dac(r, dac);
    expect(r.start() && r.scan(3), "set dop scans");
    w::Call on;
    on.tag = w::Call::SetDop;
    on.on = true;
    w::Reply no = r.call(on);
    expect(no.tag == w::Reply::Failed && no.fault == w::Fault::Argument && no.message == "dop not offered" &&
               !dac_item(r).dop.on && !dac_item(r).held,
           "on system dop is not offered and set dop is refused");
    to_output(r, w::Output::Usb);
    expect(wait_until([&]() { return sound_volume(r) == fp::kNewDacLevel; }, 3000), "set dop probed");
    expect(r.call(on).tag == w::Reply::Failed && !dac_item(r).dop.on,
           "a dac whose unit never read back is not offered dop");
    expect(play_at(r, 0) && r.playing(5000), "a pcm track opens and reads the unit back");
    expect(wait_until(
               [&]() {
                   w::Item i = dac_item(r);
                   return i.held && i.dop.on && !i.dop.v;
               },
               3000),
           "held, with dop offered and off");
    expect(r.call(on).tag == w::Reply::Done && dac_item(r).dop.on && dac_item(r).dop.v, "set dop answers done with dop on");
    expect(play_at(r, 2), "set dop plays dsd");
    expect(wait_until([&]() { return input_rate(r) == 176400; }, 8000), "the dsd64 track plays as dop");
    pause_play(r);
}

void a_unit_below_the_level_turns_dop_off()
{
    Dirs d;
    write_dsf(d.tree + "/r0/Tones/03 c.dsf");
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    dop_dac(r, dac);
    r.bus->vol_min = -5120;
    expect(r.start() && r.scan(3), "floor dsd scans");
    to_output(r, w::Output::Usb);
    expect(wait_until([&]() { return sound_volume(r) == fp::kNewDacLevel; }, 3000), "floor probed");
    w::Call v;
    v.tag = w::Call::SetVolume;
    v.value = 230;
    r.call(v);
    r.core->choose_dop(true);
    expect(play_at(r, 2), "floor dsd plays");
    expect(wait_until([&]() { return input_rate(r) == 176400; }, 8000), "dop above the floor");
    v.value = 200;
    r.call(v);
    expect(wait_until([&]() { return input_rate(r) == 352800; }, 8000),
           "a level below the unit's floor re-plays as pcm");
    pause_play(r);
}

void an_unplug_pauses_and_detaches()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "unplug scans");
    expect(r.play(w::Output::Usb) && r.playing(5000), "unplug plays");
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->unplug_at = r.bus->virtual_time ? r.bus->now : fa::mono_ns();
    }
    r.core->usb_gone(dac.name);
    expect(wait_until([&]() { return r.seen.saw(w::Event::OutputLost); }, 3000), "an unplug is a lost output");
    w::State s = r.core->state();
    expect(!s.playing && !s.anchor.running, "paused with the anchor frozen");
    expect(s.no_output, "an unplug says no audio output");
    expect(wait_until([&]() { return sound_volume(r) == -1; }, 3000) && dac.closes == 1,
           "the dac detached and its connection closed");
}

void a_usb_dac_that_stops_completing_pauses_with_output_lost()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "usb stuck scans");
    expect(r.play(w::Output::Usb) && r.playing(5000), "usb stuck plays");
    int outs = 0;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->before_done = [&r, &outs](const fp::UsbXfer& x) {
            if (x.control || (x.endpoint & 0x80))
                return;
            std::lock_guard<std::mutex> g(r.bus->mu);
            outs++;
        };
    }
    int before = 0;
    wait_until([&]() {
        std::lock_guard<std::mutex> l(r.bus->mu);
        return outs > 1;
    }, 3000);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->stick = true;
        before = outs;
    }
    expect(before > 1, "usb stuck: premise: OUT completions before the stick, " + std::to_string(before));
    expect(wait_until([&]() { return r.seen.saw(w::Event::OutputLost); }, 5000),
           "a dac that stops completing transfers is a lost output");
    w::State s = r.core->state();
    expect(!s.playing && !s.anchor.running, "usb stuck: paused with the anchor frozen");
    expect(s.no_output, "usb stuck: no audio output");
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->stick = false;
        r.bus->before_done = nullptr;
    }
}

void a_usb_rate_refined_mid_play_pauses_without_no_audio_output()
{
    for (double ratio : {1.002, 1.02}) {
        const std::string tag = "refine " + std::to_string(ratio) + ": ";
        bool near = ratio < 1.01;
        Dirs d;
        TestDac dac;
        dac.desc = fp::sim_uac2_desc(false);
        CoreRig r(d, nullptr, nullptr, &dac);
        {
            std::lock_guard<std::mutex> l(r.bus->mu);
            r.bus->zero_readback = true;
            r.bus->ratio = ratio;
        }
        expect(r.start() && r.scan(), tag + "scans");
        if (near) {
            expect(r.play(w::Output::Usb) && r.playing(5000), tag + "plays");
            std::this_thread::sleep_for(std::chrono::milliseconds(1000));
            expect(r.core->state().playing && !r.seen.saw(w::Event::OutputLost), tag + "premise: within 1% plays on");
            continue;
        }
        expect(r.play(w::Output::Usb), tag + "play answers");
        expect(wait_until([&]() { return r.seen.saw(w::Event::OutputLost); }, 5000),
               tag + "a refined rate is a lost output");
        expect(!r.core->state().playing, tag + "paused");
        expect(std::string(r.core->usb().error()) == "rate refined away", tag + "the loss is the refine");
        expect(!r.core->state().no_output, tag + "a rate refined away says no words");
    }
}

void leaving_usb_during_a_hold_releases_after_it()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.hold_ms = 1000;
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "late scans");
    expect(r.play(w::Output::Usb), "late plays");
    expect(wait_until([&]() { return dac.holds == 1; }, 3000), "the hold runs");
    to_output(r, w::Output::System);
    expect(wait_until([&]() { return dac.releases == 1; }, 5000), "one release after the late hold");
    expect(wait_until([&]() { return r.core->slot().state() == fp::DacState::None; }, 3000), "no dac held");
    std::this_thread::sleep_for(std::chrono::milliseconds(200));
    expect(dac.releases == 1, "only one release");
}

void a_slow_hold_times_out_and_is_kept_on_usb()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.hold_ms = int(fp::kHoldWaitMs) + 500;
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "slow scans");
    expect(r.play(w::Output::Usb), "slow plays");
    expect(wait_until([&]() { return r.seen.saw(w::Event::RouteTimeout); }, int64_t(fp::kHoldWaitMs) + 3000),
           "a hold slower than its wait is a route timeout");
    expect(r.core->state().no_output, "a timed out hold says no audio output");
    expect(wait_until([&]() { return r.core->slot().held_ready(); }, 3000) && dac.releases == 0,
           "the late hold is kept while the mode is usb");
}

void a_release_taking_long_then_a_play_opens()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "long release scans");
    expect(r.play(w::Output::Usb) && r.playing(5000), "long release plays");
    pause_play(r);
    dac.release_ms = 1500;
    r.core->slot().release();
    expect(wait_until([&]() { return !r.core->slot().queued_release(); }, 2000), "the release started");
    w::Call resume;
    resume.tag = w::Call::Resume;
    r.call(resume);
    expect(r.playing(int64_t(fp::kHoldWaitMs) + 3000) && !r.seen.saw(w::Event::RouteTimeout),
           "the play after a 1.5 s release opens on a new hold");
    expect(wait_until([&]() { return dac.releases == 1 && dac.holds == 2; }, 3000), "released once, held again");
}

void the_idle_release_hands_the_dac_back()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "idle scans");
    expect(r.play(w::Output::Usb) && r.playing(5000), "idle plays");
    g_skew += (fp::kDacIdleMs + 1000) * 1000000;
    r.repeat_all();
    std::this_thread::sleep_for(std::chrono::milliseconds(200));
    expect(dac.releases == 0, "no release while playing");
    pause_play(r);
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    expect(dac.releases == 0, "no release at the pause");
    g_skew += (fp::kDacIdleMs + 1000) * 1000000;
    r.repeat_all();
    expect(wait_until([&]() { return dac.releases == 1; }, 3000), "a release 60 s after the pause");
}

void pcm_opens_after_a_hold_wait_with_dop_on()
{
    Dirs d;
    write_dsf(d.tree + "/r0/Tones/03 c.dsf");
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    dop_dac(r, dac);
    expect(r.start() && r.scan(3), "pcm after dop scans");
    to_output(r, w::Output::Usb);
    expect(wait_until([&]() { return sound_volume(r) == fp::kNewDacLevel; }, 3000), "pcm after dop probed");
    r.core->choose_dop(true);
    expect(play_at(r, 2), "dsd plays");
    expect(wait_until([&]() { return input_rate(r) == 176400; }, 8000), "dop on");
    pause_play(r);
    r.core->slot().release();
    expect(wait_until([&]() { return r.core->slot().state() == fp::DacState::None; }, 3000), "released");
    expect(play_at(r, 0), "an mp3 plays after the hold wait");
    expect(wait_until([&]() { return input_rate(r) == 44100; }, 8000) && !r.seen.saw(w::Event::OutputLost),
           "a pcm open with dop on is opened, not refused as dop changed");
}

void a_gone_of_another_dac_leaves_the_held_one()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "unrelated gone scans");
    r.repeat_all();
    expect(r.play(w::Output::Usb) && r.playing(5000), "the dac plays");
    r.core->usb_gone("/dev/bus/usb/002/007");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.core->state().playing && !r.seen.saw(w::Event::OutputLost) && dac.closes == 0 &&
               sound_volume(r) == fp::kNewDacLevel,
           "a gone of another device leaves the held dac playing and attached");
}

void the_idle_release_follows_every_stop()
{
    for (int how = 0; how < 3; how++) {
        Dirs d;
        TestDac dac;
        dac.desc = fp::sim_uac2_desc(false);
        CoreRig r(d, nullptr, nullptr, &dac);
        std::string n = how == 0 ? "a stop" : how == 1 ? "the queue end" : "a hold with no play";
        expect(r.start() && r.scan(), "idle scans, " + n);
        if (how == 0) {
            expect(r.play(w::Output::Usb) && r.playing(5000), "plays before " + n);
            w::Call stop;
            stop.tag = w::Call::Stop;
            r.call(stop);
        } else if (how == 1) {
            to_output(r, w::Output::Usb);
            expect(play_at(r, 1) && r.playing(5000), "plays the last song");
            expect(wait_until([&]() { return !r.core->state().playing; }, 5000), "the queue ends");
        } else {
            to_output(r, w::Output::Usb);
            expect(wait_until([&]() { return sound_volume(r) == fp::kNewDacLevel; }, 3000), "probed");
            r.core->slot().hold();
            expect(wait_until([&]() { return r.core->slot().held_ready(); }, 3000), "held with no play");
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        expect(dac.releases == 0, "no release yet after " + n);
        g_skew += (fp::kDacIdleMs + 1000) * 1000000;
        r.repeat_all();
        expect(wait_until([&]() { return dac.releases == 1; }, 3000), "a release 60 s after " + n);
    }
}

void two_refused_tracks_on_usb_stop_the_run()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    CoreRig r(d, nullptr, nullptr, &dac);
    r.bus->rates = {32000};
    expect(r.start() && r.scan(), "advances scan");
    expect(r.play(w::Output::Usb), "advances play");
    expect(wait_until([&]() { return r.seen.count(w::Event::Failed) == 2 && !r.core->state().playing; }, 8000),
           "two refused tracks on usb fail each and stop the run");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(r.seen.count(w::Event::Failed) == 2 && !r.seen.saw(w::Event::OutputLost) &&
               r.core->usb_word() == "rate not offered",
           "two failed, no lost output, the word rate not offered");
    expect(!r.core->state().no_output, "refused tracks give no audio output words");
}

void a_second_dac_waits_for_the_first_release()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "two dacs scan");
    expect(r.play(w::Output::Usb) && r.playing(5000), "the first dac plays");
    w::Call v;
    v.tag = w::Call::SetVolume;
    v.value = 120;
    r.call(v);
    {
        std::lock_guard<std::mutex> l(dac.mu);
        dac.dac = fp::Dac{0x0003, 0x0004, "B"};
        dac.name = "/dev/bus/usb/001/009";
    }
    r.core->usb_attached();
    expect(wait_until([&]() { return dac.probes == 2; }, 3000), "the second dac probed");
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    expect(sound_volume(r) == 120, "the level stays the first dac's while it is held");
    pause_play(r);
    r.core->slot().release();
    expect(wait_until([&]() { return sound_volume(r) == fp::kNewDacLevel; }, 3000),
           "after the release the second dac's record is current");
}

int64_t anchor_ms(const w::State& s)
{
    return s.anchor.rate ? s.anchor.frame * 1000 / s.anchor.rate : -1;
}

void leave_playing(CoreRig& r, TestDac& dac, int64_t& at_ms, int64_t& released)
{
    expect(r.start() && r.scan(), "leave scans");
    expect(r.play(w::Output::Usb) && r.playing(5000), "leave plays on the dac");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    to_output(r, w::Output::System);
    expect(wait_until([&]() { return !r.core->state().playing; }, 1000), "leaving usb while playing pauses");
    at_ms = anchor_ms(r.core->state());
    expect(wait_until([&]() { return dac.releases == 1; }, 3000), "leaving usb releases the dac once");
    released = dac.released_at;
}

void leaving_usb_settles_then_plays_on_its_usb_output()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    int64_t at = 0, released = 0;
    leave_playing(r, dac, at, released);
    int opens = r.stream->opens;
    std::this_thread::sleep_for(std::chrono::milliseconds(2000));
    expect(r.stream->opens == opens && !r.core->state().playing, "no primary stream opens during the settle");
    expect(wait_until([&]() { return r.core->state().playing; }, 3000), "the session resumes after the settle");
    int64_t took = mono_ms() - released;
    expect(took >= fp::kLeaveSettleMs - 100, "resumed " + std::to_string(took) + " ms after the release");
    int64_t ms = anchor_ms(r.core->state());
    expect(ms >= at - 100 && ms <= at + 1000, "resumed at the position");
    expect(wait_until([&]() { return r.stream->opens > opens; }, 3000) && r.stream->device() == 5 &&
               !r.seen.saw(w::Event::OutputLost),
           "on a primary stream reading back the usb output's id");
    expect(dac.releases == 1, "released once");
}

void a_pause_during_the_settle_cancels_the_resume_and_a_play_waits_for_its_end()
{
    {
        Dirs d;
        TestDac dac;
        dac.desc = fp::sim_uac2_desc(false);
        dac.out_id = 5;
        CoreRig r(d, nullptr, nullptr, &dac);
        r.stream->dev = 5;
        int64_t at = 0, released = 0;
        leave_playing(r, dac, at, released);
        int opens = r.stream->opens;
        pause_play(r);
        std::this_thread::sleep_for(std::chrono::milliseconds(fp::kLeaveSettleMs + 1000));
        expect(!r.core->state().playing && r.stream->opens == opens, "a pause during the settle: nothing resumes");
    }
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    int64_t at = 0, released = 0;
    leave_playing(r, dac, at, released);
    pause_play(r);
    int opens = r.stream->opens;
    w::Call resume;
    resume.tag = w::Call::Resume;
    r.call(resume);
    std::this_thread::sleep_for(std::chrono::milliseconds(1000));
    expect(!r.core->state().playing && r.stream->opens == opens, "a play press during the settle opens nothing yet");
    expect(wait_until([&]() { return r.core->state().playing; }, 3000), "it plays at the settle's end");
    expect(mono_ms() - released >= fp::kLeaveSettleMs - 100, "not before the settle's end");
}

void a_play_during_a_leave_at_the_queue_end_plays_from_the_start()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    expect(r.start() && r.scan(), "leave at the end: two songs scanned");
    to_output(r, w::Output::Usb);
    expect(play_at(r, 1) && r.playing(5000), "leave at the end: the last song plays on the dac");
    expect(wait_until([&]() { return !r.core->state().playing; }, 5000), "leave at the end: the queue ends");
    to_output(r, w::Output::System);
    w::Call resume;
    resume.tag = w::Call::Resume;
    expect(r.call(resume).tag == w::Reply::Done, "leave at the end: a play during the leave answers done");
    expect(!wait_until([&]() { return r.core->state().playing; }, 1000), "leave at the end: nothing plays in the leave");
    w::State s;
    expect(wait_until(
               [&]() {
                   s = r.core->state();
                   return s.playing && s.anchor.running;
               },
               8500) &&
               s.index == 1 && anchor_ms(s) < 1000,
           "leave at the end: the leave's end plays the last row from its start, at " + std::to_string(anchor_ms(s)) +
               " ms");
}

void a_stream_on_another_device_after_leaving_usb_pauses_with_replug()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 1;
    int64_t at = 0, released = 0;
    leave_playing(r, dac, at, released);
    expect(wait_until([&]() { return r.seen.saw(w::Event::OutputLost); }, fp::kLeaveSettleMs + 3000),
           "a primary stream reading back another id is a lost output");
    expect(!r.core->state().playing && r.core->usb_word() == fp::kReplugDac, "paused, with the word replug the dac");
    r.core->added_output();
    w::Call resume;
    resume.tag = w::Call::Resume;
    r.call(resume);
    expect(wait_until([&]() { return r.core->state().playing; }, 3000) && r.seen.count(w::Event::OutputLost) == 1,
           "an added sink ends the check");
}

void a_hold_failing_during_a_leave_ends_the_settle()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.hold_ms = 1000;
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "failing hold scans");
    expect(r.play(w::Output::Usb), "failing hold plays");
    expect(wait_until([&]() { return dac.holds == 1; }, 3000), "the hold runs");
    {
        std::lock_guard<std::mutex> l(dac.mu);
        dac.hold_why = fp::kNoPermission;
    }
    int64_t t0 = mono_ms();
    to_output(r, w::Output::System);
    expect(wait_until([&]() { return r.core->state().playing; }, 1000 + fp::kLeaveSettleMs + 3000),
           "a hold failing during the leave ends the settle and the session plays on the system route");
    expect(mono_ms() - t0 < fp::kHoldWaitMs + fp::kTeardownMs + fp::kLeaveSettleMs && dac.releases == 0,
           "before the cap, with nothing to release");
}

bool replugged(CoreRig& r)
{
    return r.seen.saw(w::Event::OutputLost) && !r.core->state().playing && r.core->usb_word() == fp::kReplugDac;
}

void a_teardown_past_the_cap_resumes_into_the_check()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    dac.release_ms = int(fp::kHoldWaitMs + fp::kTeardownMs + fp::kLeaveSettleMs) + 1500;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 1;
    expect(r.start() && r.scan(), "late teardown scans");
    expect(r.play(w::Output::Usb) && r.playing(5000), "late teardown plays");
    to_output(r, w::Output::System);
    expect(wait_until([&]() { return replugged(r); }, fp::kHoldWaitMs + fp::kTeardownMs + fp::kLeaveSettleMs + 1500),
           "the leave ends at its cap and the open on another device pauses with replug the dac");
    w::Item i = dac_item(r);
    expect(i.why.on && i.why.v == fp::kReplugDac, "the word reaches the dac state");
    expect(wait_until([&]() { return dac.releases == 1; }, 5000), "the late release ends");
    r.stream->dev = 5;
    std::this_thread::sleep_for(std::chrono::milliseconds(200));
    w::Call resume;
    resume.tag = w::Call::Resume;
    r.call(resume);
    expect(wait_until([&]() { return r.core->state().playing; }, 3000) && r.seen.count(w::Event::OutputLost) == 1,
           "the late release refines the check to its output, which then plays");
    expect(wait_until([&]() { return !dac_item(r).why.on; }, 1000), "a good open clears the word");
}

void leave_during_a_hold(CoreRig& r, TestDac& dac, const char* why)
{
    dac.desc = fp::sim_uac2_desc(false);
    dac.hold_ms = 1000;
    expect(r.start() && r.scan(), "hold leave scans");
    expect(r.play(w::Output::Usb), "hold leave plays");
    expect(wait_until([&]() { return dac.holds == 1; }, 3000), "the hold runs");
    {
        std::lock_guard<std::mutex> l(dac.mu);
        dac.hold_why = why;
    }
    to_output(r, w::Output::System);
}

void a_hold_failing_after_its_claim_keeps_the_check()
{
    Dirs d;
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 1;
    leave_during_a_hold(r, dac, fp::kDacError);
    expect(wait_until([&]() { return replugged(r); }, 1000 + fp::kLeaveSettleMs + 3000),
           "a hold failing after its claim leaves the check failing safe");
    expect(dac.releases == 0, "nothing released");
}

void a_gone_while_holding_ends_the_leave_unplayed()
{
    Dirs d;
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 1;
    leave_during_a_hold(r, dac, "");
    int opens = r.stream->opens;
    r.core->usb_gone(dac.name);
    std::this_thread::sleep_for(std::chrono::milliseconds(1000 + fp::kLeaveSettleMs + 1000));
    expect(!r.core->state().playing && r.stream->opens == opens, "an unplug during the hold: nothing resumes, no stream");
}

void a_change_back_to_usb_during_the_leave_resumes_on_the_dac()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    int64_t at = 0, released = 0;
    leave_playing(r, dac, at, released);
    int opens = r.stream->opens;
    to_output(r, w::Output::Usb);
    expect(wait_until([&]() { return r.core->state().playing; }, 5000), "back on usb the session resumes at once");
    int64_t back = mono_ms();
    expect(wait_until([&]() { return dac.holds == 2; }, 1000), "the second hold lands");
    expect(back - released < fp::kLeaveSettleMs && r.stream->opens == opens, "on a new hold, with no primary stream");
}

void a_new_play_during_the_settle_is_held_back()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    int64_t at = 0, released = 0;
    leave_playing(r, dac, at, released);
    int opens = r.stream->opens;
    expect(play_at(r, 1), "a new play during the settle answers");
    std::this_thread::sleep_for(std::chrono::milliseconds(1000));
    expect(!r.core->state().playing && r.stream->opens == opens, "the new play opens no stream during the settle");
    expect(wait_until([&]() { return r.core->state().playing; }, fp::kLeaveSettleMs + 2000), "it plays at the end");
    expect(mono_ms() - released >= fp::kLeaveSettleMs - 300 && r.stream->device() == 5, "not before the end");
}

void no_listed_output_fails_the_check()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = -1;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 1;
    int64_t at = 0, released = 0;
    leave_playing(r, dac, at, released);
    expect(wait_until([&]() { return replugged(r); }, fp::kLeaveSettleMs + 3000),
           "with no usb output listed the first primary open pauses with replug the dac");
}

void leaving_usb_plays_dsd_as_pcm()
{
    Dirs d;
    write_dsf(d.tree + "/r0/Tones/03 c.dsf");
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    dop_dac(r, dac);
    dac.out_id = 1;
    expect(r.start() && r.scan(3), "leave dsd scans");
    to_output(r, w::Output::Usb);
    expect(wait_until([&]() { return sound_volume(r) == fp::kNewDacLevel; }, 3000), "leave dsd probed");
    r.core->choose_dop(true);
    expect(play_at(r, 2), "leave dsd plays");
    expect(wait_until([&]() { return input_rate(r) == 176400; }, 8000), "dop on usb");
    to_output(r, w::Output::System);
    expect(wait_until([&]() { return input_rate(r) == 352800; }, fp::kLeaveSettleMs + 5000),
           "after leaving usb the dsd64 track re-plays as pcm");
    expect(dac.out_id == 1 && r.stream->device() == 1, "on the stream reading back the answered usb output");
    pause_play(r);
}

void bit_perfect_to_system_clears_once()
{
    Dirs d;
    CoreRig r(d);
    r.host.answer(packed(1, 44100));
    r.host.echo = true;
    expect(r.start() && r.scan() && r.play(w::Output::BitPerfect) && r.playing(5000), "clear plays on bit perfect");
    int before = r.host.cleared;
    to_output(r, w::Output::System);
    expect(wait_until([&]() { return r.host.cleared == before + 1; }, 3000), "leaving bit perfect clears");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.host.cleared == before + 1 && r.playing(3000), "once, and plays on the system route");
}

constexpr uint8_t kNoUsb = fp::offer_bit(w::Output::System) | fp::offer_bit(w::Output::BitPerfect);
constexpr uint8_t kNoBitPerfect = fp::offer_bit(w::Output::System) | fp::offer_bit(w::Output::Usb);

void fixture_dac(CoreRig& r, TestDac& dac)
{
    dac.desc = file_bytes(g_fixtures + "/usb/uac2-async-fb.desc");
    r.bus->clock_id = 0x29;
}

void store_usb(Dirs& d)
{
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    fixture_dac(r, dac);
    expect(r.start() && r.scan(), "premise: the stored usb rig scans");
    to_output(r, w::Output::Usb);
    expect(wait_until([&]() { return sound_volume(r) == fp::kNewDacLevel; }, 3000), "premise: the stored usb probes");
}

void store_bit_perfect(Dirs& d)
{
    CoreRig r(d);
    expect(r.start() && r.scan(), "premise: the stored bit perfect rig scans");
    to_output(r, w::Output::BitPerfect);
    expect(sound_output(r) == w::Output::BitPerfect, "premise: bit perfect stored");
}

void usb_playing(CoreRig& r)
{
    expect(r.start() && r.scan(), "offer leave scans");
    expect(r.play(w::Output::Usb) && r.playing(5000), "offer leave plays on the dac");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
}

bool offer(CoreRig& r, uint8_t outputs)
{
    r.core->offers(outputs);
    return r.core->offers_taken(3000);
}

w::Call update_to(w::Output o, int32_t crossfade_ms)
{
    w::Call u;
    u.tag = w::Call::Update;
    u.sound.output = o;
    u.sound.crossfade_ms = crossfade_ms;
    return u;
}

struct HeldPass {
    std::atomic<bool> armed{false}, in{false}, go{false};

    void attach(CoreRig& r)
    {
        r.before = [this]() {
            if (!armed.exchange(false))
                return;
            in = true;
            wait_until([this]() { return go.load(); }, 5000);
        };
    }
    void hold(CoreRig& r)
    {
        armed = true;
        w::Call c;
        c.tag = w::Call::SetRepeat;
        c.mode = w::Repeat::Off;
        r.core->post(r.next++, c);
        expect(wait_until([this]() { return in.load(); }, 3000), "premise: fp-ctl holds before its commands");
    }
};

void a_stored_usb_output_not_offered_starts_on_android_with_the_choice_kept()
{
    Dirs d;
    store_usb(d);
    {
        TestDac dac;
        CoreRig r(d, nullptr, nullptr, &dac, {}, nullptr, 60000, kNoUsb);
        fixture_dac(r, dac);
        expect(r.start() && r.loaded(2) && wait_until([&]() { return dac.reattaches == 1; }, 3000),
               "usb not offered: restarts");
        std::this_thread::sleep_for(std::chrono::milliseconds(300));
        expect(dac.probes == 0, "no probe at the start");
        expect(sound_output(r) == w::Output::System, "the sound item reports android");
        expect(r.core->state().route == w::Output::System, "the state route reads android");
        expect(r.play() && r.playing(5000) && r.stream->opens >= 1 && dac.holds == 0 &&
                   !r.seen.saw(w::Event::OutputLost),
               "no hold, the primary stream plays");
    }
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    fixture_dac(r, dac);
    expect(r.start(), "usb offered: restarts");
    expect(wait_until([&]() { return dac.probes == 1; }, 3000) && sound_output(r) == w::Output::Usb,
           "the kept usb comes back");
}

void an_update_equal_to_the_reported_output_keeps_the_stored_choice()
{
    Dirs d;
    store_usb(d);
    {
        TestDac dac;
        CoreRig r(d, nullptr, nullptr, &dac, {}, nullptr, 60000, kNoUsb);
        fixture_dac(r, dac);
        expect(r.start() && wait_until([&]() { return dac.reattaches == 1; }, 3000), "report update: restarts");
        expect(r.call(update_to(w::Output::System, 2000)).tag == w::Reply::Done, "report update: the update answers");
        std::this_thread::sleep_for(std::chrono::milliseconds(300));
        expect(dac.probes == 0, "an update probes nothing");
    }
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    fixture_dac(r, dac);
    expect(r.start(), "report update: restarts with every offer");
    w::Sound s = sound_item(r);
    expect(s.output == w::Output::Usb && s.crossfade_ms == 2000, "the update kept usb and took the crossfade");
}

void an_offer_turned_off_while_playing_usb_leaves_through_the_settle()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    usb_playing(r);
    expect(offer(r, kNoUsb), "offer off: the core takes the set");
    expect(wait_until([&]() { return !r.core->state().playing; }, 1000), "an offer turned off pauses");
    expect(wait_until([&]() { return dac.releases == 1; }, 3000), "an offer turned off releases the dac once");
    int opens = r.stream->opens;
    std::this_thread::sleep_for(std::chrono::milliseconds(2000));
    expect(r.stream->opens == opens && !r.core->state().playing, "no primary stream opens during the offer settle");
    expect(wait_until([&]() { return r.core->state().playing; }, 3000) && r.stream->device() == 5 &&
               !r.seen.saw(w::Event::OutputLost),
           "resumes on android's output after the settle");
    expect(sound_output(r) == w::Output::System, "offer off: the sound item reports android");
}

void an_offer_turned_on_routes_the_kept_usb_again()
{
    Dirs d;
    store_usb(d);
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac, {}, nullptr, 60000, kNoUsb);
    fixture_dac(r, dac);
    expect(r.start() && r.loaded(2) && r.play() && r.playing(5000) && dac.holds == 0,
           "offer on: plays on the primary stream");
    r.core->offers(fp::kOffersAll);
    expect(wait_until([&]() { return sound_output(r) == w::Output::Usb; }, 1000),
           "offer on: the sound item reports usb");
    expect(wait_until([&]() { return dac.holds == 1 && bus_seen(r, "set freq 44100") >= 1; }, 5000),
           "an offer turned on plays on the dac");
}

void a_stored_bit_perfect_not_offered_asks_no_route()
{
    Dirs d;
    store_bit_perfect(d);
    {
        CoreRig r(d, nullptr, nullptr, nullptr, {}, nullptr, 60000, kNoBitPerfect);
        expect(r.start() && r.loaded(2) && r.play() && r.playing(5000), "bit perfect not offered: plays");
        expect(r.host.asked == 0, "no fp-route ask");
        expect(sound_output(r) == w::Output::System, "bit perfect not offered: the sound item reports android");
    }
    CoreRig r(d);
    expect(r.start(), "bit perfect offered: restarts");
    expect(sound_output(r) == w::Output::BitPerfect, "the kept bit perfect comes back");
}

void updates_sent_across_an_offer_change_keep_the_stored_choice()
{
    {
        Dirs d;
        store_bit_perfect(d);
        {
            HeldPass p;
            CoreRig r(d);
            p.attach(r);
            expect(r.start(), "drain order: restarts");
            std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 300));
            p.hold(r);
            int64_t id = r.next++;
            r.core->post(id, update_to(w::Output::System, 0));
            r.core->offers(kNoBitPerfect);
            p.go = true;
            w::Reply rep;
            expect(r.seen.reply(id, rep, 5000) && rep.tag == w::Reply::Done, "drain order: the pick answers done");
        }
        CoreRig r(d);
        expect(r.start(), "drain order: restarts with every offer");
        expect(sound_output(r) == w::Output::System, "a pick queued before the offer change holds");
    }
    Dirs d;
    store_usb(d);
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac, {}, nullptr, 60000, kNoUsb);
    fixture_dac(r, dac);
    expect(r.start(), "echo window: restarts");
    expect(offer(r, fp::kOffersAll), "echo window: the core takes every offer");
    r.call(update_to(w::Output::System, 2000));
    r.call(update_to(w::Output::System, 3000));
    w::Sound s = sound_item(r);
    expect(s.output == w::Output::Usb && s.crossfade_ms == 3000, "updates inside the echo window keep usb");
    std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 300));
    r.call(update_to(w::Output::System, 0));
    expect(sound_output(r) == w::Output::System, "a pick after the echo window holds");
}

void a_hold_refused_as_not_offered_during_the_leave_resumes_on_android()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.hold_ms = 1000;
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "refused leave scans");
    expect(r.play(w::Output::Usb), "refused leave plays");
    expect(wait_until([&]() { return dac.holds == 1; }, 3000), "the refused hold runs");
    {
        std::lock_guard<std::mutex> l(dac.mu);
        dac.hold_why = fp::kNotOffered;
    }
    expect(offer(r, kNoUsb), "refused leave: the core takes the set");
    expect(wait_until([&]() { return r.core->state().playing; }, 1000 + fp::kLeaveSettleMs + 3000) &&
               !r.seen.saw(w::Event::OutputLost),
           "no replug, plays on android");
}

void an_offer_turned_on_without_permission_keeps_usb_and_pauses_once()
{
    Dirs d;
    store_usb(d);
    TestDac dac;
    dac.hold_why = fp::kNoPermission;
    CoreRig r(d, nullptr, nullptr, &dac, {}, nullptr, 60000, kNoUsb);
    fixture_dac(r, dac);
    expect(r.start() && r.loaded(2) && r.play() && r.playing(5000), "no permission: plays on the primary stream");
    r.core->offers(fp::kOffersAll);
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 5000),
           "no permission: a lost output");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(r.seen.count(w::Event::OutputLost) == 1 && !r.core->state().playing && sound_output(r) == w::Output::Usb,
           "pauses once, usb kept");
    int refused = dac.holds;
    expect(refused == 2, "premise: the one open after the offer turned on held twice and both were refused, its lpa "
                         "attempt and its plain fallback");
    {
        std::lock_guard<std::mutex> l(dac.mu);
        dac.hold_why.clear();
    }
    w::Call resume;
    resume.tag = w::Call::Resume;
    r.call(resume);
    expect(r.playing(5000) && dac.holds == 3, "a grant then a play holds");
}

void an_offer_turned_off_then_on_inside_the_settle_resumes_on_the_dac()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    usb_playing(r);
    expect(offer(r, kNoUsb), "off then on: the core takes the first set");
    expect(wait_until([&]() { return dac.releases == 1; }, 3000), "off then on: the dac released once");
    int64_t released = dac.released_at;
    int opens = r.stream->opens;
    expect(offer(r, fp::kOffersAll), "off then on: the core takes every offer");
    expect(wait_until([&]() { return r.core->state().playing; }, 5000), "off then on: the session resumes at once");
    int64_t back = mono_ms();
    expect(wait_until([&]() { return dac.holds == 2; }, 1000) && back - released < fp::kLeaveSettleMs &&
               r.stream->opens == opens,
           "an offer turned on inside the settle resumes on the dac");
}

void an_offer_turned_off_while_paused_on_a_held_dac_releases_it_and_resumes_nothing()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    usb_playing(r);
    pause_play(r);
    expect(offer(r, kNoUsb), "paused offer off: the core takes the set");
    expect(wait_until([&]() { return dac.releases == 1; }, 3000), "paused offer off: the dac released once");
    std::this_thread::sleep_for(std::chrono::milliseconds(fp::kLeaveSettleMs + 1000));
    expect(!r.core->state().playing, "released, nothing resumes");
}

void an_offer_change_that_keeps_the_route_reroutes_nothing()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    usb_playing(r);
    uint32_t n = r.core->sound_saves();
    int p = dac.probes;
    size_t c = r.seen.count(w::Event::RouteChanged);
    expect(offer(r, kNoBitPerfect), "same route: the core takes the set");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.core->sound_saves() == n && dac.probes == p && r.seen.count(w::Event::RouteChanged) == c &&
               r.core->state().playing,
           "the route stays as it was");
}

void an_offer_turned_off_while_playing_bit_perfect_clears_once()
{
    Dirs d;
    CoreRig r(d);
    r.host.answer(packed(1, 44100));
    r.host.echo = true;
    expect(r.start() && r.scan() && r.play(w::Output::BitPerfect) && r.playing(5000),
           "offer clear plays on bit perfect");
    int before = r.host.cleared;
    expect(offer(r, kNoBitPerfect), "offer clear: the core takes the set");
    expect(wait_until([&]() { return r.host.cleared == before + 1; }, 3000), "an offer turned off clears");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.host.cleared == before + 1 && r.playing(3000) && r.core->state().route == w::Output::System,
           "once, and plays on the system route after the offer");
}

void a_hold_refused_as_not_offered_on_usb_pauses_with_its_word()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.hold_why = fp::kNotOffered;
    CoreRig r(d, nullptr, nullptr, &dac);
    expect(r.start() && r.scan(), "not offered word: scans");
    expect(r.play(w::Output::Usb), "not offered word: the play answers");
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 5000),
           "not offered word: a lost output");
    expect(r.core->usb_word() == fp::kNotOffered && !r.core->state().no_output,
           "the word shows, no audio output stays off");
}

void an_offer_post_held_in_a_pass_is_not_taken_until_the_pass_runs()
{
    Dirs d;
    store_usb(d);
    HeldPass p;
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    fixture_dac(r, dac);
    p.attach(r);
    expect(r.start() && wait_until([&]() { return dac.probes == 1; }, 3000), "held offer: restarts on usb");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    size_t c = r.seen.count(w::Event::RouteChanged);
    p.hold(r);
    r.core->offers(kNoUsb);
    expect(!r.core->offers_taken(200), "not taken while the pass is held");
    r.core->offers(fp::offer_bit(w::Output::System));
    p.go = true;
    bool taken = r.core->offers_taken(3000);
    w::Output o = sound_output(r);
    expect(taken && o == w::Output::System, "taken means applied");
    wait_until([&]() { return r.seen.count(w::Event::RouteChanged) > c; }, 1000);
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(r.seen.count(w::Event::RouteChanged) == c + 1, "the latest set applies once");
}

void a_start_that_routes_the_stored_usb_keeps_it_against_an_old_report()
{
    Dirs d;
    {
        CoreRig r(d, nullptr, nullptr, nullptr, {}, nullptr, 60000, kNoUsb);
        expect(r.start(), "start echo: the first rig starts");
        to_output(r, w::Output::Usb);
        expect(sound_output(r) == w::Output::System, "premise: usb stored, android reported");
    }
    CoreRig r(d);
    expect(r.start(), "start echo: restarts with every offer");
    r.call(update_to(w::Output::System, 2000));
    w::Sound s = sound_item(r);
    expect(s.output == w::Output::Usb && s.crossfade_ms == 2000, "the start echo kept usb");
    std::this_thread::sleep_for(std::chrono::milliseconds(fp::kRerouteTagMs + 300));
    r.call(update_to(w::Output::System, 0));
    expect(sound_output(r) == w::Output::System, "a pick after the start window holds");
}

void a_dac_handed_back_at_start_plays_nothing_until_android_adds_an_output()
{
    Dirs d;
    store_usb(d);
    {
        TestDac dac;
        dac.reattach_name = dac.name;
        CoreRig r(d, nullptr, nullptr, &dac, {}, nullptr, 60000, kNoUsb);
        fixture_dac(r, dac);
        expect(r.start() && r.loaded(2) && wait_until([&]() { return dac.reattaches == 1; }, 3000),
               "handed back: restarts");
        expect(wait_until([&]() { return r.core->gate().checking() != fp::kNoCheck; }, 3000),
               "premise: the handed back note reaches fp-ctl");
        expect(r.play() && wait_until([&]() { return replugged(r); }, fp::kLeaveSettleMs + 3000) &&
                   !r.seen.saw(w::Event::Started),
               "nothing plays before android has the dac");
        r.core->added_output();
        w::Call resume;
        resume.tag = w::Call::Resume;
        r.call(resume);
        expect(r.playing(3000), "the added output ends the check");
    }
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac, {}, nullptr, 60000, kNoUsb);
    fixture_dac(r, dac);
    expect(r.start() && r.loaded(2) && wait_until([&]() { return dac.reattaches == 1; }, 3000),
           "none handed back: restarts");
    expect(r.play() && r.playing(5000), "premise: with no dac handed back a play plays at once");
}

struct Burst {
    std::atomic<int> fails{0};
    std::atomic<bool> met{true}, done{false};

    void watch(CoreRig& r, std::function<bool()> until, int64_t bound_ms = 3000)
    {
        r.hook = [this, until, bound_ms](const fa::EngineEvent& ev) {
            if (ev.type != fa::EngineEvent::OpenFailed || fails++)
                return;
            if (until)
                met = wait_until(until, bound_ms);
            done = true;
        };
    }
    void settle(CoreRig& r, int n, const std::string& what)
    {
        bool ok = wait_until([this]() { return done.load(); }, int64_t(fp::kRouteCapMs) + 3000) && met.load() &&
                  wait_until([this, n]() { return fails.load() >= n; }, 3000);
        expect(ok, "premise: " + what + " not met before the pause (" + std::to_string(r.core->failed_opens()) +
                       " failed opens, " + std::to_string(fails.load()) + " open failures seen)");
    }
};

std::vector<int64_t> song_ids(CoreRig& r)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Songs;
    q.count = 10;
    w::Answer a;
    std::vector<int64_t> ids;
    if (r.core->query(uint32_t(r.generation()), q, a) && a.page.on)
        for (const w::Row& row : a.page.v.rows)
            ids.push_back(int64_t(row.id));
    return ids;
}

void deleting_the_origin_list_clears_the_origin()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), "two songs scanned");
    w::Call none;
    none.tag = w::Call::CreatePlaylist;
    none.ids = {0x5a5a};
    w::Reply nothing = r.call(none);
    expect(nothing.tag == w::Reply::Flag && !nothing.flag, "a create with no known track makes nothing");
    w::Call create = none;
    create.ids = song_ids(r);
    w::Reply made = r.call(create);
    expect(made.tag == w::Reply::Id, "a list made from the two songs");
    w::Call play;
    play.tag = w::Call::PlayListing;
    play.listing.tag = w::Listing::PlaylistTracks;
    play.listing.id = made.value;
    play.generation = r.generation();
    expect(r.call(play).tag == w::Reply::Done && r.core->state().origin.on, "the list plays as the origin");
    w::Call gone;
    gone.tag = w::Call::DeletePlaylist;
    gone.id = made.value;
    expect(r.call(gone).tag == w::Reply::Done && !r.core->state().origin.on && r.core->state().queue_size == 2,
           "the delete clears the origin and keeps the queue");
}

std::string list_title(CoreRig& r, int64_t id)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Playlists;
    q.count = 10;
    w::Answer a;
    if (r.core->query(uint32_t(r.generation()), q, a) && a.page.on)
        for (const w::Row& row : a.page.v.rows)
            if (row.id == id)
                return row.title;
    return "";
}

void a_playlist_rename_answers_through_the_core()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), "two songs scanned");
    w::Call create;
    create.tag = w::Call::CreatePlaylist;
    create.ids = song_ids(r);
    w::Reply made = r.call(create);
    expect(made.tag == w::Reply::Id, "premise: a list made from the two songs");
    w::Call ren;
    ren.tag = w::Call::PlaylistRename;
    ren.id = made.value;
    ren.name = "Road Mix";
    w::Reply x = r.call(ren);
    expect(x.tag == w::Reply::Renamed && x.ren == w::Renamed::Done && list_title(r, made.value) == "Road Mix",
           "a playlist rename answers done through the core and the list shows the name");
    ren.name = "a/b";
    x = r.call(ren);
    expect(x.tag == w::Reply::Renamed && x.ren == w::Renamed::NameNotAllowed && list_title(r, made.value) == "Road Mix",
           "a name not allowed answers through the core");
    ren.id = made.value + 1000;
    x = r.call(ren);
    expect(x.tag == w::Reply::Renamed && x.ren == w::Renamed::Gone, "a gone list answers gone through the core");
}

void resume_play(CoreRig& r)
{
    w::Call c;
    c.tag = w::Call::Resume;
    r.call(c);
}

void a_second_open_failure_after_the_pause_raises_nothing()
{
    Dirs d;
    TestDac dac;
    dac.desc = file_bytes(g_fixtures + "/usb/uac2-async-fb.desc");
    dac.hold_script = {fp::kNoPermission, fp::kNoDac};
    Burst b;
    CoreRig r(d, nullptr, nullptr, &dac);
    b.watch(r, [&]() { return r.core->failed_opens() >= 2; });
    expect(r.start() && r.scan(), "burst scans");
    expect(r.play(w::Output::Usb), "burst plays on usb");
    b.settle(r, 2, "the retry's hold");
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 5000), "the first failure is lost");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.seen.count(w::Event::OutputLost) == 1 && !r.core->state().playing &&
               r.core->usb_word() == fp::kNoPermission,
           "one lost output with the first failure's word, " + std::to_string(r.seen.count(w::Event::OutputLost)) +
               " lost, word " + r.core->usb_word());
    resume_play(r);
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 2; }, 5000),
           "a failure after a resume still raises");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.seen.count(w::Event::OutputLost) == 2,
           "the resumed burst raises once, " + std::to_string(r.seen.count(w::Event::OutputLost)) + " lost");
}

void a_second_refusal_after_the_pause_raises_nothing()
{
    Dirs d;
    Burst b;
    CoreRig r(d);
    r.host.mode = TestHost::Refuse;
    b.watch(r, [&]() { return r.core->failed_opens() >= 2; });
    expect(r.start() && r.scan() && r.play(w::Output::BitPerfect), "refusals play on bit perfect");
    b.settle(r, 2, "two refused opens");
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 3000), "the refusal is lost");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.seen.count(w::Event::OutputLost) == 1 && !r.seen.saw(w::Event::Failed) && !r.core->state().playing,
           "one lost output and no failed track, " + std::to_string(r.seen.count(w::Event::OutputLost)) + " lost");
}

void three_refused_usb_tracks_stop_the_run()
{
    Dirs d;
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/03 c.mp3");
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    Burst b;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.bus->rates = {32000};
    b.watch(r, [&]() { return r.core->failed_opens() >= 3; });
    expect(r.start() && r.scan(3), "repeat scans three songs");
    expect(r.play(w::Output::Usb), "repeat plays on usb");
    b.settle(r, 3, "three failed opens");
    expect(wait_until([&]() { return r.seen.count(w::Event::Failed) == 3 && !r.core->state().playing; }, 5000),
           "three refused tracks fail each and the third stops the run");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.seen.count(w::Event::Failed) == 3 && !r.seen.saw(w::Event::OutputLost) &&
               r.core->usb_word() == "rate not offered",
           "three failed tracks, no lost output, " + std::to_string(r.seen.count(w::Event::Failed)) + " failed, " +
               std::to_string(r.seen.count(w::Event::OutputLost)) + " lost, word " + r.core->usb_word());
}

void a_late_timeout_after_a_refusal_leaves_no_record()
{
    Dirs d;
    Burst b;
    CoreRig r(d);
    r.host.script = {{TestHost::Refuse, 0}, {TestHost::Grant, int(fp::kRouteTimeoutMs) + 300}, {TestHost::Refuse, 0}};
    b.watch(r, [&]() { return r.core->failed_opens() >= 2; }, int64_t(fp::kRouteCapMs) + 1000);
    expect(r.start() && r.scan() && r.play(w::Output::BitPerfect), "late plays on bit perfect");
    b.settle(r, 2, "a refusal and a timed out ask");
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 3000), "the refusal is lost");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(r.seen.count(w::Event::OutputLost) == 1 && !r.seen.saw(w::Event::RouteTimeout),
           "the timed out ask after the pause raises nothing");
    resume_play(r);
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 2; }, int64_t(fp::kRouteTimeoutMs) + 3000),
           "the resume's refusal is a lost output");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(!r.seen.saw(w::Event::RouteTimeout), "no route timeout from the old record");
}

void an_old_ask_that_fails_after_a_resume_raises_nothing()
{
    Dirs d;
    Burst b;
    CoreRig r(d);
    r.host.script = {{TestHost::Refuse, 0}, {TestHost::HeldRefuse, 0}, {TestHost::Grant, 0}};
    b.watch(r, [&]() { return r.host.asked >= 2; });
    expect(r.start() && r.scan() && r.play(w::Output::BitPerfect), "old ask plays on bit perfect");
    b.settle(r, 1, "the second ask started");
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 3000), "the first refusal is lost");
    resume_play(r);
    expect(r.core->failed_opens() == 1, "premise: the old ask is still in flight at the resume's reply (" +
                                            std::to_string(r.core->failed_opens()) + " failed opens)");
    r.host.release();
    expect(wait_until([&]() { return r.core->failed_opens() >= 2; }, 3000), "the old ask fails after the resume");
    expect(r.playing(5000), "the resumed play plays");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(r.seen.count(w::Event::OutputLost) == 1 && !r.seen.saw(w::Event::RouteTimeout) &&
               !r.seen.saw(w::Event::Failed),
           "the old ask's refusal raises nothing, " + std::to_string(r.seen.count(w::Event::OutputLost)) + " lost");
}

bool write_empty_wav(const std::string& path, uint32_t frames = 0)
{
    std::vector<uint8_t> b = {'R', 'I', 'F', 'F'};
    le_put(b, 36 + frames * 4, 4);
    b.insert(b.end(), {'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
    le_put(b, 16, 4);
    le_put(b, 1, 2);
    le_put(b, 2, 2);
    le_put(b, 44100, 4);
    le_put(b, 44100 * 4, 4);
    le_put(b, 4, 2);
    le_put(b, 16, 2);
    b.insert(b.end(), {'d', 'a', 't', 'a'});
    le_put(b, frames * 4, 4);
    b.resize(b.size() + frames * 4, 0);
    FILE* f = fopen(path.c_str(), "wb");
    if (!f)
        return false;
    fwrite(b.data(), 1, b.size(), f);
    return fclose(f) == 0;
}

bool write_file(const std::string& path, const std::vector<uint8_t>& b)
{
    FILE* f = fopen(path.c_str(), "wb");
    if (!f)
        return false;
    fwrite(b.data(), 1, b.size(), f);
    return fclose(f) == 0;
}

bool write_zero_flac(const std::string& path)
{
    std::vector<uint8_t> b = {'f', 'L', 'a', 'C', 0x80, 0, 0, 34, 0x10, 0, 0x10, 0, 0, 0, 0, 0, 0, 0};
    uint64_t v = uint64_t(44100) << 44 | uint64_t(1) << 41 | uint64_t(15) << 36;
    for (int i = 0; i < 8; i++)
        b.push_back(uint8_t(v >> (56 - 8 * i)));
    b.resize(b.size() + 16, 0);
    return write_file(path, b);
}

bool write_info_only_mp3(const std::string& from, const std::string& to)
{
    static const int kbps[] = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    static const int rates[] = {44100, 48000, 32000};
    std::vector<uint8_t> b = file_bytes(from);
    if (b.size() < 4 || b[0] != 0xff || (b[1] & 0xfe) != 0xfa)
        return false;
    int bi = b[2] >> 4, ri = (b[2] >> 2) & 3;
    if (bi < 1 || bi > 14 || ri > 2)
        return false;
    size_t len = size_t(144 * kbps[bi] * 1000 / rates[ri] + ((b[2] >> 1) & 1));
    size_t at = 4 + ((b[3] >> 6) == 3 ? 17 : 32);
    if (b.size() < len || len < at + 12 || memcmp(&b[at], "Info", 4) != 0 || !(b[at + 7] & 1))
        return false;
    for (size_t i = 0; i < 4; i++)
        b[at + 8 + i] = 0;
    b.resize(len);
    return write_file(to, b);
}

void a_read_only_origin_list_refuses_its_edits_and_keeps_the_origin()
{
    Dirs d;
    mkdir((d.tree + "/r0/Lists").c_str(), 0755);
    std::string m3u = "../Tones/01 a.mp3\n../Tones/02 b.mp3\n";
    expect(write_file(d.tree + "/r0/Lists/old.m3u", std::vector<uint8_t>(m3u.begin(), m3u.end())), "the read only list is written");
    CoreRig r(d);
    expect(r.start() && r.scan(), "two songs scanned");
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Playlists;
    q.count = 10;
    w::Answer a;
    expect(r.core->query(uint32_t(r.generation()), q, a) && a.page.on && a.page.v.rows.size() == 1 && !a.page.v.rows[0].writable,
           "the m3u is one read only list");
    int64_t id = a.page.on && !a.page.v.rows.empty() ? a.page.v.rows[0].id : 0;
    w::Call play;
    play.tag = w::Call::PlayListing;
    play.listing.tag = w::Listing::PlaylistTracks;
    play.listing.id = id;
    play.generation = r.generation();
    expect(r.call(play).tag == w::Reply::Done && r.core->state().origin.on, "the read only list plays as the origin");
    int64_t rev = r.core->state().queue_revision;
    std::vector<int64_t> songs = song_ids(r);
    w::Call add;
    add.tag = w::Call::PlaylistAdd;
    add.id = id;
    if (!songs.empty())
        add.ids = {songs[0]};
    w::Reply added = r.call(add);
    expect(added.tag == w::Reply::Failed && added.fault == w::Fault::Refused, "an add to the read only list is refused");
    w::Call gone;
    gone.tag = w::Call::DeletePlaylist;
    gone.id = id;
    w::Reply deleted = r.call(gone);
    expect(deleted.tag == w::Reply::Failed && deleted.fault == w::Fault::Refused && r.core->state().origin.on &&
               r.core->state().queue_revision == rev,
           "a refused delete keeps the origin and the queue revision");
}

void an_edit_of_an_unreadable_tree_list_is_a_state_fault()
{
    Dirs d;
    mkdir((d.tree + "/r0/Lists").c_str(), 0755);
    std::string m3u = "../Tones/01 a.mp3\n";
    expect(write_file(d.tree + "/r0/Lists/big.m3u8", std::vector<uint8_t>(m3u.begin(), m3u.end())), "the list is written");
    CoreRig r(d);
    expect(r.start() && r.scan(), "two songs scanned");
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Playlists;
    q.count = 10;
    w::Answer a;
    expect(r.core->query(uint32_t(r.generation()), q, a) && a.page.on && a.page.v.rows.size() == 1 && a.page.v.rows[0].writable,
           "the m3u8 is one writable list");
    int64_t id = a.page.on && !a.page.v.rows.empty() ? a.page.v.rows[0].id : 0;
    expect(write_file(d.tree + "/r0/Lists/big.m3u8", std::vector<uint8_t>((1u << 20) + 1, '#')), "the list grows past 1 MB");
    std::vector<int64_t> songs = song_ids(r);
    w::Call add;
    add.tag = w::Call::PlaylistAdd;
    add.id = id;
    if (!songs.empty())
        add.ids = {songs[0]};
    w::Reply unread = r.call(add);
    expect(unread.tag == w::Reply::Failed && unread.fault == w::Fault::State && unread.message == "playlist unreadable",
           "an add to a list that cannot be read is a state fault with its text");
}

class ThrowFs : public fp::RootFs {
public:
    ThrowFs(std::string tree, const fp::RootTable& roots, bool oom) : fp::RootFs(std::move(tree), roots), oom_(oom) {}
    fd::TreeRes read(const std::string& path, std::vector<uint8_t>& out, size_t cap) const override
    {
        if (armed_.exchange(false)) {
            if (oom_)
                throw std::bad_alloc();
            throw std::runtime_error("threw");
        }
        return fp::RootFs::read(path, out, cap);
    }
    void arm() { armed_ = true; }

private:
    bool oom_;
    mutable std::atomic<bool> armed_{false};
};

void throwing_list(Dirs& d)
{
    mkdir((d.tree + "/r0/Lists").c_str(), 0755);
    std::string m3u = "../Tones/01 a.mp3\n";
    expect(write_file(d.tree + "/r0/Lists/big.m3u8", std::vector<uint8_t>(m3u.begin(), m3u.end())),
           "a throwing read: the list is written");
    CoreRig first(d);
    expect(first.start() && first.scan(), "a throwing read: two songs scanned");
}

bool list_add(CoreRig& r, w::Call& add)
{
    fp::Shelf& s = r.core->shelf();
    if (!wait_until([&]() { return ready(r) && song_total(r) == 2 && !s.scanning() && !s.scan_queued(); }, 10000))
        return false;
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Playlists;
    q.count = 10;
    w::Answer a;
    std::vector<int64_t> songs = song_ids(r);
    if (!r.core->query(uint32_t(r.generation()), q, a) || !a.page.on || a.page.v.rows.size() != 1 ||
        !a.page.v.rows[0].writable || songs.empty())
        return false;
    add.tag = w::Call::PlaylistAdd;
    add.id = a.page.v.rows[0].id;
    add.ids = {songs[0]};
    return true;
}

void a_list_edit_that_throws_answers_an_internal_fault_with_its_text()
{
    Dirs d;
    throwing_list(d);
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    ThrowFs fs(d.tree, roots, false);
    CoreRig r(d, &fs, &roots);
    w::Call add;
    expect(r.start() && list_add(r, add), "a throwing read: the list scanned");
    fs.arm();
    w::Reply x = r.call(add);
    expect(x.tag == w::Reply::Failed && x.fault == w::Fault::Internal && x.message == "threw",
           "an add whose read throws answers an internal fault with its text");
}

class UnwrittenRoots : public fp::RootTable {
public:
    std::vector<w::Root> list(bool = false) const override { return {}; }
    fp::RootAdd add(const std::string&, std::string& err) override
    {
        err = "roots not written: disk";
        return fp::RootAdd::Unwritten;
    }
    bool remove(const std::string&) override { return false; }
};

void a_root_the_table_cannot_write_is_refused_with_its_line()
{
    Dirs d;
    UnwrittenRoots roots;
    CoreRig r(d, nullptr, &roots);
    expect(r.start(), "core starts over a table that cannot write");
    fp::Shelf& s = r.core->shelf();
    expect(wait_until([&]() { return ready(r) && !s.scanning() && !s.scan_queued(); }, 10000), "the start scan ended");
    uint32_t scans = s.scans_done();
    w::Call add;
    add.tag = w::Call::AddRoot;
    add.uri = "content://tree/primary%3AMusic%2FTones";
    w::Reply x = r.call(add);
    expect(x.tag == w::Reply::Failed && x.fault == w::Fault::Refused && x.message == "roots not written: disk",
           "a root the table cannot write is refused with its line, " + x.message);
    expect(r.core->items()[1].roots.empty(), "no root listed");
    expect(!s.scanning() && !s.scan_queued() && s.scans_done() == scans, "no rescan started");
}

void an_allocation_failure_in_a_call_ends_the_core()
{
    Dirs d;
    int pipefd[2];
    if (pipe(pipefd) != 0) {
        fail("allocation: pipe");
        return;
    }
    pid_t pid = fork();
    if (pid == 0) {
        close(pipefd[0]);
        rlimit none{0, 0};
        setrlimit(RLIMIT_CORE, &none);
        throwing_list(d);
        fp::FileRoots roots(d.files + "/roots.bin", d.tree);
        ThrowFs fs(d.tree, roots, true);
        CoreRig r(d, &fs, &roots);
        w::Call add;
        if (!r.start() || !list_add(r, add))
            _exit(3);
        fs.arm();
        char b = 1;
        if (write(pipefd[1], &b, 1) != 1)
            _exit(3);
        int64_t id = r.next++;
        r.core->post(id, add);
        w::Reply got;
        _exit(r.seen.reply(id, got, 5000) ? 0 : 2);
    }
    close(pipefd[1]);
    char b = 0;
    ssize_t n = read(pipefd[0], &b, 1);
    close(pipefd[0]);
    int status = 0;
    pid_t done = 0;
    wait_until(
        [&]() {
            done = waitpid(pid, &status, WNOHANG);
            return done != 0;
        },
        10000);
    if (done == 0) {
        kill(pid, SIGKILL);
        waitpid(pid, &status, 0);
    }
    expect(n == 1, "allocation: the child armed the throw");
    expect(done == pid && WIFSIGNALED(status) && WTERMSIG(status) == SIGABRT,
           "allocation: a bad_alloc in a call ends the core by SIGABRT, status " + std::to_string(status));
}

void good_second(Dirs& d)
{
    unlink((d.tree + "/r0/Tones/01 a.mp3").c_str());
    unlink((d.tree + "/r0/Tones/02 b.mp3").c_str());
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/01 good.mp3");
}

void empty_first(Dirs& d)
{
    good_second(d);
    expect(write_empty_wav(d.tree + "/r0/Tones/00 empty.wav"), "the empty wav is written");
}

int64_t song_at(CoreRig& r, const std::string& part)
{
    for (int64_t id : song_ids(r)) {
        w::Query q;
        q.tag = w::Query::Info;
        q.id = id;
        w::Answer a;
        if (r.core->query(uint32_t(r.generation()), q, a) && a.info.on &&
            a.info.v.path.find(part) != std::string::npos)
            return id;
    }
    return 0;
}

bool play_ids(CoreRig& r, std::vector<int64_t> ids)
{
    w::Call c;
    c.tag = w::Call::Play;
    c.ids = std::move(ids);
    return r.call(c).tag == w::Reply::Done;
}

void an_empty_entry_then_a_failing_open_raises()
{
    Dirs d;
    empty_first(d);
    copy_file(g_fixtures + "/s48v.mp3", d.tree + "/r0/Tones/01 good.mp3");
    CoreRig r(d);
    r.stream->max_rate = 44100;
    expect(r.start() && r.scan(), "empty entry scans two songs");
    int64_t empty = song_at(r, "00 empty.wav"), good = song_at(r, "01 good.mp3");
    expect(empty && good, "premise: the empty wav and the good song are listed");
    expect(play_ids(r, {empty, good}), "the empty entry plays first");
    expect(wait_until([&]() { return r.seen.count(w::Event::Failed) == 1; }, 3000),
           "the next song's refused open after an entry with no frames raises");
    expect(wait_until([&]() { return !r.core->state().playing; }, 3000), "the queue ends");
    std::lock_guard<std::mutex> l(r.seen.mu);
    expect(std::any_of(r.seen.events.begin(), r.seen.events.end(),
                       [good](const w::Event& e) {
                           return e.tag == w::Event::Failed && e.track == good && e.message == "rate refined away";
                       }),
           "the failed track is the good song, refined away");
}

struct Heard {
    std::mutex mu;
    std::vector<fa::EngineEvent::Type> types;
    std::vector<uint32_t> decoding;

    void listen(CoreRig& r)
    {
        r.hook = [this](const fa::EngineEvent& ev) {
            std::lock_guard<std::mutex> l(mu);
            types.push_back(ev.type);
            if (ev.type == fa::EngineEvent::Decoding)
                decoding.push_back(ev.track);
        };
    }
    size_t count(fa::EngineEvent::Type t)
    {
        std::lock_guard<std::mutex> l(mu);
        return size_t(std::count(types.begin(), types.end(), t));
    }
    size_t decodings()
    {
        std::lock_guard<std::mutex> l(mu);
        return decoding.size();
    }
    bool before(fa::EngineEvent::Type first, fa::EngineEvent::Type then)
    {
        std::lock_guard<std::mutex> l(mu);
        auto f = std::find(types.begin(), types.end(), first);
        return f != types.end() && std::find(f, types.end(), then) != types.end() &&
               std::find(types.begin(), f, then) == f;
    }
};

size_t started_of(CoreRig& r, int64_t id)
{
    std::lock_guard<std::mutex> l(r.seen.mu);
    return size_t(std::count_if(r.seen.events.begin(), r.seen.events.end(),
                                [id](const w::Event& e) { return e.tag == w::Event::Started && e.track == id; }));
}

std::string failed_word(CoreRig& r)
{
    std::lock_guard<std::mutex> l(r.seen.mu);
    for (const w::Event& e : r.seen.events)
        if (e.tag == w::Event::Failed)
            return e.message;
    return "";
}

int64_t anchor_now_ms(const w::State& s)
{
    if (!s.anchor.rate)
        return -1;
    int64_t ms = s.anchor.frame * 1000 / s.anchor.rate;
    if (s.anchor.running)
        ms += (boot_ns() - s.anchor.elapsed_ns) / 1000000;
    return s.anchor.duration_ms > 0 ? std::min(ms, s.anchor.duration_ms) : ms;
}

bool anchor_runs(CoreRig& r, const w::State& first, std::string& how)
{
    int64_t a = anchor_now_ms(first);
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    int64_t b = anchor_now_ms(r.core->state());
    how = std::to_string(a) + " ms then " + std::to_string(b) + " ms";
    return a >= 0 && b - a >= 200;
}

bool shown_at(CoreRig& r, int32_t index, int64_t id, w::State& s)
{
    s = r.core->state();
    return s.index == index && s.track.on && s.track.v == id;
}

void the_song_after_is_shown(Dirs& d, const std::string& first, const std::string& name, const std::string& why)
{
    Heard h;
    CoreRig r(d);
    h.listen(r);
    expect(r.start() && r.scan(), name + " scans two songs");
    int64_t silent = song_at(r, first), good = song_at(r, "01 good.mp3");
    expect(silent && good, "premise: " + name + ": the first entry and the good song are listed");
    expect(play_ids(r, {silent, good}), name + ": the first entry plays first");
    expect(wait_until([&]() { return h.count(fa::EngineEvent::Started) > 0; }, 3000),
           "premise: " + name + ": the engine starts the good song");
    expect(h.count(fa::EngineEvent::DecodeFailed) == 0, "premise: " + name + ": the first entry fails no decode");
    expect(wait_until([&]() { return started_of(r, good) > 0; }, 3000),
           name + ": a Started event of the good song" + why);
    w::State s;
    bool shown = shown_at(r, 1, good, s);
    expect(shown, name + ": the good song shown at index 1, index " + std::to_string(s.index) + why);
    std::string how;
    bool runs = anchor_runs(r, s, how);
    expect(runs, name + ": the anchor runs, " + how);
    expect(r.seen.count(w::Event::Started) == 1 && r.seen.count(w::Event::Failed) == 0,
           name + ": one Started and no Failed, " + std::to_string(r.seen.count(w::Event::Started)) + " started, " +
               std::to_string(r.seen.count(w::Event::Failed)) + " failed");
}

void a_track_after_an_empty_entry_is_shown()
{
    Dirs d;
    empty_first(d);
    the_song_after_is_shown(d, "00 empty.wav", "empty wav",
                            "; Session::handle takes the Started of a fed key after an entry with no frames, the run "
                            "count 1 below the 2 rows");
}

void a_track_after_a_zero_sample_flac_is_shown()
{
    Dirs d;
    good_second(d);
    expect(write_zero_flac(d.tree + "/r0/Tones/00 zero.flac"), "the zero sample flac is written");
    the_song_after_is_shown(d, "00 zero.flac", "zero sample flac", "");
}

void a_track_after_an_empty_info_mp3_is_shown()
{
    Dirs d;
    good_second(d);
    expect(write_info_only_mp3(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/00 info.mp3"),
           "the info frame mp3 with a frame count of 0 is written");
    the_song_after_is_shown(d, "00 info.mp3", "empty info mp3", "");
}

void a_track_after_a_failed_first_open_is_shown()
{
    Dirs d;
    CoreRig r(d);
    r.stream->max_rate = 44100;
    expect(r.start() && r.scan(), "failed first open scans two songs");
    int64_t a = song_at(r, "01 a.mp3"), b = song_at(r, "02 b.mp3");
    expect(a && b, "premise: the two songs are listed");
    expect(play_ids(r, {b, a}), "the refused song plays first");
    expect(wait_until([&]() { return r.seen.count(w::Event::Failed) == 1; }, 3000), "the first song's open fails");
    expect(wait_until([&]() { return started_of(r, a) > 0; }, 3000), "a Started event of the second song");
    w::State s;
    bool shown = shown_at(r, 1, a, s);
    expect(shown, "the second song shown at index 1, index " + std::to_string(s.index));
    std::string how;
    bool runs = anchor_runs(r, s, how);
    expect(runs, "the anchor runs after a failed first open, " + how);
    std::lock_guard<std::mutex> l(r.seen.mu);
    expect(std::any_of(r.seen.events.begin(), r.seen.events.end(),
                       [b](const w::Event& e) {
                           return e.tag == w::Event::Failed && e.track == b && e.message == "rate refined away";
                       }),
           "the failed track is the first song, refined away");
    size_t started = size_t(std::count_if(r.seen.events.begin(), r.seen.events.end(),
                                          [](const w::Event& e) { return e.tag == w::Event::Started; }));
    expect(started == 1, "one Started after a failed first open, " + std::to_string(started));
}

void the_run_after_an_empty_entry_is_shown_and_driven()
{
    Dirs d;
    empty_first(d);
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/02 good.mp3");
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/03 good.mp3");
    CoreRig r(d);
    expect(r.start() && r.scan(4), "the run scans four songs");
    int64_t empty = song_at(r, "00 empty.wav"), g1 = song_at(r, "01 good.mp3"), g2 = song_at(r, "02 good.mp3"),
            g3 = song_at(r, "03 good.mp3");
    expect(empty && g1 && g2 && g3, "premise: the empty wav and the three good songs are listed");
    expect(play_ids(r, {empty, g1, g2, g3}), "the run plays from the empty entry");
    w::State s;
    bool first = wait_until([&]() { return started_of(r, g1) > 0; }, 3000) && shown_at(r, 1, g1, s);
    expect(first, "the first good song shown at index 1, index " + std::to_string(s.index));
    w::Call n;
    n.tag = w::Call::Next;
    expect(r.call(n).tag == w::Reply::Done, "the next answers");
    bool next = wait_until([&]() { return started_of(r, g2) > 0; }, 3000) && shown_at(r, 2, g2, s);
    expect(next, "the next shows the second good song at index 2, index " + std::to_string(s.index));
    size_t second = started_of(r, g2);
    w::Call seek;
    seek.tag = w::Call::Seek;
    seek.pos_ms = 500;
    expect(r.call(seek).tag == w::Reply::Done, "the seek answers");
    s = r.core->state();
    int64_t ms = anchor_now_ms(s);
    expect(s.track.on && s.track.v == g2 && ms >= 450 && ms <= 500 + fp::kPollMs,
           "the seek lands in the second good song, " + std::to_string(ms) + " ms");
    bool third = wait_until([&]() { return started_of(r, g3) > 0; }, 3000) && shown_at(r, 3, g3, s);
    expect(third, "the third good song shown at index 3, index " + std::to_string(s.index));
    expect(started_of(r, empty) == 0 && started_of(r, g1) == 1 && second == 1 && started_of(r, g3) == 1,
           "one Started per shown track, " + std::to_string(started_of(r, g1)) + ", " + std::to_string(second) +
               ", " + std::to_string(started_of(r, g3)));
}

void a_failed_first_usb_open_shows_the_next()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    Heard h;
    CoreRig r(d, nullptr, nullptr, &dac);
    h.listen(r);
    r.bus->rates = {48000};
    expect(r.start() && r.scan(), "usb first scans two songs");
    int64_t a = song_at(r, "01 a.mp3"), b = song_at(r, "02 b.mp3");
    expect(a && b, "premise: the 44100 and the 48000 songs are listed");
    to_output(r, w::Output::Usb);
    expect(play_ids(r, {a, b}), "the 44100 song plays first on usb");
    expect(wait_until([&]() { return r.seen.count(w::Event::Failed) == 1; }, 8000), "the first usb open fails");
    expect(failed_word(r) == "rate not offered", "premise: the first failure reads rate not offered, " +
                                                     failed_word(r));
    expect(wait_until([&]() { return h.before(fa::EngineEvent::OpenFailed, fa::EngineEvent::Opened); }, 3000),
           "premise: an open follows the failed one");
    expect(wait_until([&]() { return started_of(r, b) > 0; }, 3000), "a Started event of the 48000 song");
    w::State s;
    bool shown = shown_at(r, 1, b, s);
    expect(shown, "the 48000 song shown at index 1, index " + std::to_string(s.index));
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(r.seen.count(w::Event::Failed) == 1 && r.seen.count(w::Event::Started) == 1 &&
               !r.seen.saw(w::Event::OutputLost),
           "one Failed, one Started and no lost output, " + std::to_string(r.seen.count(w::Event::Failed)) +
               " failed, " + std::to_string(r.seen.count(w::Event::Started)) + " started");
}

void a_decode_failure_first_is_shown_as_before()
{
    Dirs d;
    good_second(d);
    expect(write_file(d.tree + "/r0/Tones/00 junk.flac", {'j', 'u', 'n', 'k'}), "the junk flac is written");
    Heard h;
    CoreRig r(d);
    h.listen(r);
    expect(r.start() && r.scan(), "junk scans two songs");
    int64_t junk = song_at(r, "00 junk.flac"), good = song_at(r, "01 good.mp3");
    expect(junk && good, "premise: the junk flac and the good song are listed");
    expect(play_ids(r, {junk, good}), "the junk entry plays first");
    expect(wait_until([&]() { return started_of(r, good) > 0; }, 3000), "a Started event of the good song");
    expect(h.before(fa::EngineEvent::DecodeFailed, fa::EngineEvent::Started),
           "premise: the junk entry's decode failure comes before the next Started");
    w::State s;
    bool shown = shown_at(r, 1, good, s);
    expect(shown, "the good song shown at index 1, index " + std::to_string(s.index));
    expect(r.seen.count(w::Event::Failed) == 1 && failed_word(r) == "decode failed",
           "the junk entry fails with decode failed, " + failed_word(r));
}

std::string fails_text(const w::Fails& f)
{
    return "seq " + std::to_string(f.seq) + ", card " + std::to_string(f.card_seq) + ", run " + std::to_string(f.run) +
           ", run_n " + std::to_string(f.run_n) + ", title " + f.title;
}

void failed_tracks_count_in_runs_with_the_last_title()
{
    Dirs d;
    good_second(d);
    expect(write_file(d.tree + "/r0/Tones/00 junk.flac", {'j', 'u', 'n', 'k'}), "the junk flac is written");
    expect(write_file(d.tree + "/r0/Tones/00 worn.flac", {'w', 'o', 'r', 'n'}), "the worn flac is written");
    CoreRig r(d);
    expect(r.start() && r.scan(3), "junk scans three songs");
    int64_t junk = song_at(r, "00 junk.flac"), worn = song_at(r, "00 worn.flac"), good = song_at(r, "01 good.mp3");
    expect(junk && worn && good, "premise: the two junk flacs and the good song are listed");
    w::Fails f = r.core->state().fails;
    expect(f == w::Fails(), "no fail before a play, " + fails_text(f));
    expect(play_ids(r, {junk, worn, good}), "the two junk entries play first");
    expect(wait_until([&]() { return started_of(r, good) > 0 && r.core->state().fails.seq == 2; }, 3000),
           "a Started event of the good song after two fails");
    f = r.core->state().fails;
    expect(f.card_seq == 2 && f.run == 1 && f.run_n == 2 && f.title == "00 worn" && f.card,
           "two fails in one run titled by the last (funeOS player/ui/player.cpp Player::count_fail :2092-2111, "
           "v0.4.5), " + fails_text(f));
    expect(play_ids(r, {junk, good}), "the junk entry plays first again");
    expect(wait_until([&]() { return started_of(r, good) > 1 && r.core->state().fails.seq == 3; }, 3000),
           "a second Started event of the good song after a third fail");
    f = r.core->state().fails;
    expect(f.card_seq == 3 && f.run == 2 && f.run_n == 1 && f.title == "00 junk",
           "a fail after a start opens a new run, " + fails_text(f));
}

void a_next_while_expecting_shows_the_slot_it_lands_on()
{
    Dirs d;
    expect(write_empty_wav(d.tree + "/r0/Tones/00 empty.wav"), "the empty wav is written");
    Heard h;
    CoreRig r(d);
    h.listen(r);
    r.stream->hold_at = 1;
    expect(r.start() && r.scan(3), "next while expecting scans three songs");
    int64_t empty = song_at(r, "00 empty.wav"), a = song_at(r, "01 a.mp3"), b = song_at(r, "02 b.mp3");
    expect(empty && a && b, "premise: the empty wav and the two songs are listed");
    expect(play_ids(r, {empty, a, b}), "the empty entry plays first");
    expect(wait_until([&]() { return h.decodings() >= 2 && r.stream->opens == 1; }, 3000),
           "premise: the decoder is past the empty entry and the first open is held, " +
               std::to_string(h.decodings()) + " decoding, " + std::to_string(r.stream->opens.load()) + " opens");
    expect(h.count(fa::EngineEvent::Started) == 0 && !r.seen.saw(w::Event::Started),
           "premise: no Started before the next");
    w::Call n;
    n.tag = w::Call::Next;
    expect(r.call(n).tag == w::Reply::Done, "the next answers");
    r.stream->let_go();
    expect(wait_until([&]() { return r.stream->held_ms >= 0; }, 1000) && r.stream->held_ms < 3000,
           "the held open ended within 3 s, inside its 4 s bound, " + std::to_string(r.stream->held_ms.load()) + " ms");
    w::State s;
    bool landed = wait_until([&]() { return started_of(r, a) > 0; }, 3000) && shown_at(r, 1, a, s);
    expect(landed, "the next lands on the song after the empty entry, index " + std::to_string(s.index));
    expect(wait_until([&]() { return started_of(r, b) > 0; }, 3000), "the held song plays into the song after");
    std::vector<int64_t> order;
    {
        std::lock_guard<std::mutex> l(r.seen.mu);
        for (const w::Event& e : r.seen.events)
            if (e.tag == w::Event::Started)
                order.push_back(int64_t(e.track));
    }
    size_t held = started_of(r, a);
    expect(!order.empty() && order.front() == a && started_of(r, empty) == 0,
           "no Started of the empty entry, the held song's before the song after, " +
               std::to_string(started_of(r, empty)) + " and " + std::to_string(started_of(r, b)) + ", " +
               std::to_string(held) + " Started of the held song");
}

void set_repeat(CoreRig& r, w::Repeat m)
{
    w::Call c;
    c.tag = w::Call::SetRepeat;
    c.mode = m;
    r.call(c);
}

void call_tag(CoreRig& r, w::Call::Tag t)
{
    w::Call c;
    c.tag = t;
    r.call(c);
}

int64_t thread_cpu_ms(const std::string& name, int* found = nullptr)
{
    int64_t ticks = 0;
    if (found)
        *found = 0;
    DIR* dir = opendir("/proc/self/task");
    if (!dir)
        return -1;
    while (dirent* e = readdir(dir)) {
        if (e->d_name[0] == '.')
            continue;
        std::vector<uint8_t> b = file_bytes(std::string("/proc/self/task/") + e->d_name + "/stat");
        std::string line(b.begin(), b.end());
        size_t open = line.find('('), close = line.rfind(')');
        if (open == std::string::npos || close == std::string::npos || line.substr(open + 1, close - open - 1) != name)
            continue;
        if (found)
            (*found)++;
        std::vector<std::string> f;
        size_t at = close + 2;
        while (at < line.size()) {
            size_t sp = line.find(' ', at);
            f.push_back(line.substr(at, sp == std::string::npos ? std::string::npos : sp - at));
            at = sp == std::string::npos ? line.size() : sp + 1;
        }
        if (f.size() > 12)
            ticks += std::atoll(f[11].c_str()) + std::atoll(f[12].c_str());
    }
    closedir(dir);
    return ticks * 1000 / sysconf(_SC_CLK_TCK);
}

struct Tally {
    std::atomic<uint64_t> decoding{0}, open_failed{0}, started{0}, decode_failed{0};
    std::atomic<uint32_t> run{0};
    std::atomic<int64_t> first_frame{-1};

    void listen(CoreRig& r)
    {
        r.hook = [this](const fa::EngineEvent& ev) {
            if (ev.type == fa::EngineEvent::Decoding)
                decoding++;
            if (ev.type == fa::EngineEvent::OpenFailed)
                open_failed++;
            if (ev.type == fa::EngineEvent::DecodeFailed || ev.type == fa::EngineEvent::ReadFailed)
                decode_failed++;
            if (ev.type == fa::EngineEvent::Decoding || ev.type == fa::EngineEvent::OpenFailed ||
                ev.type == fa::EngineEvent::DecodeFailed || ev.type == fa::EngineEvent::ReadFailed) {
                uint32_t was = run;
                while (ev.delay > was && !run.compare_exchange_weak(was, ev.delay)) {
                }
            }
            if (ev.type == fa::EngineEvent::Started) {
                int64_t none = -1;
                first_frame.compare_exchange_strong(none, int64_t(ev.frame));
                started++;
            }
        };
    }
};

bool quiet(Tally& t, int64_t stop_ms, std::string& how, const std::string& tag)
{
    int decs = 0, ctls = 0;
    thread_cpu_ms("fd-decode", &decs);
    thread_cpu_ms("fp-ctl", &ctls);
    expect(decs > 0 && ctls > 0, tag + "premise: the fd-decode and fp-ctl threads were found in /proc/self/task, " +
                                     std::to_string(decs) + " and " + std::to_string(ctls));
    auto until = [](int64_t ms) {
        int64_t wait = ms - mono_ms();
        if (wait > 0)
            std::this_thread::sleep_for(std::chrono::milliseconds(wait));
    };
    until(stop_ms + 200);
    uint64_t d0 = t.decoding, f0 = t.open_failed;
    int64_t dec0 = thread_cpu_ms("fd-decode"), ctl0 = thread_cpu_ms("fp-ctl");
    until(stop_ms + 1200);
    uint64_t d = t.decoding - d0, f = t.open_failed - f0;
    int64_t dec = thread_cpu_ms("fd-decode") - dec0, ctl = thread_cpu_ms("fp-ctl") - ctl0;
    how = std::to_string(d) + " decoding, " + std::to_string(f) + " open failures, fd-decode " + std::to_string(dec) +
          " ms, fp-ctl " + std::to_string(ctl) + " ms";
    return dec0 >= 0 && d == 0 && f == 0 && dec < 50 && ctl < 50;
}

bool stopped_within(CoreRig& r, int64_t ms, int64_t& at)
{
    bool ok = wait_until([&]() { return !r.core->state().playing; }, ms);
    at = mono_ms();
    return ok;
}

size_t failed_with(CoreRig& r, const std::string& word, int64_t id = 0)
{
    std::lock_guard<std::mutex> l(r.seen.mu);
    return size_t(std::count_if(r.seen.events.begin(), r.seen.events.end(), [&](const w::Event& e) {
        return e.tag == w::Event::Failed && e.message == word && (!id || e.track == id);
    }));
}

std::vector<int64_t> failed_tracks(CoreRig& r)
{
    std::lock_guard<std::mutex> l(r.seen.mu);
    std::vector<int64_t> out;
    for (const w::Event& e : r.seen.events)
        if (e.tag == w::Event::Failed)
            out.push_back(e.track);
    return out;
}

void only_empties(Dirs& d, int n, const std::string& tag)
{
    unlink((d.tree + "/r0/Tones/01 a.mp3").c_str());
    unlink((d.tree + "/r0/Tones/02 b.mp3").c_str());
    for (int i = 0; i < n; i++)
        expect(write_empty_wav(d.tree + "/r0/Tones/0" + std::to_string(i) + " empty.wav"),
               tag + "the empty wav is written");
}

bool spin_plays(CoreRig& r, Tally& t, const std::vector<std::string>& parts, w::Repeat m, const std::string& tag,
                std::vector<int64_t>& ids)
{
    t.listen(r);
    bool ok = r.start() && r.scan(int32_t(parts.size()));
    expect(ok, tag + "the queue scans " + std::to_string(parts.size()) + " songs");
    ids.clear();
    for (const std::string& p : parts) {
        ids.push_back(song_at(r, p));
        expect(ids.back() != 0, tag + "premise: " + p + " is listed");
    }
    set_repeat(r, m);
    bool played = play_ids(r, ids);
    expect(played, tag + "the queue plays");
    return ok && played;
}

void empty_tracks_on_repeat_stop(int n, w::Repeat m, const std::string& tag)
{
    Dirs d;
    only_empties(d, n, tag);
    Tally t;
    CoreRig r(d);
    std::vector<std::string> parts;
    for (int i = 0; i < n; i++)
        parts.push_back("0" + std::to_string(i) + " empty.wav");
    std::vector<int64_t> ids;
    spin_plays(r, t, parts, m, tag, ids);
    int64_t at;
    bool stopped = stopped_within(r, 3000, at);
    expect(stopped && t.decoding >= 2, tag + "premise: the run decodes, " + std::to_string(t.decoding.load()) +
                                           " decoding");
    expect(stopped, tag + "the run with no record stops");
    std::string how;
    expect(quiet(t, at, how, tag), tag + "quiet after the stop, " + how);
    expect(r.seen.count(w::Event::Failed) == 0,
           tag + "the stop raises no Failed, " + std::to_string(r.seen.count(w::Event::Failed)) + " failed");
    std::this_thread::sleep_for(std::chrono::milliseconds(1000));
    expect(r.seen.count(w::Event::Failed) == 0 && !r.core->state().playing, tag + "still stopped 1 s later");
}

void an_empty_track_on_repeat_one_stops()
{
    empty_tracks_on_repeat_stop(1, w::Repeat::One, "spin1: ");
}

void two_empty_tracks_on_repeat_all_stop()
{
    empty_tracks_on_repeat_stop(2, w::Repeat::All, "spin2: ");
}

void failing_opens_on_repeat_all_stop_after_one_pass()
{
    const std::string tag = "spin3: ";
    {
        Dirs d;
        copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/02 b.mp3");
        Tally t;
        CoreRig r(d);
        r.stream->max_rate = 32000;
        std::vector<int64_t> ids;
        spin_plays(r, t, {"01 a.mp3", "02 b.mp3"}, w::Repeat::All, tag, ids);
        int64_t at;
        bool stopped = stopped_within(r, 2000, at);
        expect(stopped, tag + "refused opens on repeat all stop within 2 s");
        std::string how;
        expect(quiet(t, at, how, tag), tag + "quiet after the stop, " + how);
        std::vector<int64_t> f = failed_tracks(r);
        std::sort(f.begin(), f.end());
        std::vector<int64_t> want = ids;
        std::sort(want.begin(), want.end());
        expect(f == want && failed_with(r, "rate refined away") == 2 && !r.seen.saw(w::Event::OutputLost),
               tag + "one Failed per track, the second raised before the stop, no lost output, " +
                   std::to_string(f.size()) + " failed");
    }
    {
        Dirs d;
        unlink((d.tree + "/r0/Tones/02 b.mp3").c_str());
        Tally t;
        CoreRig r(d);
        r.stream->max_rate = 32000;
        std::vector<int64_t> ids;
        spin_plays(r, t, {"01 a.mp3"}, w::Repeat::One, tag, ids);
        int64_t at;
        bool stopped = stopped_within(r, 2000, at);
        expect(stopped, tag + "a refused open on repeat one stops within 2 s");
        std::string how;
        expect(quiet(t, at, how, tag), tag + "quiet after the repeat one stop, " + how);
        expect(r.seen.count(w::Event::Failed) == 1 && failed_with(r, "rate refined away", ids[0]) == 1,
               tag + "one Failed on repeat one, " + std::to_string(r.seen.count(w::Event::Failed)));
    }
}

void a_resume_after_a_stop_plays_and_stops_again()
{
    const std::string tag = "spin4: ";
    Dirs d;
    only_empties(d, 1, tag);
    Tally t;
    CoreRig r(d);
    std::vector<int64_t> ids;
    spin_plays(r, t, {"00 empty.wav"}, w::Repeat::One, tag, ids);
    int64_t at;
    expect(stopped_within(r, 3000, at), tag + "premise: the first run stops");
    std::string how;
    quiet(t, at, how, tag);
    uint64_t before = t.decoding;
    call_tag(r, w::Call::Resume);
    expect(wait_until([&]() { return t.decoding > before; }, 3000), tag + "premise: the resume decodes again");
    expect(wait_until([&]() { return t.decoding >= before + 2; }, 3000) && stopped_within(r, 3000, at),
           tag + "the resumed run stops again");
    expect(quiet(t, at, how, tag), tag + "quiet after the second stop, " + how);
    expect(r.seen.count(w::Event::Failed) == 0,
           tag + "no Failed in all, " + std::to_string(r.seen.count(w::Event::Failed)));
}

void the_queue_end_reads_the_last_row_at_its_start()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), "queue end: two songs scanned");
    expect(play_at(r, 1) && r.playing(5000), "queue end: the last song plays");
    expect(wait_until([&]() { return !r.core->state().playing; }, 5000), "queue end: the queue ends");
    w::State s = r.core->state();
    expect(s.index == 1 && s.anchor.frame == 0 && !s.anchor.running && !s.playing && s.queue_size == 2,
           "queue end: the last row at frame 0, stopped, at frame " + std::to_string(s.anchor.frame));
    size_t started = r.seen.count(w::Event::Started);
    call_tag(r, w::Call::Stop);
    s = r.core->state();
    expect(s.index == 1 && s.anchor.frame == 0 && !s.anchor.running && !s.playing && s.queue_size == 2,
           "queue end: a stop keeps the last row at frame 0, at frame " + std::to_string(s.anchor.frame));
    expect(!wait_until([&]() { return r.seen.count(w::Event::Started) > started; }, 300),
           "queue end: nothing starts after the stop");
    call_tag(r, w::Call::Resume);
    expect(wait_until(
               [&]() {
                   s = r.core->state();
                   return s.playing && s.anchor.running;
               },
               3000) &&
               s.index == 1 && anchor_ms(s) < 1000,
           "queue end: a play restarts the last row from its start, at " + std::to_string(anchor_ms(s)) + " ms");
}

void a_prev_after_the_queue_end_with_no_row_before_reads_its_start()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), "one row end: two songs scanned");
    int64_t id = song_at(r, "02 b.mp3");
    expect(id && play_ids(r, {id}) && r.playing(5000), "one row end: the one row plays");
    expect(wait_until([&]() { return !r.core->state().playing; }, 5000), "one row end: the queue ends");
    call_tag(r, w::Call::Prev);
    w::State s = r.core->state();
    expect(s.queue_size == 1 && s.index == 0 && s.anchor.frame == 0 && !s.playing,
           "one row end: a prev keeps the row at frame 0, at frame " + std::to_string(s.anchor.frame));
}

void a_prev_after_the_queue_end_plays_the_row_before()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), "prev at the end: two songs scanned");
    expect(play_at(r, 1) && r.playing(5000), "prev at the end: the last song plays");
    expect(wait_until([&]() { return !r.core->state().playing; }, 5000), "prev at the end: the queue ends");
    call_tag(r, w::Call::Prev);
    w::State s;
    expect(wait_until(
               [&]() {
                   s = r.core->state();
                   return s.playing && s.anchor.running;
               },
               3000) &&
               s.index == 0 && anchor_ms(s) < 1000,
           "prev at the end: the row before plays from its start, at " + std::to_string(anchor_ms(s)) + " ms");
}

void an_add_at_the_queue_end_starts_a_new_queue_paused_at_its_first_row()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), "add at the end: two songs scanned");
    int64_t a = song_at(r, "01 a.mp3");
    int64_t b = song_at(r, "02 b.mp3");
    expect(a && b && play_ids(r, {b}) && r.playing(5000), "add at the end: the one row plays");
    expect(wait_until([&]() { return !r.core->state().playing; }, 5000), "add at the end: the queue ends");
    w::State s = r.core->state();
    expect(s.queue_size == 1 && s.index == 0 && s.anchor.frame == 0 && !s.origin.on,
           "add at the end: premise: the one row at frame 0, no origin, at frame " + std::to_string(s.anchor.frame));
    w::Call add;
    add.tag = w::Call::EnqueueListing;
    add.listing.tag = w::Listing::Songs;
    add.generation = r.generation();
    w::Reply n = r.call(add);
    expect(n.tag == w::Reply::Id && n.value == 2,
           "add at the end: the listing add answers its two rows, " + std::to_string(n.value));
    s = r.core->state();
    expect(s.queue_size == 2 && s.index == 0 && s.track.on && s.track.v == a && s.anchor.frame == 0 &&
               !s.anchor.running && !s.playing,
           "add at the end: a new queue paused at its first row, " + std::to_string(s.queue_size) + " rows at index " +
               std::to_string(s.index));
    expect(s.origin.on && s.origin.v.tag == w::Listing::Songs, "add at the end: the origin is the listing added");
    w::Call next;
    next.tag = w::Call::PlayNext;
    next.ids = {b};
    n = r.call(next);
    expect(n.tag == w::Reply::Id && n.value == 1,
           "add at the end: the play next answers its row, " + std::to_string(n.value));
    s = r.core->state();
    expect(s.queue_size == 3 && s.index == 0,
           "add at the end: a play next on the paused queue appends, " + std::to_string(s.queue_size) + " rows");
    call_tag(r, w::Call::Resume);
    expect(wait_until(
               [&]() {
                   s = r.core->state();
                   return s.playing && s.anchor.running;
               },
               3000) &&
               s.index == 0 && s.track.on && s.track.v == a && anchor_ms(s) < 1000,
           "add at the end: a play plays the first row from its start, at " + std::to_string(anchor_ms(s)) + " ms");
}

bool plays_throughout(CoreRig& r, int64_t ms, std::string& how)
{
    int64_t until = mono_ms() + ms;
    int samples = 0;
    while (mono_ms() < until) {
        samples++;
        if (!r.core->state().playing) {
            how = "not playing at sample " + std::to_string(samples);
            return false;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
    }
    how = std::to_string(samples) + " samples";
    return true;
}

void a_good_track_among_empty_ones_keeps_playing()
{
    const std::string tag = "spin5: ";
    Dirs d;
    only_empties(d, 2, tag);
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/02 good.mp3");
    Tally t;
    CoreRig r(d);
    std::vector<int64_t> ids;
    spin_plays(r, t, {"00 empty.wav", "01 empty.wav", "02 good.mp3"}, w::Repeat::All, tag, ids);
    std::string how;
    bool on = plays_throughout(r, 6000, how);
    expect(on, tag + "playing at every 100 ms sample, " + how);
    expect(t.started >= 3, tag + "at least 3 engine Started of the good track, " + std::to_string(t.started.load()));
    expect(r.seen.count(w::Event::Failed) == 0,
           tag + "no Failed, " + std::to_string(r.seen.count(w::Event::Failed)) + " failed, highest run " +
               std::to_string(t.run.load()));
}

void a_failing_track_beside_a_good_one_keeps_playing()
{
    const std::string tag = "spin6: ";
    Dirs d;
    Tally t;
    CoreRig r(d);
    r.stream->max_rate = 44100;
    std::vector<int64_t> ids;
    spin_plays(r, t, {"01 a.mp3", "02 b.mp3"}, w::Repeat::All, tag, ids);
    std::string how;
    bool on = plays_throughout(r, 6000, how);
    expect(on, tag + "playing at every 100 ms sample, " + how);
    std::lock_guard<std::mutex> l(r.seen.mu);
    std::vector<w::Event> ev = r.seen.events;
    auto first = std::find_if(ev.begin(), ev.end(), [](const w::Event& e) { return e.tag == w::Event::Failed; });
    expect(first != ev.end() && first->message == "rate refined away" && first->track == ids[1],
           tag + "premise: the first Failed reads rate refined away and is of 02, " +
               (first == ev.end() ? std::string("none") : first->message));
    size_t fails = 0;
    bool between = true, seen_a = true;
    for (const w::Event& e : ev) {
        if (e.tag == w::Event::Started && e.track == ids[0])
            seen_a = true;
        if (e.tag == w::Event::Failed && e.track == ids[1]) {
            if (!seen_a)
                between = false;
            seen_a = false;
            fails++;
        }
    }
    expect(fails >= 2, tag + "02 fails once per pass, " + std::to_string(fails) + " failed");
    expect(between, tag + "a Started of 01 between any two Failed of 02");
}

void an_empty_and_a_broken_track_raise_one_failed_then_stop()
{
    const std::string tag = "spin7: ";
    Dirs d;
    only_empties(d, 1, tag);
    expect(write_file(d.tree + "/r0/Tones/01 junk.flac", {'j', 'u', 'n', 'k'}), tag + "the junk flac is written");
    Tally t;
    CoreRig r(d);
    std::vector<int64_t> ids;
    spin_plays(r, t, {"00 empty.wav", "01 junk.flac"}, w::Repeat::All, tag, ids);
    int64_t at;
    bool ended = stopped_within(r, 3000, at);
    expect(ended, tag + "the run ends on the junk entry's decode failure");
    std::string how;
    expect(quiet(t, at, how, tag), tag + "quiet after the end, " + how);
    w::State s = r.core->state();
    expect(r.seen.count(w::Event::Failed) == 1 && failed_with(r, "decode failed", ids[1]) == 1,
           tag + "one Failed, decode failed of 01, " + std::to_string(r.seen.count(w::Event::Failed)) + " failed");
    expect(s.index == 0, tag + "stopped at the run's first entry, index " + std::to_string(s.index));
}

void a_paused_spin_stops_with_no_event()
{
    const std::string tag = "spin8: ";
    Dirs d;
    only_empties(d, 1, tag);
    Tally t;
    CoreRig r(d);
    std::vector<int64_t> ids;
    spin_plays(r, t, {"00 empty.wav"}, w::Repeat::One, tag, ids);
    call_tag(r, w::Call::Pause);
    expect(!r.core->state().playing, tag + "premise: paused right after the play");
    expect(wait_until([&]() { return t.decoding >= 2; }, 3000),
           tag + "premise: the paused run decodes, " + std::to_string(t.decoding.load()) + " decoding");
    std::string how;
    expect(quiet(t, mono_ms(), how, tag), tag + "the paused run stops, no wake loop, " + how);
    expect(r.seen.count(w::Event::Failed) == 0, tag + "a paused stop raises no Failed, " +
                                                    std::to_string(r.seen.count(w::Event::Failed)));
    uint64_t before = t.decoding;
    call_tag(r, w::Call::Resume);
    expect(wait_until([&]() { return t.decoding >= before + 2; }, 3000),
           tag + "premise: the resume decodes again, " + std::to_string(t.decoding - before) + " decoding");
    int64_t at;
    expect(stopped_within(r, 3000, at), tag + "the resume plays and stops again");
    expect(quiet(t, at, how, tag), tag + "quiet after the second stop, " + how);
    expect(r.seen.count(w::Event::Failed) == 0,
           tag + "no Failed after the resume, " + std::to_string(r.seen.count(w::Event::Failed)) + " failed");
}

void repeat_off_ends_as_before()
{
    const std::string tag = "spin9: ";
    for (int k = 0; k < 3; k++) {
        std::string form = tag + (k == 0 ? "(a) " : k == 1 ? "(b) " : "(c) ");
        Dirs d;
        if (k < 2)
            only_empties(d, k + 1, form);
        else
            copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/02 b.mp3");
        std::vector<std::string> parts = k == 0   ? std::vector<std::string>{"00 empty.wav"}
                                         : k == 1 ? std::vector<std::string>{"00 empty.wav", "01 empty.wav"}
                                                  : std::vector<std::string>{"01 a.mp3", "02 b.mp3"};
        Tally t;
        CoreRig r(d);
        if (k == 2)
            r.stream->max_rate = 32000;
        std::vector<int64_t> ids;
        spin_plays(r, t, parts, w::Repeat::Off, form, ids);
        expect(wait_until([&]() { return !r.core->state().playing; }, 2000), form + "the queue ends within 2 s");
        std::this_thread::sleep_for(std::chrono::milliseconds(500));
        expect(!r.seen.saw(w::Event::Ended),
               form + "no Ended, " + std::to_string(r.seen.count(w::Event::Ended)) + " ended");
        if (k == 2)
            expect(r.seen.count(w::Event::Failed) == 2 && t.run == 2,
                   form + "exactly 2 Failed with the run at 2, " + std::to_string(r.seen.count(w::Event::Failed)) +
                       " failed, run " + std::to_string(t.run.load()));
        else
            expect(r.seen.count(w::Event::Failed) == 0,
                   form + "no Failed, " + std::to_string(r.seen.count(w::Event::Failed)));
    }
}

void a_refused_usb_track_on_repeat_one_stops()
{
    const std::string tag = "spin10: ";
    Dirs d;
    unlink((d.tree + "/r0/Tones/02 b.mp3").c_str());
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    CoreRig r(d, nullptr, nullptr, &dac);
    r.bus->rates = {32000};
    expect(r.start() && r.scan(1), tag + "the usb song scans");
    set_repeat(r, w::Repeat::One);
    expect(r.play(w::Output::Usb), tag + "the song plays on usb on repeat one");
    expect(wait_until([&]() { return r.seen.count(w::Event::Failed) == 1 && !r.core->state().playing; }, 8000),
           tag + "the refused usb track fails and stops");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.seen.count(w::Event::Failed) == 1 && failed_with(r, "rate not offered") == 1 &&
               !r.seen.saw(w::Event::OutputLost) && !r.core->state().playing,
           tag + "one Failed, rate not offered, no lost output, stopped, " +
               std::to_string(r.seen.count(w::Event::Failed)) + " failed, " +
               std::to_string(r.seen.count(w::Event::OutputLost)) + " lost");
}

w::Reply remove_at(CoreRig& r, int32_t index)
{
    w::Call c;
    c.tag = w::Call::Remove;
    c.index = index;
    c.revision = r.core->state().queue_revision;
    return r.call(c);
}

void seek_to(CoreRig& r, int64_t ms)
{
    w::Call c;
    c.tag = w::Call::Seek;
    c.pos_ms = ms;
    r.call(c);
}

void the_stopped_player_resumes_where_the_user_left_it()
{
    for (char form : {'a', 'b', 'c', 'd'}) {
        const std::string tag = std::string("spin11") + form + ": ";
        Dirs d;
        empty_first(d);
        Tally t;
        CoreRig r(d);
        std::vector<int64_t> ids;
        spin_plays(r, t, {"00 empty.wav", "01 good.mp3"}, w::Repeat::One, tag, ids);
        int64_t at;
        expect(stopped_within(r, 3000, at) && t.started == 0 && t.decoding >= 2,
               tag + "premise: the run stops on the empty wav with no Started");
        if (form == 'b')
            expect(remove_at(r, 0).tag == w::Reply::Done, tag + "the remove of the current row answers");
        else
            seek_to(r, 500);
        if (form == 'a' || form == 'b') {
            if (form == 'a')
                expect(remove_at(r, 0).tag == w::Reply::Done, tag + "the remove of the current row answers");
            else
                seek_to(r, 300);
            call_tag(r, w::Call::Resume);
            int64_t want = 0;
            expect(wait_until([&]() { return t.first_frame >= 0; }, 3000) && t.first_frame == want,
                   tag + "the first Started is of 01 at frame " + std::to_string(want) + ", frame " +
                       std::to_string(t.first_frame.load()));
            continue;
        }
        if (form == 'c') {
            call_tag(r, w::Call::Clear);
        } else {
            expect(remove_at(r, 1).tag == w::Reply::Done, tag + "the remove of the good row answers");
            expect(remove_at(r, 0).tag == w::Reply::Done, tag + "the remove of the last row answers");
        }
        int64_t cleared = mono_ms();
        w::State s;
        bool stopped = wait_until(
            [&]() {
                s = r.core->state();
                return s.queue_size == 0 && !s.playing && s.anchor.frame == 0;
            },
            200);
        expect(stopped, tag + "an emptied queue ends stopped at frame 0, " + std::to_string(s.queue_size) +
                            " rows, frame " + std::to_string(s.anchor.frame));
        std::string how;
        expect(quiet(t, cleared, how, tag), tag + "quiet after the emptied queue, " + how);
    }
}

w::Call queue_call(w::Call::Tag t, int32_t index, int64_t revision)
{
    w::Call c;
    c.tag = t;
    c.index = index;
    c.revision = revision;
    return c;
}

bool play_ids_at(CoreRig& r, std::vector<int64_t> ids, int32_t index)
{
    w::Call c;
    c.tag = w::Call::Play;
    c.ids = std::move(ids);
    c.index = index;
    return r.call(c).tag == w::Reply::Done;
}

void more_songs(Dirs& d, int n)
{
    for (int i = 3; i < 3 + n; i++)
        copy_file(g_fixtures + (i % 2 ? "/s48v.mp3" : "/m44.mp3"), d.tree + "/r0/Tones/0" + std::to_string(i) + " x.mp3");
}

std::vector<int64_t> songs_by_path(CoreRig& r, const std::vector<std::string>& parts)
{
    std::vector<int64_t> ids;
    for (const std::string& p : parts)
        ids.push_back(song_at(r, p));
    return ids;
}

void play_at_plays_the_slot_and_keeps_the_queue()
{
    Dirs d;
    more_songs(d, 1);
    CoreRig r(d);
    expect(r.start() && r.scan(3), "play at: three songs scanned");
    std::vector<int64_t> ids = songs_by_path(r, {"01 a.mp3", "02 b.mp3", "03 x.mp3"});
    expect(play_ids(r, ids) && r.playing(5000), "play at: the first song plays");
    pause_play(r);
    w::State before = r.core->state();
    size_t ended = r.seen.count(w::Event::Ended), started = started_of(r, ids[2]);
    expect(before.index < 2, "play at: premise: paused before the third song, slot " + std::to_string(before.index));
    expect(r.call(queue_call(w::Call::PlayAt, 2, before.queue_revision)).tag == w::Reply::Done, "play at answers");
    expect(wait_until([&]() { return started_of(r, ids[2]) == started + 1; }, 3000),
           "play at: one Started of the third song");
    expect(r.seen.count(w::Event::Ended) == ended, "play at: no Ended");
    w::State s;
    expect(wait_until(
               [&]() {
                   s = r.core->state();
                   return s.index == 2 && s.playing && s.anchor.rate == 48000;
               },
               3000),
           "play at: playing slot 2 with the new track's rate");
    expect(anchor_now_ms(s) >= 0 && anchor_now_ms(s) < 500,
           "play at: the anchor from frame 0, " + std::to_string(anchor_now_ms(s)) + " ms");
    expect(s.queue_revision == before.queue_revision && queue_ids(r) == ids, "play at: the queue and its revision kept");
}

void play_at_with_an_old_revision_is_stale()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan() && r.play() && r.playing(5000), "play at stale: the songs play");
    pause_play(r);
    w::State before = r.core->state();
    w::Reply rep = r.call(queue_call(w::Call::PlayAt, 1 - before.index, before.queue_revision + 5));
    expect(rep.tag == w::Reply::Stale && rep.value == before.queue_revision + 5, "play at an old revision is stale");
    w::State s = r.core->state();
    expect(s.index == before.index && s.track == before.track && !s.playing,
           "play at stale: the slot and track unchanged, paused");
}

void play_at_out_of_range_changes_nothing()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan() && r.play() && r.playing(5000), "play at range: the songs play");
    pause_play(r);
    w::State before = r.core->state();
    expect(r.call(queue_call(w::Call::PlayAt, 2, before.queue_revision)).tag == w::Reply::Done &&
               r.call(queue_call(w::Call::PlayAt, -1, before.queue_revision)).tag == w::Reply::Done,
           "play at out of range answers");
    w::State s = r.core->state();
    expect(s.index == before.index && s.track == before.track && s.anchor == before.anchor && !s.playing &&
               s.queue_revision == before.queue_revision,
           "play at out of range changes nothing");
}

void play_at_after_a_spin_stop_plays_the_slot()
{
    const std::string tag = "play at spin: ";
    Dirs d;
    empty_first(d);
    Tally t;
    CoreRig r(d);
    std::vector<int64_t> ids;
    spin_plays(r, t, {"00 empty.wav", "01 good.mp3"}, w::Repeat::One, tag, ids);
    int64_t at;
    expect(stopped_within(r, 3000, at) && t.started == 0 && t.decoding >= 2,
           tag + "premise: the run stopped on the empty wav, highest run " + std::to_string(t.run.load()));
    expect(r.call(queue_call(w::Call::PlayAt, 1, r.core->state().queue_revision)).tag == w::Reply::Done,
           tag + "play at answers");
    expect(wait_until([&]() { return t.first_frame >= 0 && started_of(r, ids[1]) >= 1; }, 3000) && t.first_frame == 0,
           tag + "an engine Started of 01 at frame " + std::to_string(t.first_frame.load()));
}

void play_at_before_the_library_is_ready_plays_the_restored_queue()
{
    Dirs d;
    {
        CoreRig first(d);
        bool ok = first.start() && first.scan() && first.play() && first.playing(5000);
        w::Call p;
        p.tag = w::Call::Pause;
        first.call(p);
        ok = ok && wait_until(
                       [&]() {
                           std::vector<uint8_t> b;
                           return fd::read_file(d.files + "/state.json", b, 4096) &&
                                  std::string(b.begin(), b.end()).find("\"paused\"") != std::string::npos &&
                                  access((d.files + "/queue.ids").c_str(), F_OK) == 0;
                       },
                       3000);
        expect(ok, "play at ready: the first core played, paused and saved");
    }
    expect(unlink((d.files + "/lib/library.bin").c_str()) == 0, "play at ready: the index removed");
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    fs.close_gate();
    CoreRig r(d, &fs, &roots);
    expect(r.start() && fs.wait_blocked(10000), "play at ready: the start scan is inside r0");
    w::State s = r.core->state();
    expect(!ready(r) && s.queue_size == 2, "play at ready: not ready, the queue restored");
    w::Reply rep = r.call(queue_call(w::Call::PlayAt, 1, s.queue_revision));
    expect(rep.tag == w::Reply::Done, "play at passes the core gate");
    expect(wait_until([&]() { w::State t = r.core->state(); return t.index == 1 && t.playing; }, 5000),
           "play at plays slot 1 of the restored queue");
    fs.open_gate();
}

void play_next_at_moves_the_row_after_the_current_slot()
{
    Dirs d;
    more_songs(d, 3);
    CoreRig r(d);
    expect(r.start() && r.scan(5), "play next at: five songs scanned");
    std::vector<int64_t> ids = songs_by_path(r, {"01 a.mp3", "02 b.mp3", "03 x.mp3", "04 x.mp3", "05 x.mp3"});
    expect(play_ids_at(r, ids, 2) && r.playing(5000), "play next at: slot 2 plays");
    pause_play(r);
    expect(r.core->state().index == 2, "play next at: premise: paused on slot 2");
    expect(r.call(queue_call(w::Call::PlayNextAt, 4, r.core->state().queue_revision)).tag == w::Reply::Done,
           "play next at slot 4 answers");
    std::vector<int64_t> want = {ids[0], ids[1], ids[2], ids[4], ids[3]};
    expect(queue_ids(r) == want && r.core->state().index == 2, "slot 4 goes after the current slot 2");
    expect(r.call(queue_call(w::Call::PlayNextAt, 0, r.core->state().queue_revision)).tag == w::Reply::Done,
           "play next at slot 0 answers");
    want = {ids[1], ids[2], ids[0], ids[4], ids[3]};
    w::State s = r.core->state();
    expect(queue_ids(r) == want && s.index == 1 && s.track.on && s.track.v == ids[2],
           "slot 0 goes to the current slot and the current moves to 1");
    int64_t rev = s.queue_revision;
    expect(r.call(queue_call(w::Call::PlayNextAt, 2, rev)).tag == w::Reply::Done && queue_ids(r) == want &&
               r.core->state().queue_revision == rev,
           "the slot after the current one changes nothing");
}

void play_next_at_with_an_old_revision_is_stale()
{
    Dirs d;
    more_songs(d, 1);
    CoreRig r(d);
    expect(r.start() && r.scan(3), "play next at stale: three songs scanned");
    std::vector<int64_t> ids = songs_by_path(r, {"01 a.mp3", "02 b.mp3", "03 x.mp3"});
    expect(play_ids(r, ids) && r.playing(5000), "play next at stale: the songs play");
    pause_play(r);
    int64_t rev = r.core->state().queue_revision;
    w::Reply rep = r.call(queue_call(w::Call::PlayNextAt, 2, rev + 5));
    expect(rep.tag == w::Reply::Stale && queue_ids(r) == ids, "play next at an old revision is stale");
}

void a_shuffled_play_listing_sets_the_queue_shuffled()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), "shuffled listing: two songs scanned");
    expect(!r.core->state().shuffle, "shuffled listing: premise: shuffle off");
    w::Call c;
    c.tag = w::Call::PlayListing;
    c.listing.tag = w::Listing::Songs;
    c.generation = r.generation();
    c.index = -1;
    c.shuffle = true;
    expect(r.call(c).tag == w::Reply::Done && r.playing(5000), "shuffled listing plays");
    w::State s = r.core->state();
    std::vector<int64_t> songs = song_ids(r);
    expect(s.shuffle && s.track.on && std::find(songs.begin(), songs.end(), s.track.v) != songs.end(),
           "the queue is shuffled and the current track is in the listing");
}

std::vector<int64_t> ids_of(CoreRig& r, const std::vector<std::string>& parts)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Songs;
    q.count = 64;
    w::Answer a;
    std::map<std::string, int64_t> by;
    if (r.core->query(uint32_t(r.generation()), q, a) && a.page.on)
        for (const w::Row& row : a.page.v.rows) {
            w::Query i;
            i.tag = w::Query::Info;
            i.id = int64_t(row.id);
            w::Answer b;
            if (r.core->query(uint32_t(r.generation()), i, b) && b.info.on)
                for (const std::string& p : parts)
                    if (b.info.v.path.find(p) != std::string::npos)
                        by[p] = int64_t(row.id);
        }
    std::vector<int64_t> ids;
    for (const std::string& p : parts)
        ids.push_back(by.count(p) ? by[p] : 0);
    return ids;
}

std::vector<std::string> long_rows(Dirs& d, const std::string& first)
{
    unlink((d.tree + "/r0/Tones/01 a.mp3").c_str());
    unlink((d.tree + "/r0/Tones/02 b.mp3").c_str());
    std::vector<std::string> parts = {"/" + first};
    for (int i = 1; i < 20; i++) {
        std::string name = std::string(i < 10 ? "0" : "") + std::to_string(i) + " r.mp3";
        copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/" + name);
        parts.push_back("/" + name);
    }
    return parts;
}

void a_long_queue_on_repeat_one_stops(const std::string& tag, const std::string& first, uint32_t max_rate,
                                      const std::string& word)
{
    Dirs d;
    std::vector<std::string> parts = long_rows(d, first);
    std::string path = d.tree + "/r0/Tones/" + first;
    if (first.find(".wav") != std::string::npos)
        expect(write_empty_wav(path), tag + "the empty wav is written");
    else if (first.find(".flac") != std::string::npos)
        expect(write_file(path, {'j', 'u', 'n', 'k'}), tag + "the junk flac is written");
    else
        copy_file(g_fixtures + "/s48v.mp3", path);
    Tally t;
    CoreRig r(d);
    r.stream->max_rate = max_rate;
    t.listen(r);
    expect(r.start() && r.scan(20), tag + "the long queue scans 20 songs");
    std::vector<int64_t> ids = ids_of(r, parts);
    expect(std::count(ids.begin(), ids.end(), int64_t(0)) == 0, tag + "premise: the 20 rows are listed");
    set_repeat(r, w::Repeat::One);
    int64_t t0 = mono_ms();
    expect(play_ids(r, ids), tag + "the long queue plays from row 0");
    bool stopped = wait_until([&]() { return t.run >= 20 && !r.core->state().playing; }, 10000);
    int64_t at = mono_ms();
    printf("core: %s%lld ms from the play to stopped, run %u, read %u KiB\n", tag.c_str(),
           static_cast<long long>(at - t0), t.run.load(), r.core->read_kib());
    expect(stopped, tag + "stopped once the run reaches 20, run " + std::to_string(t.run.load()));
    std::string how;
    expect(quiet(t, at, how, tag), tag + "quiet after the stop, " + how);
    if (word.empty())
        expect(r.seen.count(w::Event::Failed) == 0,
               tag + "no Failed, " + std::to_string(r.seen.count(w::Event::Failed)) + " failed");
    else
        expect(r.seen.count(w::Event::Failed) == 1 && failed_with(r, word, ids[0]) == 1,
               tag + "one Failed of row 0, " + word + ", " + std::to_string(r.seen.count(w::Event::Failed)) +
                   " failed");
    expect(!r.seen.saw(w::Event::OutputLost), tag + "no lost output");
}

void a_refused_row_on_repeat_one_in_a_long_queue_raises_one_failed()
{
    a_long_queue_on_repeat_one_stops("long refused: ", "00 r.mp3", 44100, "rate refined away");
}

void a_junk_row_on_repeat_one_in_a_long_queue_raises_one_failed()
{
    a_long_queue_on_repeat_one_stops("long junk: ", "00 junk.flac", 0, "decode failed");
}

void an_empty_row_on_repeat_one_in_a_long_queue_stops_after_its_passes()
{
    a_long_queue_on_repeat_one_stops("long empty: ", "00 empty.wav", 0, "");
}

void a_stream_open_failure_pauses_with_output_lost()
{
    Dirs d;
    CoreRig r(d);
    r.stream->fail_opens = 1 << 30;
    expect(r.start() && r.scan() && r.play(), "stream open failure: plays");
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1 && !r.core->state().playing; }, 3000),
           "a stream open failure pauses with a lost output");
    std::this_thread::sleep_for(std::chrono::milliseconds(1700));
    expect(r.seen.count(w::Event::OutputLost) == 1 && !r.seen.saw(w::Event::Failed),
           "the retries before the pause are answered, " + std::to_string(r.seen.count(w::Event::OutputLost)) +
               " lost, " + std::to_string(r.seen.count(w::Event::Failed)) + " failed");
    resume_play(r);
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 2; }, 3000),
           "a resume reopens and, still failing, is lost again");
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    expect(r.seen.count(w::Event::OutputLost) == 2 && !r.seen.saw(w::Event::Failed),
           "two lost outputs and no failed track, " + std::to_string(r.seen.count(w::Event::OutputLost)) + " lost");
}

void kept_retries_raise_nothing_and_leave_no_wrong_word()
{
    {
        Dirs d;
        Burst b;
        CoreRig r(d);
        r.stream->fail_opens = 1 << 30;
        b.watch(r, [&]() { return r.core->failed_opens() >= 6; });
        expect(r.start() && r.scan() && r.play(), "orphan a: plays with failing opens");
        b.settle(r, 5, "orphan a: six failed opens for five events");
        expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1 && !r.core->state().playing; }, 3000),
               "orphan a: the first event pauses with a lost output");
        std::this_thread::sleep_for(std::chrono::milliseconds(300));
        expect(r.seen.count(w::Event::OutputLost) == 1 && !r.seen.saw(w::Event::Failed) && r.core->failed_opens() >= 6,
               "orphan a: the other events are answered, " + std::to_string(r.seen.count(w::Event::OutputLost)) +
                   " lost, " + std::to_string(r.core->failed_opens()) + " failed opens");
        r.stream->max_rate = 32000;
        r.stream->fail_opens = 0;
        resume_play(r);
        expect(wait_until([&]() { return r.seen.count(w::Event::Failed) >= 1; }, 3000),
               "orphan a: the resume's refusal fails the track");
        std::this_thread::sleep_for(std::chrono::milliseconds(300));
        expect(failed_word(r) == "rate refined away" && r.seen.count(w::Event::OutputLost) == 1,
               "orphan a: the refusal shows its own word with no second lost output, word " + failed_word(r) + ", " +
                   std::to_string(r.seen.count(w::Event::OutputLost)) + " lost");
    }
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    Burst b;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 1;
    b.watch(r, [&]() { return r.core->failed_opens() >= 6; });
    int64_t at = 0, released = 0;
    leave_playing(r, dac, at, released);
    b.settle(r, 5, "orphan b: six replug failures for five events");
    expect(wait_until([&]() { return replugged(r); }, 3000), "orphan b: the first event pauses with replug the dac");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(r.seen.count(w::Event::OutputLost) == 1 && !r.seen.saw(w::Event::Failed),
           "orphan b: the other events are answered, " + std::to_string(r.seen.count(w::Event::OutputLost)) + " lost");
    r.core->added_output();
    r.stream->max_rate = 32000;
    resume_play(r);
    expect(wait_until([&]() { return r.seen.count(w::Event::Failed) >= 1; }, 3000),
           "orphan b: the resume's refusal of the same format fails the track");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(r.seen.count(w::Event::OutputLost) == 1 && failed_word(r) == "rate refined away",
           "orphan b: no second lost output, " + std::to_string(r.seen.count(w::Event::OutputLost)) + " lost, word " +
               failed_word(r));
}

struct Hold {
    std::atomic<bool> armed{false}, in{false}, go{false}, done{false};

    void attach(CoreRig& r)
    {
        r.before = [this]() {
            if (!armed.exchange(false))
                return;
            in = true;
            wait_until([this]() { return go.load(); }, 3000);
            done = true;
        };
    }
};

void dop_held(CoreRig& r, TestDac& dac, const std::string& tag, int songs)
{
    dop_dac(r, dac);
    expect(r.start() && r.scan(songs), tag + "the songs scan");
    to_output(r, w::Output::Usb);
    expect(wait_until([&]() { return sound_volume(r) == fp::kNewDacLevel; }, 3000), tag + "probed");
}

bool dop_offered_held(CoreRig& r)
{
    return wait_until(
        [&]() {
            w::Item i = dac_item(r);
            return i.held && i.dop.on;
        },
        3000);
}

void dop_on(CoreRig& r, const std::string& tag)
{
    w::Call on;
    on.tag = w::Call::SetDop;
    on.on = true;
    expect(r.call(on).tag == w::Reply::Done, tag + "dop is chosen");
}

void unit_dies_at_the_alt(CoreRig& r)
{
    std::lock_guard<std::mutex> l(r.bus->mu);
    r.bus->reset_unit_at_alt = true;
    r.bus->unit_stuck = true;
}

void a_dead_unit_writes_sound_once()
{
    const std::string tag = "dead unit: ";
    Dirs d;
    write_dsf(d.tree + "/r0/Tones/03 c.dsf");
    TestDac dac;
    Burst b;
    CoreRig r(d, nullptr, nullptr, &dac);
    std::atomic<uint32_t> base{1u << 30};
    b.watch(r, [&]() { return r.core->failed_opens() >= base + 5; });
    dop_held(r, dac, tag, 3);
    expect(play_at(r, 0) && r.playing(5000), tag + "a pcm track opens and reads the unit back");
    expect(dop_offered_held(r), tag + "premise: held, with dop offered");
    dop_on(r, tag);
    pause_play(r);
    unit_dies_at_the_alt(r);
    std::this_thread::sleep_for(std::chrono::milliseconds(200));
    uint32_t saves = r.core->sound_saves();
    base = r.core->failed_opens();
    std::vector<int64_t> c = ids_of(r, {"/03 c.dsf"});
    expect(c[0] && play_ids(r, {c[0]}), tag + "the dsd track plays as dop");
    b.settle(r, 5, tag + "the kept record's five events");
    expect(wait_until([&]() { return input_rate(r) == 352800; }, 8000), tag + "the session re-plays as pcm");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(r.core->sound_saves() == saves + 1,
           tag + "one sound.bin write, " + std::to_string(r.core->sound_saves() - saves));
    expect(!dac_item(r).dop.on, tag + "the unit marked dead: dop no longer offered");
    expect(!r.seen.saw(w::Event::OutputLost) && !r.seen.saw(w::Event::Failed), tag + "no event");
}

void a_dead_unit_with_no_dop_change_pauses()
{
    const std::string tag = "dead unit quiet: ";
    Dirs d;
    write_dsf(d.tree + "/r0/Tones/03 c.dsf");
    for (const char* n : {"04 e.mp3", "05 f.mp3", "06 g.mp3"})
        copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/" + n);
    TestDac dac;
    CoreRig r(d, nullptr, nullptr, &dac);
    dop_held(r, dac, tag, 6);
    std::vector<int64_t> ids = ids_of(r, {"/01 a.mp3", "/04 e.mp3", "/05 f.mp3", "/06 g.mp3", "/03 c.dsf"});
    expect(std::count(ids.begin(), ids.end(), int64_t(0)) == 0, tag + "premise: the rows are listed");
    expect(play_ids(r, ids) && r.playing(5000), tag + "the pcm rows play before the dsd row");
    expect(dop_offered_held(r), tag + "premise: held, with dop offered");
    uint32_t base = r.core->failed_opens();
    dop_on(r, tag);
    unit_dies_at_the_alt(r);
    expect(wait_until([&]() { return r.seen.count(w::Event::OutputLost) == 1; }, 8000),
           tag + "the dop open refused unit dead behind a pcm row pauses with a lost output");
    expect(r.core->failed_opens() > base && !r.core->state().playing,
           tag + "premise: a failed open, paused, " + std::to_string(r.core->failed_opens() - base) + " failed opens");
    std::this_thread::sleep_for(std::chrono::milliseconds(200));
    uint32_t flat = r.core->failed_opens();
    std::this_thread::sleep_for(std::chrono::milliseconds(3000));
    expect(r.core->failed_opens() == flat && r.seen.count(w::Event::OutputLost) == 1,
           tag + "no retries after the pause, " + std::to_string(r.core->failed_opens() - flat) + " more failed opens");
}

struct Claim {
    std::string prefix, slow;
    std::mutex mu;
    std::condition_variable cv;
    bool let = false, waiting = false;

    explicit Claim(std::string p, std::string s = std::string()) : prefix(std::move(p)), slow(std::move(s))
    {
        fa::register_stream(prefix, [this](const std::string& path, fa::StreamSource*) {
            if (path == slow) {
                std::unique_lock<std::mutex> l(mu);
                waiting = true;
                cv.notify_all();
                cv.wait(l, [this]() { return let; });
            }
            return fp::open_saf(::open(path.c_str(), O_RDONLY | O_CLOEXEC));
        });
    }
    ~Claim()
    {
        release();
        fa::unregister_stream(prefix);
    }
    bool waits(int64_t ms)
    {
        std::unique_lock<std::mutex> l(mu);
        return cv.wait_for(l, std::chrono::milliseconds(ms), [this]() { return waiting; });
    }
    void release()
    {
        {
            std::lock_guard<std::mutex> l(mu);
            let = true;
        }
        cv.notify_all();
    }
};

struct Parks {
    std::atomic<int> parked{0}, failures{0}, stale{-1};
    std::atomic<int64_t> frame{-1};

    void listen(CoreRig& r)
    {
        r.hook = [this, &r](const fa::EngineEvent& ev) {
            if (ev.type == fa::EngineEvent::Parked) {
                parked++;
                int none = -1;
                stale.compare_exchange_strong(none, r.core->engine_stale(ev.token) ? 1 : 0);
            }
            if (ev.type == fa::EngineEvent::DecodeFailed || ev.type == fa::EngineEvent::ReadFailed)
                failures++;
            if (ev.type == fa::EngineEvent::Started)
                frame = int64_t(ev.frame);
        };
    }
};

std::vector<int64_t> four_rows(Dirs& d, CoreRig& r, const std::string& tag)
{
    expect(r.start() && r.scan(4), tag + "four songs scanned");
    std::vector<int64_t> ids = ids_of(r, {"/01 a.mp3", "/02 b.mp3", "/03 c.mp3", "/04 d.mp3"});
    expect(std::count(ids.begin(), ids.end(), int64_t(0)) == 0, tag + "premise: the four rows are listed");
    unlink((d.tree + "/r0/Tones/02 b.mp3").c_str());
    unlink((d.tree + "/r0/Tones/03 c.mp3").c_str());
    return ids;
}

void four_files(Dirs& d)
{
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/02 b.mp3");
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/03 c.mp3");
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/04 d.mp3");
}

void a_parked_session_keeps_the_yielded_paths()
{
    const std::string tag = "parked: ";
    Dirs d;
    four_files(d);
    Claim c(d.tree + "/r0/");
    Parks p;
    CoreRig r(d);
    p.listen(r);
    std::vector<int64_t> ids = four_rows(d, r, tag);
    expect(play_ids_at(r, ids, 1), tag + "plays from row 1");
    expect(wait_until([&]() { return p.parked == 1 && !r.core->state().playing; }, 3000) && p.stale == 0,
           tag + "two claimed failures in a row park the session");
    call_tag(r, w::Call::Next);
    seek_to(r, 200);
    resume_play(r);
    expect(wait_until([&]() { return started_of(r, ids[3]) == 1; }, 3000) && p.frame == 8820,
           tag + "a move to row 3 and a seek: the resume plays row 3 from the seek frame, frame " +
               std::to_string(p.frame.load()));
    expect(play_ids_at(r, ids, 1) && wait_until([&]() { return p.parked == 2 && !r.core->state().playing; }, 3000),
           tag + "parked again");
    call_tag(r, w::Call::Next);
    resume_play(r);
    expect(wait_until([&]() { return started_of(r, ids[3]) == 2; }, 3000) && p.frame == 0,
           tag + "a Next with no seek: the resume plays the row from frame 0, frame " + std::to_string(p.frame.load()));
    expect(play_ids_at(r, ids, 1) && wait_until([&]() { return p.parked == 3 && !r.core->state().playing; }, 3000),
           tag + "parked a third time");
    call_tag(r, w::Call::Clear);
    w::State s;
    expect(wait_until(
               [&]() {
                   s = r.core->state();
                   return s.queue_size == 0 && !s.playing && s.anchor.frame == 0;
               },
               1000),
           tag + "emptying the queue while yielded ends stopped at frame 0, " + std::to_string(s.queue_size) + " rows");
    w::Call e;
    e.tag = w::Call::Enqueue;
    e.ids = {ids[3]};
    w::Reply added = r.call(e);
    expect(added.tag == w::Reply::Id && added.value == 1, tag + "an enqueue after the empty queue answers its row");
    resume_play(r);
    expect(wait_until([&]() { return started_of(r, ids[3]) == 3; }, 3000), tag + "the enqueued row plays");
}

void a_parked_event_behind_a_next_parks_nothing()
{
    const std::string tag = "parked behind next: ";
    Dirs d;
    four_files(d);
    Claim c(d.tree + "/r0/", d.tree + "/r0/Tones/03 c.mp3");
    Parks p;
    Hold h;
    CoreRig r(d);
    p.listen(r);
    h.attach(r);
    std::vector<int64_t> ids = four_rows(d, r, tag);
    expect(play_ids_at(r, ids, 1), tag + "plays from row 1");
    expect(c.waits(3000), tag + "premise: the second claimed row's open waits");
    h.armed = true;
    w::Call n;
    n.tag = w::Call::Next;
    r.core->post(r.next++, n);
    expect(wait_until([&]() { return h.in.load(); }, 3000), tag + "premise: the pass is held before its commands");
    c.release();
    expect(wait_until([&]() { return r.core->engine_events_ready(); }, 3000),
           tag + "premise: the claimed failures are queued while fp-ctl is held");
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    h.go = true;
    expect(wait_until([&]() { return p.parked >= 1; }, 3000) && p.stale == 1,
           tag + "premise: the Parked event is handled after the Next and reads stale, " +
               std::to_string(p.parked.load()) + " parked, stale " + std::to_string(p.stale.load()));
    expect(wait_until([&]() { return started_of(r, ids[3]) >= 1 && r.core->state().playing; }, 3000),
           tag + "not yielded: the Next plays on to row 3");
}

void a_next_during_the_leave_settle_keeps_the_held_back_answer()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    std::atomic<bool> armed{false}, queued{false}, released{false}, watching{false}, holding{false};
    std::atomic<uint32_t> base{0};
    std::atomic<int> opens{0}, at_event{-1}, stale_at{-1};
    std::atomic<int> seen_at_release{-1};
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    r.hook = [&](const fa::EngineEvent& ev) {
        if (ev.type != fa::EngineEvent::OpenFailed)
            return;
        opens++;
        int none = -1;
        if (watching && at_event.compare_exchange_strong(none, released ? 1 : 0))
            stale_at = r.core->engine_stale(ev.gen) ? 1 : 0;
    };
    r.before = [&]() {
        if (!armed.exchange(false))
            return;
        holding = true;
        wait_until([&]() { return r.core->failed_opens() > base && queued.load(); }, 3000);
        seen_at_release = opens.load();
        released = true;
    };
    int64_t at = 0, released_ms = 0;
    leave_playing(r, dac, at, released_ms);
    int64_t one = song_at(r, "01 a.mp3");
    Claim latch(d.tree + "/r0/Tones/01 a", d.tree + "/r0/Tones/01 a.mp3");
    base = r.core->failed_opens();
    int seen = opens;
    watching = true;
    expect(one && play_ids(r, {one}), "settle next: a one row play during the settle answers");
    expect(latch.waits(3000), "premise: the new play's source open waits");
    armed = true;
    w::Call rep;
    rep.tag = w::Call::SetRepeat;
    rep.mode = w::Repeat::Off;
    r.core->post(r.next++, rep);
    expect(wait_until([&]() { return holding.load(); }, 3000), "premise: fp-ctl holds before its commands");
    latch.release();
    expect(wait_until([&]() { return r.core->failed_opens() > base; }, 3000),
           "premise: the settle held back the new play's open");
    w::Call n;
    n.tag = w::Call::Next;
    r.core->post(r.next++, n);
    queued = true;
    expect(wait_until([&]() { return released.load(); }, 4000) && seen_at_release == seen,
           "premise: the held back event was handled after the Next, " + std::to_string(seen_at_release.load()) +
               " open failures at the release, " + std::to_string(seen) + " before the play");
    expect(wait_until([&]() { return at_event >= 0; }, 3000) && at_event == 1 && stale_at == 0,
           "premise: the held back event reads not stale after the Next, " + std::to_string(at_event.load()) + ", " +
               std::to_string(stale_at.load()));
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(!r.seen.saw(w::Event::OutputLost) && !r.core->state().playing,
           "settle next: no lost output, paused quietly");
    expect(wait_until([&]() { return r.core->state().playing; }, fp::kLeaveSettleMs + 2000),
           "settle next: the settle's end resumes");
    expect(mono_ms() - released_ms >= fp::kLeaveSettleMs - 300 && r.stream->device() == 5 &&
               !r.seen.saw(w::Event::OutputLost),
           "settle next: on the usb output, not before the settle's end");
}

void a_stall_past_the_history_resumes_at_the_heard_frame()
{
    const std::string tag = "stall past history: ";
    Dirs d;
    copy_file(g_fixtures + "/a44m.m4a", d.tree + "/r0/Tones/00 long.m4a");
    std::mutex mu;
    std::vector<fa::EngineEvent> starts;
    CoreRig r(d);
    r.hook = [&](const fa::EngineEvent& ev) {
        if (ev.type != fa::EngineEvent::Started)
            return;
        std::lock_guard<std::mutex> l(mu);
        starts.push_back(ev);
    };
    expect(r.start() && r.scan(3), tag + "three songs scanned");
    std::vector<int64_t> ids = ids_of(r, {"/00 long.m4a"});
    expect(ids[0] != 0, tag + "premise: the long row is listed");
    r.stream->latency = 40000;
    r.stream->lose_refuses = true;
    expect(play_ids(r, ids) && r.playing(5000), tag + "the long row plays");
    std::this_thread::sleep_for(std::chrono::milliseconds(2500));
    size_t before = 0;
    uint32_t gen = 0;
    {
        std::lock_guard<std::mutex> l(mu);
        before = starts.size();
        gen = before ? starts.back().gen : 0;
    }
    expect(before >= 1, tag + "premise: the row started before the loss");
    r.core->added_output();
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    int opens = r.stream->opens;
    r.stream->lose = true;
    expect(wait_until([&]() { return r.stream->opens > opens; }, 3000), tag + "a rerouted stream opens again");
    expect(r.stream->refused == 1, tag + "premise: the loss write refused its frames, so the engine owes them");
    int64_t heard = r.stream->shut_at;
    expect(heard > 32768, tag + "premise: the lost stream had presented past the history, " + std::to_string(heard));
    auto fresh = [&]() {
        std::lock_guard<std::mutex> l(mu);
        for (size_t i = before; i < starts.size(); i++)
            if (starts[i].gen > gen)
                return int64_t(starts[i].frame);
        return int64_t(-1);
    };
    expect(wait_until([&]() { return fresh() >= 0; }, 3000),
           tag + "premise: a Started after the loss carries a newer generation than " + std::to_string(gen));
    int64_t at = fresh();
    expect(at >= 0 && std::abs(at - heard) < 4096,
           tag + "the row resumes at the heard frame " + std::to_string(heard) + ", started at " + std::to_string(at));
    expect(r.playing(3000), tag + "playing again");
    expect(!r.seen.saw(w::Event::Failed) && !r.seen.saw(w::Event::OutputLost), tag + "no Failed and no lost output");
}

void an_add_after_a_seek_starts_at_the_seek_target()
{
    const std::string tag = "add after seek: ";
    Dirs d;
    std::string longer = d.tree + "/r0/Tones/00 long.m4a";
    copy_file(g_fixtures + "/a44m.m4a", longer);
    Claim c(d.tree + "/r0/Tones/00 long", longer);
    std::mutex mu;
    std::vector<fa::EngineEvent> starts;
    CoreRig r(d);
    r.hook = [&](const fa::EngineEvent& ev) {
        if (ev.type != fa::EngineEvent::Started)
            return;
        std::lock_guard<std::mutex> l(mu);
        starts.push_back(ev);
    };
    expect(r.start() && r.scan(3), tag + "three songs scanned");
    std::vector<int64_t> ids = ids_of(r, {"/00 long.m4a", "/02 b.mp3"});
    expect(std::count(ids.begin(), ids.end(), int64_t(0)) == 0, tag + "premise: the rows are listed");
    expect(play_ids(r, {ids[0]}), tag + "the long row plays");
    expect(c.waits(3000), tag + "premise: the long row's open waits");
    w::Call seek;
    seek.tag = w::Call::Seek;
    seek.pos_ms = 2000;
    w::Call add;
    add.tag = w::Call::Enqueue;
    add.ids = {ids[1]};
    w::Reply sought = r.call(seek);
    w::Reply added = r.call(add);
    expect(sought.tag == w::Reply::Done && added.tag == w::Reply::Id && added.value == 1,
           tag + "premise: the seek and the add of one row are replied while the open waits");
    c.release();
    auto frames = [&]() {
        std::lock_guard<std::mutex> l(mu);
        std::string out;
        for (const fa::EngineEvent& e : starts)
            out += " " + std::to_string(e.frame);
        return out;
    };
    auto near = [&]() {
        std::lock_guard<std::mutex> l(mu);
        for (const fa::EngineEvent& e : starts)
            if (std::abs(int64_t(e.frame) - 88200) < 4096)
                return true;
        return false;
    };
    expect(wait_until(near, 3000), tag + "the row starts within a block of the seek target, started at" + frames());
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    bool one = true, low = false;
    {
        std::lock_guard<std::mutex> l(mu);
        for (const fa::EngineEvent& e : starts) {
            one = one && e.track == starts.front().track;
            low = low || e.frame < 4096;
        }
    }
    expect(one, tag + "premise: every Started is of the long row");
    expect(!low, tag + "no Started at the row's head, started at" + frames());
}

void a_decode_failure_behind_a_next_raises_nothing()
{
    const std::string tag = "decode behind next: ";
    Dirs d;
    good_second(d);
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/02 good.mp3");
    mkdir((d.tree + "/r0/Junk").c_str(), 0755);
    std::string junk = d.tree + "/r0/Junk/00 junk.flac";
    expect(write_file(junk, {'j', 'u', 'n', 'k'}), tag + "the junk flac is written");
    Claim c(d.tree + "/r0/Junk/", junk);
    Hold h;
    std::atomic<int> failures{0}, stale{-1};
    CoreRig r(d);
    r.hook = [&](const fa::EngineEvent& ev) {
        if (ev.type != fa::EngineEvent::DecodeFailed && ev.type != fa::EngineEvent::ReadFailed)
            return;
        failures++;
        int none = -1;
        stale.compare_exchange_strong(none, r.core->engine_stale(ev.token) ? 1 : 0);
    };
    h.attach(r);
    expect(r.start() && r.scan(3), tag + "three songs scanned");
    std::vector<int64_t> ids = ids_of(r, {"/Junk/00 junk.flac", "/01 good.mp3", "/02 good.mp3"});
    expect(std::count(ids.begin(), ids.end(), int64_t(0)) == 0, tag + "premise: the rows are listed");
    expect(play_ids(r, ids), tag + "the junk row plays first");
    expect(c.waits(3000), tag + "premise: the junk row's open waits");
    h.armed = true;
    w::Call n;
    n.tag = w::Call::Next;
    r.core->post(r.next++, n);
    expect(wait_until([&]() { return h.in.load(); }, 3000), tag + "premise: the pass is held before its commands");
    c.release();
    expect(wait_until([&]() { return r.core->engine_events_ready(); }, 3000),
           tag + "premise: the junk row's failure is queued while fp-ctl is held");
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    h.go = true;
    expect(wait_until([&]() { return failures >= 1; }, 3000) && stale == 1,
           tag + "premise: the junk row's failure is handled after the Next and reads stale, " +
               std::to_string(failures.load()) + " failures, stale " + std::to_string(stale.load()));
    expect(wait_until([&]() { return started_of(r, ids[1]) >= 1; }, 3000), tag + "the good row plays");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(failed_with(r, "decode failed", ids[0]) == 0 && failed_with(r, "read failed", ids[0]) == 0,
           tag + "no Failed of the junk row, " + std::to_string(r.seen.count(w::Event::Failed)) + " failed");
}

void an_edit_after_a_skip_arms_nothing()
{
    Dirs d;
    copy_file(g_fixtures + "/s48v.mp3", d.tree + "/r0/Tones/01 a.mp3");
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/03 c.mp3");
    Claim latch(d.tree + "/r0/Tones/03 c", d.tree + "/r0/Tones/03 c.mp3");
    std::atomic<uint32_t> first{0};
    std::atomic<int> refusals{0};
    CoreRig r(d);
    r.hook = [&](const fa::EngineEvent& ev) {
        if (ev.type != fa::EngineEvent::OpenFailed)
            return;
        uint32_t none = 0;
        first.compare_exchange_strong(none, ev.track);
        if (ev.track == first.load())
            refusals++;
    };
    r.stream->max_rate = 44100;
    expect(r.start() && r.scan(3), "edit scans three songs");
    std::vector<int64_t> ids = ids_of(r, {"/01 a.mp3", "/02 b.mp3", "/03 c.mp3"});
    expect(std::count(ids.begin(), ids.end(), int64_t(0)) == 0 && play_ids(r, ids), "edit plays");
    expect(wait_until([&]() { return failed_with(r, "rate refined away", ids[0]) == 1; }, 3000),
           "the first song fails and skips");
    expect(latch.waits(3000) && failed_with(r, "rate refined away", ids[1]) == 0,
           "premise: the decoder waits on the third song's open and the second song has not failed");
    w::Call e;
    e.tag = w::Call::Enqueue;
    e.ids = {ids[0]};
    w::Reply added = r.call(e);
    expect(added.tag == w::Reply::Id && added.value == 1, "the enqueue answers its row");
    latch.release();
    expect(wait_until([&]() { return started_of(r, ids[2]) > 0; }, 3000), "the third song plays after the edit");
    expect(refusals >= 2,
           "premise: the edit replays the first song, " + std::to_string(refusals.load()) + " refused opens of it");
    size_t fa = failed_with(r, "rate refined away", ids[0]), fb = failed_with(r, "rate refined away", ids[1]);
    expect(fa == 1 && fb == 1,
           "the edit's replay raises nothing, one Failed of the first song and one of the second, " +
               std::to_string(fa) + " and " + std::to_string(fb));
    expect(r.core->state().playing, "the session still plays");
    expect(wait_until([&]() { return failed_with(r, "rate refined away", ids[0]) == 2; }, 3000),
           "the enqueued copy fails after the third song");
}

void a_switch_to_usb_raises_a_refused_song_again()
{
    Dirs d;
    copy_file(g_fixtures + "/s48v.mp3", d.tree + "/r0/Tones/01 a.mp3");
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/03 c.mp3");
    Claim latch(d.tree + "/r0/Tones/03 c", d.tree + "/r0/Tones/03 c.mp3");
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    CoreRig r(d, nullptr, nullptr, &dac);
    r.bus->rates = {32000};
    r.stream->max_rate = 44100;
    expect(r.start() && r.scan(3), "switch scans three songs");
    std::vector<int64_t> ids = ids_of(r, {"/01 a.mp3", "/02 b.mp3", "/03 c.mp3"});
    expect(std::count(ids.begin(), ids.end(), int64_t(0)) == 0 && play_ids(r, ids),
           "switch plays on the system output");
    expect(wait_until([&]() { return failed_with(r, "rate refined away", ids[0]) == 1; }, 3000),
           "the first song is refused on the system output");
    expect(latch.waits(3000) && failed_with(r, "rate refined away", ids[1]) == 0,
           "premise: the decoder waits on the third song's open and the second song has not failed");
    w::Call e;
    e.tag = w::Call::Enqueue;
    e.ids = {ids[2]};
    w::Reply added = r.call(e);
    expect(added.tag == w::Reply::Id && added.value == 1, "the enqueue answers its row");
    to_output(r, w::Output::Usb);
    latch.release();
    expect(wait_until([&]() { return r.core->usb_word() == "rate not offered"; }, 5000),
           "premise: the edit's replay is refused on usb, word " + r.core->usb_word());
    expect(wait_until(
               [&]() { return failed_with(r, "rate not offered", ids[1]) >= 1 && !r.core->state().playing; }, 5000),
           "premise: the run stops on usb after the second song's refusal there, " +
               std::to_string(failed_with(r, "rate not offered", ids[1])) + " usb refusals of the second song");
    size_t sys = failed_with(r, "rate refined away", ids[0]), usb = failed_with(r, "rate not offered", ids[0]);
    expect(usb == 1, "after the switch to usb the first song's refusal raises again with the usb word, " +
                         std::to_string(sys) + " on the system output and " + std::to_string(usb) + " on usb");
}

void a_junk_saf_row_on_repeat_one_parks()
{
    const std::string tag = "junk saf: ";
    Dirs d;
    good_second(d);
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/02 good.mp3");
    expect(write_file(d.tree + "/r0/Tones/00 junk.flac", {'j', 'u', 'n', 'k'}), tag + "the junk flac is written");
    Claim c(d.tree + "/r0/");
    Parks p;
    CoreRig r(d);
    p.listen(r);
    expect(r.start() && r.scan(3), tag + "three songs scanned");
    std::vector<int64_t> ids = ids_of(r, {"/00 junk.flac", "/01 good.mp3", "/02 good.mp3"});
    expect(std::count(ids.begin(), ids.end(), int64_t(0)) == 0, tag + "premise: the rows are listed");
    set_repeat(r, w::Repeat::One);
    int64_t t0 = mono_ms();
    expect(play_ids(r, ids), tag + "the junk row plays on repeat one");
    bool parked = wait_until([&]() { return p.parked >= 1 && !r.core->state().playing; }, 10000);
    printf("core: %s%lld ms from the play to the park, %d failures\n", tag.c_str(),
           static_cast<long long>(mono_ms() - t0), p.failures.load());
    expect(parked && p.failures == 2, tag + "two failures, then parked and paused, " +
                                          std::to_string(p.failures.load()) + " failures");
    expect(wait_until([&]() { return r.seen.count(w::Event::Failed) == 1; }, 3000) && r.core->state().queue_size == 3,
           tag + "one Failed of the junk row, the queue kept, " + std::to_string(r.seen.count(w::Event::Failed)) +
               " failed");
}

const char kCueSheet[] = "PERFORMER \"Cue Artist\"\nTITLE \"Cue Album\"\nFILE \"img.flac\" WAVE\n  TRACK 01 AUDIO\n"
                         "    TITLE \"One\"\n    INDEX 01 00:00:00\n  TRACK 02 AUDIO\n    TITLE \"Two\"\n"
                         "    INDEX 01 00:30:00\n";

std::string le32_of(uint32_t v)
{
    std::string s(4, '\0');
    for (int i = 0; i < 4; i++)
        s[size_t(i)] = char(v >> (8 * i));
    return s;
}

std::string flac_block(int type, bool last, const std::string& body)
{
    std::string h(4, '\0');
    h[0] = char((last ? 0x80 : 0) | type);
    h[1] = char(body.size() >> 16);
    h[2] = char(body.size() >> 8);
    h[3] = char(body.size());
    return h + body;
}

std::vector<uint8_t> tagged_flac(uint32_t seconds, const std::vector<std::string>& f)
{
    std::string info(34, '\0');
    info[0] = 0x10;
    info[2] = 0x10;
    uint64_t v = uint64_t(44100) << 44 | uint64_t(1) << 41 | uint64_t(15) << 36 | uint64_t(44100) * seconds;
    for (int i = 0; i < 8; i++)
        info[size_t(10 + i)] = char(v >> (56 - 8 * i));
    std::string vc = le32_of(6) + "fptest" + le32_of(uint32_t(f.size()));
    for (const std::string& c : f)
        vc += le32_of(uint32_t(c.size())) + c;
    std::string b = "fLaC" + flac_block(0, false, info) + flac_block(4, true, vc);
    return std::vector<uint8_t>(b.begin(), b.end());
}

std::vector<uint8_t> image_flac(uint32_t seconds)
{
    return tagged_flac(seconds, {"TITLE=Image", "ALBUM=Cue Album", "ARTIST=Cue Artist"});
}

void cue_album(const std::string& dir, const std::string& sheet = kCueSheet)
{
    mkdir(dir.c_str(), 0755);
    expect(write_file(dir + "/img.flac", image_flac(60)), "the image flac is written");
    expect(write_file(dir + "/img.cue", std::vector<uint8_t>(sheet.begin(), sheet.end())), "the cue sheet is written");
    expect(write_file(dir + "/cover.jpg", {0xff, 0xd8, 0xff, 0xd9}), "the folder art is written");
}

void more_root(Dirs& d)
{
    mkdir((d.tree + "/r1").c_str(), 0755);
    cue_album(d.tree + "/r1/More");
    copy_file(g_fixtures + "/m22.mp3", d.tree + "/r1/More/03 c.mp3");
}

bool add_more(CoreRig& r, int32_t songs)
{
    w::Call add;
    add.tag = w::Call::AddRoot;
    add.uri = "content://tree/primary%3AMusic%2FMore";
    return r.call(add).tag == w::Reply::Done && wait_until([&]() { return song_total(r) == songs; }, 10000);
}

class OutFs : public fp::RootFs {
public:
    OutFs(std::string tree, const fp::RootTable& roots) : fp::RootFs(tree, roots), tree_(std::move(tree)) {}
    fd::TreeRes root(const std::string& path) const override
    {
        fd::TreeRes r;
        return hit(path, r) ? r : fp::RootFs::root(path);
    }
    fd::TreeRes list(const std::string& dir, std::vector<fd::TreeEnt>& out) const override
    {
        if (dir == tree_)
            walks_++;
        fd::TreeRes r;
        if (hit(dir, r)) {
            out.clear();
            return r;
        }
        return fp::RootFs::list(dir, out);
    }
    fd::TreeRes open(const std::string& path, int& fd) const override
    {
        fd::TreeRes r;
        if (hit(path, r)) {
            fd = -1;
            return r;
        }
        return fp::RootFs::open(path, fd);
    }
    fd::TreeRes read(const std::string& path, std::vector<uint8_t>& out, size_t cap) const override
    {
        fd::TreeRes r;
        if (hit(path, r)) {
            out.clear();
            return r;
        }
        return fp::RootFs::read(path, out, cap);
    }
    void out(const std::string& sub, fd::TreeErr cls, int err)
    {
        std::lock_guard<std::mutex> l(mu_);
        sub_ = tree_ + "/" + sub;
        res_ = {cls, err};
        on_ = true;
        calls_ = 0;
    }
    void back()
    {
        std::lock_guard<std::mutex> l(mu_);
        on_ = false;
    }
    int calls() const { return calls_.load(); }
    int walks() const { return walks_.load(); }

private:
    bool hit(const std::string& p, fd::TreeRes& r) const
    {
        std::lock_guard<std::mutex> l(mu_);
        if (sub_.empty() || (p != sub_ && p.compare(0, sub_.size() + 1, sub_ + "/") != 0))
            return false;
        calls_++;
        r = res_;
        return on_;
    }
    std::string tree_;
    mutable std::mutex mu_;
    std::string sub_;
    fd::TreeRes res_;
    bool on_ = false;
    mutable std::atomic<int> calls_{0}, walks_{0};
};

struct Shelved {
    fp::FileRoots roots;
    OutFs fs;
    explicit Shelved(Dirs& d) : roots(d.files + "/roots.bin", d.tree), fs(d.tree, roots) {}
};

std::shared_ptr<const fp::View> view_of(CoreRig& r)
{
    return r.core->shelf().current();
}

uint32_t titled(const fd::Snapshot& s, const char* title)
{
    for (uint32_t i = 0; i < s.tracks(); i++)
        if (!strcmp(s.str(s.track(i).title), title))
            return i;
    return fd::kNone;
}

std::string art_of(const fd::Snapshot& s, const char* title)
{
    uint32_t t = titled(s, title);
    if (t == fd::kNone || s.track(t).album >= s.albums())
        return "";
    const fd::LibAlbum& a = s.album(s.track(t).album);
    return a.art_name == fd::kNone ? "" : s.str(a.art_name);
}

std::set<uint64_t> track_ids(const fd::Snapshot& s)
{
    std::set<uint64_t> out;
    for (uint32_t i = 0; i < s.tracks(); i++)
        out.insert(s.track(i).id);
    return out;
}

bool rescanned(CoreRig& r, OutFs& fs)
{
    int walks = fs.walks();
    w::Call c;
    c.tag = w::Call::Rescan;
    r.call(c);
    return wait_until(
        [&]() { return fs.walks() > walks && !r.core->shelf().scanning() && !r.core->shelf().scan_queued(); }, 10000);
}

bool kept_whole(CoreRig& r, const std::set<uint64_t>& ids, const std::string& tag)
{
    std::shared_ptr<const fp::View> v = view_of(r);
    const fd::Snapshot& s = v->snap();
    bool ids_kept = track_ids(s) == ids;
    bool cues = titled(s, "One") != fd::kNone && titled(s, "Two") != fd::kNone;
    std::string art = art_of(s, "One");
    expect(ids_kept, tag + "the tracks and their ids kept, " + std::to_string(s.tracks()) + " tracks");
    expect(cues, tag + "the cue tracks kept");
    expect(art == "cover.jpg", tag + "the album art kept, art '" + art + "'");
    return ids_kept && cues && art == "cover.jpg";
}

bool pinned(CoreRig& r, w::Kind k, int64_t id)
{
    w::Query q;
    q.tag = w::Query::Pinned;
    q.kind = k;
    q.id = id;
    w::Answer a;
    return r.core->query(uint32_t(r.generation()), q, a) && a.flag;
}

int32_t pins_shown(CoreRig& r)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Pins;
    q.count = 10;
    w::Answer a;
    return r.core->query(uint32_t(r.generation()), q, a) && a.page.on ? a.page.v.total : -1;
}

void pin(CoreRig& r, w::Kind k, int64_t id)
{
    w::Call c;
    c.tag = w::Call::Pin;
    c.kind = k;
    c.id = id;
    r.call(c);
}

struct MorePins {
    int64_t song = 0, album = 0;
};

MorePins pin_more(CoreRig& r)
{
    MorePins p;
    std::shared_ptr<const fp::View> v = view_of(r);
    uint32_t c = titled(v->snap(), "One");
    if (c == fd::kNone)
        return p;
    p.song = int64_t(v->track_id(c));
    p.album = int64_t(v->album_id(v->snap().track(c).album));
    pin(r, w::Kind::Song, p.song);
    pin(r, w::Kind::Album, p.album);
    return p;
}

bool pins_kept(CoreRig& r, const MorePins& p)
{
    return p.song && pinned(r, w::Kind::Song, p.song) && pinned(r, w::Kind::Album, p.album);
}

bool start_scanned(CoreRig& r)
{
    bool done = wait_until(
        [&]() {
            fp::Shelf& s = r.core->shelf();
            return ready(r) && s.scans_done() > 0 && !s.scanning() && s.last_scan().status == fd::ScanStatus::Done;
        },
        10000);
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    return done;
}

void a_start_with_an_unmounted_root_keeps_its_tracks()
{
    const std::string tag = "ghost start: ";
    Dirs d;
    cue_album(d.tree + "/r0/Cue");
    std::set<uint64_t> ids;
    {
        Shelved h(d);
        CoreRig r(d, &h.fs, &h.roots);
        expect(r.start() && r.scan(4), tag + "r0 scans its songs and the cue album");
        ids = track_ids(view_of(r)->snap());
        expect(art_of(view_of(r)->snap(), "One") == "cover.jpg", tag + "premise: the cue album has its folder art");
    }
    Shelved h(d);
    h.fs.out("r0", fd::TreeErr::Keep, ENOMEDIUM);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && start_scanned(r), tag + "the second core starts with r0 out and its start scan ends Done");
    fd::ScanStats st = r.core->shelf().last_scan();
    expect(st.status == fd::ScanStatus::Done && st.parsed == 0 && st.not_read.empty(),
           tag + "the start scan parses nothing and reads every path, " + std::to_string(st.parsed) + " parsed, " +
               std::to_string(st.not_read.size()) + " not read");
    kept_whole(r, ids, tag);
}

void an_unmounted_root_keeps_its_tracks_through_a_rescan()
{
    const std::string tag = "ghost rescan: ";
    Dirs d;
    more_root(d);
    std::set<uint64_t> ids;
    MorePins p;
    {
        Shelved h(d);
        CoreRig r(d, &h.fs, &h.roots);
        expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
        ids = track_ids(view_of(r)->snap());
        p = pin_more(r);
        expect(pins_kept(r, p) && pins_shown(r) == 2, tag + "premise: r1's song and album pinned");
        h.fs.out("r1", fd::TreeErr::Keep, ENOMEDIUM);
        expect(rescanned(r, h.fs), tag + "the rescan with r1 unmounted runs");
        fd::ScanStats st = r.core->shelf().last_scan();
        expect(st.status == fd::ScanStatus::Done && st.parsed == 0 && st.not_read.empty(),
               tag + "the rescan parses nothing, " + std::to_string(st.parsed) + " parsed, " +
                   std::to_string(st.not_read.size()) + " not read");
        kept_whole(r, ids, tag);
        expect(pins_kept(r, p) && pins_shown(r) == 2, tag + "r1's pins kept and shown");
    }
    Shelved h(d);
    h.fs.out("r1", fd::TreeErr::Keep, ENOMEDIUM);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && start_scanned(r), tag + "a second core starts with r1 out and its start scan ends Done");
    kept_whole(r, ids, tag + "second core: ");
    expect(pins_kept(r, p) && pins_shown(r) == 2, tag + "r1's pins kept through a second core");
}

void a_returned_root_reads_its_changes()
{
    const std::string tag = "ghost return: ";
    Dirs d;
    more_root(d);
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r1/More/04 d.mp3");
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan() && add_more(r, 6), tag + "r0 and r1 scan six songs");
    std::set<uint64_t> ids = track_ids(view_of(r)->snap());
    h.fs.out("r1", fd::TreeErr::Keep, ENOMEDIUM);
    expect(rescanned(r, h.fs) && track_ids(view_of(r)->snap()) == ids, tag + "r1 out at a rescan keeps its tracks");
    unlink((d.tree + "/r1/More/03 c.mp3").c_str());
    copy_file(g_fixtures + "/m22.mp3", d.tree + "/r1/More/04 d.mp3");
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r1/More/05 e.mp3");
    std::string sheet = kCueSheet;
    sheet.replace(sheet.find("\"One\""), 5, "\"Uno\"");
    sheet.replace(sheet.find("\"Two\""), 5, "\"Dos!\"");
    expect(write_file(d.tree + "/r1/More/img.cue", std::vector<uint8_t>(sheet.begin(), sheet.end())),
           tag + "the cue sheet is edited");
    h.fs.back();
    expect(rescanned(r, h.fs) && wait_until([&]() { return titled(view_of(r)->snap(), "Uno") != fd::kNone; }, 3000),
           tag + "the rescan with r1 back runs");
    fd::ScanStats st = r.core->shelf().last_scan();
    std::shared_ptr<const fp::View> v = view_of(r);
    const fd::Snapshot& s = v->snap();
    bool has_c = false, has_d = false, has_e = false;
    for (uint32_t i = 0; i < s.tracks(); i++) {
        std::string p;
        if (!v->path_of(i, p))
            continue;
        has_c = has_c || p.find("03 c.mp3") != std::string::npos;
        has_d = has_d || p.find("04 d.mp3") != std::string::npos;
        has_e = has_e || p.find("05 e.mp3") != std::string::npos;
    }
    expect(st.status == fd::ScanStatus::Done && st.not_read.empty() && st.parsed >= 3,
           tag + "the returned root is listed for real, " + std::to_string(st.parsed) + " parsed");
    expect(!has_c && has_d && has_e, tag + "the deleted file drops, the edited one stays, the added one is parsed");
    expect(titled(s, "Uno") != fd::kNone && titled(s, "Dos!") != fd::kNone && titled(s, "One") == fd::kNone,
           tag + "the edited cue gives new cue tracks");
}

void a_ghost_path_calls_no_provider()
{
    const std::string tag = "ghost calls: ";
    Dirs d;
    more_root(d);
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    fp::GhostFs g(d.tree, h.fs);
    g.set_snapshot(view_of(r)->snap_ptr());
    h.fs.out("r1", fd::TreeErr::Keep, ENOMEDIUM);
    std::vector<fd::TreeEnt> ents;
    g.list(d.tree, ents);
    fd::TreeRes top = g.list(d.tree + "/r1", ents);
    expect(top.cls == fd::TreeErr::Ok && !ents.empty() && h.fs.calls() == 1,
           tag + "the first list of the unmounted root asks the provider once and answers the ghost, " +
               std::to_string(h.fs.calls()) + " calls");
    fd::TreeRes more = g.list(d.tree + "/r1/More", ents);
    int got = 0;
    fd::TreeRes opened = g.open(d.tree + "/r1/More/03 c.mp3", got);
    fd::TreeRes rooted = g.root(d.tree + "/r1/More");
    expect(more.cls == fd::TreeErr::Ok && opened.cls == fd::TreeErr::Keep && got < 0 &&
               rooted.cls == fd::TreeErr::Keep && h.fs.calls() == 1,
           tag + "a second list, an open and a root under the ghosted root make no provider call, " +
               std::to_string(h.fs.calls()) + " calls");
    g.list(d.tree, ents);
    g.list(d.tree + "/r1", ents);
    expect(h.fs.calls() == 2, tag + "the next walk asks the provider again, " + std::to_string(h.fs.calls()) + " calls");
}

void a_root_out_keeps_or_drops(const std::string& tag, int err, bool kept)
{
    Dirs d;
    more_root(d);
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    std::set<uint64_t> ids = track_ids(view_of(r)->snap());
    h.fs.out("r1", fd::TreeErr::Keep, err);
    expect(rescanned(r, h.fs), tag + "the rescan with r1 out runs");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    fd::ScanStats st = r.core->shelf().last_scan();
    if (kept) {
        expect(st.status == fd::ScanStatus::Done && st.not_read.empty(), tag + "nothing not read");
        kept_whole(r, ids, tag);
        return;
    }
    expect(st.status == fd::ScanStatus::Done && fd::not_read_has(st.not_read, "r1/More/03 c.mp3"),
           tag + "r1 reads not read, " + std::to_string(st.not_read.size()) + " not read");
    expect(song_total(r) == 2 && titled(view_of(r)->snap(), "One") == fd::kNone,
           tag + "r1's tracks drop, " + std::to_string(song_total(r)) + " songs");
}

void a_revoked_root_keeps_its_tracks()
{
    a_root_out_keeps_or_drops("ghost revoked: ", EACCES, true);
}

void a_timed_out_root_reads_not_read()
{
    a_root_out_keeps_or_drops("ghost timeout: ", ETIMEDOUT, false);
}

void a_timed_out_root_counts_in_the_scan_state()
{
    Dirs d;
    more_root(d);
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan() && add_more(r, 5), "scan count: r0 and r1 scan five songs");
    h.fs.out("r1", fd::TreeErr::Keep, ETIMEDOUT);
    expect(rescanned(r, h.fs), "scan count: the rescan with r1 out runs");
    expect(wait_until([&]() { return r.core->items()[2].scan.not_read > 0; }, 10000),
           "scan count: the scan state counts r1 not read");
    h.fs.back();
    expect(rescanned(r, h.fs), "scan count: the rescan with r1 back runs");
    expect(wait_until([&]() { return r.core->items()[2].scan.not_read == 0; }, 10000),
           "scan count: a scan that reads everything counts none");
}

void a_removed_tree_document_drops_its_root()
{
    a_root_out_keeps_or_drops("ghost gone: ", ENOENT, false);
}

bool set_index_version(Dirs& d, uint32_t v)
{
    std::string path = d.files + "/lib/library.bin";
    std::vector<uint8_t> b = file_bytes(path);
    if (b.size() < 12)
        return false;
    for (int i = 0; i < 4; i++)
        b[size_t(8 + i)] = uint8_t(v >> (8 * i));
    return write_file(path, b);
}

void a_root_out_at_the_version_bump_drops_once()
{
    const std::string tag = "ghost bump: ";
    Dirs d;
    more_root(d);
    MorePins p;
    {
        Shelved h(d);
        CoreRig r(d, &h.fs, &h.roots);
        expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
        p = pin_more(r);
        expect(pins_kept(r, p), tag + "premise: r1's song and album pinned");
    }
    expect(set_index_version(d, 8), tag + "the index header reads version 8");
    Shelved h(d);
    h.fs.out("r1", fd::TreeErr::Keep, ENOMEDIUM);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && wait_until([&]() { return ready(r) && song_total(r) == 2; }, 10000),
           tag + "the first start after the bump drops r1 once, " + std::to_string(song_total(r)) + " songs");
    fd::ScanStats st = r.core->shelf().last_scan();
    expect(fd::not_read_has(st.not_read, "r1/More/03 c.mp3"), tag + "r1 is in not read");
    expect(pins_kept(r, p), tag + "r1's pins kept");
    h.fs.back();
    expect(rescanned(r, h.fs) && wait_until([&]() { return song_total(r) == 5; }, 10000),
           tag + "r1 back reparses");
    expect(pins_kept(r, p) && pins_shown(r) == 2, tag + "the pins resolve");
}

void a_version_8_index_keeps_its_ids_through_the_reparse()
{
    const std::string tag = "version 8: ";
    Dirs d;
    std::set<uint64_t> ids;
    std::vector<int64_t> songs;
    {
        CoreRig r(d);
        expect(r.start() && r.scan(), tag + "two songs scanned");
        ids = track_ids(view_of(r)->snap());
        songs = song_ids(r);
        expect(songs.size() == 2, tag + "premise: two song ids");
        if (songs.size() != 2)
            return;
        r.call(favorite_of(songs[0]));
        fd::PlayEntry e;
        e.track = uint64_t(songs[1]);
        e.played_ms = 60000;
        e.dur_ms = 120000;
        r.core->shelf().log_append(e);
    }
    expect(set_index_version(d, 8), tag + "the index header reads version 8");
    CoreRig r(d);
    expect(r.start() && start_scanned(r) &&
               wait_until([&]() { return view_of(r)->snap().head().version == fd::kLibVersion; }, 3000),
           tag + "the core starts on the version 8 index and shows the reparsed one");
    fd::ScanStats st = r.core->shelf().last_scan();
    expect(st.reused == 0 && st.parsed == 2, tag + "the first scan reparses every file, " +
                                                 std::to_string(st.reused) + " reused");
    expect(track_ids(view_of(r)->snap()) == ids, tag + "the ids carry over");
    w::Query q;
    q.tag = w::Query::Rows;
    q.count = 10;
    w::Answer a;
    q.listing.tag = w::Listing::Favorites;
    bool fav = r.core->query(uint32_t(r.generation()), q, a) && a.page.on && a.page.v.rows.size() == 1 &&
               int64_t(a.page.v.rows[0].id) == songs[0];
    q.listing.tag = w::Listing::History;
    bool hist = r.core->query(uint32_t(r.generation()), q, a) && a.page.on && a.page.v.rows.size() == 1 &&
                int64_t(a.page.v.rows[0].id) == songs[1];
    expect(fav && hist, tag + "favorites and history equal");
}

void a_version_9_index_is_reused_at_version_10()
{
    const std::string tag = "version 9: ";
    Dirs d;
    std::set<uint64_t> ids;
    std::vector<int64_t> songs;
    {
        CoreRig r(d);
        expect(r.start() && r.scan(), tag + "two songs scanned");
        ids = track_ids(view_of(r)->snap());
        songs = song_ids(r);
        expect(songs.size() == 2, tag + "premise: two song ids");
        if (songs.size() != 2)
            return;
        r.call(favorite_of(songs[0]));
        fd::PlayEntry e;
        e.track = uint64_t(songs[1]);
        e.played_ms = 60000;
        e.dur_ms = 120000;
        r.core->shelf().log_append(e);
    }
    std::vector<uint8_t> head = file_bytes(d.files + "/lib/library.bin");
    auto u32 = [&](size_t at) {
        uint32_t v = 0;
        for (size_t i = 0; i < 4; i++)
            v |= uint32_t(head[at + i]) << (8 * i);
        return v;
    };
    expect(head.size() >= 96 && u32(92) == u32(44),
           tag + "premise: the artist links count equals the links count, as in a version 9 file");
    expect(set_index_version(d, 9), tag + "the index header reads version 9");
    CoreRig r(d);
    expect(r.start() && start_scanned(r) &&
               wait_until([&]() { return view_of(r)->snap().head().version == fd::kLibVersion; }, 3000),
           tag + "the core starts on the version 9 index and shows version " + std::to_string(fd::kLibVersion));
    fd::ScanStats st = r.core->shelf().last_scan();
    expect(st.reused == 2 && st.parsed == 0,
           tag + "the first scan reuses every file, " + std::to_string(st.reused) + " reused, " +
               std::to_string(st.parsed) + " parsed");
    expect(track_ids(view_of(r)->snap()) == ids, tag + "the ids carry over");
    w::Query q;
    q.tag = w::Query::Rows;
    q.count = 10;
    w::Answer a;
    q.listing.tag = w::Listing::Favorites;
    bool fav = r.core->query(uint32_t(r.generation()), q, a) && a.page.on && a.page.v.rows.size() == 1 &&
               int64_t(a.page.v.rows[0].id) == songs[0];
    q.listing.tag = w::Listing::History;
    bool hist = r.core->query(uint32_t(r.generation()), q, a) && a.page.on && a.page.v.rows.size() == 1 &&
                int64_t(a.page.v.rows[0].id) == songs[1];
    expect(fav && hist, tag + "favorites and history equal");
}

void pin_cases_follow_the_not_read_rule()
{
    const std::string tag = "pins: ";
    Dirs d;
    more_root(d);
    MorePins p;
    {
        Shelved h(d);
        CoreRig r(d, &h.fs, &h.roots);
        expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
        p = pin_more(r);
        expect(pins_kept(r, p), tag + "premise: r1's song and album pinned");
        h.fs.out("r1", fd::TreeErr::Keep, ETIMEDOUT);
        expect(rescanned(r, h.fs) && wait_until([&]() { return song_total(r) == 2; }, 3000),
               tag + "premise: a scan with r1 unread drops its tracks");
        expect(pins_kept(r, p), tag + "(a) r1's pins kept after the unread scan");
    }
    Shelved h(d);
    h.fs.out("r1", fd::TreeErr::Keep, ETIMEDOUT);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && start_scanned(r), tag + "a second core starts with r1 unread and its start scan ends Done");
    expect(pins_kept(r, p), tag + "(a) r1's pins kept through a second core");
    for (int k = 0; k < 2; k++) {
        copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/0" + std::to_string(3 + k) + " x.mp3");
        expect(rescanned(r, h.fs) && wait_until([&]() { return song_total(r) == 3 + k; }, 3000),
               tag + "premise: a fresh scan with a change in r0 and r1 unread");
    }
    expect(pins_kept(r, p), tag + "(b) r1's pins kept through two fresh scans with r1 unread");
    h.fs.back();
    expect(rescanned(r, h.fs) && wait_until([&]() { return song_total(r) == 7; }, 3000), tag + "premise: r1 reads again");
    expect(pins_kept(r, p) && pins_shown(r) == 2, tag + "(c) r1's pins resolve");
    w::Call rm;
    rm.tag = w::Call::RemoveRoot;
    rm.uri = "content://tree/primary%3AMusic%2FMore";
    r.call(rm);
    expect(wait_until([&]() { return song_total(r) == 4; }, 10000), tag + "premise: r1 removed from the roots");
    expect(wait_until([&]() { return !pinned(r, w::Kind::Song, p.song) && !pinned(r, w::Kind::Album, p.album); }, 3000),
           tag + "(d) r1's pins pruned");
}

w::Reply scan_call(CoreRig& r, w::Call::Tag t)
{
    w::Call c;
    c.tag = t;
    return r.call(c);
}

bool scan_answer(CoreRig& r, int64_t n, bool good)
{
    return wait_until(
        [&]() {
            std::lock_guard<std::mutex> l(r.seen.mu);
            return std::any_of(r.seen.events.begin(), r.seen.events.end(), [&](const w::Event& e) {
                return e.tag == w::Event::Scanned && e.scan.done == n && e.scan.good == good;
            });
        },
        10000);
}

bool numbered(const w::Reply& x, CoreRig& r)
{
    return x.tag == w::Reply::Id && x.value == int64_t(r.core->shelf().scans_asked());
}

std::vector<int64_t> rows_of(CoreRig& r, w::Listing::Tag t)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = t;
    q.count = 10;
    w::Answer a;
    std::vector<int64_t> out;
    if (r.core->query(uint32_t(r.generation()), q, a) && a.page.on)
        for (const w::Row& row : a.page.v.rows)
            out.push_back(int64_t(row.id));
    return out;
}

std::vector<uint8_t> index_bytes(Dirs& d)
{
    return file_bytes(d.files + "/lib/library.bin");
}

struct Unpublished {
    int64_t gen = 0;
    std::vector<uint8_t> index;
    std::set<uint64_t> ids;
};

Unpublished published(Dirs& d, CoreRig& r)
{
    return {r.generation(), index_bytes(d), track_ids(view_of(r)->snap())};
}

bool same_published(Dirs& d, CoreRig& r, const Unpublished& was)
{
    return r.generation() == was.gen && index_bytes(d) == was.index && track_ids(view_of(r)->snap()) == was.ids;
}

void a_rescan_answers_its_scan_number()
{
    const std::string tag = "scan number: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    w::Reply x = scan_call(r, w::Call::Rescan);
    expect(numbered(x, r), tag + "a rescan answers the number it asked, " + std::to_string(x.value));
    expect(wait_until(
               [&]() {
                   w::Scan s = r.core->items()[2].scan;
                   return s.asked == x.value && s.done == x.value && s.good && !s.running;
               },
               10000),
           tag + "the scan state counts it asked, then answered good");
}

void a_failed_scan_reads_not_good_with_its_done()
{
    const std::string tag = "scan failed: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    std::string lib = d.files + "/lib";
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/03 c.mp3");
    chmod(lib.c_str(), 0555);
    w::Reply x = scan_call(r, w::Call::Rescan);
    bool ended = numbered(x, r) && scan_answer(r, x.value, false);
    chmod(lib.c_str(), 0755);
    w::Scan s;
    expect(ended && wait_until(
                        [&]() {
                            s = r.core->items()[2].scan;
                            return s.done == x.value && !s.good && !s.running && s.failed;
                        },
                        3000),
           tag + "a scan that cannot write reads not good at its number, done " + std::to_string(s.done));
}

void a_rebuild_reads_every_file_again_and_keeps_ids()
{
    const std::string tag = "rebuild ids: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan() && r.play() && r.playing(5000), tag + "two songs scanned and playing");
    w::Call pause;
    pause.tag = w::Call::Pause;
    r.call(pause);
    std::vector<int64_t> songs = song_ids(r);
    expect(songs.size() == 2, tag + "premise: two song ids");
    if (songs.size() != 2)
        return;
    pin(r, w::Kind::Song, songs[0]);
    r.call(favorite_of(songs[1]));
    fd::PlayEntry e;
    e.track = uint64_t(songs[0]);
    e.played_ms = 60000;
    e.dur_ms = 120000;
    r.core->shelf().played(e);
    std::vector<int64_t> pins = rows_of(r, w::Listing::Pins), favs = rows_of(r, w::Listing::Favorites),
                         hist = rows_of(r, w::Listing::History), queue = queue_ids(r);
    expect(pins.size() == 1 && favs.size() == 1 && !hist.empty() && queue.size() == 2,
           tag + "premise: a pin, a favorite, a history row and the queue");
    std::set<uint64_t> ids = track_ids(view_of(r)->snap());
    int64_t gen = r.generation();
    w::Reply x = scan_call(r, w::Call::Rebuild);
    expect(numbered(x, r), tag + "the rebuild answers the number it asked, " + std::to_string(x.value));
    expect(scan_answer(r, x.value, true) && wait_until([&]() { return r.generation() > gen; }, 3000),
           tag + "the rebuild answers good with a new generation");
    fd::ScanStats st = r.core->shelf().last_scan();
    expect(st.status == fd::ScanStatus::Done && st.tracks == 2 && st.parsed == st.tracks && st.reused == 0,
           tag + "every file read again, " + std::to_string(st.parsed) + " parsed, " + std::to_string(st.reused) +
               " reused");
    expect(track_ids(view_of(r)->snap()) == ids, tag + "the track ids kept");
    expect(rows_of(r, w::Listing::Pins) == pins && rows_of(r, w::Listing::Favorites) == favs &&
               rows_of(r, w::Listing::History) == hist && queue_ids(r) == queue,
           tag + "pins, favorites, history and the queue kept");
}

void a_rebuild_during_a_running_scan_asks_one_after_it()
{
    const std::string tag = "rebuild after a scan: ";
    Dirs d;
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    CoreRig r(d, &fs, &roots);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    fs.close_gate();
    w::Reply plain = scan_call(r, w::Call::Rescan);
    bool held = fs.wait_blocked(10000);
    int walks = fs.walks();
    w::Reply x = scan_call(r, w::Call::Rebuild);
    bool xn = numbered(x, r);
    fs.open_gate();
    expect(held && plain.tag == w::Reply::Id && xn && x.value == plain.value + 1,
           tag + "the rebuild asked during the running scan takes the next number, " + std::to_string(x.value));
    expect(scan_answer(r, x.value, true), tag + "the rebuild answers good after the running scan");
    fd::ScanStats st = r.core->shelf().last_scan();
    expect(fs.walks() == walks + 1 && st.reused == 0 && st.parsed == st.tracks,
           tag + "one walk after the running one reads every file again, " + std::to_string(fs.walks() - walks) +
               " walks, " + std::to_string(st.reused) + " reused");
}

void a_second_rebuild_takes_the_running_ones_number()
{
    const std::string tag = "rebuild twice: ";
    Dirs d;
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    CoreRig r(d, &fs, &roots);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    fs.close_gate();
    w::Reply first = scan_call(r, w::Call::Rebuild);
    bool fn = numbered(first, r);
    bool held = fs.wait_blocked(10000);
    int walks = fs.walks();
    w::Reply second = scan_call(r, w::Call::Rebuild);
    fs.open_gate();
    expect(held && fn && second.tag == w::Reply::Id && second.value == first.value,
           tag + "a rebuild asked while one runs takes its number, " + std::to_string(second.value));
    fp::Shelf& s = r.core->shelf();
    expect(scan_answer(r, first.value, true) &&
               wait_until([&]() { return !s.scanning() && !s.scan_queued(); }, 10000) && fs.walks() == walks,
           tag + "the running rebuild answers both with no second walk, " + std::to_string(fs.walks() - walks));
}

void a_rebuild_while_loading_passes()
{
    const std::string tag = "rebuild loading: ";
    Dirs d;
    {
        CoreRig first(d);
        expect(first.start() && first.scan(), tag + "two songs scanned");
    }
    expect(unlink((d.files + "/lib/library.bin").c_str()) == 0, tag + "the index removed");
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    fs.close_gate();
    CoreRig r(d, &fs, &roots);
    expect(r.start() && fs.wait_blocked(10000) && !ready(r), tag + "the start scan is inside r0, not ready");
    w::Reply x = scan_call(r, w::Call::Rebuild);
    bool xn = numbered(x, r);
    fs.open_gate();
    expect(xn, tag + "a rebuild passes while loading, reply " + std::to_string(int(x.tag)));
    expect(scan_answer(r, x.value, true) && wait_until([&]() { return ready(r) && song_total(r) == 2; }, 10000),
           tag + "the start scan and the rebuild answered, then ready");
}

void a_rebuild_with_a_root_out_is_refused_and_asks_none()
{
    const std::string tag = "rebuild refused: ";
    Dirs d;
    more_root(d);
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    std::set<uint64_t> ids = track_ids(view_of(r)->snap());
    expect(rename((d.tree + "/r1").c_str(), (d.tree + "/r1.out").c_str()) == 0, tag + "r1 goes away");
    h.fs.out("r1", fd::TreeErr::Keep, ENOMEDIUM);
    uint32_t asked = r.core->shelf().scans_asked();
    w::Reply x = scan_call(r, w::Call::Rebuild);
    expect(x.tag == w::Reply::Failed && x.fault == w::Fault::Refused && x.message == "folder not present" &&
               r.core->shelf().scans_asked() == asked,
           tag + "a rebuild with r1 out is refused and asks nothing, reply " + std::to_string(int(x.tag)));
    w::Reply y = scan_call(r, w::Call::Rescan);
    expect(numbered(y, r) && scan_answer(r, y.value, true) && track_ids(view_of(r)->snap()) == ids,
           tag + "a rescan with r1 still out answers good and keeps r1's tracks");
}

class FreshRoots : public fp::RootTable {
public:
    explicit FreshRoots(fp::RootTable& in) : in_(in) {}
    std::vector<w::Root> list(bool fresh = false) const override
    {
        std::vector<w::Root> rs = in_.list(fresh);
        if (fresh) {
            freshes_++;
            for (w::Root& r : rs)
                r.available = r.available && !out.load();
        }
        return rs;
    }
    fp::RootAdd add(const std::string& uri, std::string& err) override { return in_.add(uri, err); }
    bool remove(const std::string& uri) override { return in_.remove(uri); }
    int freshes() const { return freshes_.load(); }

    std::atomic<bool> out{false};

private:
    fp::RootTable& in_;
    mutable std::atomic<int> freshes_{0};
};

void a_rebuild_reads_the_roots_fresh()
{
    const std::string tag = "rebuild fresh: ";
    Dirs d;
    fp::FileRoots file(d.files + "/roots.bin", d.tree);
    FreshRoots roots(file);
    CoreRig r(d, nullptr, &roots);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    roots.out = true;
    uint32_t asked = r.core->shelf().scans_asked();
    w::Reply x = scan_call(r, w::Call::Rebuild);
    expect(x.tag == w::Reply::Failed && x.fault == w::Fault::Refused && roots.freshes() == 1 &&
               r.core->shelf().scans_asked() == asked,
           tag + "a fresh read with r0 out refuses the rebuild, " + std::to_string(roots.freshes()) + " fresh reads");
}

void an_eject_during_a_rebuild_publishes_nothing()
{
    const std::string tag = "rebuild eject: ";
    Dirs d;
    more_root(d);
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots, "r1");
    CoreRig r(d, &fs, &roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    MorePins p = pin_more(r);
    expect(pins_kept(r, p), tag + "premise: r1's song and album pinned");
    Unpublished was = published(d, r);
    fs.close_gate();
    w::Reply x = scan_call(r, w::Call::Rebuild);
    bool xn = numbered(x, r);
    bool held = fs.wait_blocked(10000);
    fs.go_out();
    r.core->ejected({1});
    w::Call pause;
    pause.tag = w::Call::Pause;
    r.call(pause);
    fs.open_gate();
    expect(held && xn && scan_answer(r, x.value, false), tag + "the rebuild's rerun stops card out at its number");
    expect(same_published(d, r, was) && pins_kept(r, p),
           tag + "nothing published: the generation, the index, r1's tracks and pins kept");
    fs.back();
    r.core->mounted({1});
    expect(wait_until(
               [&]() {
                   w::Scan s = r.core->items()[2].scan;
                   return s.done > x.value && s.good && !s.running;
               },
               10000) &&
               track_ids(view_of(r)->snap()) == was.ids && pins_kept(r, p),
           tag + "the mount's plain rescan keeps r1's tracks and pins");
}

void a_root_going_out_during_a_rebuild_publishes_nothing()
{
    const std::string tag = "rebuild root out: ";
    Dirs d;
    more_root(d);
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    MorePins p = pin_more(r);
    expect(pins_kept(r, p), tag + "premise: r1's song and album pinned");
    Unpublished was = published(d, r);
    h.fs.out("r1", fd::TreeErr::Keep, ENOMEDIUM);
    w::Reply x = scan_call(r, w::Call::Rebuild);
    expect(numbered(x, r) && scan_answer(r, x.value, false), tag + "the rebuild stops card out at its number");
    expect(same_published(d, r, was) && pins_kept(r, p),
           tag + "nothing published: the generation, the index, r1's tracks and pins kept");
}

void a_failed_read_during_a_rebuild_publishes_nothing()
{
    const std::string tag = "rebuild read fails: ";
    Dirs d;
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    Unpublished was = published(d, r);
    h.fs.out("r0/Tones/01 a.mp3", fd::TreeErr::Fail, EIO);
    w::Reply x = scan_call(r, w::Call::Rebuild);
    expect(numbered(x, r) && scan_answer(r, x.value, false), tag + "the rebuild stops at the failed open");
    expect(same_published(d, r, was), tag + "nothing published: the generation, the index and the track kept");
}

void a_stopped_rebuild_with_nothing_folded_asks_no_further_walk()
{
    const std::string tag = "rebuild stop alone: ";
    Dirs d;
    more_root(d);
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    Unpublished was = published(d, r);
    h.fs.out("r1", fd::TreeErr::Keep, ETIMEDOUT);
    w::Reply x = scan_call(r, w::Call::Rebuild);
    bool stopped = numbered(x, r) && scan_answer(r, x.value, false);
    int walks = h.fs.walks();
    expect(stopped && r.core->shelf().scans_asked() == uint32_t(x.value),
           tag + "the stop asks no further scan, " + std::to_string(r.core->shelf().scans_asked()) + " asked");
    std::this_thread::sleep_for(std::chrono::milliseconds(1000));
    expect(h.fs.walks() == walks && same_published(d, r, was),
           tag + "no walk follows and nothing published, " + std::to_string(h.fs.walks() - walks) + " walks");
}

void a_stopped_rebuild_is_followed_by_one_plain_rescan()
{
    const std::string tag = "rebuild follow up: ";
    Dirs d;
    more_root(d);
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots, "r1");
    CoreRig r(d, &fs, &roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    fs.close_gate();
    w::Reply plain = scan_call(r, w::Call::Rescan);
    bool held = fs.wait_blocked(10000);
    fs.go_out();
    w::Reply x = scan_call(r, w::Call::Rebuild);
    w::Reply folded = scan_call(r, w::Call::Rescan);
    fs.hold_next_probe();
    fs.open_gate();
    bool parked = fs.wait_probe(10000);
    int walks = fs.walks();
    bool deleted = unlink((d.tree + "/r0/Tones/02 b.mp3").c_str()) == 0;
    fs.let_probe();
    expect(held && parked && deleted && plain.tag == w::Reply::Id && x.value == plain.value + 1 &&
               folded.value == x.value + 1,
           tag + "premise: a rescan folded into the rebuild's job, held at its start probe while a file goes");
    expect(scan_answer(r, folded.value, false), tag + "the rebuild's walk stops at r1 and answers the folded rescan");
    fp::Shelf& s = r.core->shelf();
    expect(scan_answer(r, folded.value + 1, true) && wait_until([&]() { return song_total(r) == 4; }, 3000),
           tag + "one plain rescan follows, keeps r1 and drops the deleted track, " + std::to_string(song_total(r)) +
               " songs");
    expect(wait_until([&]() { return !s.scanning() && !s.scan_queued(); }, 10000) && fs.walks() == walks + 2,
           tag + "exactly one walk after the rebuild's, " + std::to_string(fs.walks() - walks) + " walks");
}

void a_stop_of_two_rebuilds_asked_during_a_walk_asks_no_further_walk()
{
    const std::string tag = "rebuild twice stopped: ";
    Dirs d;
    more_root(d);
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots, "r1");
    CoreRig r(d, &fs, &roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    fs.go_out();
    fs.close_gate();
    w::Reply plain = scan_call(r, w::Call::Rescan);
    bool held = fs.wait_blocked(10000);
    w::Reply x = scan_call(r, w::Call::Rebuild);
    w::Reply y = scan_call(r, w::Call::Rebuild);
    bool yn = numbered(y, r);
    fs.hold_next_probe();
    fs.open_gate();
    bool first = scan_answer(r, plain.value, true);
    bool parked = fs.wait_probe(10000);
    int walks = fs.walks();
    fs.let_probe();
    expect(held && first && parked && yn && x.value == plain.value + 1 && y.value == x.value + 1,
           tag + "premise: two rebuilds asked while a plain walk runs take two numbers, that walk answers good");
    fp::Shelf& s = r.core->shelf();
    expect(scan_answer(r, y.value, false) && s.scans_asked() == uint32_t(y.value),
           tag + "the rebuilds' walk stops at r1 and asks no further scan, " + std::to_string(s.scans_asked()) +
               " asked");
    expect(!wait_until([&]() { return fs.walks() > walks + 1 || s.scans_asked() > uint32_t(y.value); }, 1000),
           tag + "no walk follows the rebuilds' one, " + std::to_string(fs.walks() - walks) + " walks");
}

class ParkRoots : public fp::RootTable {
public:
    explicit ParkRoots(fp::RootTable& in) : in_(in) {}
    std::vector<w::Root> list(bool fresh = false) const override
    {
        if (!fresh && std::this_thread::get_id() == on.load()) {
            std::unique_lock<std::mutex> l(mu_);
            if (when_ && when_()) {
                when_ = nullptr;
                parked_ = true;
                cv_.notify_all();
                cv_.wait_for(l, std::chrono::milliseconds(10000), [this]() { return !parked_; });
            }
        }
        return in_.list(fresh);
    }
    fp::RootAdd add(const std::string& uri, std::string& err) override { return in_.add(uri, err); }
    bool remove(const std::string& uri) override { return in_.remove(uri); }
    void arm(std::function<bool()> when)
    {
        std::lock_guard<std::mutex> l(mu_);
        when_ = std::move(when);
    }
    bool wait_parked(int64_t ms)
    {
        std::unique_lock<std::mutex> l(mu_);
        return cv_.wait_for(l, std::chrono::milliseconds(ms), [this]() { return parked_; });
    }
    void let_go()
    {
        std::lock_guard<std::mutex> l(mu_);
        parked_ = false;
        cv_.notify_all();
    }

    std::atomic<std::thread::id> on{};

private:
    fp::RootTable& in_;
    mutable std::mutex mu_;
    mutable std::condition_variable cv_;
    mutable std::function<bool()> when_;
    mutable bool parked_ = false;
};

void a_card_out_answer_after_the_poll_is_polled()
{
    const std::string tag = "scan unpolled: ";
    Dirs d;
    more_root(d);
    fp::FileRoots files(d.files + "/roots.bin", d.tree);
    ParkRoots roots(files);
    SlowFs fs(d.tree, roots, "r1");
    CoreRig r(d, &fs, &roots);
    r.before = [&]() { roots.on = std::this_thread::get_id(); };
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    fp::Shelf& s = r.core->shelf();
    int64_t n = int64_t(s.scans_asked()) + 1;
    fs.go_out();
    roots.arm([&]() { return s.items()[2].scan.asked >= n; });
    fs.hold_next_probe();
    w::Reply x = scan_call(r, w::Call::Rebuild);
    bool parked = roots.wait_parked(10000) && fs.wait_probe(10000);
    roots.arm(nullptr);
    w::Scan polled = s.items()[2].scan;
    fs.let_probe();
    bool ended = wait_until([&]() { return s.scans_done() == uint32_t(n) && !s.scanning(); }, 10000);
    expect(parked && x.tag == w::Reply::Id && x.value == n && polled.asked == n && polled.done == n - 1 && ended,
           tag + "premise: the rebuild ends card out while the loop is parked in the poll that read its ask, done " +
               std::to_string(polled.done));
    roots.let_go();
    expect(numbered(x, r) && scan_answer(r, n, false), tag + "the answer that landed after the poll is polled");
    w::Scan shown;
    expect(wait_until(
               [&]() {
                   shown = r.core->items()[2].scan;
                   return shown.done == n && !shown.good && !shown.running && shown.failed;
               },
               3000),
           tag + "the scan state reads it ended not good, done " + std::to_string(shown.done));
}

void a_latched_good_rebuild(Dirs& d, Shelved& h, CoreRig& r, const std::string& tag)
{
    int64_t gen = r.generation();
    h.fs.out("r0/Lists/mix.m3u8", fd::TreeErr::Fail, EIO);
    w::Reply x = scan_call(r, w::Call::Rebuild);
    expect(numbered(x, r) && scan_answer(r, x.value, true) &&
               wait_until([&]() { return r.generation() > gen; }, 3000),
           tag + "the rebuild publishes though a list read failed after its walk");
    h.fs.back();
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/03 c.mp3");
    w::Reply y = scan_call(r, w::Call::Rescan);
    expect(numbered(y, r) && scan_answer(r, y.value, true) && wait_until([&]() { return song_total(r) == 3; }, 3000),
           tag + "a plain rescan after it publishes a changed file, " + std::to_string(song_total(r)) + " songs");
}

void list_root(Dirs& d)
{
    mkdir((d.tree + "/r0/Lists").c_str(), 0755);
    std::string m3u = "../Tones/01 a.mp3\n";
    expect(write_file(d.tree + "/r0/Lists/mix.m3u8", std::vector<uint8_t>(m3u.begin(), m3u.end())),
           "the list is written");
}

void a_latch_after_a_good_strict_walk_lets_the_next_scan_publish()
{
    const std::string tag = "rebuild latch: ";
    Dirs d;
    list_root(d);
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    a_latched_good_rebuild(d, h, r, tag);
}

void a_second_rebuild_after_a_latch_publishes()
{
    const std::string tag = "rebuild after a latch: ";
    Dirs d;
    list_root(d);
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    a_latched_good_rebuild(d, h, r, tag);
    w::Reply z = scan_call(r, w::Call::Rebuild);
    expect(numbered(z, r) && scan_answer(r, z.value, true), tag + "a second rebuild answers good");
    fd::ScanStats st = r.core->shelf().last_scan();
    expect(st.status == fd::ScanStatus::Done && st.tracks == 3 && st.parsed == st.tracks,
           tag + "the second rebuild reads every file again, " + std::to_string(st.parsed) + " parsed");
}

void a_second_rebuild_during_a_latched_walk_keeps_the_latch()
{
    const std::string tag = "rebuild latched twice: ";
    Dirs d;
    more_root(d);
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots, "r1");
    CoreRig r(d, &fs, &roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    MorePins p = pin_more(r);
    expect(pins_kept(r, p), tag + "premise: r1's song and album pinned");
    Unpublished was = published(d, r);
    fs.go_out();
    fs.hold_probe_at_out();
    w::Reply x = scan_call(r, w::Call::Rebuild);
    bool xn = numbered(x, r);
    bool parked = fs.wait_probe(10000);
    w::Reply y = scan_call(r, w::Call::Rebuild);
    fs.let_probe();
    expect(parked && xn && y.tag == w::Reply::Id && y.value == x.value,
           tag + "a second rebuild asked during the latched walk takes its number");
    expect(scan_answer(r, x.value, false), tag + "the walk stops card out");
    expect(same_published(d, r, was) && pins_kept(r, p),
           tag + "nothing published: the generation, the index, r1's tracks and pins kept");
}

void a_walk_starting_after_the_tickets_answer_is_plain()
{
    const std::string tag = "rebuild late walk: ";
    Dirs d;
    more_root(d);
    std::atomic<bool> stall{false}, stalled{false};
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots, "r1");
    CoreRig r(d, &fs, &roots);
    r.before = [&]() {
        while (stall.load()) {
            stalled = true;
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        }
        stalled = false;
    };
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    std::set<uint64_t> ids = track_ids(view_of(r)->snap());
    fs.close_gate();
    w::Reply x = scan_call(r, w::Call::Rebuild);
    bool held = fs.wait_blocked(10000);
    w::Reply y = scan_call(r, w::Call::Rescan);
    bool yn = numbered(y, r);
    stall = true;
    bool paused = wait_until([&]() { return stalled.load(); }, 3000);
    fs.hold_next_probe();
    fs.open_gate();
    bool parked = fs.wait_probe(10000);
    fs.go_out();
    fs.let_probe();
    fp::Shelf& s = r.core->shelf();
    bool walked = wait_until([&]() { return s.scans_done() >= uint32_t(y.value) && !s.scanning(); }, 10000);
    stall = false;
    expect(held && paused && parked && walked && yn && y.value == x.value + 1,
           tag + "premise: the rescan's walk listed after the rebuild's answer, before any poll");
    expect(scan_answer(r, y.value, true) && track_ids(view_of(r)->snap()) == ids,
           tag + "that walk ghosts r1 and answers good with r1's tracks kept");
}

void a_walk_running_at_the_rebuild_ask_is_not_strict()
{
    const std::string tag = "rebuild running walk: ";
    Dirs d;
    more_root(d);
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots, "r1");
    CoreRig r(d, &fs, &roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    std::set<uint64_t> ids = track_ids(view_of(r)->snap());
    fs.go_out();
    fs.close_gate();
    w::Reply plain = scan_call(r, w::Call::Rescan);
    bool held = fs.wait_blocked(10000);
    w::Reply x = scan_call(r, w::Call::Rebuild);
    bool xn = numbered(x, r);
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/03 d.mp3");
    fs.hold_next_probe();
    fs.open_gate();
    bool first = scan_answer(r, plain.value, true);
    bool parked = fs.wait_probe(10000);
    fs.let_probe();
    expect(held && plain.tag == w::Reply::Id && first, tag + "the walk running at the ask ghosts r1 and answers good");
    expect(parked && xn && scan_answer(r, x.value, false), tag + "the rebuild's own walk is strict and stops at r1");
    std::set<uint64_t> now;
    expect(wait_until(
               [&]() {
                   now = track_ids(view_of(r)->snap());
                   return now.size() == 6 && std::includes(now.begin(), now.end(), ids.begin(), ids.end());
               },
               3000),
           tag + "the running walk published the new file with r1's tracks, " + std::to_string(now.size()) +
               " tracks");
}

void a_walk_counted_before_the_ask_and_listed_after_it_is_strict()
{
    const std::string tag = "rebuild counted walk: ";
    Dirs d;
    more_root(d);
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots, "r1");
    CoreRig r(d, &fs, &roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    std::set<uint64_t> ids = track_ids(view_of(r)->snap());
    fs.go_out();
    int at = fs.probes();
    fs.hold_probe(at + 1);
    w::Reply plain = scan_call(r, w::Call::Rescan);
    bool parked = fs.wait_probe(10000);
    w::Reply x = scan_call(r, w::Call::Rebuild);
    bool xn = numbered(x, r);
    fs.let_probe(at + 3);
    bool first = scan_answer(r, plain.value, false);
    bool again = fs.wait_probe(10000);
    fs.let_probe();
    expect(parked && plain.tag == w::Reply::Id && first,
           tag + "the rescan's job held at its start probe lists after the ask, so it is strict and stops at r1");
    expect(again && xn && x.value == plain.value + 1 && scan_answer(r, x.value, false),
           tag + "the rebuild's job stops at its start probe on the latch");
    expect(scan_answer(r, x.value + 1, true) && track_ids(view_of(r)->snap()) == ids,
           tag + "one plain walk follows, answers good and keeps r1's tracks through the ghost");
}

void a_plain_scan_after_a_rebuild_ghosts_again()
{
    const std::string tag = "rebuild then ghost: ";
    Dirs d;
    more_root(d);
    Shelved h(d);
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && r.scan() && add_more(r, 5), tag + "r0 and r1 scan five songs");
    std::set<uint64_t> ids = track_ids(view_of(r)->snap());
    w::Reply x = scan_call(r, w::Call::Rebuild);
    expect(numbered(x, r) && scan_answer(r, x.value, true), tag + "the rebuild publishes");
    h.fs.out("r1", fd::TreeErr::Keep, ENOMEDIUM);
    w::Reply y = scan_call(r, w::Call::Rescan);
    expect(numbered(y, r) && scan_answer(r, y.value, true) && track_ids(view_of(r)->snap()) == ids,
           tag + "a plain rescan with r1 out ghosts it and keeps its tracks");
}

int64_t list_id(CoreRig& r)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Playlists;
    q.count = 10;
    w::Answer a;
    return r.core->query(uint32_t(r.generation()), q, a) && a.page.on && a.page.v.rows.size() == 1
               ? a.page.v.rows[0].id
               : 0;
}

std::vector<int64_t> list_tracks(CoreRig& r, int64_t id)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::PlaylistTracks;
    q.listing.id = id;
    q.count = 10;
    w::Answer a;
    std::vector<int64_t> out;
    if (r.core->query(uint32_t(r.generation()), q, a) && a.page.on)
        for (const w::Row& row : a.page.v.rows)
            out.push_back(int64_t(row.id));
    return out;
}

void a_held_list_entry_binds_no_decoy()
{
    const std::string tag = "decoy: ";
    Dirs d;
    for (const char* sub : {"/r0/Held", "/r0/held", "/r0/Lists"})
        mkdir((d.tree + sub).c_str(), 0755);
    copy_file(g_fixtures + "/m22.mp3", d.tree + "/r0/Held/x.mp3");
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/held/x.mp3");
    std::string m3u = "../Tones/01 a.mp3\n../Held/x.mp3\n";
    expect(write_file(d.tree + "/r0/Lists/mix.m3u8", std::vector<uint8_t>(m3u.begin(), m3u.end())),
           tag + "the mixed list is written");
    Shelved h(d);
    std::vector<int64_t> ids;
    {
        CoreRig r(d, &h.fs, &h.roots);
        expect(r.start() && r.scan(4), tag + "four songs scanned");
        ids = ids_of(r, {"/Tones/01 a.mp3", "/Held/x.mp3", "/held/x.mp3", "/Tones/02 b.mp3"});
        int64_t list = list_id(r);
        expect(list && list_tracks(r, list) == std::vector<int64_t>{ids[0], ids[1]},
               tag + "premise: the list holds a and x");
        h.fs.out("r0/Held", fd::TreeErr::Keep, ETIMEDOUT);
        expect(rescanned(r, h.fs) && wait_until([&]() { return song_total(r) == 3; }, 3000),
               tag + "premise: the held dir reads not read and its track drops");
        w::Call add;
        add.tag = w::Call::PlaylistAdd;
        add.id = list_id(r);
        add.ids = {ids[3]};
        expect(r.call(add).tag == w::Reply::Done, tag + "an add to the list answers");
        std::vector<int64_t> now = list_tracks(r, list_id(r));
        expect(std::find(now.begin(), now.end(), ids[2]) == now.end() &&
                   std::count(now.begin(), now.end(), ids[0]) == 1 && std::count(now.begin(), now.end(), ids[3]) == 1,
               tag + "the held entry stays unresolved and binds no decoy, " + std::to_string(now.size()) + " rows");
    }
    h.fs.back();
    CoreRig r(d, &h.fs, &h.roots);
    expect(r.start() && start_scanned(r), tag + "a second core starts with the held dir readable");
    std::vector<int64_t> again;
    expect(wait_until(
               [&]() {
                   again = list_tracks(r, list_id(r));
                   return again == std::vector<int64_t>{ids[0], ids[1], ids[3]};
               },
               3000),
           tag + "the held line survives the saved edit: the list shows x again, " + std::to_string(again.size()) +
               " rows");
}

void a_short_row_on_repeat_one_keeps_the_outbox_bounded()
{
    const std::string tag = "outbox: ";
    Dirs d;
    only_empties(d, 0, tag);
    expect(write_empty_wav(d.tree + "/r0/Tones/00 short.wav", 1), tag + "the one frame wav is written");
    CoreRig r(d);
    expect(r.start() && r.scan(1), tag + "the one frame wav scans");
    std::vector<int64_t> ids = ids_of(r, {"/00 short.wav"});
    set_repeat(r, w::Repeat::One);
    expect(ids[0] && play_ids(r, ids), tag + "the short row plays on repeat one");
    expect(wait_until([&]() { return r.seen.count(w::Event::Started) >= 5; }, 3000),
           tag + "premise: the short row passes, " + std::to_string(r.seen.count(w::Event::Started)) + " started");
    r.seen.hold_until = mono_ms() + 1000;
    std::this_thread::sleep_for(std::chrono::milliseconds(1000));
    size_t passes = r.core->queued_passes();
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    call_tag(r, w::Call::Stop);
    expect(passes <= 3, tag + "at most 3 pass events queued after 1 s unread, " + std::to_string(passes));
    expect(r.seen.skipped == 0, tag + "no event skipped, " + std::to_string(r.seen.skipped.load()) + " skipped");
}

constexpr char kRoomOne[] = "Preamp: -3 dB\nFilter 1: ON PK Fc 1000 Hz Gain 2 dB Q 1.41\n";

std::string graphic_eq()
{
    std::string text = "GraphicEQ:";
    for (int i = 0; i < 40; i++) {
        double f = 20 * std::pow(1000.0, i / 39.0);
        double o = std::log2(f / 1000);
        char b[64];
        snprintf(b, sizeof b, "%s %.1f %.2f", i ? ";" : "", f, -3 * std::exp(-o * o));
        text += b;
    }
    return text + "\n";
}

w::Call eq_import_of(const std::string& name, const std::string& text)
{
    w::Call c;
    c.tag = w::Call::EqImport;
    c.name = name;
    c.text = text;
    return c;
}

w::Call eq_on_of(bool on)
{
    w::Call c;
    c.tag = w::Call::EqOn;
    c.on = on;
    return c;
}

w::Call eq_preamp_of(int32_t preamp10)
{
    w::Call c;
    c.tag = w::Call::EqPreamp;
    c.value = preamp10;
    return c;
}

w::EqView eq_view_of(CoreRig& r)
{
    for (const w::Item& i : r.core->items())
        if (i.tag == w::Item::EqState)
            return i.view;
    return w::EqView{};
}

void an_eq_call_changes_the_eq_state_item_and_the_applied_curve()
{
    const std::string tag = "eq call: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start(), tag + "the core starts");
    expect(eq_view_of(r).key == fp::kEqOff && !r.core->eq().applied(fp::kEqUser),
           tag + "premise: the key is off and nothing plays");
    w::Reply x = r.call(eq_import_of("Room One", kRoomOne));
    expect(x.tag == w::Reply::Eq && x.answer == w::EqAnswer::Done && x.name.on && x.name.v == "Room One",
           tag + "the import answers done with its name");
    w::EqView v = eq_view_of(r);
    expect(v.on && v.key == "Room One" && v.presets == std::vector<std::string>{"Room One"} && v.shown.on &&
               v.shown.v.preamp10 == -30 &&
               v.shown.v.filters == std::vector<w::EqFilter>{{w::EqFilterType::Peak, 1000000, 20, 141}},
           tag + "the item shows the imported preset");
    const fa::EqProfile* a = r.core->eq().applied(fp::kEqUser);
    expect(a && a->preamp == -3.0 && a->count == 1 && a->bands[0].type == fa::BandType::Peak &&
               a->bands[0].freq == 1000.0 && a->bands[0].gain == 2.0,
           tag + "the store's applied curve is the preset's");
    expect(r.call(eq_on_of(false)).answer == w::EqAnswer::Done, tag + "eq off answers done");
    v = eq_view_of(r);
    expect(!v.on && v.key == "Room One" && v.shown.on && !r.core->eq().applied(fp::kEqUser),
           tag + "eq off keeps the key and its bands and applies nothing");
}

void an_eq_rename_answers_through_the_core()
{
    const std::string tag = "eq rename: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start(), tag + "the core starts");
    expect(r.call(eq_import_of("Room One", kRoomOne)).answer == w::EqAnswer::Done, tag + "premise: Room One imported");
    expect(r.call(eq_import_of("Other", kRoomOne + std::string("Filter 2: ON PK Fc 2000 Hz Gain 1 dB Q 1.00\n")))
                   .answer == w::EqAnswer::Done,
           tag + "premise: Other imported");
    w::Call c;
    c.tag = w::Call::EqRename;
    c.key = "Other";
    c.name = "Hall";
    w::Reply x = r.call(c);
    expect(x.tag == w::Reply::Eq && x.answer == w::EqAnswer::Done && x.name.on && x.name.v == "Hall",
           tag + "the rename answers done with the new name");
    w::EqView v = eq_view_of(r);
    expect(v.key == "Hall" && v.presets == (std::vector<std::string>{"Hall", "Room One"}),
           tag + "the item shows the key and the list renamed");
    c.key = "Hall";
    c.name = "ROOM ONE";
    x = r.call(c);
    expect(x.tag == w::Reply::Eq && x.answer == w::EqAnswer::Taken, tag + "a listed name in another case answers taken");
}

void a_restart_through_core_restores_on_key_custom_and_presets()
{
    const std::string tag = "eq restart: ";
    Dirs d;
    w::EqView before;
    {
        CoreRig r(d);
        expect(r.start(), tag + "the first core starts");
        expect(r.call(eq_import_of("Room One", kRoomOne)).answer == w::EqAnswer::Done,
               tag + "premise: the import answers done");
        expect(r.call(eq_preamp_of(-40)).answer == w::EqAnswer::Done && r.core->eq().origin(fp::kEqUser) == "Room One",
               tag + "premise: an edit of the preset forks custom from it");
        expect(r.call(eq_on_of(false)).answer == w::EqAnswer::Done, tag + "premise: eq off answers done");
        before = eq_view_of(r);
    }
    CoreRig r(d);
    expect(r.start(), tag + "a second core starts");
    w::EqView v = eq_view_of(r), a = v, b = before;
    a.levels = b.levels = w::EqLevels{};
    expect(a == b && !v.on && v.key == fp::kEqCustom && v.presets == std::vector<std::string>{"Room One"} &&
               v.shown.on && v.shown.v.preamp10 == -40,
           tag + "the second core shows eq off, custom and the preset");
    expect(r.core->eq().origin(fp::kEqUser) == "Room One" && !r.core->eq().applied(fp::kEqUser),
           tag + "custom keeps its origin and the store applies nothing while eq is off");
}

void a_restart_through_core_restores_both_stages()
{
    const std::string tag = "eq stages: ";
    Dirs d;
    {
        fp::EqStoreConfig c;
        c.dir = d.files;
        c.cap = fd::tok::eq_profilesMax >> 16;
        fp::EqStore s(std::move(c));
        s.load();
        fp::EqResult x;
        expect(s.import(0, fp::kEqUser, "Room One", kRoomOne, 0, x) && x.answer == w::EqAnswer::Done,
               tag + "premise: the user stage imports Room One");
        expect(s.pick(fp::kEqCorrection, "Room One", 10).answer == w::EqAnswer::Done &&
                   s.set_preamp(fp::kEqCorrection, -40, 20).answer == w::EqAnswer::Done,
               tag + "premise: the correction stage forks custom from it");
        s.stop();
    }
    CoreRig r(d);
    expect(r.start(), tag + "the core starts");
    const fp::EqStore& eq = r.core->eq();
    expect(eq.key(fp::kEqUser) == "Room One" && eq.key(fp::kEqCorrection) == fp::kEqCustom &&
               eq.origin(fp::kEqCorrection) == "Room One" && eq.shown(fp::kEqCorrection) &&
               eq.shown(fp::kEqCorrection)->preamp10 == -40,
           tag + "both stages read back");
    expect(wait_until([&]() { return eq.applied(fp::kEqUser) && eq.applied(fp::kEqCorrection); }, 5000),
           tag + "both stages play");
    std::unique_ptr<fa::EqSet> set = eq.make_set();
    expect(set && set->has_correction, tag + "the set holds the correction rows");
}

void an_import_with_a_fit_replies_when_the_fit_lands()
{
    const std::string tag = "eq fit: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start(), tag + "the core starts");
    r.fits.hold();
    int64_t id = r.next++;
    r.core->post(id, eq_import_of("Tilt GraphicEQ", graphic_eq()));
    expect(r.fits.reached(1), tag + "premise: the fit runs on the worker");
    expect(r.call(eq_on_of(false)).answer == w::EqAnswer::Done, tag + "a call during the fit answers at once");
    w::Reply x;
    expect(!r.seen.reply(id, x, 200), tag + "the import's reply waits for its fit");
    r.fits.open();
    expect(r.seen.reply(id, x, 10000) && x.tag == w::Reply::Eq && x.answer == w::EqAnswer::Done && x.name.on &&
               x.name.v == "Tilt",
           tag + "the reply comes when the fit lands, done with its name");
    w::EqView v = eq_view_of(r);
    expect(v.key == "Tilt" && v.presets == std::vector<std::string>{"Tilt"} && v.shown.on,
           tag + "the fitted preset shows");
}

void a_scan_landing_resends_the_eq_levels()
{
    const std::string tag = "eq scan: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start(), tag + "the core starts");
    r.scans.hold();
    expect(r.call(eq_import_of("Room One", kRoomOne)).answer == w::EqAnswer::Done,
           tag + "premise: the import answers done");
    expect(r.scans.reached(1), tag + "premise: the applied curve's scan runs on the worker");
    expect(!eq_view_of(r).levels.peak10.on, tag + "no peak gain while the scan runs");
    r.scans.open();
    expect(wait_until([&]() { return eq_view_of(r).levels.peak10.on; }, 10000),
           tag + "the landed scan resends the levels with the peak");
}

void the_core_writes_the_eq_state_at_its_due()
{
    const std::string tag = "eq due: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start() && wait_until([&]() { return ready(r); }, 5000), tag + "the core starts with its library ready");
    std::string state = d.files + "/" + fp::kEqStateFile;
    int64_t t0 = boot_ns() / 1000000;
    expect(r.call(eq_on_of(false)).answer == w::EqAnswer::Done, tag + "eq off answers done");
    expect(wait_until([&]() { return access(state.c_str(), F_OK) == 0; }, 3000),
           tag + "the core writes the state at its due");
    expect(boot_ns() / 1000000 - t0 >= (fd::tok::settings_writeDelay >> 16),
           tag + "the state is written no sooner than its delay after the call");
}

void a_stop_during_a_fit_answers_the_import_failed_with_its_name()
{
    const std::string tag = "eq stop: ";
    Dirs d;
    CoreRig r(d);
    expect(r.start(), tag + "the core starts");
    r.fits.hold();
    int64_t id = r.next++;
    r.core->post(id, eq_import_of("Tilt GraphicEQ", graphic_eq()));
    expect(r.fits.reached(1), tag + "premise: the fit runs on the worker");
    r.core->stop();
    w::Reply x;
    expect(r.seen.reply(id, x, 5000) && x.tag == w::Reply::Eq && x.answer == w::EqAnswer::Failed && x.name.on &&
               x.name.v == "Tilt",
           tag + "the stop answers the owed import failed with its name");
}

void an_eq_call_answers_while_the_library_loads()
{
    const std::string tag = "eq loading: ";
    Dirs d;
    {
        CoreRig first(d);
        expect(first.start() && first.scan(), tag + "premise: two songs scanned");
    }
    expect(unlink((d.files + "/lib/library.bin").c_str()) == 0, tag + "premise: the index removed");
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    fs.close_gate();
    CoreRig r(d, &fs, &roots);
    expect(r.start() && fs.wait_blocked(10000) && !ready(r), tag + "premise: the start scan holds the library");
    w::Call p;
    p.tag = w::Call::PlayListing;
    p.listing.tag = w::Listing::Songs;
    p.generation = r.generation();
    expect(loading(r.call(p)), tag + "premise: a library call answers loading");
    w::Reply x = r.call(eq_import_of("Room One", kRoomOne));
    expect(x.tag == w::Reply::Eq && x.answer == w::EqAnswer::Done && eq_view_of(r).key == "Room One",
           tag + "the import answers done and shows while the library loads");
    fs.open_gate();
    expect(wait_until([&]() { return ready(r); }, 10000), tag + "ready once the start scan lands");
}


constexpr char kBootA[] = "6f2c1d3a-9b8e-4c7d-a1f0-2e3d4c5b6a79";

w::PlayPrefs play_item(CoreRig& r)
{
    for (const w::Item& i : r.core->items())
        if (i.tag == w::Item::PlayState)
            return i.play;
    fail("no play state item");
    return {};
}

w::PlayPrefs prefs(w::Through t, w::ResumeMode m, w::Listing::Tag list = w::Listing::Queue, int64_t id = 0)
{
    w::PlayPrefs p;
    p.through = t;
    p.resume = m;
    if (list != w::Listing::Queue) {
        p.list.on = true;
        p.list.v.tag = list;
        p.list.v.id = id;
    }
    return p;
}

w::Reply set_play(CoreRig& r, const w::PlayPrefs& p)
{
    w::Call c;
    c.tag = w::Call::SetPlay;
    c.play = p;
    return r.call(c);
}

struct PlayStore {
    w::PlayPrefs prefs;
    std::string boot;
    int64_t stamp = 0;
};

bool stored_play(Dirs& d, PlayStore& out)
{
    std::vector<uint8_t> b;
    if (!fp::read_store(d.files + "/play.bin", b))
        return false;
    w::Reader in(b.data(), b.size());
    out.prefs.through = w::Through(in.i32());
    out.prefs.list.on = in.flag();
    if (out.prefs.list.on)
        w::get(in, out.prefs.list.v);
    out.prefs.resume = w::ResumeMode(in.i32());
    out.boot = in.str();
    out.stamp = in.i64();
    return in.ok();
}

void play_prefs_survive_a_restart()
{
    Dirs d;
    w::PlayPrefs want = prefs(w::Through::Playlist, w::ResumeMode::Track, w::Listing::PlaylistTracks, 7);
    {
        CoreRig r(d);
        expect(r.start(), "the core starts");
        expect(play_item(r) == w::PlayPrefs{}, "the prefs start off, with no list, at position");
        expect(set_play(r, want).tag == w::Reply::Done, "the prefs are set");
        expect(play_item(r) == want, "the play state item shows the set prefs");
        PlayStore st;
        expect(wait_until([&]() { return stored_play(d, st) && st.prefs == want; }, 3000), "the set saves the store");
    }
    CoreRig r(d);
    expect(r.start() && play_item(r) == want, "the prefs survive a restart");
}

void a_damaged_play_store_reads_off_and_position()
{
    Dirs d;
    {
        CoreRig r(d);
        expect(r.start() && set_play(r, prefs(w::Through::Albums, w::ResumeMode::Off)).tag == w::Reply::Done,
               "premise: albums and off are set");
    }
    std::vector<uint8_t> b;
    expect(fd::read_file(d.files + "/play.bin", b, 4096) && b.size() > 12, "premise: the store was written");
    b[b.size() - 5] ^= 0x5a;
    expect(write_file(d.files + "/play.bin", b), "premise: a stamp byte damaged");
    {
        CoreRig r(d);
        expect(r.start() && play_item(r) == w::PlayPrefs{}, "a store failing its seal reads off, no list, position");
    }
    w::Writer o;
    o.i32(9);
    o.flag(false);
    o.i32(0);
    o.str(kBootA);
    o.i64(1);
    expect(write_file(d.files + "/play.bin", fp::seal_store(o)), "premise: a sealed store with mode 9");
    CoreRig r(d);
    expect(r.start() && play_item(r) == w::PlayPrefs{}, "a mode out of range reads off, no list, position");
}

void set_play_refuses_a_bad_ordinal()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start(), "the core starts");
    w::PlayPrefs set = prefs(w::Through::Folders, w::ResumeMode::Track);
    expect(set_play(r, set).tag == w::Reply::Done, "premise: folders and track are set");
    w::PlayPrefs bad = set;
    bad.through = w::Through(5);
    w::Reply a = set_play(r, bad);
    expect(a.tag == w::Reply::Failed && a.fault == w::Fault::Argument, "play through 5 answers argument");
    bad = set;
    bad.resume = w::ResumeMode(3);
    w::Reply b = set_play(r, bad);
    expect(b.tag == w::Reply::Failed && b.fault == w::Fault::Argument, "resume 3 answers argument");
    expect(play_item(r) == set, "the refused sets change nothing");
}

void set_play_refuses_a_list_of_another_tag()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start(), "the core starts");
    for (w::Listing::Tag t : {w::Listing::Albums, w::Listing::Songs, w::Listing::AlbumTracks}) {
        w::Reply a = set_play(r, prefs(w::Through::Folders, w::ResumeMode::Position, t, 3));
        expect(a.tag == w::Reply::Failed && a.fault == w::Fault::Argument,
               "a list of tag " + std::to_string(int(t)) + " answers argument");
    }
    expect(play_item(r) == w::PlayPrefs{}, "the refused sets change nothing");
    w::PlayPrefs fav = prefs(w::Through::Playlist, w::ResumeMode::Position, w::Listing::Favorites);
    expect(set_play(r, fav).tag == w::Reply::Done && play_item(r) == fav, "favorites is taken as the list");
    w::PlayPrefs kept = prefs(w::Through::Library, w::ResumeMode::Position, w::Listing::Favorites);
    expect(set_play(r, kept).tag == w::Reply::Done && play_item(r) == kept, "a list is kept under another mode");
}

void set_play_refuses_playlist_with_no_list()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start(), "the core starts");
    w::Reply a = set_play(r, prefs(w::Through::Playlist, w::ResumeMode::Position));
    expect(a.tag == w::Reply::Failed && a.fault == w::Fault::Argument, "playlist with no list answers argument");
    expect(play_item(r) == w::PlayPrefs{}, "the refused set changes nothing");
}

void an_older_reader_takes_a_newer_play_store()
{
    Dirs d;
    w::Writer o;
    o.i32(int32_t(w::Through::Library));
    o.flag(false);
    o.i32(int32_t(w::ResumeMode::Track));
    o.str(kBootA);
    o.i64(1234);
    o.i32(77);
    o.str("a later field");
    expect(write_file(d.files + "/play.bin", fp::seal_store(o)), "premise: a store with two fields more");
    CoreRig r(d);
    expect(r.start() && play_item(r) == prefs(w::Through::Library, w::ResumeMode::Track),
           "the fields this reader knows are read and the rest ignored");
}

void the_restored_origin_is_row_zeros()
{
    Dirs d;
    {
        CoreRig r(d);
        expect(r.start() && r.scan(), "two songs scanned");
        w::Call play;
        play.tag = w::Call::Play;
        play.ids = song_ids(r);
        expect(r.call(play).tag == w::Reply::Done && !r.core->state().origin.on, "the songs play with no origin");
        w::Call p;
        p.tag = w::Call::Pause;
        r.call(p);
    }
    fa::PlayState st;
    expect(fa::load_state(d.files, st) && st.paths.size() == 2, "premise: the queue was saved");
    w::Listing songs;
    songs.tag = w::Listing::Songs;
    std::vector<uint8_t> raw = w::encode(songs);
    std::string tag;
    static const char kDigits[] = "0123456789abcdef";
    for (uint8_t v : raw) {
        tag.push_back(kDigits[v >> 4]);
        tag.push_back(kDigits[v & 15]);
    }
    st.origins = {tag};
    st.entry_origin = {fa::kNoOrigin, 0};
    expect(fa::save_queue(d.files, st), "premise: the second row given an origin");
    {
        CoreRig r(d);
        expect(r.start() && r.core->state().queue_size == 2, "the queue comes back");
        expect(!r.core->state().origin.on, "row 0 has no origin, so none is restored");
    }
    st.entry_origin = {0, 0};
    expect(fa::save_queue(d.files, st), "premise: both rows given the origin");
    CoreRig r(d);
    expect(r.start() && r.core->state().origin.on && r.core->state().origin.v == songs, "row 0's origin is restored");
}

void the_stamp_moves_while_playing_only_with_no_id()
{
    g_skew = int64_t(600) * 1000000000;
    for (bool known : {false, true}) {
        Dirs d;
        std::string what = known ? "with an id" : "with no id";
        CoreRig r(d, nullptr, nullptr, nullptr, known ? kBootA : "");
        int64_t before = boot_ns();
        expect(r.start(), what + ": the core starts");
        PlayStore first;
        expect(wait_until([&]() { return stored_play(d, first); }, 3000), what + ": the start writes the store");
        expect(first.boot == (known ? kBootA : "-"), what + ": the start writes the id it read");
        expect(first.stamp >= before, what + ": the stamp is the core's clock");
        expect(r.scan() && r.play() && r.playing(5000), what + ": premise: plays");
        w::Call p;
        p.tag = w::Call::Pause;
        r.call(p);
        expect(wait_until(
                   [&]() {
                       std::vector<uint8_t> b;
                       return fd::read_file(d.files + "/state.json", b, 4096) &&
                              std::string(b.begin(), b.end()).find("\"paused\"") != std::string::npos;
                   },
                   3000),
               what + ": premise: the pause saves the state");
        PlayStore after;
        if (known) {
            w::Call clear;
            clear.tag = w::Call::Clear;
            r.call(clear);
            expect(wait_until([&]() { return access((d.files + "/queue.bin").c_str(), F_OK) != 0; }, 3000),
                   what + ": premise: a later write landed after the pause's state save");
            expect(stored_play(d, after) && after.stamp == first.stamp, what + ": the state saves keep the stamp");
        } else {
            expect(wait_until([&]() { return stored_play(d, after) && after.stamp > first.stamp; }, 3000),
                   what + ": a state save moves the stamp");
        }
    }
    g_skew = 0;
}

constexpr uint32_t kLongFrames = 44100 * 6;

int32_t queue_size(CoreRig& r)
{
    return r.core->state().queue_size;
}

std::string row_path(CoreRig& r, int64_t id)
{
    w::Query q;
    q.tag = w::Query::Info;
    q.id = id;
    w::Answer a;
    return r.core->query(uint32_t(r.generation()), q, a) && a.info.on ? a.info.v.path : std::string();
}

bool tag_album(const std::string& path, const std::string& album)
{
    std::vector<uint8_t> mp3 = file_bytes(path);
    if (mp3.empty())
        return false;
    std::vector<uint8_t> frame = {'T', 'A', 'L', 'B'};
    uint32_t n = uint32_t(album.size() + 1);
    for (int i = 3; i >= 0; i--)
        frame.push_back(uint8_t(n >> (8 * i)));
    frame.insert(frame.end(), {0, 0, 0});
    frame.insert(frame.end(), album.begin(), album.end());
    std::vector<uint8_t> b = {'I', 'D', '3', 3, 0, 0};
    uint32_t size = uint32_t(frame.size());
    for (int i = 3; i >= 0; i--)
        b.push_back(uint8_t((size >> (7 * i)) & 0x7f));
    b.insert(b.end(), frame.begin(), frame.end());
    b.insert(b.end(), mp3.begin(), mp3.end());
    return write_file(path, b);
}

void violet(Dirs& d)
{
    mkdir((d.tree + "/r0/Violet").c_str(), 0755);
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Violet/01 v.mp3");
    copy_file(g_fixtures + "/s48v.mp3", d.tree + "/r0/Violet/02 w.mp3");
}

void long_tail(Dirs& d)
{
    expect(write_empty_wav(d.tree + "/r0/Tones/03 long.wav", kLongFrames), "premise: a six second tail written");
}

void through(CoreRig& r, w::Through t, w::Listing::Tag list = w::Listing::Queue, int64_t id = 0)
{
    expect(set_play(r, prefs(t, w::ResumeMode::Position, list, id)).tag == w::Reply::Done, "premise: play through set");
}

bool grows_to(CoreRig& r, int32_t n, int64_t ms = 5000)
{
    return wait_until([&]() { return queue_size(r) == n; }, ms);
}

void settle(CoreRig& r, int passes = 3)
{
    for (int i = 0; i < passes; i++)
        r.call(queue_call(w::Call::PlayAt, 0, -1));
}

bool stays(CoreRig& r, int32_t n)
{
    settle(r);
    return queue_size(r) == n;
}

bool long_tail_plays(CoreRig& r, std::vector<int64_t> ids)
{
    return play_ids_at(r, std::move(ids), 1) && r.playing(5000);
}

int64_t made_list(CoreRig& r, std::vector<int64_t> ids)
{
    w::Call c;
    c.tag = w::Call::CreatePlaylist;
    c.ids = std::move(ids);
    w::Reply made = r.call(c);
    expect(made.tag == w::Reply::Id, "premise: a list made");
    return made.tag == w::Reply::Id ? made.value : 0;
}

std::vector<std::string> logged(const std::function<void()>& f)
{
    std::vector<std::string> lines;
    const char* tmp = getenv("TMPDIR");
    std::string path = std::string(tmp && *tmp ? tmp : "/tmp") + "/core_log.XXXXXX";
    std::vector<char> name(path.begin(), path.end());
    name.push_back(0);
    int fd = mkstemp(name.data());
    if (fd < 0) {
        fail("a log capture file under TMPDIR");
        return lines;
    }
    fflush(stdout);
    int out = dup(1);
    dup2(fd, 1);
    fd::log_info_set(true);
    f();
    fflush(stdout);
    dup2(out, 1);
    close(out);
    fd::log_info_set(false);
    close(fd);
    std::vector<uint8_t> b = file_bytes(name.data());
    unlink(name.data());
    std::string text(b.begin(), b.end());
    for (size_t a = 0, e; a < text.size(); a = e + 1) {
        e = text.find('\n', a);
        if (e == std::string::npos)
            e = text.size();
        lines.push_back(text.substr(a, e - a));
    }
    return lines;
}

size_t lines_with(const std::vector<std::string>& lines, const std::string& part)
{
    return size_t(std::count_if(lines.begin(), lines.end(), [&](const std::string& l) { return l.find(part) != std::string::npos; }));
}

constexpr char kBootB[] = "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d";
constexpr uint64_t kAt = 4410;

void queue_at(Dirs& d, const std::string& boot, w::ResumeMode mode, uint32_t index = 0)
{
    {
        CoreRig r(d, nullptr, nullptr, nullptr, boot);
        expect(r.start() && r.scan() && r.play(), "premise: two songs play");
        w::Call p;
        p.tag = w::Call::Pause;
        r.call(p);
        expect(set_play(r, prefs(w::Through::Off, mode)).tag == w::Reply::Done, "premise: the resume mode is set");
    }
    fa::PlayState st;
    expect(fa::load_state(d.files, st) && st.paths.size() == 2, "premise: the queue was saved");
    st.index = index;
    st.position = kAt;
    st.rate = 0;
    st.playing = false;
    expect(fa::save_state(d.files, st), "premise: the state put at a position");
}

void expect_restore(CoreRig& r, w::ResumeMode m, const std::string& what, int32_t index = 0)
{
    w::State s = r.core->state();
    if (m == w::ResumeMode::Off) {
        expect(s.queue_size == 0, what + ": no queue comes back");
        return;
    }
    bool track = m == w::ResumeMode::Track;
    expect(s.queue_size == 2 && s.index == index && !s.playing && s.anchor.frame == (track ? 0 : int64_t(kAt)),
           what + (track ? ": the row comes back paused at 0" : ": the queue comes back at its position"));
}

int64_t saved_position(Dirs& d)
{
    std::vector<uint8_t> b;
    if (!fd::read_file(d.files + "/state.json", b, 4096))
        return -1;
    std::string text(b.begin(), b.end());
    size_t at = text.find("\"position\":");
    return at == std::string::npos ? -1 : std::stoll(text.substr(at + 11));
}

bool died_after_start(Dirs& d, const std::string& boot)
{
    int pipefd[2];
    if (pipe(pipefd) != 0)
        return false;
    pid_t pid = fork();
    if (pid == 0) {
        close(pipefd[0]);
        CoreRig r(d, nullptr, nullptr, nullptr, boot);
        PlayStore st;
        char ok = r.start() && wait_until([&]() { return stored_play(d, st) && st.boot == boot; }, 3000) ? 1 : 0;
        ssize_t n = write(pipefd[1], &ok, 1);
        (void)n;
        raise(SIGKILL);
        _exit(1);
    }
    close(pipefd[1]);
    char ok = 0;
    ssize_t n = read(pipefd[0], &ok, 1);
    close(pipefd[0]);
    int status = 0;
    waitpid(pid, &status, 0);
    return n == 1 && ok == 1 && WIFSIGNALED(status) && WTERMSIG(status) == SIGKILL;
}

void a_new_boot_id_applies_the_mode()
{
    for (w::ResumeMode m : {w::ResumeMode::Track, w::ResumeMode::Off}) {
        Dirs d;
        std::string word = m == w::ResumeMode::Track ? "track" : "off";
        std::string what = "a new id, " + word;
        queue_at(d, kBootA, m);
        CoreRig r(d, nullptr, nullptr, nullptr, kBootB);
        std::vector<std::string> lines = logged([&]() { expect(r.start(), what + ": the core starts"); });
        expect(lines_with(lines, std::string("funeplayer: boot ") + kBootB + ", resume " + word + ", new boot") == 1,
               what + ": the start logs a new boot");
        expect_restore(r, m, what);
    }
}

void the_same_boot_id_restores_the_position()
{
    for (w::ResumeMode m : {w::ResumeMode::Track, w::ResumeMode::Off}) {
        Dirs d;
        std::string word = m == w::ResumeMode::Track ? "track" : "off";
        std::string what = "the same id, " + word;
        queue_at(d, kBootA, m);
        CoreRig r(d, nullptr, nullptr, nullptr, kBootA);
        std::vector<std::string> lines = logged([&]() { expect(r.start(), what + ": the core starts"); });
        expect(lines_with(lines, std::string("funeplayer: boot ") + kBootA + ", resume " + word + ", same boot") == 1,
               what + ": the start logs the same boot");
        expect_restore(r, w::ResumeMode::Position, what);
    }
}

void a_clock_gone_back_is_a_new_boot_with_no_id()
{
    for (w::ResumeMode m : {w::ResumeMode::Track, w::ResumeMode::Off}) {
        Dirs d;
        std::string what = std::string("a clock gone back, ") + (m == w::ResumeMode::Track ? "track" : "off");
        g_skew = int64_t(1000) * 1000000000;
        queue_at(d, "", m);
        g_skew = 0;
        CoreRig r(d);
        expect(r.start(), what + ": the core starts");
        expect_restore(r, m, what);
    }
}

void no_id_and_a_later_clock_restores_the_position()
{
    for (w::ResumeMode m : {w::ResumeMode::Track, w::ResumeMode::Off}) {
        Dirs d;
        std::string what = std::string("no id and a later clock, ") + (m == w::ResumeMode::Track ? "track" : "off");
        queue_at(d, "", m);
        CoreRig r(d);
        expect(r.start(), what + ": the core starts");
        expect_restore(r, w::ResumeMode::Position, what);
    }
}

void an_unreadable_start_then_a_readable_one_is_the_same_boot()
{
    Dirs d;
    queue_at(d, kBootA, w::ResumeMode::Off);
    {
        CoreRig r(d);
        expect(r.start(), "unreadable: the core starts");
        expect_restore(r, w::ResumeMode::Position, "unreadable");
    }
    PlayStore st;
    expect(stored_play(d, st) && st.boot == "-", "unreadable: the start saves no id");
    CoreRig r(d, nullptr, nullptr, nullptr, kBootB);
    expect(r.start(), "readable: the core starts");
    expect_restore(r, w::ResumeMode::Position, "readable after unreadable");
}

void a_soft_restart_keeps_the_boot()
{
    Dirs d;
    queue_at(d, kBootA, w::ResumeMode::Off);
    g_skew = int64_t(3600) * 1000000000;
    {
        CoreRig r(d, nullptr, nullptr, nullptr, kBootA);
        expect(r.start(), "soft restart: the core starts");
        expect_restore(r, w::ResumeMode::Position, "the same id an hour later");
    }
    g_skew = 0;
}

void resume_track_starts_the_row_at_zero()
{
    Dirs d;
    queue_at(d, kBootA, w::ResumeMode::Track, 1);
    CoreRig r(d, nullptr, nullptr, nullptr, kBootB);
    expect(r.start(), "track: the core starts");
    expect_restore(r, w::ResumeMode::Track, "track on the second row", 1);
}

void a_death_after_a_track_start_keeps_zero()
{
    Dirs d;
    queue_at(d, kBootA, w::ResumeMode::Track, 1);
    expect(saved_position(d) == int64_t(kAt), "premise: the state is at its position");
    expect(died_after_start(d, kBootB), "the track start dies after its store is written");
    expect(saved_position(d) == 0, "the track start wrote position 0");
    CoreRig r(d, nullptr, nullptr, nullptr, kBootB);
    expect(r.start(), "after the death: the core starts");
    expect_restore(r, w::ResumeMode::Track, "after the death in the boot", 1);
}

void resume_off_keeps_repeat_and_shuffle_only()
{
    Dirs d;
    queue_at(d, kBootA, w::ResumeMode::Off);
    fa::PlayState st;
    expect(fa::load_state(d.files, st), "premise: the queue is saved");
    st.repeat = fa::Repeat::All;
    st.shuffle = true;
    expect(fa::save_state(d.files, st), "premise: repeat all and shuffle saved");
    std::vector<std::string> lines = logged([&]() {
        CoreRig r(d, nullptr, nullptr, nullptr, kBootB);
        expect(r.start(), "off: the core starts");
        w::State s = r.core->state();
        expect(s.queue_size == 0, "off: no queue comes back");
        expect(s.repeat == w::Repeat::All && s.shuffle, "off: repeat and shuffle come back");
        expect(wait_until(
                   [&]() {
                       std::vector<uint8_t> b;
                       if (!fd::read_file(d.files + "/state.json", b, 4096))
                           return false;
                       std::string t(b.begin(), b.end());
                       return access((d.files + "/queue.bin").c_str(), F_OK) != 0 &&
                              access((d.files + "/queue.ids").c_str(), F_OK) != 0 &&
                              t.find("\"index\":0,\"position\":0") != std::string::npos &&
                              t.find("\"shuffle\":true,\"repeat\":\"all\"") != std::string::npos;
                   },
                   3000),
               "off: the queue files go and the state keeps repeat and shuffle only");
    });
    expect(lines_with(lines, "funeplayer: resume off, queue not restored") == 1, "off: the start logs it");
}

void resume_off_then_a_death_in_the_boot_restores_nothing()
{
    Dirs d;
    queue_at(d, kBootA, w::ResumeMode::Off);
    expect(died_after_start(d, kBootB), "the off start dies after its store is written");
    CoreRig r(d, nullptr, nullptr, nullptr, kBootB);
    expect(r.start(), "after the death: the core starts");
    expect_restore(r, w::ResumeMode::Off, "a start after the death in the boot");
}

void repeat_survives_a_clear_and_a_restart()
{
    Dirs d;
    {
        CoreRig r(d);
        expect(r.start() && r.scan() && r.play(), "premise: two songs play");
        r.repeat_all();
        w::Call c;
        c.tag = w::Call::Clear;
        expect(r.call(c).tag == w::Reply::Done && r.core->state().queue_size == 0, "premise: the queue is cleared");
        expect(r.core->state().repeat == w::Repeat::All, "premise: the clear keeps repeat");
    }
    expect(access((d.files + "/queue.bin").c_str(), F_OK) != 0, "premise: the clear removed the queue");
    CoreRig r(d);
    expect(r.start(), "the core starts again");
    w::State s = r.core->state();
    expect(s.queue_size == 0 && s.repeat == w::Repeat::All, "repeat comes back with no queue");
}

void play_through_folders_appends_the_next_folder()
{
    Dirs d;
    violet(d);
    CoreRig r(d);
    expect(r.start() && r.scan(4), "folders: four songs scanned");
    through(r, w::Through::Folders);
    std::vector<int64_t> tones = songs_by_path(r, {"Tones/01 a.mp3", "Tones/02 b.mp3"});
    expect(play_ids_at(r, tones, 1) && r.playing(5000), "folders: the last slot plays");
    expect(grows_to(r, 4), "folders: the next folder is appended");
    std::vector<int64_t> q = queue_ids(r);
    expect(q.size() == 4 && q[0] == tones[0] && q[1] == tones[1] && row_path(r, q[2]).find("Violet/01 v.mp3") != std::string::npos &&
               row_path(r, q[3]).find("Violet/02 w.mp3") != std::string::npos,
           "folders: the queue, then the next folder's own songs in order");
    expect(stays(r, 4), "folders: one block");
}

void play_through_albums_appends_the_next_album()
{
    Dirs d;
    violet(d);
    mkdir((d.tree + "/r0/Wren").c_str(), 0755);
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Wren/01 x.mp3");
    expect(tag_album(d.tree + "/r0/Tones/01 a.mp3", "Alpha") && tag_album(d.tree + "/r0/Tones/02 b.mp3", "Alpha") &&
               tag_album(d.tree + "/r0/Violet/01 v.mp3", "Beta") && tag_album(d.tree + "/r0/Violet/02 w.mp3", "Beta") &&
               tag_album(d.tree + "/r0/Wren/01 x.mp3", "Gamma"),
           "albums: premise: three tagged albums");
    CoreRig r(d);
    expect(r.start() && r.scan(5), "albums: five songs scanned");
    through(r, w::Through::Albums);
    std::vector<int64_t> alpha = songs_by_path(r, {"Tones/01 a.mp3", "Tones/02 b.mp3"});
    expect(play_ids_at(r, alpha, 1) && r.playing(5000), "albums: the last slot plays");
    expect(grows_to(r, 4), "albums: the next album is appended");
    std::vector<int64_t> q = queue_ids(r);
    expect(q.size() == 4 && row_path(r, q[2]).find("Violet/") != std::string::npos &&
               row_path(r, q[3]).find("Violet/") != std::string::npos,
           "albums: Beta's two songs, not Gamma's");
}

void play_through_library_appends_every_song_once()
{
    Dirs d;
    violet(d);
    CoreRig r(d);
    expect(r.start() && r.scan(4), "library: four songs scanned");
    through(r, w::Through::Library);
    std::vector<int64_t> tones = songs_by_path(r, {"Tones/01 a.mp3", "Tones/02 b.mp3"});
    expect(play_ids_at(r, tones, 1) && r.playing(5000), "library: the last slot plays");
    expect(grows_to(r, 6), "library: every song is appended");
    std::vector<int64_t> q = queue_ids(r);
    std::vector<int64_t> all = song_ids(r);
    std::vector<int64_t> block(q.size() > 2 ? q.begin() + 2 : q.end(), q.end());
    std::sort(block.begin(), block.end());
    std::sort(all.begin(), all.end());
    expect(block == all, "library: the block holds each song once");
    expect(r.core->state().origin.on == false, "library: the listing played stays the queue's");
    expect(wait_until([&]() { return r.core->state().index == 5 && r.core->state().playing; }, 15000),
           "library: the block's last song plays");
    expect(stays(r, 6), "library: a queue holding the library block takes no second one");
}

void play_through_playlist_appends_the_list()
{
    Dirs d;
    violet(d);
    CoreRig r(d);
    expect(r.start() && r.scan(4), "playlist: four songs scanned");
    std::vector<int64_t> list = songs_by_path(r, {"Violet/02 w.mp3", "Violet/01 v.mp3"});
    int64_t id = made_list(r, list);
    through(r, w::Through::Playlist, w::Listing::PlaylistTracks, id);
    std::vector<int64_t> tones = songs_by_path(r, {"Tones/01 a.mp3", "Tones/02 b.mp3"});
    expect(play_ids_at(r, tones, 1) && r.playing(5000), "playlist: the last slot plays");
    expect(grows_to(r, 4), "playlist: the list is appended");
    std::vector<int64_t> q = queue_ids(r);
    expect(q.size() == 4 && q[2] == list[0] && q[3] == list[1], "playlist: the list's songs in its order");
}

void play_through_favorites_appends_favorites()
{
    Dirs d;
    violet(d);
    CoreRig r(d);
    expect(r.start() && r.scan(4), "favorites: four songs scanned");
    int64_t fav = song_at(r, "Violet/02 w.mp3");
    expect(r.call(favorite_of(fav)).tag == w::Reply::Flag, "favorites: premise: one favorite");
    through(r, w::Through::Playlist, w::Listing::Favorites);
    std::vector<int64_t> tones = songs_by_path(r, {"Tones/01 a.mp3", "Tones/02 b.mp3"});
    expect(play_ids_at(r, tones, 1) && r.playing(5000), "favorites: the last slot plays");
    expect(grows_to(r, 3), "favorites: the favorites are appended");
    std::vector<int64_t> q = queue_ids(r);
    expect(q.size() == 3 && q[2] == fav, "favorites: the favorite song");
}

std::vector<w::Row> rows_in(CoreRig& r, const w::Listing& l)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing = l;
    q.count = 10;
    w::Answer a;
    return r.core->query(uint32_t(r.generation()), q, a) && a.page.on ? a.page.v.rows : std::vector<w::Row>();
}

std::vector<int64_t> song_rows(const std::vector<w::Row>& rows)
{
    std::vector<int64_t> ids;
    for (const w::Row& row : rows)
        if (row.kind == w::Kind::Song)
            ids.push_back(row.id);
    return ids;
}

bool play_listing_at(CoreRig& r, const w::Listing& l, int32_t index)
{
    w::Call c;
    c.tag = w::Call::PlayListing;
    c.listing = l;
    c.generation = r.generation();
    c.index = index;
    return r.call(c).tag == w::Reply::Done;
}

bool starts_at(CoreRig& r, int32_t index, int64_t id)
{
    w::State s = r.core->state();
    std::vector<int64_t> q = queue_ids(r);
    return s.index == index && index >= 0 && size_t(index) < q.size() && q[size_t(index)] == id;
}

bool folder_in(CoreRig& r, int64_t parent, const std::string& name, w::Listing& out)
{
    w::Listing l;
    l.tag = w::Listing::Folder;
    l.id = parent;
    for (const w::Row& row : rows_in(r, l))
        if (row.kind == w::Kind::Folder && (name.empty() || row.title == name)) {
            out = l;
            out.id = row.id;
            return true;
        }
    return false;
}

bool tag_alpha(Dirs& d)
{
    return tag_album(d.tree + "/r0/Tones/01 a.mp3", "Alpha") && tag_album(d.tree + "/r0/Tones/02 b.mp3", "Alpha");
}

w::Listing alpha_search(bool songs)
{
    w::Listing l;
    l.tag = w::Listing::Search;
    l.query = "alpha";
    l.has_kind = songs;
    l.kind = w::Kind::Song;
    return l;
}

void a_song_search_plays_its_hits_from_the_tapped_one()
{
    const std::string tag = "song search: ";
    Dirs d;
    expect(tag_alpha(d), tag + "premise: the two songs are tagged Alpha");
    CoreRig r(d);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    std::vector<int64_t> hits = song_rows(rows_in(r, alpha_search(true)));
    expect(hits.size() == 2, tag + "premise: the query hits both songs");
    expect(hits.size() == 2 && play_listing_at(r, alpha_search(true), 1), tag + "the play answers");
    expect(queue_ids(r) == hits, tag + "the queue is the song hits");
    expect(hits.size() == 2 && starts_at(r, 1, hits[1]), tag + "the play starts at the second hit");
}

void a_joined_search_plays_its_songs_part_from_an_index_in_that_part()
{
    const std::string tag = "joined search: ";
    Dirs d;
    expect(tag_alpha(d), tag + "premise: the two songs are tagged Alpha");
    CoreRig r(d);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    std::vector<w::Row> joined = rows_in(r, alpha_search(false));
    std::vector<int64_t> hits = song_rows(rows_in(r, alpha_search(true)));
    expect(std::any_of(joined.begin(), joined.end(), [](const w::Row& row) { return row.kind != w::Kind::Song; }),
           tag + "premise: the query has an artist or album hit");
    expect(hits.size() == 2 && song_rows(joined) == hits, tag + "premise: the joined rows hold the two song hits");
    expect(hits.size() == 2 && play_listing_at(r, alpha_search(false), 1), tag + "the play answers");
    expect(queue_ids(r) == hits, tag + "the queue is the songs part");
    expect(hits.size() == 2 && starts_at(r, 1, hits[1]), tag + "index 1 counts in the songs part");
}

void a_folder_play_queues_its_tracks_depth_first_from_an_index_in_them()
{
    const std::string tag = "folder play: ";
    Dirs d;
    violet(d);
    CoreRig r(d);
    expect(r.start() && r.scan(4), tag + "four songs scanned");
    w::Listing folder;
    expect(folder_in(r, 0, "", folder), tag + "premise: a root folder");
    w::Listing tracks = folder;
    tracks.tag = w::Listing::FolderTracks;
    std::vector<int64_t> own = song_rows(rows_in(r, folder));
    std::vector<int64_t> want = song_rows(rows_in(r, tracks));
    expect(want.size() == 4 && want != own, tag + "premise: the folder's tracks are not its own songs");
    expect(want.size() == 4 && std::find(own.begin(), own.end(), want[1]) == own.end(),
           tag + "premise: the folder's second track is a subfolder's");
    expect(play_listing_at(r, folder, 1), tag + "the play answers");
    expect(queue_ids(r) == want, tag + "the queue is the folder's tracks depth first");
    expect(want.size() == 4 && starts_at(r, 1, want[1]), tag + "index 1 counts in those tracks");
}

void a_folder_add_queues_its_tracks_depth_first()
{
    const std::string tag = "folder add: ";
    Dirs d;
    violet(d);
    CoreRig r(d);
    expect(r.start() && r.scan(4), tag + "four songs scanned");
    w::Listing folder;
    expect(folder_in(r, 0, "", folder), tag + "premise: a root folder");
    w::Listing tracks = folder;
    tracks.tag = w::Listing::FolderTracks;
    std::vector<int64_t> want = song_rows(rows_in(r, tracks));
    expect(want.size() == 4 && song_rows(rows_in(r, folder)).empty(),
           tag + "premise: the root's four tracks are in its subfolders");
    expect(queue_size(r) == 0, tag + "premise: the queue is empty");
    w::Call add;
    add.tag = w::Call::EnqueueListing;
    add.listing = folder;
    add.generation = r.generation();
    w::Reply n = r.call(add);
    expect(n.tag == w::Reply::Id && n.value == 4,
           tag + "the add answers the root's four tracks, " + std::to_string(n.value));
    expect(queue_ids(r) == want, tag + "the queue is the root's tracks depth first");
}

void a_folder_with_own_songs_plays_its_subfolder_tracks_first_and_its_own_songs_last()
{
    const std::string tag = "folder with own songs: ";
    Dirs d;
    mkdir((d.tree + "/r0/Tones/Sub").c_str(), 0755);
    copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Tones/Sub/01 c.mp3");
    CoreRig r(d);
    expect(r.start() && r.scan(3), tag + "three songs scanned");
    w::Listing root, tones;
    expect(folder_in(r, 0, "", root) && folder_in(r, root.id, "Tones", tones),
           tag + "premise: the Tones folder under the root");
    std::vector<w::Row> rows = rows_in(r, tones);
    std::vector<int64_t> own = song_rows(rows);
    std::vector<int64_t> want = songs_by_path(r, {"Tones/Sub/01 c.mp3", "Tones/01 a.mp3", "Tones/02 b.mp3"});
    expect(rows.size() == 3 && rows[0].kind == w::Kind::Folder && own.size() == 2,
           tag + "premise: Tones holds the Sub folder and two own songs");
    expect(play_listing_at(r, tones, 1), tag + "the play answers");
    expect(queue_ids(r) == want, tag + "the queue is the subfolder's track, then the folder's own songs");
    expect(want.size() == 3 && starts_at(r, 1, want[1]),
           tag + "index 1, the tracks less the own songs, is the first own song");
}

void a_pins_play_counts_its_index_in_its_songs()
{
    const std::string tag = "pins play: ";
    Dirs d;
    expect(tag_alpha(d), tag + "premise: the two songs are tagged Alpha");
    CoreRig r(d);
    expect(r.start() && r.scan(), tag + "two songs scanned");
    std::vector<int64_t> albums = rows_of(r, w::Listing::Albums), songs = song_ids(r);
    expect(albums.size() == 1 && songs.size() == 2, tag + "premise: one album and two songs");
    if (albums.size() != 1 || songs.size() != 2)
        return;
    pin(r, w::Kind::Album, albums[0]);
    pin(r, w::Kind::Song, songs[0]);
    pin(r, w::Kind::Song, songs[1]);
    w::Listing pins;
    pins.tag = w::Listing::Pins;
    std::vector<w::Row> rows = rows_in(r, pins);
    expect(rows.size() == 3 && rows[0].kind == w::Kind::Album && song_rows(rows) == songs,
           tag + "premise: the album pin is before the two song pins");
    expect(play_listing_at(r, pins, 1), tag + "the play answers");
    expect(queue_ids(r) == songs, tag + "the queue is the song pins");
    expect(starts_at(r, 1, songs[1]), tag + "index 1 counts in the song pins");
}

void play_through_waits_for_the_last_slot()
{
    Dirs d;
    violet(d);
    long_tail(d);
    CoreRig r(d);
    expect(r.start() && r.scan(5), "last slot: five songs scanned");
    through(r, w::Through::Folders);
    std::vector<int64_t> ids = songs_by_path(r, {"Tones/03 long.wav", "Tones/01 a.mp3"});
    expect(play_ids_at(r, ids, 0) && r.playing(5000), "last slot: the first slot plays");
    expect(stays(r, 2) && r.core->state().index == 0, "last slot: nothing is appended before the last slot");
    expect(wait_until([&]() { return r.core->state().index == 1 && queue_size(r) == 4; }, 15000),
           "last slot: at the last slot the next folder is appended");
}

void play_through_needs_repeat_off()
{
    Dirs d;
    violet(d);
    CoreRig r(d);
    expect(r.start() && r.scan(4), "repeat: four songs scanned");
    w::Call one;
    one.tag = w::Call::SetRepeat;
    one.mode = w::Repeat::One;
    r.call(one);
    through(r, w::Through::Folders);
    std::vector<int64_t> tones = songs_by_path(r, {"Tones/01 a.mp3", "Tones/02 b.mp3"});
    expect(play_ids_at(r, tones, 1) && r.playing(5000), "repeat: the last slot plays on repeat one");
    expect(stays(r, 2), "repeat: nothing is appended on repeat one");
    one.mode = w::Repeat::Off;
    r.call(one);
    expect(grows_to(r, 4), "repeat: with repeat off the next folder is appended");
}

void play_through_needs_playing()
{
    Dirs d;
    violet(d);
    long_tail(d);
    CoreRig r(d);
    expect(r.start() && r.scan(5), "playing: five songs scanned");
    std::vector<int64_t> ids = songs_by_path(r, {"Tones/01 a.mp3", "Tones/03 long.wav"});
    expect(long_tail_plays(r, ids), "playing: the last slot plays");
    pause_play(r);
    expect(!r.core->state().playing, "playing: premise: paused");
    through(r, w::Through::Folders);
    expect(stays(r, 2), "playing: nothing is appended while paused");
    call_tag(r, w::Call::Resume);
    expect(grows_to(r, 4), "playing: a resume appends the next folder");
}

void play_through_needs_the_library_ready()
{
    Dirs d;
    violet(d);
    long_tail(d);
    {
        CoreRig first(d);
        expect(first.start() && first.scan(5), "ready: five songs scanned");
        std::vector<int64_t> ids = songs_by_path(first, {"Tones/01 a.mp3", "Tones/03 long.wav"});
        expect(play_ids(first, ids) && first.playing(5000), "ready: the first core plays");
        pause_play(first);
        through(first, w::Through::Library);
        expect(wait_until([&]() { return access((d.files + "/queue.ids").c_str(), F_OK) == 0; }, 3000),
               "ready: the queue is saved");
    }
    expect(unlink((d.files + "/lib/library.bin").c_str()) == 0, "ready: the index removed");
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    fs.close_gate();
    CoreRig r(d, &fs, &roots);
    expect(r.start() && fs.wait_blocked(10000) && !ready(r), "ready: the start scan is held, the library not ready");
    w::State s = r.core->state();
    expect(r.call(queue_call(w::Call::PlayAt, 1, s.queue_revision)).tag == w::Reply::Done &&
               wait_until([&]() { return r.core->state().playing; }, 5000),
           "ready: the restored last slot plays");
    expect(stays(r, 2), "ready: nothing is appended before the library is ready");
    fs.open_gate();
    expect(grows_to(r, 2 + 5, 15000), "ready: once ready the library is appended");
}

void play_through_drops_an_ejected_root()
{
    Dirs d;
    long_tail(d);
    mkdir((d.tree + "/r1").c_str(), 0755);
    mkdir((d.tree + "/r1/More").c_str(), 0755);
    copy_file(g_fixtures + "/m22.mp3", d.tree + "/r1/More/04 c.mp3");
    CoreRig r(d);
    expect(r.start() && r.scan(3), "eject: three songs scanned on r0");
    w::Call add;
    add.tag = w::Call::AddRoot;
    add.uri = "content://tree/primary%3AMusic%2FMore";
    expect(r.call(add).tag == w::Reply::Done && wait_until([&r]() { return song_total(r) == 4; }, 10000),
           "eject: a fourth song scanned on r1");
    through(r, w::Through::Folders);
    std::vector<int64_t> ids = songs_by_path(r, {"Tones/03 long.wav", "Tones/01 a.mp3"});
    expect(play_ids_at(r, ids, 0) && r.playing(5000), "eject: the queue on r0 plays its first slot");
    std::string out = d.tree + "/r1.out";
    expect(rename((d.tree + "/r1").c_str(), out.c_str()) == 0, "eject: r1 goes away");
    r.core->ejected({1});
    expect(wait_until([&]() { std::vector<w::Root> rs = r.core->items()[1].roots; return rs.size() == 2 && !rs[1].available; }, 3000),
           "eject: r1 reads not available");
    settle(r);
    expect(r.core->state().playing && r.core->state().index == 0, "eject: premise: r0 plays on at its first slot");
    call_tag(r, w::Call::Next);
    expect(wait_until([&]() { return r.core->state().index == 1 && r.core->state().playing; }, 5000), "eject: the last slot plays");
    expect(stays(r, 2), "eject: the next folder on the ejected root is not appended");
}

void play_through_once_per_tail()
{
    Dirs d;
    violet(d);
    long_tail(d);
    CoreRig r(d);
    expect(r.start() && r.scan(5), "once: five songs scanned");
    through(r, w::Through::Folders);
    std::vector<int64_t> ids = songs_by_path(r, {"Tones/01 a.mp3", "Tones/03 long.wav"});
    expect(long_tail_plays(r, ids) && grows_to(r, 4), "once: the next folder is appended");
    for (int32_t slot : {3, 2}) {
        w::Reply rm = r.call(queue_call(w::Call::Remove, slot, r.core->state().queue_revision));
        expect(rm.tag == w::Reply::Done, "once: premise: appended slot " + std::to_string(slot) + " removed");
    }
    expect(r.core->state().index == 1 && r.core->state().playing, "once: premise: the tail plays again at the last slot");
    expect(stays(r, 2), "once: the tail it was tried for takes no second block");
}

void play_through_stops_after_the_list_itself()
{
    Dirs d;
    CoreRig r(d);
    expect(r.start() && r.scan(), "list itself: two songs scanned");
    int64_t id = made_list(r, songs_by_path(r, {"Tones/01 a.mp3", "Tones/02 b.mp3"}));
    through(r, w::Through::Playlist, w::Listing::PlaylistTracks, id);
    w::Call play;
    play.tag = w::Call::PlayListing;
    play.listing.tag = w::Listing::PlaylistTracks;
    play.listing.id = id;
    play.generation = r.generation();
    play.index = 1;
    expect(r.call(play).tag == w::Reply::Done && r.playing(5000), "list itself: the list plays at its last slot");
    expect(stays(r, 2), "list itself: a last row of the list's own origin takes no block of it");
}

void play_through_stops_after_a_library_block()
{
    for (w::Through t : {w::Through::Folders, w::Through::Albums}) {
        Dirs d;
        mkdir((d.tree + "/r0/Vale").c_str(), 0755);
        copy_file(g_fixtures + "/m44.mp3", d.tree + "/r0/Vale/00 v.mp3");
        copy_file(g_fixtures + "/s48v.mp3", d.tree + "/r0/Vale/00 w.mp3");
        std::string what = t == w::Through::Folders ? "library block, folders: " : "library block, albums: ";
        if (t == w::Through::Albums)
            expect(tag_album(d.tree + "/r0/Tones/01 a.mp3", "Alpha") && tag_album(d.tree + "/r0/Tones/02 b.mp3", "Alpha") &&
                       tag_album(d.tree + "/r0/Vale/00 v.mp3", "Beta") && tag_album(d.tree + "/r0/Vale/00 w.mp3", "Beta"),
                   what + "premise: two tagged albums");
        CoreRig r(d);
        expect(r.start() && r.scan(4), what + "four songs scanned");
        expect(row_path(r, song_ids(r).back()).find("Tones/02 b.mp3") != std::string::npos,
               what + "premise: the last song in song order has a folder and an album after it");
        through(r, t);
        expect(play_at(r, 3) && r.playing(5000), what + "all songs play at the last slot");
        expect(stays(r, 4), what + "a last row of the library's origin takes no block");
    }
}

void a_gone_list_logs_and_stops()
{
    Dirs d;
    long_tail(d);
    CoreRig r(d);
    expect(r.start() && r.scan(3), "gone list: three songs scanned");
    through(r, w::Through::Playlist, w::Listing::PlaylistTracks, 0x5a5a);
    std::vector<int64_t> ids = songs_by_path(r, {"Tones/01 a.mp3", "Tones/03 long.wav"});
    std::vector<std::string> lines = logged([&]() {
        expect(long_tail_plays(r, ids), "gone list: the last slot plays");
        settle(r, 6);
    });
    expect(lines_with(lines, "play through: playlist 23130 not found") == 1, "gone list: one line for the tail");
    expect(queue_size(r) == 2, "gone list: nothing is appended");
}

void an_emptied_list_stops_for_the_tail()
{
    Dirs d;
    long_tail(d);
    CoreRig r(d);
    expect(r.start() && r.scan(3), "emptied list: three songs scanned");
    int64_t song = song_at(r, "Tones/02 b.mp3");
    int64_t id = made_list(r, {song});
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::PlaylistTracks;
    q.listing.id = id;
    q.count = 10;
    w::Answer a;
    expect(r.core->query(uint32_t(r.generation()), q, a) && a.page.on && a.page.v.rows.size() == 1,
           "emptied list: premise: the list holds one song");
    w::Call rm;
    rm.tag = w::Call::PlaylistRemove;
    rm.id = id;
    rm.index = 0;
    rm.revision = a.page.on ? a.page.v.revision : 0;
    expect(r.call(rm).tag == w::Reply::Done, "emptied list: premise: its song removed");
    through(r, w::Through::Playlist, w::Listing::PlaylistTracks, id);
    std::vector<int64_t> ids = songs_by_path(r, {"Tones/01 a.mp3", "Tones/03 long.wav"});
    expect(long_tail_plays(r, ids), "emptied list: the last slot plays");
    expect(stays(r, 2), "emptied list: nothing is appended");
    w::Call add;
    add.tag = w::Call::PlaylistAdd;
    add.id = id;
    add.ids = {song};
    expect(r.call(add).tag == w::Reply::Done, "emptied list: premise: the song added back");
    expect(stays(r, 2), "emptied list: the tail stays stopped once the list fills again");
    through(r, w::Through::Playlist, w::Listing::PlaylistTracks, id);
    expect(grows_to(r, 3), "emptied list: a pick of the same list tries the tail again");
}

void a_list_set_not_loaded_waits()
{
    Dirs d;
    violet(d);
    long_tail(d);
    mkdir((d.tree + "/r0/Lists").c_str(), 0755);
    std::string m3u = "../Violet/01 v.mp3\n";
    expect(write_file(d.tree + "/r0/Lists/mix.m3u8", std::vector<uint8_t>(m3u.begin(), m3u.end())), "set wait: a tree list written");
    int64_t id = 0;
    {
        CoreRig first(d);
        expect(first.start() && first.scan(5), "set wait: five songs scanned");
        w::Query q;
        q.tag = w::Query::Rows;
        q.listing.tag = w::Listing::Playlists;
        q.count = 10;
        w::Answer a;
        expect(first.core->query(uint32_t(first.generation()), q, a) && a.page.on && a.page.v.rows.size() == 1,
               "set wait: premise: the tree list is listed");
        id = a.page.on && !a.page.v.rows.empty() ? a.page.v.rows[0].id : 0;
    }
    expect(unlink((d.files + "/lib/playlists.bin").c_str()) == 0, "set wait: the saved list set removed");
    expect(write_empty_wav(d.tree + "/r0/Tones/04 new.wav", 44100),
           "set wait: a new song, so the start scan publishes an index");
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    fs.close_gate();
    CoreRig r(d, &fs, &roots);
    expect(r.start() && fs.wait_blocked(10000) && wait_until([&]() { return ready(r); }, 10000),
           "set wait: the index read, the start scan held");
    through(r, w::Through::Playlist, w::Listing::PlaylistTracks, id);
    std::vector<int64_t> ids = songs_by_path(r, {"Tones/01 a.mp3", "Tones/03 long.wav"});
    expect(long_tail_plays(r, ids), "set wait: the last slot plays");
    expect(stays(r, 2), "set wait: a list set not read yet waits");
    fs.open_gate();
    expect(grows_to(r, 3, 15000), "set wait: once the set is read the list is appended");
}

void an_unresolved_last_row_is_tried_again()
{
    Dirs d;
    violet(d);
    {
        CoreRig first(d);
        expect(first.start() && first.scan(4), "unresolved: four songs scanned");
        expect(play_ids(first, songs_by_path(first, {"Tones/01 a.mp3", "Tones/02 b.mp3"})) && first.playing(5000),
               "unresolved: the first core plays");
        pause_play(first);
        through(first, w::Through::Folders);
        expect(wait_until([&]() { return access((d.files + "/queue.ids").c_str(), F_OK) == 0; }, 3000),
               "unresolved: the queue is saved");
    }
    fa::PlayState st;
    expect(fa::load_state(d.files, st) && st.paths.size() == 2, "unresolved: premise: the queue read");
    std::string later = d.tree + "/r0/Tones/05 later.wav";
    expect(write_empty_wav(later, kLongFrames), "unresolved: a song the index has not seen");
    st.paths[1] = later;
    expect(fa::save_queue(d.files, st) && unlink((d.files + "/queue.ids").c_str()) == 0,
           "unresolved: the last row moved to it, the ids removed");
    fp::FileRoots roots(d.files + "/roots.bin", d.tree);
    SlowFs fs(d.tree, roots);
    fs.close_gate();
    CoreRig r(d, &fs, &roots);
    expect(r.start() && fs.wait_blocked(10000) && wait_until([&]() { return ready(r); }, 10000),
           "unresolved: the index read, the start scan held");
    w::State s = r.core->state();
    expect(r.call(queue_call(w::Call::PlayAt, 1, s.queue_revision)).tag == w::Reply::Done &&
               wait_until([&]() { return r.core->state().playing; }, 5000),
           "unresolved: the last row plays");
    expect(stays(r, 2), "unresolved: a last row with no id appends nothing yet");
    fs.open_gate();
    expect(grows_to(r, 4, 15000), "unresolved: once the row resolves the next folder is appended");
}

void the_first_appended_row_plays_gapless()
{
    Dirs d;
    violet(d);
    long_tail(d);
    std::mutex mu;
    std::vector<std::pair<fa::EngineEvent::Type, uint32_t>> seen;
    std::atomic<bool> counting{false};
    CoreRig r(d);
    r.hook = [&](const fa::EngineEvent& ev) {
        if (counting && (ev.type == fa::EngineEvent::Decoding || ev.type == fa::EngineEvent::Ended)) {
            std::lock_guard<std::mutex> l(mu);
            seen.emplace_back(ev.type, ev.track);
        }
    };
    expect(r.start() && r.scan(5), "gapless: five songs scanned");
    std::vector<int64_t> tones = songs_by_path(r, {"Tones/01 a.mp3", "Tones/03 long.wav"});
    counting = true;
    expect(play_ids_at(r, tones, 1) && r.playing(5000), "gapless: the six second tail plays with play through off");
    through(r, w::Through::Folders);
    expect(grows_to(r, 4), "gapless: the next folder is appended while the tail plays, after its start");
    bool stopped = false;
    bool next = wait_until(
        [&]() {
            w::State t = r.core->state();
            if (!t.playing)
                stopped = true;
            return t.index == 2 && t.playing;
        },
        15000);
    counting = false;
    expect(next, "gapless: the first appended row plays");
    expect(!stopped, "gapless: the session never stops between the tail and the block");
    std::lock_guard<std::mutex> l(mu);
    size_t block = seen.size(), end = seen.size();
    for (size_t i = 0; i < seen.size(); i++) {
        if (block == seen.size() && seen[i].first == fa::EngineEvent::Decoding && seen[i].second != seen[0].second)
            block = i;
        if (end == seen.size() && seen[i].first == fa::EngineEvent::Ended)
            end = i;
    }
    expect(!seen.empty() && seen[0].first == fa::EngineEvent::Decoding, "gapless: premise: the tail's decode is seen");
    expect(block < end, "gapless: the block decodes before the tail's end (an append after the tail's start meets no "
                        "session event until the tail ends, so only the append's requeue feeds the block in time; with "
                        "no requeue it is fed at the tail's final end, after the stream drained)");
}

void appended_ids_come_back_from_queue_ids()
{
    Dirs d;
    violet(d);
    long_tail(d);
    std::vector<int64_t> q;
    {
        CoreRig r(d);
        expect(r.start() && r.scan(5), "ids: five songs scanned");
        through(r, w::Through::Folders);
        std::vector<int64_t> ids = songs_by_path(r, {"Tones/01 a.mp3", "Tones/03 long.wav"});
        expect(long_tail_plays(r, ids) && grows_to(r, 4), "ids: the next folder is appended");
        q = queue_ids(r);
        pause_play(r);
        expect(wait_until(
                   [&]() {
                       std::vector<uint8_t> b;
                       if (!fp::read_store(d.files + "/queue.ids", b))
                           return false;
                       w::Reader in(b.data(), b.size());
                       in.i32();
                       return in.i32() == 4;
                   },
                   3000),
               "ids: queue.ids holds the four rows");
    }
    expect(q.size() == 4 && q[2] && q[3], "ids: premise: four rows with ids");
    CoreRig r(d);
    expect(r.start() && queue_ids(r) == q, "ids: the restart reads the appended ids back");
}

void a_mode_change_tries_the_tail_again()
{
    Dirs d;
    long_tail(d);
    CoreRig r(d);
    expect(r.start() && r.scan(3), "mode change: three songs scanned");
    through(r, w::Through::Folders);
    std::vector<int64_t> ids = songs_by_path(r, {"Tones/01 a.mp3", "Tones/03 long.wav"});
    expect(long_tail_plays(r, ids), "mode change: the last slot plays");
    expect(stays(r, 2), "mode change: no folder after the last one");
    through(r, w::Through::Library);
    expect(grows_to(r, 5), "mode change: the library is tried for the same tail");
}

void an_append_keeps_the_origin()
{
    Dirs d;
    violet(d);
    CoreRig r(d);
    expect(r.start() && r.scan(4), "origin: four songs scanned");
    int64_t id = made_list(r, songs_by_path(r, {"Tones/01 a.mp3", "Tones/02 b.mp3"}));
    through(r, w::Through::Folders);
    w::Call play;
    play.tag = w::Call::PlayListing;
    play.listing.tag = w::Listing::PlaylistTracks;
    play.listing.id = id;
    play.generation = r.generation();
    play.index = 1;
    expect(r.call(play).tag == w::Reply::Done && r.playing(5000) && grows_to(r, 4), "origin: the next folder is appended");
    w::State s = r.core->state();
    expect(s.origin.on && s.origin.v.tag == w::Listing::PlaylistTracks && s.origin.v.id == id,
           "origin: the listing played stays the origin after the append");
}

void an_engine_pause_during_a_leave_leaves_nothing_to_resume()
{
    Dirs d;
    TestDac dac;
    dac.desc = fp::sim_uac2_desc(false);
    dac.out_id = 5;
    CoreRig r(d, nullptr, nullptr, &dac);
    r.stream->dev = 5;
    int64_t at = 0, released = 0;
    leave_playing(r, dac, at, released);
    pause_play(r);
    to_output(r, w::Output::Usb);
    std::this_thread::sleep_for(std::chrono::milliseconds(fp::kLeaveSettleMs + 500));
    expect(!r.core->state().playing, "a pause posted during the leave leaves nothing to resume when the dac is back");
}

class DelFs : public fp::RootFs {
public:
    DelFs(std::string tree, const fp::RootTable& roots)
        : fp::RootFs(tree, roots, [this](const std::string&) { return access_err.load(); }), tree_(std::move(tree))
    {
    }
    fd::TreeRes list(const std::string& dir, std::vector<fd::TreeEnt>& out) const override
    {
        if (dir == tree_)
            walks_++;
        {
            std::unique_lock<std::mutex> l(mu_);
            if (scan_gate_) {
                listing_ = true;
                cv_.notify_all();
                cv_.wait(l, [this]() { return !scan_gate_; });
            }
        }
        return fp::RootFs::list(dir, out);
    }
    int unlink(const std::string& path, int64_t size) const override
    {
        std::string rel = path.substr(tree_.size() + 1);
        {
            std::unique_lock<std::mutex> l(mu_);
            asked_.push_back(rel);
            cv_.notify_all();
            cv_.wait(l, [this]() { return !held_ || released_; });
            if (held_)
                return ETIMEDOUT;
            auto f = fails_.find(rel);
            if (f != fails_.end())
                return f->second;
        }
        return fp::RootFs::unlink(path, size);
    }
    void release() const override
    {
        std::lock_guard<std::mutex> l(mu_);
        released_ = true;
        cv_.notify_all();
    }
    void close_scan()
    {
        std::lock_guard<std::mutex> l(mu_);
        scan_gate_ = true;
        listing_ = false;
    }
    void open_scan()
    {
        std::lock_guard<std::mutex> l(mu_);
        scan_gate_ = false;
        cv_.notify_all();
    }
    bool wait_listing(int64_t ms)
    {
        std::unique_lock<std::mutex> l(mu_);
        return cv_.wait_for(l, std::chrono::milliseconds(ms), [this]() { return listing_; });
    }
    void hold()
    {
        std::lock_guard<std::mutex> l(mu_);
        held_ = true;
    }
    void let_go()
    {
        std::lock_guard<std::mutex> l(mu_);
        held_ = false;
        cv_.notify_all();
    }
    void fail(const std::string& rel, int err)
    {
        std::lock_guard<std::mutex> l(mu_);
        fails_[rel] = err;
    }
    bool wait_asked(size_t n, int64_t ms)
    {
        std::unique_lock<std::mutex> l(mu_);
        return cv_.wait_for(l, std::chrono::milliseconds(ms), [&]() { return asked_.size() >= n; });
    }
    std::vector<std::string> asked() const
    {
        std::lock_guard<std::mutex> l(mu_);
        return asked_;
    }
    int walks() const { return walks_.load(); }

    std::atomic<int> access_err{0};

private:
    std::string tree_;
    mutable std::mutex mu_;
    mutable std::condition_variable cv_;
    mutable bool listing_ = false, released_ = false;
    bool scan_gate_ = false, held_ = false;
    std::map<std::string, int> fails_;
    mutable std::vector<std::string> asked_;
    mutable std::atomic<int> walks_{0};
};

class OutRoots : public fp::RootTable {
public:
    explicit OutRoots(fp::RootTable& in) : in_(in) {}
    std::vector<w::Root> list(bool fresh = false) const override
    {
        std::vector<w::Root> rs = in_.list(fresh);
        for (w::Root& r : rs)
            r.available = r.available && !out.load();
        return rs;
    }
    fp::RootAdd add(const std::string& uri, std::string& err) override { return in_.add(uri, err); }
    bool remove(const std::string& uri) override { return in_.remove(uri); }

    std::atomic<bool> out{false};

private:
    fp::RootTable& in_;
};

struct DelRig {
    fp::FileRoots roots;
    DelFs fs;
    explicit DelRig(Dirs& d) : roots(d.files + "/roots.bin", d.tree), fs(d.tree, roots) {}
};

const char kOneA[] = "r0/One/one a.flac";
const char kOneB[] = "r0/One/one b.flac";
const char kOneC[] = "r0/One/one c.flac";
const char kTonesA[] = "r0/Tones/01 a.mp3";

void del_album(Dirs& d, const std::vector<std::string>& titles)
{
    std::string at = d.tree + "/r0/One";
    mkdir(at.c_str(), 0755);
    for (const std::string& t : titles)
        expect(write_file(at + "/" + t + ".flac", tagged_flac(60, {"TITLE=" + t, "ALBUM=One", "ARTIST=Del Artist"})),
               "the song " + t + " is written");
}

int64_t track_titled(CoreRig& r, const char* title)
{
    std::shared_ptr<const fp::View> v = view_of(r);
    uint32_t t = titled(v->snap(), title);
    return t == fd::kNone ? 0 : int64_t(v->track_id(t));
}

int64_t album_titled(CoreRig& r, const char* title)
{
    std::shared_ptr<const fp::View> v = view_of(r);
    uint32_t t = titled(v->snap(), title);
    return t == fd::kNone ? 0 : int64_t(v->album_id(v->snap().track(t).album));
}

w::Call del_call(CoreRig& r, w::Kind k, int64_t id, int32_t songs)
{
    w::Call c;
    c.tag = w::Call::Delete;
    c.kind = k;
    c.id = id;
    c.generation = r.generation();
    c.value = songs;
    return c;
}

bool answered(const w::Reply& r, w::DelAnswer a, int32_t kept)
{
    return r.tag == w::Reply::Deleted && r.del == a && r.value == kept;
}

std::string said(const w::Reply& r)
{
    return "reply " + std::to_string(int(r.tag)) + " answer " + std::to_string(int(r.del)) + " value " +
           std::to_string(r.value) + " " + r.message;
}

bool on_disk(Dirs& d, const std::string& rel)
{
    struct stat sb;
    return stat((d.tree + "/" + rel).c_str(), &sb) == 0;
}

int64_t post_call(CoreRig& r, w::Call c)
{
    int64_t id = r.next++;
    r.core->post(id, std::move(c));
    return id;
}

bool no_reply(CoreRig& r, int64_t id)
{
    w::Reply out;
    return !r.seen.reply(id, out, 0);
}

int32_t listed(CoreRig& r, w::Listing::Tag tag, int64_t id = 0)
{
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = tag;
    q.listing.id = id;
    q.count = 10;
    w::Answer a;
    return r.core->query(uint32_t(r.generation()), q, a) && a.page.on ? a.page.v.total : -1;
}

void a_delete_while_loading_answers_busy()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    int64_t id = 0;
    {
        CoreRig first(d);
        expect(first.start() && first.scan(4), "del loading: four songs scanned");
        id = track_titled(first, "one a");
    }
    expect(unlink((d.files + "/lib/library.bin").c_str()) == 0, "del loading: the index removed");
    DelRig h(d);
    h.fs.close_scan();
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && h.fs.wait_listing(10000) && !ready(r), "del loading: the start scan is inside r0, not ready");
    w::Reply rep = r.call(del_call(r, w::Kind::Song, id, 1));
    expect(loading(rep) && h.fs.asked().empty(), "del loading: a delete waits for the library, " + said(rep));
    h.fs.open_scan();
}

void a_stale_generation_answers_expired()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del stale: four songs scanned");
    w::Call c = del_call(r, w::Kind::Song, track_titled(r, "one a"), 1);
    c.generation += 1;
    w::Reply rep = r.call(c);
    expect(rep.tag == w::Reply::Expired && rep.value == c.generation && h.fs.asked().empty() && on_disk(d, kOneA),
           "del stale: another generation answers expired, " + said(rep));
}

void a_delete_after_a_mount_before_its_scan_is_busy()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del mount: four songs scanned");
    int64_t id = track_titled(r, "one a");
    h.fs.close_scan();
    r.core->ejected({0});
    r.core->mounted({0});
    expect(h.fs.wait_listing(10000), "del mount: the mount's scan is inside r0");
    w::Reply rep = r.call(del_call(r, w::Kind::Song, id, 1));
    expect(loading(rep) && h.fs.asked().empty() && on_disk(d, kOneA),
           "del mount: a delete before the mount's scan ends is busy, " + said(rep));
    h.fs.open_scan();
}

void a_delete_while_the_card_settles_is_busy_and_raises_no_floor()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del settle: four songs scanned");
    int64_t id = track_titled(r, "one a");
    int64_t g = r.generation();
    h.fs.close_scan();
    w::Call add;
    add.tag = w::Call::AddRoot;
    add.uri = "content://tree/primary%3AMusic%2FTones";
    expect(r.call(add).tag == w::Reply::Done && h.fs.wait_listing(10000),
           "del settle: the add of the same folder scans again");
    w::Reply rep = r.call(del_call(r, w::Kind::Song, id, 1));
    expect(loading(rep) && h.fs.asked().empty(), "del settle: a delete while the card settles is busy, " + said(rep));
    expect(r.generation() == g && song_total(r) == 4, "del settle: a read at the same generation still answers");
    h.fs.open_scan();
}

void a_delete_after_an_eject_rescan_that_changed_nothing_runs()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del unchanged: four songs scanned");
    int64_t id = track_titled(r, "one a");
    int64_t g = r.generation();
    uint32_t seq = r.core->shelf().card_seq();
    r.core->ejected({0});
    r.core->mounted({0});
    expect(wait_until([&]() { return r.core->shelf().card_seq() == seq + 2 && r.core->shelf().card_settled(); }, 10000),
           "del unchanged: the mount's scan ended");
    expect(r.generation() == g, "del unchanged: premise: the scan published nothing");
    w::Reply rep = r.call(del_call(r, w::Kind::Song, id, 1));
    expect(answered(rep, w::DelAnswer::Done, 0) && !on_disk(d, kOneA),
           "del unchanged: a delete after a scan that changed nothing runs, " + said(rep));
}

void a_delete_during_an_eject_hold_is_no_card()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del hold: four songs scanned");
    w::Call c = del_call(r, w::Kind::Song, track_titled(r, "one a"), 1);
    int64_t id = r.next++;
    std::atomic<bool> armed{true};
    r.before = [&]() {
        if (armed && r.core->shelf().holding()) {
            armed = false;
            r.core->post(id, c);
        }
    };
    r.core->ejected({0});
    w::Reply rep;
    expect(r.seen.reply(id, rep, 5000) && answered(rep, w::DelAnswer::NoCard, 1) && h.fs.asked().empty(),
           "del hold: a delete during the eject's hold is no card, " + said(rep));
    r.core->stop();
}

void a_missing_id_is_refused()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del missing: four songs scanned");
    w::Reply song = r.call(del_call(r, w::Kind::Song, 424242, 1));
    w::Reply album = r.call(del_call(r, w::Kind::Album, 424242, 2));
    expect(answered(song, w::DelAnswer::Refused, 1) && answered(album, w::DelAnswer::Refused, 2) &&
               h.fs.asked().empty(),
           "del missing: an id not in the view is refused, " + said(song) + ", " + said(album));
}

void an_unavailable_root_answers_no_card()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    fp::FileRoots files(d.files + "/roots.bin", d.tree);
    OutRoots roots(files);
    DelFs fs(d.tree, files);
    CoreRig r(d, &fs, &roots, nullptr, {}, &fs);
    expect(r.start() && r.scan(4), "del unavailable: four songs scanned");
    int64_t id = track_titled(r, "one a");
    roots.out = true;
    r.core->ejected({7});
    expect(wait_until([&]() { return root_shown(r, false); }, 5000), "del unavailable: premise: r0 shows unavailable");
    pause_play(r);
    pause_play(r);
    w::Reply rep = r.call(del_call(r, w::Kind::Song, id, 1));
    expect(answered(rep, w::DelAnswer::NoCard, 1) && fs.asked().empty() && on_disk(d, kOneA),
           "del unavailable: a root not available is no card, " + said(rep));
}

void a_read_only_root_answers_read_only()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del read only: four songs scanned");
    h.fs.access_err = EROFS;
    w::Reply rep = r.call(del_call(r, w::Kind::Song, track_titled(r, "one a"), 1));
    expect(answered(rep, w::DelAnswer::ReadOnly, 1) && h.fs.asked().empty() && on_disk(d, kOneA),
           "del read only: a read only root answers read only, " + said(rep));
}

void a_root_with_no_write_answers_no_write()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del no write: four songs scanned");
    h.fs.access_err = EACCES;
    w::Reply rep = r.call(del_call(r, w::Kind::Album, album_titled(r, "one a"), 2));
    expect(answered(rep, w::DelAnswer::NoWrite, 2) && h.fs.asked().empty() && on_disk(d, kOneA),
           "del no write: a root with no write answers no write, " + said(rep));
}

void a_cue_album_on_a_read_only_root_answers_read_only()
{
    Dirs d;
    cue_album(d.tree + "/r0/Cue");
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del cue read only: the songs and the cue album scanned");
    h.fs.access_err = EROFS;
    w::Reply rep = r.call(del_call(r, w::Kind::Album, album_titled(r, "One"), 2));
    expect(answered(rep, w::DelAnswer::ReadOnly, 2) && h.fs.asked().empty(),
           "del cue read only: the card check comes before the cue check, " + said(rep));
}

void a_moved_count_is_refused()
{
    Dirs d;
    del_album(d, {"one a", "one b", "one c"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(5), "del count: five songs scanned");
    w::Reply rep = r.call(del_call(r, w::Kind::Album, album_titled(r, "one a"), 2));
    expect(answered(rep, w::DelAnswer::Refused, 2) && h.fs.asked().empty() && on_disk(d, kOneA) &&
               on_disk(d, kOneB) && on_disk(d, kOneC),
           "del count: an album whose count moved is refused, " + said(rep));
}

void a_cue_track_is_refused_and_nothing_goes()
{
    Dirs d;
    cue_album(d.tree + "/r0/Cue");
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del cue: the songs and the cue album scanned");
    w::Reply album = r.call(del_call(r, w::Kind::Album, album_titled(r, "One"), 2));
    w::Reply song = r.call(del_call(r, w::Kind::Song, track_titled(r, "One"), 1));
    expect(answered(album, w::DelAnswer::Cue, 2) && answered(song, w::DelAnswer::Cue, 1) && h.fs.asked().empty() &&
               on_disk(d, "r0/Cue/img.flac"),
           "del cue: a cue album and a cue track are refused, " + said(album) + ", " + said(song));
}

void a_song_delete_removes_its_file_and_keeps_its_lrc_and_folder()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    expect(write_file(d.tree + "/r0/One/one a.lrc", {'[', '0', '0', ':', '0', '1', ']', 'a'}), "del song: the lrc");
    expect(write_file(d.tree + "/r0/One/cover.jpg", {0xff, 0xd8, 0xff, 0xd9}), "del song: the cover");
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del song: four songs scanned");
    w::Reply rep = r.call(del_call(r, w::Kind::Song, track_titled(r, "one a"), 1));
    expect(answered(rep, w::DelAnswer::Done, 0) && h.fs.asked() == std::vector<std::string>{kOneA},
           "del song: the song's file is asked once and done, " + said(rep));
    expect(!on_disk(d, kOneA) && on_disk(d, kOneB) && on_disk(d, "r0/One/one a.lrc") &&
               on_disk(d, "r0/One/cover.jpg") && on_disk(d, "r0/One"),
           "del song: the file goes, its lrc, the cover and the folder stay");
}

void an_album_delete_keeps_its_folder_and_leftovers()
{
    Dirs d;
    del_album(d, {"one a", "one b", "one c"});
    expect(write_file(d.tree + "/r0/One/one a.lrc", {'[', '0', '0', ':', '0', '1', ']', 'a'}), "del album: the lrc");
    expect(write_file(d.tree + "/r0/One/cover.jpg", {0xff, 0xd8, 0xff, 0xd9}), "del album: the cover");
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(5), "del album: five songs scanned");
    w::Reply rep = r.call(del_call(r, w::Kind::Album, album_titled(r, "one a"), 3));
    expect(answered(rep, w::DelAnswer::Done, 0) && h.fs.asked().size() == 3, "del album: done, " + said(rep));
    expect(!on_disk(d, kOneA) && !on_disk(d, kOneB) && !on_disk(d, kOneC) && on_disk(d, "r0/One/one a.lrc") &&
               on_disk(d, "r0/One/cover.jpg") && on_disk(d, "r0/One"),
           "del album: the songs go, the folder, its art and its lrc stay");
}

void a_gone_file_counts_as_deleted()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del gone: four songs scanned");
    expect(::unlink((d.tree + "/" + kOneA).c_str()) == 0, "del gone: the file goes behind the library's back");
    w::Reply rep = r.call(del_call(r, w::Kind::Song, track_titled(r, "one a"), 1));
    expect(answered(rep, w::DelAnswer::Done, 0), "del gone: a file already gone counts deleted, " + said(rep));
}

void some_kept_unlinks_answer_partly_with_the_kept_count()
{
    Dirs d;
    del_album(d, {"one a", "one b", "one c"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(5), "del partly: five songs scanned");
    h.fs.fail(kOneB, EACCES);
    w::Reply rep = r.call(del_call(r, w::Kind::Album, album_titled(r, "one a"), 3));
    expect(answered(rep, w::DelAnswer::Partly, 1) && !on_disk(d, kOneA) && on_disk(d, kOneB) && !on_disk(d, kOneC),
           "del partly: one kept of three answers partly with 1 kept, " + said(rep));
}

void every_kept_unlink_answers_refused()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del all kept: four songs scanned");
    h.fs.fail(kOneA, EACCES);
    h.fs.fail(kOneB, EIO);
    w::Reply rep = r.call(del_call(r, w::Kind::Album, album_titled(r, "one a"), 2));
    expect(answered(rep, w::DelAnswer::Refused, 2) && on_disk(d, kOneA) && on_disk(d, kOneB),
           "del all kept: every path kept answers refused with 2 kept, " + said(rep));
}

std::vector<int64_t> tones_playing(CoreRig& r)
{
    std::vector<int64_t> ids = songs_by_path(r, {"Tones/01 a.mp3", "Tones/02 b.mp3"});
    bool ok = ids[0] && ids[1] && play_ids(r, ids) && r.playing(5000) && r.core->state().track.v == ids[0];
    expect(ok, "del queue: the first of two songs plays");
    return ok ? ids : std::vector<int64_t>{};
}

void a_deleted_song_leaves_the_queue_and_the_next_plays_from_zero()
{
    Dirs d;
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(), "del next: two songs scanned");
    std::vector<int64_t> ids = tones_playing(r);
    if (ids.empty())
        return;
    w::Reply rep = r.call(del_call(r, w::Kind::Song, ids[0], 1));
    w::State s;
    expect(answered(rep, w::DelAnswer::Done, 0) && wait_until(
                                                         [&]() {
                                                             s = r.core->state();
                                                             return s.playing && s.track.on && s.track.v == ids[1];
                                                         },
                                                         3000),
           "del next: the next song plays, " + said(rep));
    expect(s.queue_size == 1 && queue_ids(r) == std::vector<int64_t>{ids[1]}, "del next: the deleted song left the queue");
    expect(anchor_now_ms(s) >= 0 && anchor_now_ms(s) < 500,
           "del next: the next plays from 0, " + std::to_string(anchor_now_ms(s)) + " ms");
}

void a_paused_queue_stays_paused()
{
    Dirs d;
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(), "del paused: two songs scanned");
    std::vector<int64_t> ids = tones_playing(r);
    if (ids.empty())
        return;
    expect(wait_until([&]() { return anchor_now_ms(r.core->state()) >= 100; }, 3000), "del paused: the first song plays");
    pause_play(r);
    w::State was;
    expect(wait_until(
               [&]() {
                   was = r.core->state();
                   return !was.playing && was.anchor.frame > 0;
               },
               3000) &&
               was.track.on && was.track.v == ids[0],
           "del paused: the first song pauses past its start");
    h.fs.close_scan();
    w::Reply rep = r.call(del_call(r, w::Kind::Song, ids[0], 1));
    w::State s;
    expect(answered(rep, w::DelAnswer::Done, 0) && wait_until(
                                                         [&]() {
                                                             s = r.core->state();
                                                             return s.track.on && s.track.v == ids[1];
                                                         },
                                                         3000),
           "del paused: the next song is current, " + said(rep));
    expect(s.anchor.frame == 0, "del paused: the next song waits at its start, frame " + std::to_string(s.anchor.frame));
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    expect(!r.core->state().playing && s.queue_size == 1, "del paused: the queue stays paused");
    h.fs.open_scan();
}

void deleting_every_queued_song_stops()
{
    Dirs d;
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(), "del every: two songs scanned");
    std::vector<int64_t> ids = tones_playing(r);
    if (ids.empty())
        return;
    w::Reply a = r.call(del_call(r, w::Kind::Song, ids[0], 1));
    w::Reply b = r.call(del_call(r, w::Kind::Song, ids[1], 1));
    expect(answered(a, w::DelAnswer::Done, 0) && answered(b, w::DelAnswer::Done, 0) &&
               wait_until(
                   [&]() {
                       w::State s = r.core->state();
                       return s.queue_size == 0 && !s.playing && !s.track.on;
                   },
                   3000),
           "del every: deleting every queued song stops with nothing current");
}

void the_queue_drops_before_the_batch()
{
    Dirs d;
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(), "del order: two songs scanned");
    std::vector<int64_t> ids = tones_playing(r);
    if (ids.empty())
        return;
    h.fs.hold();
    int64_t id = post_call(r, del_call(r, w::Kind::Song, ids[0], 1));
    expect(h.fs.wait_asked(1, 5000), "del order: the remover is reached");
    w::State s = r.core->state();
    expect(no_reply(r, id) && s.queue_size == 1 && s.track.on && s.track.v == ids[1],
           "del order: the queue shows the next song while the remover is held");
    h.fs.let_go();
    w::Reply rep;
    expect(r.seen.reply(id, rep, 5000) && answered(rep, w::DelAnswer::Done, 0), "del order: done, " + said(rep));
}

void a_failed_delete_still_dropped_its_rows()
{
    Dirs d;
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(), "del failed rows: two songs scanned");
    std::vector<int64_t> ids = tones_playing(r);
    if (ids.empty())
        return;
    h.fs.fail(kTonesA, EACCES);
    w::Reply rep = r.call(del_call(r, w::Kind::Song, ids[0], 1));
    expect(answered(rep, w::DelAnswer::Refused, 1) && on_disk(d, kTonesA), "del failed rows: kept, " + said(rep));
    expect(r.core->state().queue_size == 1 && queue_ids(r) == std::vector<int64_t>{ids[1]},
           "del failed rows: the rows dropped before the batch stay dropped");
}

uint32_t scans_asked(CoreRig& r) { return r.core->shelf().scans_asked(); }

void a_delete_asks_its_rescan_at_the_batch_end()
{
    Dirs d;
    del_album(d, {"one a", "one b", "one c"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(5), "del rescan: five songs scanned");
    uint32_t asked = scans_asked(r);
    w::Reply rep = r.call(del_call(r, w::Kind::Album, album_titled(r, "one a"), 3));
    set_repeat(r, w::Repeat::Off);
    expect(answered(rep, w::DelAnswer::Done, 0) && scans_asked(r) == asked + 1,
           "the batch asks its rescan in the pass that drains it, " + std::to_string(scans_asked(r) - asked) +
               " asked, " + said(rep));
    expect(wait_until([&]() { return song_total(r) == 2; }, 10000), "del rescan: the rescan drops the three songs");
}

void a_failed_song_delete_rescans_nothing()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del failed song: four songs scanned");
    h.fs.fail(kOneA, EACCES);
    uint32_t asked = scans_asked(r);
    w::Reply rep = r.call(del_call(r, w::Kind::Song, track_titled(r, "one a"), 1));
    set_repeat(r, w::Repeat::Off);
    expect(answered(rep, w::DelAnswer::Refused, 1) && scans_asked(r) == asked,
           "del failed song: a song kept rescans nothing, " + std::to_string(scans_asked(r) - asked) + " asked");
}

void each_delete_batch_asks_its_own_rescan()
{
    Dirs d;
    del_album(d, {"one a", "one b", "one c"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(5), "del each: five songs scanned");
    int64_t a = track_titled(r, "one a"), b = track_titled(r, "one b");
    uint32_t asked = scans_asked(r);
    w::Reply ra = r.call(del_call(r, w::Kind::Song, a, 1));
    set_repeat(r, w::Repeat::Off);
    uint32_t after_a = scans_asked(r);
    expect(wait_until([&]() { return song_total(r) == 4; }, 10000), "del each: the first song drops");
    w::Reply rb = r.call(del_call(r, w::Kind::Song, b, 1));
    set_repeat(r, w::Repeat::Off);
    uint32_t after_b = scans_asked(r);
    expect(answered(ra, w::DelAnswer::Done, 0) && answered(rb, w::DelAnswer::Done, 0), "del each: both done");
    expect(after_a == asked + 1 && after_b == asked + 2,
           "del each: one rescan per batch, " + std::to_string(after_a - asked) + " then " +
               std::to_string(after_b - asked) + " asked");
    expect(wait_until([&]() { return song_total(r) == 3; }, 10000), "del each: both songs drop");
}

void a_slow_delete_holds_the_rescan_until_it_returns()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del slow: four songs scanned");
    int walks = h.fs.walks();
    uint32_t asked = scans_asked(r);
    h.fs.hold();
    int64_t id = post_call(r, del_call(r, w::Kind::Song, track_titled(r, "one a"), 1));
    expect(h.fs.wait_asked(1, 5000), "del slow: the remover is reached");
    set_repeat(r, w::Repeat::Off);
    expect(no_reply(r, id) && scans_asked(r) == asked, "del slow: no reply and no rescan while the remover is held");
    h.fs.let_go();
    w::Reply rep;
    expect(r.seen.reply(id, rep, 5000) && answered(rep, w::DelAnswer::Done, 0), "del slow: done, " + said(rep));
    expect(wait_until([&]() { return h.fs.walks() > walks && song_total(r) == 3; }, 10000),
           "del slow: the rescan follows the answer");
}

int64_t held_delete(CoreRig& r, DelRig& h, int64_t track)
{
    h.fs.hold();
    int64_t id = post_call(r, del_call(r, w::Kind::Song, track, 1));
    expect(h.fs.wait_asked(1, 5000), "del held: the remover is reached");
    return id;
}

void let_held_go(CoreRig& r, DelRig& h, int64_t id)
{
    h.fs.let_go();
    w::Reply rep;
    expect(r.seen.reply(id, rep, 5000) && answered(rep, w::DelAnswer::Done, 0), "del held: done, " + said(rep));
}

void a_play_of_a_deleting_song_keeps_the_queue()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del play: four songs scanned");
    int64_t a = track_titled(r, "one a"), b = track_titled(r, "one b");
    expect(play_ids(r, {b}) && queue_ids(r) == std::vector<int64_t>{b}, "del play: one b is queued");
    int64_t id = held_delete(r, h, a);
    expect(play_ids(r, {a}), "del play: the play answers done");
    expect(queue_ids(r) == std::vector<int64_t>{b} && r.core->state().track.v == b,
           "a held song's play keeps the queue and plays nothing");
    let_held_go(r, h, id);
}

void a_play_with_a_deleting_row_starts_on_the_next_kept_row()
{
    Dirs d;
    del_album(d, {"one a", "one b", "one c"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(5), "del start: five songs scanned");
    int64_t a = track_titled(r, "one a"), b = track_titled(r, "one b"), c = track_titled(r, "one c");
    int64_t id = held_delete(r, h, b);
    expect(play_ids_at(r, {a, b, c}, 1), "del start: the play answers done");
    expect(queue_ids(r) == std::vector<int64_t>{a, c} && r.core->state().track.v == c,
           "an album play with its second row held starts on the next kept row");
    let_held_go(r, h, id);
}

void an_enqueue_of_deleting_rows_adds_nothing()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del enqueue: four songs scanned");
    int64_t a = track_titled(r, "one a"), b = track_titled(r, "one b");
    expect(play_ids(r, {b}), "del enqueue: one b is queued");
    int64_t id = held_delete(r, h, a);
    w::Call e;
    e.tag = w::Call::Enqueue;
    e.ids = {a};
    w::Reply added = r.call(e);
    expect(added.tag == w::Reply::Id && added.value == 0 && queue_ids(r) == std::vector<int64_t>{b},
           "an enqueue of held rows adds nothing");
    let_held_go(r, h, id);
}

void a_refused_batch_plays_its_rows()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del refused play: four songs scanned");
    int64_t a = track_titled(r, "one a");
    h.fs.fail(kOneA, EACCES);
    w::Reply rep = r.call(del_call(r, w::Kind::Song, a, 1));
    expect(answered(rep, w::DelAnswer::Refused, 1), "del refused play: refused, " + said(rep));
    expect(play_ids(r, {a}) && queue_ids(r) == std::vector<int64_t>{a}, "a refused batch's rows play");
}

void a_file_back_after_its_delete_plays()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del back: four songs scanned");
    int64_t a = track_titled(r, "one a");
    w::Reply rep = r.call(del_call(r, w::Kind::Song, a, 1));
    expect(answered(rep, w::DelAnswer::Done, 0) && wait_until([&]() { return song_total(r) == 3; }, 10000),
           "del back: the song drops, " + said(rep));
    expect(write_file(d.tree + "/" + kOneA, tagged_flac(60, {"TITLE=one a", "ALBUM=One", "ARTIST=Del Artist"})),
           "del back: the file is written back");
    scan_call(r, w::Call::Rescan);
    expect(wait_until([&]() { return song_total(r) == 4; }, 10000) && track_titled(r, "one a") == a,
           "del back: the song comes back with its id");
    expect(play_ids(r, {a}) && queue_ids(r) == std::vector<int64_t>{a}, "a file back after its delete plays");
}

void a_second_delete_of_a_deleting_song_answers_running()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del second: four songs scanned");
    int64_t a = track_titled(r, "one a");
    int64_t id = held_delete(r, h, a);
    int64_t again = post_call(r, del_call(r, w::Kind::Song, a, 1));
    w::Reply second;
    expect(r.seen.reply(again, second, 5000) && answered(second, w::DelAnswer::Running, 1),
           "a second delete of a held song answers Running, " + said(second));
    let_held_go(r, h, id);
}

int deleting_of(CoreRig& r, w::Kind k, int64_t id, int64_t gen = -1)
{
    w::Query q;
    q.tag = w::Query::Deleting;
    q.kind = k;
    q.id = id;
    w::Answer a;
    if (!r.core->query(uint32_t(gen < 0 ? r.generation() : gen), q, a) || a.tag != w::Answer::Flag)
        return -1;
    return a.flag ? 1 : 0;
}

void a_held_song_and_its_album_read_deleting()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    std::string two = d.tree + "/r0/Two";
    mkdir(two.c_str(), 0755);
    expect(write_file(two + "/two a.flac", tagged_flac(60, {"TITLE=two a", "ALBUM=Two", "ARTIST=Del Artist"})),
           "del asked: the song two a is written");
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(5), "del asked: five songs scanned");
    int64_t a = track_titled(r, "one a"), b = track_titled(r, "one b");
    int64_t one = album_titled(r, "one a"), other = album_titled(r, "two a");
    int64_t gen = r.generation();
    expect(deleting_of(r, w::Kind::Song, a) == 0 && deleting_of(r, w::Kind::Album, one) == 0,
           "del asked: nothing reads deleting before the delete");
    int64_t id = held_delete(r, h, a);
    expect(deleting_of(r, w::Kind::Song, a) == 1, "a held song reads deleting");
    expect(deleting_of(r, w::Kind::Album, one) == 1, "an album with a held song reads deleting");
    expect(deleting_of(r, w::Kind::Song, b) == 0 && deleting_of(r, w::Kind::Album, other) == 0,
           "a song and an album with no held song read not deleting");
    let_held_go(r, h, id);
    expect(wait_until([&]() { return song_total(r) == 4; }, 10000) && r.generation() != gen,
           "del asked: the rescan drops the song");
    bool ended = wait_until(
        [&]() { return deleting_of(r, w::Kind::Song, a, gen) == 0 && deleting_of(r, w::Kind::Album, one, gen) == 0; },
        5000);
    expect(ended, "after the batch and its rescan the song and its album read not deleting in the view they were in");
}

void a_deleting_read_past_the_view_lease_is_expired()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs, 300);
    expect(r.start() && r.scan(4), "del lease: four songs scanned");
    int64_t a = track_titled(r, "one a"), b = track_titled(r, "one b");
    int64_t gen = r.generation();
    expect(deleting_of(r, w::Kind::Song, b, gen) == 0, "del lease: the current view answers");
    w::Reply rep = r.call(del_call(r, w::Kind::Song, a, 1));
    expect(answered(rep, w::DelAnswer::Done, 0) && wait_until([&]() { return song_total(r) == 3; }, 10000) &&
               r.generation() != gen,
           "del lease: the rescan supersedes the view, " + said(rep));
    expect(wait_until([&]() { return deleting_of(r, w::Kind::Song, b, gen) == -1; }, 5000),
           "a deleting read of a view past its lease is not answered");
    expect(deleting_of(r, w::Kind::Song, b) == 0, "the current view still answers");
}

void a_refused_batch_reads_not_deleting_at_its_end()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del asked refused: four songs scanned");
    int64_t a = track_titled(r, "one a"), one = album_titled(r, "one a");
    h.fs.fail(kOneA, EACCES);
    int64_t id = held_delete(r, h, a);
    expect(deleting_of(r, w::Kind::Song, a) == 1 && deleting_of(r, w::Kind::Album, one) == 1,
           "del asked refused: the held song and its album read deleting");
    h.fs.let_go();
    w::Reply rep;
    expect(r.seen.reply(id, rep, 5000) && answered(rep, w::DelAnswer::Refused, 1),
           "del asked refused: refused, " + said(rep));
    bool ended = wait_until(
        [&]() { return deleting_of(r, w::Kind::Song, a) == 0 && deleting_of(r, w::Kind::Album, one) == 0; }, 5000);
    expect(ended, "a refused batch's song and album read not deleting at its end");
}

void a_pinned_album_leaves_quickplay_at_the_rescan()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del pin: four songs scanned");
    int64_t album = album_titled(r, "one a");
    pin(r, w::Kind::Album, album);
    expect(pins_shown(r) == 1, "del pin: premise: the album is pinned");
    h.fs.close_scan();
    w::Reply rep = r.call(del_call(r, w::Kind::Album, album, 2));
    expect(h.fs.wait_listing(10000), "del pin: premise: the rescan is held at its first list");
    expect(answered(rep, w::DelAnswer::Done, 0) && pins_shown(r) == 1, "del pin: the pin stays at the answer");
    h.fs.open_scan();
    expect(wait_until([&]() { return pins_shown(r) == 0; }, 10000), "del pin: the pin goes at the rescan");
}

void favorites_and_lists_hide_a_deleted_song()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del lists: four songs scanned");
    int64_t id = track_titled(r, "one a");
    w::Call create;
    create.tag = w::Call::CreatePlaylist;
    create.ids = {id};
    w::Reply list = r.call(create);
    expect(r.call(favorite_of(id)).tag == w::Reply::Flag && list.tag == w::Reply::Id &&
               listed(r, w::Listing::Favorites) == 1 && listed(r, w::Listing::PlaylistTracks, list.value) == 1,
           "del lists: premise: the song is a favorite and on a list");
    w::Reply rep = r.call(del_call(r, w::Kind::Song, id, 1));
    expect(answered(rep, w::DelAnswer::Done, 0), "del lists: done, " + said(rep));
    expect(wait_until(
               [&]() {
                   return song_total(r) == 3 && listed(r, w::Listing::Favorites) == 0 &&
                          listed(r, w::Listing::PlaylistTracks, list.value) == 0;
               },
               10000),
           "del lists: the favorites and the list hide the deleted song after the rescan");
}

void a_command_during_a_slow_batch_answers_first()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del first: four songs scanned");
    h.fs.hold();
    int64_t id = post_call(r, del_call(r, w::Kind::Song, track_titled(r, "one a"), 1));
    expect(h.fs.wait_asked(1, 5000), "del first: the remover is reached");
    w::Call p;
    p.tag = w::Call::Pause;
    expect(r.call(p).tag == w::Reply::Done && no_reply(r, id), "del first: a command answers while the batch waits");
    h.fs.let_go();
    w::Reply rep;
    expect(r.seen.reply(id, rep, 5000) && answered(rep, w::DelAnswer::Done, 0), "del first: done, " + said(rep));
}

void the_reply_wakes_an_idle_core()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del wake: four songs scanned");
    h.fs.hold();
    int64_t id = post_call(r, del_call(r, w::Kind::Song, track_titled(r, "one a"), 1));
    expect(h.fs.wait_asked(1, 5000), "del wake: the remover is reached");
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    h.fs.let_go();
    w::Reply rep;
    expect(r.seen.reply(id, rep, 1000) && answered(rep, w::DelAnswer::Done, 0),
           "del wake: the batch's end wakes an idle core to answer, " + said(rep));
}

void a_stop_during_a_batch_answers_the_owed_delete()
{
    Dirs d;
    del_album(d, {"one a", "one b"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(4), "del stop: four songs scanned");
    h.fs.hold();
    int64_t id = post_call(r, del_call(r, w::Kind::Album, album_titled(r, "one a"), 2));
    expect(h.fs.wait_asked(1, 5000), "del stop: the remover is reached");
    r.core->stop();
    w::Reply rep;
    expect(r.seen.reply(id, rep, 5000) && answered(rep, w::DelAnswer::Refused, 2) && on_disk(d, kOneA) &&
               on_disk(d, kOneB),
           "del stop: the stop releases the remover and answers the owed delete, " + said(rep));
}

void an_eject_during_a_batch_keeps_the_rest()
{
    Dirs d;
    del_album(d, {"one a", "one b", "one c"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(5), "del eject: five songs scanned");
    h.fs.hold();
    int64_t id = post_call(r, del_call(r, w::Kind::Album, album_titled(r, "one a"), 3));
    expect(h.fs.wait_asked(1, 5000), "del eject: the remover is reached");
    uint32_t seq = r.core->shelf().card_seq();
    r.core->ejected({0});
    expect(wait_until([&]() { return r.core->shelf().card_seq() != seq; }, 5000), "del eject: the eject is taken");
    h.fs.let_go();
    w::Reply rep;
    expect(r.seen.reply(id, rep, 5000) && answered(rep, w::DelAnswer::Partly, 2) && h.fs.asked().size() == 1,
           "del eject: the path in flight finishes and the rest is kept, " + said(rep));
    expect(!on_disk(d, kOneA) && on_disk(d, kOneB) && on_disk(d, kOneC), "del eject: only the first file went");
}

void a_root_removed_during_its_batch_keeps_the_rest()
{
    Dirs d;
    del_album(d, {"one a", "one b", "one c"});
    DelRig h(d);
    CoreRig r(d, &h.fs, &h.roots, nullptr, {}, &h.fs);
    expect(r.start() && r.scan(5), "del root gone: five songs scanned");
    h.fs.hold();
    int64_t id = post_call(r, del_call(r, w::Kind::Album, album_titled(r, "one a"), 3));
    expect(h.fs.wait_asked(1, 5000), "del root gone: the remover is reached");
    w::Call drop;
    drop.tag = w::Call::RemoveRoot;
    drop.uri = "content://tree/primary%3AMusic%2FTones";
    expect(r.call(drop).tag == w::Reply::Done, "del root gone: the root is removed");
    h.fs.let_go();
    w::Reply rep;
    expect(r.seen.reply(id, rep, 5000) && answered(rep, w::DelAnswer::Refused, 3) && h.fs.asked().size() == 1,
           "del root gone: nothing more is asked once the root left, " + said(rep));
    expect(on_disk(d, kOneA) && on_disk(d, kOneB) && on_disk(d, kOneC), "del root gone: every file stays");
}

int main(int argc, char** argv)
{
    if (argc < 2) {
        printf("core: usage: core_test <fixtures>\n");
        return 2;
    }
    g_fixtures = argv[1];
    an_allocation_failure_in_a_call_ends_the_core();
    restores_paused_after_a_death();
    restored_rows_resolve_by_path_without_saved_ids();
    volume_curve_follows_the_pb_board();
    outbox_conflates_state_and_keeps_replies();
    route_answer_opens_the_sink();
    route_timeout_fails_the_open();
    route_abort_ends_the_wait();
    route_engine_stop_ends_the_wait();
    route_refusal_fails_the_open();
    system_route_asks_nothing();
    bit_perfect_shows_only_on_the_answered_device_and_format();
    an_answer_with_no_encoding_takes_the_system_rules();
    a_late_set_is_cleared_ahead_of_the_next_ask();
    a_deadline_counts_from_the_job_start();
    a_stuck_host_call_fails_new_asks_at_once();
    an_ask_queued_behind_a_hung_clear_times_out_at_the_cap();
    a_dropped_ask_leaves_a_queued_clear();
    plays_a_scanned_track_and_pauses();
    stop_ends_a_blocked_write();
    lost_output_pauses_and_a_tagged_reroute_resumes();
    bit_perfect_asks_fp_route_and_a_timeout_pauses();
    a_matched_bit_perfect_open_shows_on_the_state_and_a_refusal_pauses();
    only_routing_jobs_tag();
    a_play_after_a_lost_output_plays();
    a_stalled_system_stream_says_no_audio_output_until_a_frame_is_heard();
    a_frozen_audio_server_pauses_with_no_audio_output_while_frozen();
    a_play_into_a_frozen_server_says_no_audio_output();
    a_system_disconnect_pauses_without_no_audio_output();
    a_toggle_after_a_lost_output_plays();
    a_stall_past_the_history_resumes_at_the_heard_frame();
    a_pause_clears_before_the_resume_asks();
    an_eject_pauses_keeps_the_index_and_a_mount_rescans();
    an_eject_of_another_root_leaves_playback_on();
    an_eject_during_a_scan_ends_done_with_the_records_kept();
    an_eject_during_the_start_scan_turns_ready_after_the_rerun();
    a_rescan_during_the_start_scan_walks_once_more();
    library_calls_wait_for_the_library_and_transport_passes();
    deleting_the_origin_list_clears_the_origin();
    a_playlist_rename_answers_through_the_core();
    a_read_only_origin_list_refuses_its_edits_and_keeps_the_origin();
    an_edit_of_an_unreadable_tree_list_is_a_state_fault();
    a_list_edit_that_throws_answers_an_internal_fault_with_its_text();
    a_root_the_table_cannot_write_is_refused_with_its_line();
    a_failed_first_scan_with_no_index_turns_ready();
    usb_with_no_dac_or_permission_is_lost();
    a_usb_dac_that_will_not_open_says_no_audio_output();
    usb_probes_at_the_change_and_holds_at_the_first_play();
    dop_needs_a_live_unit();
    a_unit_below_the_level_turns_dop_off();
    an_unplug_pauses_and_detaches();
    a_usb_dac_that_stops_completing_pauses_with_output_lost();
    a_usb_rate_refined_mid_play_pauses_without_no_audio_output();
    leaving_usb_during_a_hold_releases_after_it();
    a_slow_hold_times_out_and_is_kept_on_usb();
    a_release_taking_long_then_a_play_opens();
    the_idle_release_hands_the_dac_back();
    two_refused_tracks_on_usb_stop_the_run();
    pcm_opens_after_a_hold_wait_with_dop_on();
    a_gone_of_another_dac_leaves_the_held_one();
    the_idle_release_follows_every_stop();
    a_second_dac_waits_for_the_first_release();
    dop_is_chosen_through_set_dop();
    leaving_usb_settles_then_plays_on_its_usb_output();
    a_pause_during_the_settle_cancels_the_resume_and_a_play_waits_for_its_end();
    a_play_during_a_leave_at_the_queue_end_plays_from_the_start();
    a_stream_on_another_device_after_leaving_usb_pauses_with_replug();
    a_hold_failing_during_a_leave_ends_the_settle();
    a_teardown_past_the_cap_resumes_into_the_check();
    a_hold_failing_after_its_claim_keeps_the_check();
    a_gone_while_holding_ends_the_leave_unplayed();
    a_change_back_to_usb_during_the_leave_resumes_on_the_dac();
    a_new_play_during_the_settle_is_held_back();
    no_listed_output_fails_the_check();
    leaving_usb_plays_dsd_as_pcm();
    bit_perfect_to_system_clears_once();
    a_stored_usb_output_not_offered_starts_on_android_with_the_choice_kept();
    an_update_equal_to_the_reported_output_keeps_the_stored_choice();
    an_offer_turned_off_while_playing_usb_leaves_through_the_settle();
    an_offer_turned_on_routes_the_kept_usb_again();
    a_stored_bit_perfect_not_offered_asks_no_route();
    updates_sent_across_an_offer_change_keep_the_stored_choice();
    a_hold_refused_as_not_offered_during_the_leave_resumes_on_android();
    an_offer_turned_on_without_permission_keeps_usb_and_pauses_once();
    an_offer_turned_off_then_on_inside_the_settle_resumes_on_the_dac();
    an_offer_turned_off_while_paused_on_a_held_dac_releases_it_and_resumes_nothing();
    an_offer_change_that_keeps_the_route_reroutes_nothing();
    an_offer_turned_off_while_playing_bit_perfect_clears_once();
    a_hold_refused_as_not_offered_on_usb_pauses_with_its_word();
    an_offer_post_held_in_a_pass_is_not_taken_until_the_pass_runs();
    a_start_that_routes_the_stored_usb_keeps_it_against_an_old_report();
    a_dac_handed_back_at_start_plays_nothing_until_android_adds_an_output();
    a_second_open_failure_after_the_pause_raises_nothing();
    a_second_refusal_after_the_pause_raises_nothing();
    three_refused_usb_tracks_stop_the_run();
    a_late_timeout_after_a_refusal_leaves_no_record();
    an_edit_after_a_skip_arms_nothing();
    a_switch_to_usb_raises_a_refused_song_again();
    an_old_ask_that_fails_after_a_resume_raises_nothing();
    an_empty_entry_then_a_failing_open_raises();
    a_track_after_an_empty_entry_is_shown();
    a_track_after_a_zero_sample_flac_is_shown();
    a_track_after_an_empty_info_mp3_is_shown();
    a_track_after_a_failed_first_open_is_shown();
    the_run_after_an_empty_entry_is_shown_and_driven();
    a_failed_first_usb_open_shows_the_next();
    a_decode_failure_first_is_shown_as_before();
    failed_tracks_count_in_runs_with_the_last_title();
    a_next_while_expecting_shows_the_slot_it_lands_on();
    an_empty_track_on_repeat_one_stops();
    two_empty_tracks_on_repeat_all_stop();
    failing_opens_on_repeat_all_stop_after_one_pass();
    a_resume_after_a_stop_plays_and_stops_again();
    the_queue_end_reads_the_last_row_at_its_start();
    a_prev_after_the_queue_end_with_no_row_before_reads_its_start();
    a_prev_after_the_queue_end_plays_the_row_before();
    an_add_at_the_queue_end_starts_a_new_queue_paused_at_its_first_row();
    a_good_track_among_empty_ones_keeps_playing();
    a_failing_track_beside_a_good_one_keeps_playing();
    an_empty_and_a_broken_track_raise_one_failed_then_stop();
    a_paused_spin_stops_with_no_event();
    repeat_off_ends_as_before();
    a_refused_usb_track_on_repeat_one_stops();
    the_stopped_player_resumes_where_the_user_left_it();
    play_at_plays_the_slot_and_keeps_the_queue();
    play_at_with_an_old_revision_is_stale();
    play_at_out_of_range_changes_nothing();
    play_at_after_a_spin_stop_plays_the_slot();
    play_at_before_the_library_is_ready_plays_the_restored_queue();
    play_next_at_moves_the_row_after_the_current_slot();
    play_next_at_with_an_old_revision_is_stale();
    a_shuffled_play_listing_sets_the_queue_shuffled();
    a_stream_open_failure_pauses_with_output_lost();
    a_refused_row_on_repeat_one_in_a_long_queue_raises_one_failed();
    a_junk_row_on_repeat_one_in_a_long_queue_raises_one_failed();
    an_empty_row_on_repeat_one_in_a_long_queue_stops_after_its_passes();
    kept_retries_raise_nothing_and_leave_no_wrong_word();
    a_next_during_the_leave_settle_keeps_the_held_back_answer();
    a_dead_unit_writes_sound_once();
    a_dead_unit_with_no_dop_change_pauses();
    a_parked_session_keeps_the_yielded_paths();
    a_parked_event_behind_a_next_parks_nothing();
    a_decode_failure_behind_a_next_raises_nothing();
    an_add_after_a_seek_starts_at_the_seek_target();
    a_junk_saf_row_on_repeat_one_parks();
    a_start_with_an_unmounted_root_keeps_its_tracks();
    an_unmounted_root_keeps_its_tracks_through_a_rescan();
    a_returned_root_reads_its_changes();
    a_ghost_path_calls_no_provider();
    a_revoked_root_keeps_its_tracks();
    a_timed_out_root_reads_not_read();
    a_timed_out_root_counts_in_the_scan_state();
    a_removed_tree_document_drops_its_root();
    a_root_out_at_the_version_bump_drops_once();
    a_version_8_index_keeps_its_ids_through_the_reparse();
    a_version_9_index_is_reused_at_version_10();
    pin_cases_follow_the_not_read_rule();
    a_rescan_answers_its_scan_number();
    a_failed_scan_reads_not_good_with_its_done();
    a_rebuild_reads_every_file_again_and_keeps_ids();
    a_rebuild_during_a_running_scan_asks_one_after_it();
    a_second_rebuild_takes_the_running_ones_number();
    a_rebuild_while_loading_passes();
    a_rebuild_with_a_root_out_is_refused_and_asks_none();
    a_rebuild_reads_the_roots_fresh();
    an_eject_during_a_rebuild_publishes_nothing();
    a_root_going_out_during_a_rebuild_publishes_nothing();
    a_failed_read_during_a_rebuild_publishes_nothing();
    a_stopped_rebuild_with_nothing_folded_asks_no_further_walk();
    a_stopped_rebuild_is_followed_by_one_plain_rescan();
    a_stop_of_two_rebuilds_asked_during_a_walk_asks_no_further_walk();
    a_card_out_answer_after_the_poll_is_polled();
    a_latch_after_a_good_strict_walk_lets_the_next_scan_publish();
    a_second_rebuild_after_a_latch_publishes();
    a_second_rebuild_during_a_latched_walk_keeps_the_latch();
    a_walk_starting_after_the_tickets_answer_is_plain();
    a_walk_running_at_the_rebuild_ask_is_not_strict();
    a_walk_counted_before_the_ask_and_listed_after_it_is_strict();
    a_plain_scan_after_a_rebuild_ghosts_again();
    a_held_list_entry_binds_no_decoy();
    a_short_row_on_repeat_one_keeps_the_outbox_bounded();
    an_eq_call_changes_the_eq_state_item_and_the_applied_curve();
    an_eq_rename_answers_through_the_core();
    a_restart_through_core_restores_on_key_custom_and_presets();
    a_restart_through_core_restores_both_stages();
    an_import_with_a_fit_replies_when_the_fit_lands();
    a_scan_landing_resends_the_eq_levels();
    the_core_writes_the_eq_state_at_its_due();
    a_stop_during_a_fit_answers_the_import_failed_with_its_name();
    an_eq_call_answers_while_the_library_loads();
    play_prefs_survive_a_restart();
    a_damaged_play_store_reads_off_and_position();
    set_play_refuses_a_bad_ordinal();
    set_play_refuses_a_list_of_another_tag();
    set_play_refuses_playlist_with_no_list();
    an_older_reader_takes_a_newer_play_store();
    the_restored_origin_is_row_zeros();
    the_stamp_moves_while_playing_only_with_no_id();
    a_new_boot_id_applies_the_mode();
    the_same_boot_id_restores_the_position();
    a_clock_gone_back_is_a_new_boot_with_no_id();
    no_id_and_a_later_clock_restores_the_position();
    an_unreadable_start_then_a_readable_one_is_the_same_boot();
    a_soft_restart_keeps_the_boot();
    resume_track_starts_the_row_at_zero();
    a_death_after_a_track_start_keeps_zero();
    resume_off_keeps_repeat_and_shuffle_only();
    resume_off_then_a_death_in_the_boot_restores_nothing();
    repeat_survives_a_clear_and_a_restart();
    play_through_folders_appends_the_next_folder();
    play_through_albums_appends_the_next_album();
    play_through_library_appends_every_song_once();
    play_through_playlist_appends_the_list();
    play_through_favorites_appends_favorites();
    a_song_search_plays_its_hits_from_the_tapped_one();
    a_joined_search_plays_its_songs_part_from_an_index_in_that_part();
    a_folder_play_queues_its_tracks_depth_first_from_an_index_in_them();
    a_folder_add_queues_its_tracks_depth_first();
    a_folder_with_own_songs_plays_its_subfolder_tracks_first_and_its_own_songs_last();
    a_pins_play_counts_its_index_in_its_songs();
    play_through_waits_for_the_last_slot();
    play_through_needs_repeat_off();
    play_through_needs_playing();
    play_through_needs_the_library_ready();
    play_through_drops_an_ejected_root();
    play_through_once_per_tail();
    play_through_stops_after_the_list_itself();
    play_through_stops_after_a_library_block();
    a_gone_list_logs_and_stops();
    an_emptied_list_stops_for_the_tail();
    a_list_set_not_loaded_waits();
    an_unresolved_last_row_is_tried_again();
    the_first_appended_row_plays_gapless();
    appended_ids_come_back_from_queue_ids();
    a_mode_change_tries_the_tail_again();
    an_append_keeps_the_origin();
    an_engine_pause_during_a_leave_leaves_nothing_to_resume();
    a_delete_while_loading_answers_busy();
    a_stale_generation_answers_expired();
    a_delete_after_a_mount_before_its_scan_is_busy();
    a_delete_while_the_card_settles_is_busy_and_raises_no_floor();
    a_delete_after_an_eject_rescan_that_changed_nothing_runs();
    a_delete_during_an_eject_hold_is_no_card();
    a_missing_id_is_refused();
    an_unavailable_root_answers_no_card();
    a_read_only_root_answers_read_only();
    a_root_with_no_write_answers_no_write();
    a_cue_album_on_a_read_only_root_answers_read_only();
    a_moved_count_is_refused();
    a_cue_track_is_refused_and_nothing_goes();
    a_song_delete_removes_its_file_and_keeps_its_lrc_and_folder();
    an_album_delete_keeps_its_folder_and_leftovers();
    a_gone_file_counts_as_deleted();
    some_kept_unlinks_answer_partly_with_the_kept_count();
    every_kept_unlink_answers_refused();
    a_deleted_song_leaves_the_queue_and_the_next_plays_from_zero();
    a_paused_queue_stays_paused();
    deleting_every_queued_song_stops();
    the_queue_drops_before_the_batch();
    a_failed_delete_still_dropped_its_rows();
    a_delete_asks_its_rescan_at_the_batch_end();
    a_failed_song_delete_rescans_nothing();
    each_delete_batch_asks_its_own_rescan();
    a_slow_delete_holds_the_rescan_until_it_returns();
    a_play_of_a_deleting_song_keeps_the_queue();
    a_play_with_a_deleting_row_starts_on_the_next_kept_row();
    an_enqueue_of_deleting_rows_adds_nothing();
    a_refused_batch_plays_its_rows();
    a_file_back_after_its_delete_plays();
    a_second_delete_of_a_deleting_song_answers_running();
    a_held_song_and_its_album_read_deleting();
    a_deleting_read_past_the_view_lease_is_expired();
    a_refused_batch_reads_not_deleting_at_its_end();
    a_pinned_album_leaves_quickplay_at_the_rescan();
    favorites_and_lists_hide_a_deleted_song();
    a_command_during_a_slow_batch_answers_first();
    the_reply_wakes_an_idle_core();
    a_stop_during_a_batch_answers_the_owed_delete();
    an_eject_during_a_batch_keeps_the_rest();
    a_root_removed_during_its_batch_keeps_the_rest();
    if (!failed)
        printf("core: ok\n");
    return failed;
}
