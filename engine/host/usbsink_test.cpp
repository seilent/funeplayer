#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <fcntl.h>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <thread>
#include <unistd.h>
#include <vector>

#include "sim_dac.h"
#include "sinkgain.h"
#include "usb/uac_ctl.h"
#include "usb/usb_dac.h"
#include "usb/usb_sink.h"

namespace {

int failed = 0;

void fail(const std::string& what)
{
    printf("usbsink: FAIL %s\n", what.c_str());
    failed = 1;
}

void expect(bool ok, const std::string& what)
{
    if (!ok)
        fail(what);
}

int64_t now_ms()
{
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

bool wait_until(const std::function<bool()>& p, int64_t ms)
{
    int64_t until = now_ms() + ms;
    while (!p()) {
        if (now_ms() >= until)
            return false;
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    return true;
}

int32_t sample(uint32_t i, uint32_t c)
{
    return int32_t((uint64_t(i) * 7919 + c * 104729) % (1u << 23)) - (1 << 22) + 1;
}

fa::PcmFormat format(uint32_t rate, bool dop = false)
{
    fa::PcmFormat f;
    f.rate = rate;
    f.channels = 2;
    f.bytes = 4;
    f.bits = 24;
    f.pad = dop ? fa::kDopFlag : 0;
    return f;
}

class Lane {
public:
    Lane()
    {
        th_ = std::thread([this]() {
            std::unique_lock<std::mutex> l(mu_);
            while (!quit_) {
                if (jobs_.empty()) {
                    cv_.wait(l);
                    continue;
                }
                std::function<void()> j = std::move(jobs_.front());
                jobs_.pop_front();
                l.unlock();
                j();
                l.lock();
            }
        });
    }
    ~Lane()
    {
        {
            std::lock_guard<std::mutex> l(mu_);
            quit_ = true;
        }
        cv_.notify_all();
        th_.join();
    }
    void post(std::function<void()> j)
    {
        {
            std::lock_guard<std::mutex> l(mu_);
            jobs_.push_back(std::move(j));
        }
        cv_.notify_all();
    }

private:
    std::mutex mu_;
    std::condition_variable cv_;
    std::deque<std::function<void()>> jobs_;
    bool quit_ = false;
    std::thread th_;
};

class Host : public fp::DacHost {
public:
    std::vector<uint8_t> desc;
    std::string name = "/dev/bus/usb/001/002";
    std::atomic<int> holds{0}, releases{0}, closes{0}, leaks{0};
    int fd = -1;

    Host() { fd = ::open("/dev/null", O_RDONLY | O_CLOEXEC); }
    ~Host() override
    {
        if (fd >= 0)
            ::close(fd);
    }
    void probe(fp::DacProbe& out) override
    {
        out.name = name;
        out.dac = fp::Dac{1, 2, "S"};
        out.desc = desc;
    }
    void hold(fp::DacGrant& out, const std::vector<std::string>&) override
    {
        holds++;
        out.name = name;
        out.dac = fp::Dac{1, 2, "S"};
        out.fd = fd;
        out.desc = desc;
        out.ifaces = {0, 1};
    }
    int32_t release(const std::string&) override
    {
        releases++;
        return -1;
    }
    void closed(const std::string&) override { closes++; }
    void leaked(const std::string&) override { leaks++; }
    std::string reattach() override { return {}; }
};

struct Rig {
    std::shared_ptr<fp::SimBus> bus = std::make_shared<fp::SimBus>();
    Host host;
    std::mutex nmu;
    std::vector<fp::DacNote> notes;
    std::unique_ptr<Lane> lane = std::make_unique<Lane>();
    std::unique_ptr<fp::DacSlot> slot;
    std::unique_ptr<fp::UsbSink> sink;

    explicit Rig(std::vector<uint8_t> desc, bool uac2 = true)
    {
        bus->virtual_time = true;
        bus->uac2 = uac2;
        if (!uac2) {
            bus->speed = fp::UsbSpeed::Full;
            bus->service_hz = 1000;
        }
        host.desc = std::move(desc);
        fp::UsbConfig c;
        c.host = &host;
        c.wrap = [this](int fd) {
            std::shared_ptr<fp::SimBus> b = bus;
            {
                std::lock_guard<std::mutex> l(b->mu);
                b->fd = fd;
                b->closed = false;
            }
            return std::unique_ptr<fp::UsbIo>(new fp::SimUsb(b));
        };
        slot = std::make_unique<fp::DacSlot>(
            c, [this](std::function<void()> j) { lane->post(std::move(j)); },
            [this](fp::DacNote n) {
                std::lock_guard<std::mutex> l(nmu);
                notes.push_back(n);
            },
            []() { return now_ms(); });
        sink = std::make_unique<fp::UsbSink>(*slot);
    }
    ~Rig()
    {
        lane.reset();
        slot->shutdown();
        sink.reset();
        slot->free_leaks();
        slot.reset();
    }
    bool held()
    {
        uint64_t id = slot->hold();
        if (!id)
            return true;
        uint64_t gen = 0;
        bool landed = wait_until(
            [&]() {
                std::lock_guard<std::mutex> l(nmu);
                for (const fp::DacNote& n : notes)
                    if (n.kind == fp::DacNote::Held) {
                        gen = n.gen;
                        return true;
                    }
                int64_t at = -1;
                std::string why;
                return slot->poll(id, at, why) == fp::DacSlot::Wait::Failed;
            },
            3000);
        if (!landed)
            return false;
        {
            std::lock_guard<std::mutex> l(nmu);
            notes.clear();
        }
        slot->ready(gen);
        return slot->held_ready();
    }
    std::vector<std::string> log() { return bus->calls_seen(); }
    size_t seen(const std::string& what)
    {
        std::vector<std::string> l = log();
        return size_t(std::count(l.begin(), l.end(), what));
    }
    long find(const std::string& what)
    {
        std::vector<std::string> l = log();
        auto it = std::find(l.begin(), l.end(), what);
        return it == l.end() ? -1 : long(it - l.begin());
    }
    std::vector<uint8_t> wire()
    {
        std::lock_guard<std::mutex> l(bus->mu);
        return bus->wire;
    }
    void advance(int64_t ms)
    {
        for (int64_t i = 0; i < ms; i++)
            bus->advance(1000000);
    }
};

struct Writer {
    std::thread th;
    std::atomic<bool> done{false};
    std::atomic<int> result{0};
    std::atomic<uint32_t> taken{0};

    void run(fp::UsbSink& sink, uint32_t from, uint32_t frames, bool dop = false)
    {
        th = std::thread([this, &sink, from, frames, dop]() {
            std::vector<int32_t> buf;
            uint32_t at = from;
            taken = 0;
            uint32_t end = from + frames;
            while (at < end) {
                uint32_t n = std::min<uint32_t>(1024, end - at);
                buf.resize(size_t(n) * 2);
                for (uint32_t i = 0; i < n; i++)
                    for (uint32_t c = 0; c < 2; c++) {
                        int32_t v = sample(at + i, c);
                        buf[i * 2 + c] = dop ? int32_t(uint32_t(v) & 0xffff) | 0x050000 : v;
                    }
                int r = sink.write(buf.data(), n);
                if (r < 0) {
                    result = r;
                    break;
                }
                at += uint32_t(r);
                taken += uint32_t(r);
            }
            done = true;
        });
    }
    void join()
    {
        if (th.joinable())
            th.join();
    }
};

void ahead(Writer& w, int64_t t, uint32_t rate)
{
    uint64_t need = uint64_t(t + 3) * rate / 1000;
    wait_until([&]() { return w.done.load() || w.taken.load() >= need; }, 2000);
}

void play(Rig& r, Writer& w, int64_t max_ms, uint32_t rate = 0)
{
    int64_t t = 0;
    while (!w.done && t < max_ms) {
        if (rate)
            ahead(w, t, rate);
        r.advance(1);
        t++;
    }
    r.advance(250);
}

void during(Rig& r, const std::function<void()>& f, const std::function<bool()>& ready = nullptr)
{
    std::atomic<bool> done{false};
    std::thread t([&]() {
        f();
        done = true;
    });
    if (ready)
        expect(wait_until([&]() { return done.load() || ready(); }, 2000),
               "the thread under test reached its ready state before the clock moved");
    while (!done)
        r.advance(1);
    t.join();
}

struct OrderTap : fp::Tap {
    std::mutex mu;
    std::vector<const uint8_t*> cuts;
    std::vector<size_t> sizes;
    void add(const void* data, size_t n) override
    {
        std::lock_guard<std::mutex> l(mu);
        cuts.push_back(static_cast<const uint8_t*>(data));
        sizes.push_back(n);
    }
    size_t count()
    {
        std::lock_guard<std::mutex> l(mu);
        return cuts.size();
    }
    size_t size_at(size_t i)
    {
        std::lock_guard<std::mutex> l(mu);
        return i < sizes.size() ? sizes[i] : 0;
    }
    const uint8_t* cut_at(size_t i)
    {
        std::lock_guard<std::mutex> l(mu);
        return i < cuts.size() ? cuts[i] : nullptr;
    }
};

void expect_cut_order(Rig& r, OrderTap& tap, const std::string& what, const std::vector<size_t>& skip = {})
{
    std::vector<const uint8_t*> cuts, order;
    {
        std::lock_guard<std::mutex> l(tap.mu);
        for (size_t i = 0; i < tap.cuts.size(); i++)
            if (std::find(skip.begin(), skip.end(), i) == skip.end())
                cuts.push_back(tap.cuts[i]);
    }
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        order = r.bus->out_order;
    }
    size_t at = 0;
    while (at < cuts.size() && at < order.size() && cuts[at] == order[at])
        at++;
    expect(cuts == order && cuts.size() > 20, what + ", cut " + std::to_string(cuts.size()) + ", submitted " +
                                                  std::to_string(order.size()) + ", first difference at " +
                                                  std::to_string(at));
}

int32_t wire_at(const std::vector<uint8_t>& w, size_t frame, uint32_t c)
{
    int32_t v;
    memcpy(&v, w.data() + (frame * 2 + c) * 4, 4);
    return v;
}

size_t marker_breaks(const std::vector<uint8_t>& wire, size_t& marked)
{
    size_t frames = wire.size() / 8;
    size_t bad = 0;
    uint8_t last = 0;
    marked = 0;
    for (size_t f = 0; f < frames; f++) {
        int32_t v = wire_at(wire, f, 0);
        uint8_t m = uint8_t(uint32_t(v) >> 24);
        if (m != 0x05 && m != 0xfa)
            continue;
        if (marked && m == last)
            bad++;
        last = m;
        marked++;
    }
    return bad;
}

size_t outs_flying(Rig& r)
{
    std::lock_guard<std::mutex> l(r.bus->mu);
    return size_t(std::count_if(r.bus->iso.begin(), r.bus->iso.end(),
                                [](const fp::UsbXfer* x) { return !(x->endpoint & 0x80); }));
}

bool outs_settle(Rig& r)
{
    for (int i = 0; i < 500; i++) {
        if (!outs_flying(r))
            return true;
        r.advance(1);
    }
    return !outs_flying(r);
}

size_t out_submitted(Rig& r)
{
    std::lock_guard<std::mutex> l(r.bus->mu);
    return r.bus->out_order.size();
}

long data_start(const std::vector<uint8_t>& w, uint32_t probe)
{
    size_t frames = w.size() / 8;
    int32_t a = int32_t(uint32_t(sample(probe, 0)) << 8), b = int32_t(uint32_t(sample(probe, 1)) << 8);
    for (size_t f = 0; f < frames; f++)
        if (wire_at(w, f, 0) == a && wire_at(w, f, 1) == b)
            return long(f) - long(probe);
    return -1;
}

void rates_play_at_unity()
{
    for (uint32_t rate : {44100u, 48000u, 96000u, 192000u}) {
        Rig r(fp::sim_uac2_desc(false));
        std::string n = std::to_string(rate);
        expect(r.held(), n + " held");
        r.sink->set_level(255);
        fa::SinkInfo info;
        bool up = r.sink->open(format(rate), info);
        expect(up, n + " opens, " + r.sink->error());
        if (!up)
            continue;
        long a0 = r.find("alt 1 0"), sf = r.find("set freq " + n), gf = r.find("get freq"), gv = r.find("get valid"),
             a1 = r.find("alt 1 1"), out = r.find("first out");
        expect(a0 >= 0 && a0 < sf && sf < gf && gf < gv && gv < a1 && a1 < out,
               n + " alt 0, the clock set and read back, valid, alt 1, then the first out packet");
        uint32_t frames = rate == 48000 ? rate * 10 : rate;
        Writer w;
        w.run(*r.sink, 0, frames);
        play(r, w, int64_t(frames) * 1000 / rate + 1000, rate);
        w.join();
        expect(w.result == 0, n + " every write taken");
        during(r, [&]() { r.sink->close(); });
        expect(r.seen("alt 1 0") == 2, n + " alt 0 at close");
        std::vector<uint8_t> wire = r.wire();
        uint32_t ramp = rate * 30 / 1000;
        long s = data_start(wire, ramp + 10);
        expect(s >= 0, n + " the data reach the wire");
        if (s < 0)
            continue;
        size_t bad = 0;
        uint32_t checked = 0;
        for (uint32_t i = ramp; i < frames && size_t(s) + i < wire.size() / 8; i++, checked++)
            for (uint32_t c = 0; c < 2; c++)
                if (wire_at(wire, size_t(s) + i, c) != int32_t(uint32_t(sample(i, c)) << 8))
                    bad++;
        expect(bad == 0 && checked + ramp + 1500 >= frames,
               n + " every frame at unity outside the ramp equals its input, bad " + std::to_string(bad) + " of " +
                   std::to_string(checked));
        expect(r.bus->biggest <= 1024, n + " no packet over the endpoint");
    }
}

void unit_before_alt_and_split()
{
    {
        Rig r(fp::sim_uac2_desc(true));
        expect(r.held(), "unit held");
        r.sink->set_level(fp::kNewDacLevel);
        fa::SinkInfo info;
        expect(r.sink->open(format(48000), info), "unit opens");
        long set = r.find("set vol -7680 0"), a1 = r.find("alt 1 1"), get = -1, out = r.find("first out");
        std::vector<std::string> l = r.log();
        for (size_t i = size_t(std::max<long>(a1, 0)); i < l.size(); i++)
            if (l[i] == "get vol 0") {
                get = long(i);
                break;
            }
        expect(set >= 0 && set < a1, "a new DAC's unit at -30 dB before alt 1");
        expect(a1 < get && get < out, "the unit read back after alt 1 before the first out packet");
        r.advance(400);
        bool above = false;
        for (const std::string& s : r.log())
            if (s.rfind("set vol ", 0) == 0 && std::stoi(s.substr(8)) > -7680)
                above = true;
        expect(!above, "no later SET_CUR above the level");
        expect(!r.sink->unit_dead(), "the unit is live");
        r.sink->close();
    }
    {
        Rig r(fp::sim_uac2_desc(true));
        r.bus->vol_min = -5120;
        expect(r.held(), "floor held");
        r.sink->set_level(fp::kNewDacLevel);
        fa::SinkInfo info;
        expect(r.sink->open(format(48000), info), "floor opens");
        expect(r.seen("set vol -5120 0") == 1, "the unit at its -20 dB floor");
        Writer w;
        w.run(*r.sink, 0, 48000);
        play(r, w, 2000, 48000);
        w.join();
        r.sink->close();
        std::vector<uint8_t> wire = r.wire();
        int64_t g = fp::gain_q29(235);
        size_t frames = wire.size() / 8;
        size_t hit = 0;
        for (size_t f = 0; f + 1 < frames && !hit; f++) {
            int32_t want = int32_t(((int64_t(sample(4000, 0)) * g + (int64_t(1) << 28)) >> 29));
            if (wire_at(wire, f, 0) == int32_t(uint32_t(want) << 8))
                hit = f + 1;
        }
        expect(hit, "the app gain makes up -10 dB under the floor");
    }
    {
        Rig r(fp::sim_uac2_desc(true));
        r.bus->stall_unit_get = true;
        expect(r.held(), "stall held");
        r.sink->set_level(fp::kNewDacLevel);
        fa::SinkInfo info;
        expect(r.sink->open(format(48000), info), "a unit GET_CUR stall still opens");
        expect(r.sink->unit_dead(), "a unit GET_CUR stall marks the unit dead");
        Writer w;
        w.run(*r.sink, 0, 24000);
        play(r, w, 1500, 48000);
        w.join();
        r.sink->close();
        std::vector<uint8_t> wire = r.wire();
        int64_t g = fp::gain_q29(fp::kNewDacLevel);
        int32_t want = int32_t(((int64_t(sample(6000, 0)) * g + (int64_t(1) << 28)) >> 29));
        bool hit = false;
        for (size_t f = 0; f < wire.size() / 8 && !hit; f++)
            hit = wire_at(wire, f, 0) == int32_t(uint32_t(want) << 8);
        expect(hit, "the app gain takes the level on a dead unit");
    }
}

void glide_sends_each_value_once()
{
    Rig r(fp::sim_uac2_desc(true));
    expect(r.held(), "glide held");
    r.sink->set_level(195);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "glide opens");
    size_t from = r.log().size();
    r.sink->set_level(205);
    r.advance(400);
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    std::vector<std::string> l = r.log();
    std::vector<int> sent;
    for (size_t i = from; i < l.size(); i++)
        if (l[i].rfind("set vol ", 0) == 0)
            sent.push_back(std::stoi(l[i].substr(8)));
    bool repeated = false;
    for (size_t i = 1; i < sent.size(); i++)
        repeated = repeated || sent[i] == sent[i - 1];
    expect(!sent.empty() && sent.back() == -6400 && !repeated,
           "the glide sends one SET_CUR per changed value, ending at -6400, " + std::to_string(sent.size()) + " sent");
    r.sink->close();
}

void refined_rates()
{
    {
        Rig r(fp::sim_uac2_desc(false, 1024, false));
        r.bus->rates = {44100, 48000, 88200, 96000, 176400, 192000, 352800};
        r.bus->refuse_rate = 352800;
        expect(r.held(), "refine held");
        fa::SinkInfo info;
        bool up = r.sink->open(format(352800), info);
        expect(up && r.sink->out_rate() == 176400 && r.sink->resampled(),
               "a readback refusing 352800 tries 176400 with the stage");
        if (up)
            r.sink->close();
    }
    {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->refuse_rate = 48000;
        expect(r.held(), "feedback refine held");
        fa::SinkInfo info;
        expect(r.sink->open(format(48000), info) && r.sink->out_rate() == 96000 && r.sink->resampled(),
               "a nonzero readback of another rate drops it even with explicit feedback");
        during(r, [&]() { r.sink->close(); });
    }
    for (double ratio : {1.002, 1.02}) {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->zero_readback = true;
        r.bus->ratio = ratio;
        bool near = ratio < 1.01;
        expect(r.held(), "zero readback held");
        fa::SinkInfo info;
        expect(r.sink->open(format(48000), info) && r.sink->out_rate() == 48000,
               "explicit feedback opens when the readback is zero");
        r.advance(200);
        expect(r.sink->stalled() != near, near ? "a locked feedback within 1% keeps the stream"
                                               : "a locked feedback 2% off loses the stream as rate refined away");
        during(r, [&]() { r.sink->close(); });
    }
}

void control_errors()
{
    {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->unplug_at_freq = true;
        expect(r.held(), "unplug held");
        fa::SinkInfo info;
        expect(!r.sink->open(format(48000), info) && !strcmp(r.sink->error(), fp::kNoDac),
               "an unplug during SET_CUR is no dac");
    }
    {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->stall_clock = true;
        expect(r.held(), "clock stall held");
        fa::SinkInfo info;
        expect(!r.sink->open(format(48000), info) && !strcmp(r.sink->error(), fp::kDacError),
               "a STALL on the clock GET_CUR is dac error");
    }
    Rig r(fp::sim_uac2_desc(false));
    r.bus->never_valid = true;
    expect(r.held(), "invalid held");
    fa::SinkInfo info;
    expect(!r.sink->open(format(48000), info) && !strcmp(r.sink->error(), fp::kDacError),
           "CLOCK_VALID never true is dac error");
    fp::DacSlot::Use u = r.slot->enter();
    expect(u.ok(), "the hold survives a failed open");
    r.slot->leave(u);
}

void no_device_mid_transfer_is_lost()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "nodev held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "nodev opens");
    Writer w;
    w.run(*r.sink, 0, 48000 * 4);
    r.advance(100);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->unplug_at = r.bus->now;
    }
    r.advance(9);
    expect(r.sink->stalled() && !strcmp(r.sink->error(), fp::kNoDac), "lost within one transfer period");
    r.advance(30);
    w.join();
    expect(w.result == -1, "a write after the loss returns -1");
    r.sink->close();
}

void loss_sequence_makes_no_call_after_the_teardown()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "loss held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "loss opens");
    Writer w;
    w.run(*r.sink, 0, 48000 * 4);
    r.advance(20);
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    r.slot->gone(r.host.name);
    expect(wait_until([&]() { return r.slot->state() == fp::DacState::None; }, 3000), "the teardown ends at none");
    w.join();
    expect(w.result == -1, "a write after the loss returns -1");
    uint64_t calls;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        calls = r.bus->calls;
    }
    uint32_t delay = 0;
    timespec ts{};
    r.sink->position(delay, ts);
    r.sink->close();
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        expect(r.bus->calls == calls && r.bus->closed, "no UsbIo call after the teardown, the context closed");
    }
    expect(r.host.closes == 1 && r.host.releases == 0, "a gone teardown upcalls closed once");
}

void late_packets_count_xruns()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "late held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "late opens");
    Writer w;
    w.run(*r.sink, 0, 48000 * 2);
    r.advance(200);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->late_from = r.bus->now;
        r.bus->late_until = r.bus->now + 100000000;
    }
    play(r, w, 3000, 48000);
    w.join();
    expect(r.sink->xruns() > 0 && !r.sink->stalled() && w.result == 0, "a 100 ms stall counts xruns, no loss");
    r.sink->close();
}

void a_failed_submit_retries_at_the_next_interval()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "retry held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "retry opens");
    Writer w;
    w.run(*r.sink, 0, 48000);
    r.advance(50);
    uint64_t before;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->fail_submits = 1;
        before = r.bus->out_submits;
    }
    play(r, w, 2000, 48000);
    w.join();
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        expect(r.bus->submit_fails == 1 && r.bus->out_submits > before + 10, "one failed submit, then the stream runs");
    }
    expect(!r.sink->stalled() && w.result == 0, "a failed submit is no loss");
    r.sink->close();
}

void pause_replays_the_fade_window()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "pause held");
    r.sink->set_level(255);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "pause opens");
    Writer w;
    uint32_t total = 4000;
    w.run(*r.sink, 0, total);
    w.join();
    r.advance(40);
    uint32_t delay = 0;
    timespec ts{};
    r.sink->position(delay, ts);
    during(r, [&]() { r.sink->close(); }, [&]() { return r.sink->holding(); });
    std::vector<uint8_t> wire = r.wire();
    long s = data_start(wire, 1500);
    uint32_t replay = total - delay;
    size_t frames = wire.size() / 8;
    auto played = [&](uint32_t k) {
        return wire_at(wire, size_t(s) + k, 0) == int32_t(uint32_t(sample(k, 0)) << 8) &&
               wire_at(wire, size_t(s) + k, 1) == int32_t(uint32_t(sample(k, 1)) << 8);
    };
    uint32_t ramp = 48000 * 30 / 1000;
    uint32_t sent = ramp;
    while (s >= 0 && sent < total && size_t(s) + sent < frames && played(sent))
        sent++;
    expect(s >= 0 && replay > ramp && sent >= replay && sent < total && size_t(s) + sent + 2 < frames,
           "the fade window reaches the wire after every frame the position read counted as played");
    if (s < 0 || sent == 0 || size_t(s) + sent >= frames)
        return;
    int32_t first = wire_at(wire, size_t(s) + sent, 0);
    int32_t whole = int32_t(uint32_t(sample(sent, 0)) << 8);
    expect(first != 0 && std::abs(int64_t(first) - int64_t(whole) * 1439 / 1440) <= 256,
           "the last submitted frame whole, then the replay starts at the first frame of the fade window");
}

void drain_ends_unramped()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "drain held");
    r.sink->set_level(255);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "drain opens");
    Writer w;
    uint32_t total = 12000;
    w.run(*r.sink, 0, total);
    std::atomic<bool> drained{false};
    std::thread d([&]() {
        w.join();
        r.sink->drain();
        drained = true;
    });
    for (int i = 0; i < 2000 && !drained; i++) {
        ahead(w, i, 48000);
        r.advance(1);
    }
    d.join();
    std::vector<uint8_t> wire = r.wire();
    long s = data_start(wire, 3000);
    expect(s >= 0 && wire_at(wire, size_t(s) + total - 1, 1) == int32_t(uint32_t(sample(total - 1, 1)) << 8),
           "the last frame reaches the wire unramped");
    std::vector<std::string> l = r.log();
    expect(!l.empty() && l.back() == "alt 1 0", "then alt 0");
    r.sink->close();
}

void dop_markers_hold()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "dop held");
    fa::SinkInfo info;
    expect(r.sink->open(format(176400, true), info), "dop opens at 176400");
    Writer w;
    w.run(*r.sink, 0, 17640, true);
    play(r, w, 1000);
    w.join();
    during(r, [&]() { r.sink->flush(); });
    r.advance(20);
    during(r, [&]() { r.sink->close(); });
    std::vector<uint8_t> wire = r.wire();
    size_t frames = wire.size() / 8;
    size_t marked = 0;
    size_t bad = marker_breaks(wire, marked);
    expect(marked > 17640 && bad == 0, "every DoP frame alternates its marker, idle and flush included, bad " +
                                           std::to_string(bad));
    bool payload = false;
    for (size_t f = 0; f + 1 < frames && !payload; f++)
        payload = (uint32_t(wire_at(wire, f, 0)) >> 8 & 0xffff) == (uint32_t(sample(500, 0)) & 0xffff) &&
                  (uint32_t(wire_at(wire, f + 1, 0)) >> 8 & 0xffff) == (uint32_t(sample(501, 0)) & 0xffff);
    expect(payload, "DoP payload bytes reach the wire unramped");
}

void submits_keep_the_cut_order()
{
    OrderTap tap;
    std::atomic<std::thread::id> armed{};
    std::atomic<bool> fired{false}, stalled{false}, completed{false};
    bool in = false;
    int outs = 0;
    uint64_t done = 0;
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "order held");
    r.sink->set_taps(nullptr, &tap);
    fa::SinkInfo info;
    expect(r.sink->open(format(176400, true), info), "order opens at 176400");
    Writer w;
    w.run(*r.sink, 0, 17640, true);
    play(r, w, 1000);
    w.join();
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->on_submit = [&](const fp::UsbXfer& x) {
            if (std::this_thread::get_id() != armed.load() || fired.load())
                return;
            if (x.endpoint & 0x80) {
                if (!in) {
                    std::lock_guard<std::mutex> g(r.bus->mu);
                    done = r.bus->out_done;
                }
                in = true;
                return;
            }
            if (!in || ++outs < 2)
                return;
            fired = true;
            uint64_t subs = 0;
            {
                std::lock_guard<std::mutex> g(r.bus->mu);
                subs = r.bus->out_submits;
            }
            completed = wait_until(
                [&]() {
                    std::lock_guard<std::mutex> g(r.bus->mu);
                    return r.bus->out_done > done;
                },
                2000);
            wait_until(
                [&]() {
                    std::lock_guard<std::mutex> g(r.bus->mu);
                    return r.bus->out_submits > subs;
                },
                300);
            stalled = true;
        };
    }
    during(r, [&]() {
        armed = std::this_thread::get_id();
        r.sink->flush();
    });
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->on_submit = nullptr;
    }
    r.advance(20);
    during(r, [&]() { r.sink->close(); });
    expect(stalled, "premise: the flush stalled after its second OUT submit");
    expect(completed, "premise: an OUT transfer completed while the flush stalled");
    expect_cut_order(r, tap, "every OUT transfer reaches the bus in the order it was cut");
}

void a_failed_submit_keeps_the_cut_order()
{
    OrderTap tap;
    const uint8_t* target = nullptr;
    uint64_t base = 0, went = 0, went_subs = 0;
    int refusals = 0;
    bool out = false;
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "refused held");
    r.sink->set_taps(nullptr, &tap);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "refused opens");
    Writer w;
    w.run(*r.sink, 0, 48000);
    r.advance(50);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = [&](const fp::UsbXfer& x) {
            if (!target) {
                target = x.buf.data();
                base = r.bus->out_done;
            }
            if (x.buf.data() != target || r.bus->out_done >= base + 2 || refusals >= 1000)
                return false;
            refusals++;
            return true;
        };
        r.bus->on_submit = [&](const fp::UsbXfer& x) {
            if (x.endpoint & 0x80)
                return;
            std::lock_guard<std::mutex> g(r.bus->mu);
            if (out || x.buf.data() != target)
                return;
            out = true;
            went = r.bus->out_done;
            went_subs = r.bus->out_submits;
        };
    }
    play(r, w, 2000, 48000);
    w.join();
    bool refused = false, waited = false, runs = false;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = nullptr;
        r.bus->on_submit = nullptr;
        refused = target && refusals > 0;
        waited = out && went >= base + 2;
        runs = out && r.bus->out_submits > went_subs + 10;
    }
    r.sink->close();
    expect(refused, "premise: the target was refused at its first submit");
    expect(waited, "premise: two OUT transfers completed before the target went out");
    expect_cut_order(r, tap, "after a refused submit every OUT transfer reaches the bus in the order it was cut");
    expect(runs, "the stream runs after the refusals");
}

void a_stale_completion_leaves_a_resubmitted_transfer_alone()
{
    const uint8_t* buf = nullptr;
    size_t from = 0;
    std::atomic<bool> stalled{false}, flushed{false}, late{false}, early{false}, held{false};
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "stale held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "stale opens");
    Writer w;
    w.run(*r.sink, 0, 9600);
    play(r, w, 200, 48000);
    w.join();
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->before_done = [&](const fp::UsbXfer& x) {
            if ((x.endpoint & 0x80) || x.err == fp::UsbErr::Cancelled || stalled.exchange(true))
                return;
            size_t at = 0;
            {
                std::lock_guard<std::mutex> g(r.bus->mu);
                buf = x.buf.data();
                at = r.bus->out_order.size();
            }
            early = !flushed.load();
            late = wait_until([&]() { return flushed.load(); }, 2000);
            std::lock_guard<std::mutex> g(r.bus->mu);
            for (size_t i = at; i < r.bus->out_order.size(); i++)
                held = held || r.bus->out_order[i] == buf;
        };
    }
    during(r, [&]() {
        {
            std::lock_guard<std::mutex> l(r.bus->mu);
            from = r.bus->out_order.size();
        }
        r.sink->flush();
        flushed = true;
    });
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->before_done = nullptr;
    }
    r.advance(20);
    bool again = false;
    uint64_t busy = 0;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        for (size_t i = from; i < r.bus->out_order.size() && buf; i++)
            again = again || r.bus->out_order[i] == buf;
        busy = r.bus->busy_submits;
    }
    expect(early, "premise: the completion stalled before the flush ended");
    expect(late, "premise: the stale completion arrived after the flush");
    expect(again, "premise: the flush resubmitted the stalled transfer");
    expect(held, "premise: the flush resubmitted the stalled transfer while its completion was held");
    expect(busy == 0, "no transfer is submitted while it is in flight, busy " + std::to_string(busy));
    r.sink->close();
}

void a_stale_feedback_leaves_a_resubmitted_transfer_alone()
{
    const uint8_t* buf = nullptr;
    size_t from = 0;
    std::vector<const uint8_t*> ins;
    std::atomic<bool> stalled{false}, flushed{false}, late{false}, early{false}, held{false};
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "usbdrop4b: held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "usbdrop4b: opens");
    Writer w;
    w.run(*r.sink, 0, 9600);
    play(r, w, 200, 48000);
    w.join();
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->on_submit = [&](const fp::UsbXfer& x) {
            if (!(x.endpoint & 0x80))
                return;
            std::lock_guard<std::mutex> g(r.bus->mu);
            ins.push_back(x.buf.data());
        };
        r.bus->before_done = [&](const fp::UsbXfer& x) {
            if (!(x.endpoint & 0x80) || x.err == fp::UsbErr::Cancelled || stalled.exchange(true))
                return;
            size_t at = 0;
            {
                std::lock_guard<std::mutex> g(r.bus->mu);
                buf = x.buf.data();
                at = ins.size();
            }
            early = !flushed.load();
            late = wait_until([&]() { return flushed.load(); }, 2000);
            std::lock_guard<std::mutex> g(r.bus->mu);
            for (size_t i = at; i < ins.size(); i++)
                held = held || ins[i] == buf;
        };
    }
    during(r, [&]() {
        {
            std::lock_guard<std::mutex> l(r.bus->mu);
            from = ins.size();
        }
        r.sink->flush();
        flushed = true;
    });
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->before_done = nullptr;
        r.bus->on_submit = nullptr;
    }
    r.advance(20);
    bool again = false;
    uint64_t busy = 0;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        for (size_t i = from; i < ins.size() && buf; i++)
            again = again || ins[i] == buf;
        busy = r.bus->busy_submits;
    }
    expect(early, "usbdrop4b: premise: the feedback completion stalled before the flush ended");
    expect(late, "usbdrop4b: premise: the stale feedback completion arrived after the flush");
    expect(again, "usbdrop4b: premise: the flush resubmitted the stalled feedback transfer");
    expect(held, "usbdrop4b: premise: the flush resubmitted the stalled feedback transfer while its completion was held");
    expect(busy == 0, "usbdrop4b: no transfer is submitted while it is in flight, busy " + std::to_string(busy));
    r.sink->close();
}

void pending_cut_cycles(bool fade)
{
    std::string t = fade ? "usbdrop1b: " : "usbdrop1a: ";
    OrderTap tap;
    bool off = false;
    const uint8_t* fade_buf = nullptr;
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), t + "held");
    r.sink->set_taps(nullptr, &tap);
    fa::SinkInfo info;
    expect(r.sink->open(format(176400, true), info), t + "opens at 176400");
    std::vector<size_t> dropped;
    bool shape = true, kept = true, odd_cut = false, odd_fade = false, fade_refused = true;
    int cycles = 0;
    for (; cycles < 32 && (cycles < 4 || !(fade ? odd_fade : odd_cut)); cycles++) {
        Writer w;
        w.run(*r.sink, 0, 8820, true);
        play(r, w, 1000);
        w.join();
        size_t t0 = tap.count(), o0 = out_submitted(r);
        {
            std::lock_guard<std::mutex> l(r.bus->mu);
            off = false;
            fade_buf = nullptr;
            r.bus->refuse = [&](const fp::UsbXfer& x) {
                if (off)
                    return false;
                if (!r.sink->holding())
                    return true;
                off = true;
                if (fade)
                    fade_buf = x.buf.data();
                return fade;
            };
        }
        bool settled = outs_settle(r);
        shape = shape && settled && tap.count() == t0 + 1 && out_submitted(r) == o0 && r.sink->transfers() == 3;
        dropped.push_back(t0);
        odd_cut = odd_cut || (tap.size_at(t0) / 8) % 2 == 1;
        during(r, [&]() { r.sink->flush(); }, [&]() { return r.sink->holding(); });
        {
            std::lock_guard<std::mutex> l(r.bus->mu);
            r.bus->refuse = nullptr;
        }
        if (fade) {
            bool hit = fade_buf && tap.cut_at(t0 + 1) == fade_buf;
            fade_refused = fade_refused && hit;
            dropped.push_back(t0 + 1);
            odd_fade = odd_fade || (hit && (tap.size_at(t0 + 1) / 8) % 2 == 1);
        }
        kept = kept && !r.sink->stalled();
    }
    Writer w;
    w.run(*r.sink, 0, 8820, true);
    play(r, w, 1000);
    w.join();
    during(r, [&]() { r.sink->close(); });
    expect(shape, t + "premise: each cycle left one cut pending and two transfers idle");
    expect(kept, t + "premise: the sink is not lost after the flush");
    if (fade) {
        expect(fade_refused, t + "premise: each cycle refused its first fade");
        expect(odd_fade, t + "premise: a cycle refused a fade with an odd frame total, " + std::to_string(cycles) +
                             " cycles");
    } else {
        expect(odd_cut, t + "premise: a cycle dropped an odd frame total, " + std::to_string(cycles) + " cycles");
        expect_cut_order(r, tap, t + "every OUT transfer but the dropped cuts reaches the bus in the order it was cut",
                         dropped);
    }
    std::vector<uint8_t> wire = r.wire();
    size_t marked = 0;
    size_t bad = marker_breaks(wire, marked);
    expect(marked > 17640 && bad == 0,
           t + "every DoP frame alternates its marker, idle and flush included, bad " + std::to_string(bad));
}

void a_flush_drops_a_pending_cut_and_keeps_the_dop_markers()
{
    pending_cut_cycles(false);
}

void a_refused_fade_keeps_the_dop_markers()
{
    pending_cut_cycles(true);
}

void a_pause_with_a_pending_cut_counts_only_frames_on_the_bus()
{
    OrderTap tap;
    bool off = false;
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "usbdrop1c: held");
    r.sink->set_level(255);
    r.sink->set_taps(nullptr, &tap);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "usbdrop1c: opens");
    Writer w;
    uint32_t total = 9600;
    w.run(*r.sink, 0, total);
    for (int64_t t = 0; t < 2000 && !w.done; t++) {
        ahead(w, t, 48000);
        r.advance(1);
    }
    w.join();
    size_t t0 = tap.count(), o0 = out_submitted(r);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = [&](const fp::UsbXfer&) {
            if (off)
                return false;
            if (!r.sink->holding())
                return true;
            off = true;
            return false;
        };
    }
    bool settled = outs_settle(r);
    expect(settled && tap.count() == t0 + 1 && out_submitted(r) == o0 && r.sink->transfers() == 3,
           "usbdrop1c: premise: one cut pending, two transfers idle");
    uint32_t delay = 0;
    timespec ts{};
    r.sink->position(delay, ts);
    std::vector<uint8_t> wire = r.wire();
    long s = data_start(wire, 3000);
    size_t frames = wire.size() / 8;
    uint32_t played = delay <= total ? total - delay : 0;
    bool last = s >= 0 && played && frames == size_t(s) + played &&
                wire_at(wire, frames - 1, 0) == int32_t(uint32_t(sample(played - 1, 0)) << 8) &&
                wire_at(wire, frames - 1, 1) == int32_t(uint32_t(sample(played - 1, 1)) << 8);
    expect(last, "usbdrop1c: handed less delay equals the frames on the wire, played " + std::to_string(played) +
                     ", on the wire " + std::to_string(s >= 0 ? long(frames) - s : -1));
    during(r, [&]() { r.sink->close(); }, [&]() { return r.sink->holding(); });
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = nullptr;
    }
    expect(!r.sink->stalled(), "usbdrop1c: premise: the sink is not lost after the close");
}

bool holds_frame(const fp::UsbXfer& x, uint32_t i)
{
    size_t bytes = 0;
    for (uint32_t n : x.lengths)
        bytes += n;
    int32_t a = int32_t(uint32_t(sample(i, 0)) << 8), b = int32_t(uint32_t(sample(i, 1)) << 8);
    for (size_t f = 0; (f + 1) * 8 <= bytes && (f + 1) * 8 <= x.buf.size(); f++)
        if (wire_at(x.buf, f, 0) == a && wire_at(x.buf, f, 1) == b)
            return true;
    return false;
}

void a_pending_cut_at_a_drain_sends_the_tail()
{
    const uint32_t total = 9600;
    std::atomic<bool> started{false}, drained{false};
    const uint8_t* target = nullptr;
    int after = 0;
    bool off = false, went = false, before_end = false;
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "usbdrop1d: held");
    r.sink->set_level(255);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "usbdrop1d: opens");
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = [&](const fp::UsbXfer& x) {
            if (off)
                return false;
            if (!target) {
                if (!holds_frame(x, total - 1))
                    return false;
                target = x.buf.data();
            }
            if (x.buf.data() != target)
                return false;
            if (started.load()) {
                if (after >= 20) {
                    off = true;
                    return false;
                }
                after++;
            }
            return true;
        };
        r.bus->on_submit = [&](const fp::UsbXfer& x) {
            if (x.endpoint & 0x80)
                return;
            std::lock_guard<std::mutex> g(r.bus->mu);
            if (went || !target || x.buf.data() != target)
                return;
            went = true;
            before_end = !drained.load();
        };
    }
    Writer w;
    w.run(*r.sink, 0, total);
    std::thread d([&]() {
        w.join();
        started = true;
        r.sink->drain();
        drained = true;
    });
    int64_t until = now_ms() + 5000;
    for (int64_t i = 0; !drained && now_ms() < until; i++) {
        if (i < 2000)
            ahead(w, i, 48000);
        if (w.done && !started.load())
            expect(wait_until([&]() { return started.load(); }, 2000),
                   "usbdrop1d: premise: the writer's end is seen before the clock moves past it");
        r.advance(1);
    }
    d.join();
    bool refused = false, out = false;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = nullptr;
        r.bus->on_submit = nullptr;
        refused = target && after >= 20;
        out = went && before_end;
    }
    std::vector<uint8_t> wire = r.wire();
    long s = data_start(wire, 3000);
    bool tail = s >= 0 && size_t(s) + total <= wire.size() / 8 &&
                wire_at(wire, size_t(s) + total - 1, 0) == int32_t(uint32_t(sample(total - 1, 0)) << 8) &&
                wire_at(wire, size_t(s) + total - 1, 1) == int32_t(uint32_t(sample(total - 1, 1)) << 8);
    expect(refused, "usbdrop1d: premise: the transfer with the last frame was refused 20 times after the drain began");
    expect(out, "usbdrop1d: premise: the target went out before the drain ended");
    expect(tail, "usbdrop1d: the track's last frame reaches the wire");
    expect(!r.sink->stalled(), "usbdrop1d: premise: the sink is not lost after the drain");
    r.sink->close();
}

constexpr int64_t kMs = 1000000;

int64_t bus_now(Rig& r)
{
    std::lock_guard<std::mutex> l(r.bus->mu);
    return r.bus->now;
}

void advance_to(Rig& r, int64_t ns)
{
    while (bus_now(r) < ns)
        r.advance(1);
}

void a_refused_submit_past_the_fail_bound_loses_the_sink()
{
    std::string t = "refuselost1: ";
    int64_t first = -1;
    uint64_t taken = 0;
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), t + "held");
    r.sink->set_level(255);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), t + "opens");
    Writer w;
    w.run(*r.sink, 0, 48000 * 4);
    r.advance(50);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = [&](const fp::UsbXfer&) {
            if (first < 0)
                first = r.bus->now;
            return true;
        };
        r.bus->on_submit = [&](const fp::UsbXfer& x) {
            if (x.endpoint & 0x80)
                return;
            std::lock_guard<std::mutex> g(r.bus->mu);
            if (first >= 0)
                taken++;
        };
    }
    int64_t from = -1;
    for (int i = 0; i < 1000 && from < 0; i++) {
        r.advance(1);
        std::lock_guard<std::mutex> l(r.bus->mu);
        from = first;
    }
    expect(from >= 0, t + "premise: an OUT submit was refused");
    if (from >= 0) {
        advance_to(r, from + 100 * kMs);
        expect(outs_flying(r) == 0, t + "premise: no OUT transfer in flight");
        advance_to(r, from + 490 * kMs);
        uint64_t since = 0;
        {
            std::lock_guard<std::mutex> l(r.bus->mu);
            since = taken;
        }
        expect(since == 0, t + "premise: no OUT submit accepted since the first refusal, " + std::to_string(since));
        uint32_t a = w.taken.load();
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
        expect(!w.done && w.taken.load() == a, t + "premise: the writer is blocked");
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
        expect(!r.sink->stalled(), t + "not lost before the bound");
        advance_to(r, from + 505 * kMs);
        expect(wait_until([&]() { return r.sink->stalled(); }, 1000), t + "lost within the bound plus a pass");
        expect(!strcmp(r.sink->error(), fp::kDacError), t + "the error is dac error, " + r.sink->error());
    }
    bool ended = wait_until([&]() { return w.done.load(); }, 1000);
    expect(ended && w.result == -1, t + "a write after the loss returns -1");
    if (!w.done)
        r.sink->abort();
    w.join();
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = nullptr;
        r.bus->on_submit = nullptr;
    }
    r.sink->close();
}

struct EnterTap : fp::Tap {
    std::atomic<bool> seen{false};
    void add(const void*, size_t) override { seen = true; }
};

struct OneWrite {
    std::vector<int32_t> buf;
    std::atomic<int> got{0};
    std::atomic<bool> done{false};
    std::thread th;

    void run(fp::UsbSink& sink, uint32_t frames)
    {
        buf.assign(size_t(frames) * 2, 0);
        th = std::thread([this, &sink, frames]() {
            got = sink.write(buf.data(), frames);
            done = true;
        });
    }
    void join()
    {
        if (th.joinable())
            th.join();
    }
};

bool fills_the_ring(Rig& r, EnterTap& in, OneWrite& w, uint32_t frames)
{
    w.run(*r.sink, frames);
    bool entered = wait_until([&]() { return in.seen.load(); }, 2000);
    std::this_thread::sleep_for(std::chrono::milliseconds(20));
    return entered && !w.done;
}

void a_refused_write_adds_nothing_to_the_delay()
{
    std::string t = "usbtaken: ";
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), t + "held");
    r.sink->set_level(255);
    EnterTap in;
    r.sink->set_taps(&in, nullptr);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), t + "opens");
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = [](const fp::UsbXfer&) { return true; };
    }
    OneWrite w;
    uint32_t n = info.buffer + 4096;
    expect(fills_the_ring(r, in, w, n),
           t + "premise: one write past the ring's size fills it and blocks, the clock stopped");
    for (int i = 0; i < 2000 && !r.sink->stalled(); i++)
        r.advance(1);
    expect(r.sink->stalled(), t + "premise: refused submits lose the sink");
    bool ended = wait_until([&]() { return w.done.load(); }, 1000);
    if (!w.done)
        r.sink->abort();
    w.join();
    int took = w.got;
    expect(ended && took > 0 && uint32_t(took) < n,
           t + "the write lost mid push returns the frames it took, " + std::to_string(took) + " of " +
               std::to_string(n));
    uint32_t before = 0, after = 0;
    timespec ts{};
    r.sink->position(before, ts);
    expect(before > 0 && took > 0 && before <= uint32_t(took),
           t + "the delay holds taken frames only, " + std::to_string(before) + " of " + std::to_string(took) +
               " taken");
    std::vector<int32_t> buf(2048, 0);
    expect(r.sink->write(buf.data(), 1024) == -1, t + "a write after the loss takes nothing");
    r.sink->position(after, ts);
    expect(after == before, t + "and adds nothing to the delay, " + std::to_string(after) + " after " +
                                std::to_string(before));
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = nullptr;
    }
    r.sink->close();
}

void an_aborted_write_counts_nothing()
{
    std::string t = "usbabort: ";
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), t + "held");
    EnterTap in;
    r.sink->set_taps(&in, nullptr);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), t + "opens");
    OneWrite w;
    expect(fills_the_ring(r, in, w, info.buffer + 4096),
           t + "premise: one write past the ring's size fills it and blocks, the clock stopped");
    r.sink->abort();
    bool ended = wait_until([&]() { return w.done.load(); }, 1000);
    w.join();
    uint32_t delay = 1;
    timespec ts{};
    r.sink->position(delay, ts);
    expect(ended && w.got == -1 && delay == 0,
           t + "an aborted write returns -1 and counts nothing, " + std::to_string(w.got.load()) + ", delay " +
               std::to_string(delay));
}

void a_refusal_that_ends_at_400_ms_is_no_loss()
{
    std::string t = "refuselost2: ";
    int64_t first = -1, last = -1;
    uint64_t between = 0, after = 0;
    bool off = false;
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), t + "held");
    r.sink->set_level(255);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), t + "opens");
    Writer w;
    w.run(*r.sink, 0, 48000);
    r.advance(50);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = [&](const fp::UsbXfer&) {
            if (off)
                return false;
            int64_t now = r.bus->now;
            if (first < 0)
                first = now;
            if (now < first + 400 * kMs) {
                last = now;
                return true;
            }
            off = true;
            return false;
        };
        r.bus->on_submit = [&](const fp::UsbXfer& x) {
            if (x.endpoint & 0x80)
                return;
            std::lock_guard<std::mutex> g(r.bus->mu);
            if (first < 0)
                return;
            if (off)
                after++;
            else
                between++;
        };
    }
    for (int i = 0; i < 2000; i++) {
        {
            std::lock_guard<std::mutex> l(r.bus->mu);
            if (first >= 0 && r.bus->now >= first + 400 * kMs)
                break;
        }
        r.advance(1);
    }
    play(r, w, 2000, 48000);
    bool ended = wait_until([&]() { return w.done.load(); }, 1000);
    bool refused = false, none = false, runs = false;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = nullptr;
        r.bus->on_submit = nullptr;
        refused = first >= 0 && last >= first + 395 * kMs;
        none = between == 0;
        runs = after > 10;
    }
    expect(refused && none, t + "premise: refused from T to at least T + 395, nothing accepted between");
    expect(!r.sink->stalled(), t + "not lost");
    expect(ended && w.result == 0, t + "the writer ends with no error");
    expect(runs, t + "the stream runs after the refusals");
    if (!w.done)
        r.sink->abort();
    w.join();
    r.sink->close();
}

void outs_seen(Rig& r, std::function<void()> also, int64_t& last, int& outs)
{
    std::lock_guard<std::mutex> l(r.bus->mu);
    r.bus->before_done = [&r, also, &last, &outs](const fp::UsbXfer& x) {
        if (x.control || (x.endpoint & 0x80))
            return;
        std::lock_guard<std::mutex> g(r.bus->mu);
        last = r.bus->now;
        outs++;
        if (also)
            also();
    };
}

bool writer_blocked(Writer& w)
{
    std::this_thread::sleep_for(std::chrono::milliseconds(20));
    uint32_t a = w.taken.load();
    std::this_thread::sleep_for(std::chrono::milliseconds(20));
    return !w.done && w.taken.load() == a;
}

void lost_at(Rig& r, Writer& w, const std::string& t, int64_t before, int64_t by, const std::string& bound)
{
    advance_to(r, before);
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    expect(!r.sink->stalled(), t + "not lost before the " + bound);
    advance_to(r, by);
    expect(wait_until([&]() { return r.sink->stalled(); }, 1000), t + "lost within the " + bound + " plus a pass");
    expect(!strcmp(r.sink->error(), fp::kDacError), t + "the error is dac error, " + r.sink->error());
    bool ended = wait_until([&]() { return w.done.load(); }, 1000);
    expect(ended && w.result == -1, t + "a write after the loss returns -1");
}

void unstick(Rig& r, Writer& w)
{
    if (!w.done)
        r.sink->abort();
    w.join();
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->stick = false;
        r.bus->before_done = nullptr;
    }
    r.sink->close();
}

void a_dac_that_stops_completing_loses_after_the_move_bound()
{
    std::string t = "pushbound1: ";
    int64_t last = -1;
    int outs = 0;
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), t + "held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), t + "opens");
    outs_seen(r, nullptr, last, outs);
    Writer w;
    w.run(*r.sink, 0, 48000 * 10);
    r.advance(200);
    int64_t from = -1;
    int before = 0;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->stick = true;
        from = last;
        before = outs;
    }
    expect(from > 0 && before > 1, t + "premise: OUT completions before the stick, " + std::to_string(before));
    expect(writer_blocked(w), t + "premise: the writer is blocked");
    if (from > 0)
        lost_at(r, w, t, from + 1990 * kMs, from + 2010 * kMs, "move bound");
    unstick(r, w);
}

void a_dac_that_never_completes_loses_after_the_start_bound()
{
    std::string t = "pushbound2: ";
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), t + "held");
    r.advance(100);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->stick = true;
    }
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), t + "opens with every transfer held");
    int64_t from = bus_now(r);
    Writer w;
    w.run(*r.sink, 0, 48000 * 10);
    expect(writer_blocked(w), t + "premise: the writer is blocked");
    lost_at(r, w, t, from + 4990 * kMs, from + 5010 * kMs, "start bound");
    unstick(r, w);
}

void a_dac_that_completes_one_transfer_and_hangs_loses_at_the_start_bound()
{
    std::string t = "pushbound5: ";
    int64_t last = -1;
    int outs = 0;
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), t + "held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), t + "opens");
    int64_t from = bus_now(r);
    outs_seen(r, [&r]() { r.bus->stick = true; }, last, outs);
    Writer w;
    w.run(*r.sink, 0, 48000 * 10);
    int seen = 0;
    for (int i = 0; i < 100000 && !seen; i++) {
        r.bus->advance(100000);
        std::lock_guard<std::mutex> l(r.bus->mu);
        seen = outs;
    }
    advance_to(r, from + 100 * kMs);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        seen = outs;
    }
    expect(seen == 1, t + "premise: one OUT completion, then none, " + std::to_string(seen));
    expect(writer_blocked(w), t + "premise: the writer is blocked");
    lost_at(r, w, t, from + 4990 * kMs, from + 5010 * kMs, "start bound, the one completion its base");
    unstick(r, w);
}

void a_flush_rearms_the_bound()
{
    std::string t = "pushbound3: ";
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), t + "held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), t + "opens");
    Writer w;
    w.run(*r.sink, 0, 48000 * 6);
    play(r, w, 7000, 48000);
    w.join();
    expect(w.result == 0 && !r.sink->stalled() && bus_now(r) > 6000 * kMs,
           t + "premise: 6000 ms of bus time played with no loss");
    during(r, [&]() { r.sink->flush(); });
    Writer v;
    v.run(*r.sink, 0, 48000 * 2);
    expect(writer_blocked(v), t + "premise: the writer is blocked with the clock held after the flush");
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    expect(!r.sink->stalled(), t + "not lost with the clock held after the flush");
    uint32_t a = v.taken.load();
    play(r, v, 500);
    expect(!r.sink->stalled() && v.taken.load() > a, t + "500 ms of play after it with no loss, the writer moving");
    if (!v.done)
        r.sink->abort();
    v.join();
    r.sink->close();
}

void completions_with_packet_errors_are_no_loss()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "pushbound4 held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "pushbound4 opens");
    Writer w;
    w.run(*r.sink, 0, 48000 * 5);
    r.advance(200);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->late_from = r.bus->now;
        r.bus->late_until = r.bus->now + 3000 * kMs;
    }
    play(r, w, 6000, 48000);
    w.join();
    expect(r.sink->xruns() > 0 && !r.sink->stalled() && w.result == 0,
           "pushbound4: 3000 ms of completions with packet errors count xruns, no loss");
    r.sink->close();
}

void an_accepted_submit_restarts_the_fail_clock()
{
    std::string t = "refuselost3: ";
    int64_t first = -1, second = -1, t2 = -1;
    uint64_t one = 0, during_runs = 0, after = 0;
    int phase = 0;
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), t + "held");
    r.sink->set_level(255);
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), t + "opens");
    Writer w;
    w.run(*r.sink, 0, 48000);
    r.advance(50);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = [&](const fp::UsbXfer&) {
            int64_t now = r.bus->now;
            if (phase == 0) {
                first = now;
                phase = 1;
            }
            if (phase == 1) {
                if (now < first + 400 * kMs)
                    return true;
                phase = 2;
                return false;
            }
            if (phase == 3) {
                if (second < 0)
                    second = now;
                if (now < t2 + 400 * kMs)
                    return true;
                phase = 4;
                return false;
            }
            return false;
        };
        r.bus->on_submit = [&](const fp::UsbXfer& x) {
            if (x.endpoint & 0x80)
                return;
            std::lock_guard<std::mutex> g(r.bus->mu);
            if (phase == 2) {
                t2 = r.bus->now;
                one++;
                phase = 3;
            } else if (phase == 1 || phase == 3) {
                during_runs++;
            } else if (phase == 4) {
                after++;
            }
        };
    }
    for (int i = 0; i < 3000; i++) {
        {
            std::lock_guard<std::mutex> l(r.bus->mu);
            if (phase >= 3 && r.bus->now >= t2 + 400 * kMs)
                break;
        }
        r.advance(1);
    }
    play(r, w, 2000, 48000);
    bool ended = wait_until([&]() { return w.done.load(); }, 1000);
    bool between = false, from_t2 = false, runs = false;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->refuse = nullptr;
        r.bus->on_submit = nullptr;
        between = one == 1 && during_runs == 0;
        from_t2 = t2 >= 0 && second >= t2 && second <= t2 + 2 * kMs;
        runs = after > 10;
    }
    expect(between, t + "premise: one OUT submit accepted between the two refusal runs");
    expect(from_t2, t + "premise: the second run refused from T2");
    expect(!r.sink->stalled(), t + "not lost");
    expect(ended && w.result == 0, t + "the writer ends with no error");
    expect(runs, t + "the stream runs after the refusals");
    if (!w.done)
        r.sink->abort();
    w.join();
    r.sink->close();
}

struct Discard {
    bool opened = false, run = false, lost = false, quiet_odd = false, fade_odd = false, two_fades = false;
    bool first_odd = false, prefix = false, sums = false;
    size_t bad = 0, marked = 0;
};

Discard discard_at(int64_t k, bool miss)
{
    Discard d;
    std::vector<uint64_t> sums;
    bool used = false;
    Rig r(fp::sim_uac2_desc(false));
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->ratio = 0.9995;
    }
    if (!r.held())
        return d;
    fa::SinkInfo info;
    d.opened = r.sink->open(format(176400, true), info);
    if (!d.opened)
        return d;
    r.advance(200 + k);
    size_t flying = 0;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->before_done = [&](const fp::UsbXfer& x) {
            if ((x.endpoint & 0x80) || x.err != fp::UsbErr::Cancelled)
                return;
            uint64_t n = 0;
            for (uint32_t a : x.actual)
                n += a;
            std::lock_guard<std::mutex> g(r.bus->mu);
            sums.push_back(n);
        };
        fp::UsbXfer* a = nullptr;
        for (fp::UsbXfer* x : r.bus->iso)
            if (!(x->endpoint & 0x80)) {
                flying++;
                if (!a)
                    a = x;
            }
        d.run = !miss;
        if (miss && a) {
            uint32_t sent = r.bus->sent_by(a, r.bus->now);
            for (size_t i = 0; i + 1 < sent && !d.run; i++)
                if ((a->lengths[i] / 8) % 2 == 1) {
                    d.run = true;
                    r.bus->miss = [&used, a, i](const fp::UsbXfer& x, size_t j) {
                        if (used || &x != a || j != i)
                            return false;
                        used = true;
                        return true;
                    };
                }
        }
    }
    if (d.run)
        r.sink->flush();
    d.lost = r.sink->stalled();
    r.advance(50);
    during(r, [&]() { r.sink->close(); });
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->before_done = nullptr;
        r.bus->miss = nullptr;
        const std::vector<uint64_t>& u = r.bus->unsent;
        uint64_t q = 0, f = 0;
        for (size_t i = 0; i < u.size(); i++)
            (i < flying ? q : f) += u[i];
        d.quiet_odd = flying && u.size() >= flying && q % 2 == 1;
        d.fade_odd = u.size() > flying && f % 2 == 1;
        d.two_fades = u.size() == flying + 2;
        d.first_odd = d.two_fades && u[flying] % 2 == 1;
        for (size_t i = 0; i < flying && i < u.size() && i < r.bus->kept.size(); i++)
            d.prefix = d.prefix || (r.bus->kept[i] > 0 && u[i] > 0);
        d.sums = !sums.empty() && sums == r.bus->kept;
    }
    std::vector<uint8_t> wire = r.wire();
    d.bad = marker_breaks(wire, d.marked);
    return d;
}

void a_transfer_discarded_mid_bus_keeps_the_dop_marker_at_the_join()
{
    bool runs = true, lost = false, quiet_odd = false, fade_odd = false, first_odd = false, prefix = false;
    bool sums = true, marks = true;
    std::string bads;
    for (int64_t k = 0; k < 8; k++) {
        Discard d = discard_at(k, false);
        runs = runs && d.opened && d.run;
        lost = lost || d.lost;
        quiet_odd = quiet_odd || d.quiet_odd;
        fade_odd = fade_odd || d.fade_odd;
        first_odd = first_odd || d.first_odd;
        prefix = prefix || d.prefix;
        sums = sums && d.sums;
        marks = marks && d.bad == 0 && d.marked > 17640;
        bads += " " + std::to_string(d.bad);
    }
    expect(runs, "usbdrop2: premise: every rig opened and flushed at the frozen clock");
    expect(!lost, "usbdrop2: premise: the sink is not lost after the flush");
    expect(quiet_odd, "usbdrop2: premise: a rig discarded an odd frame count at quiet");
    expect(fade_odd, "usbdrop2: premise: a rig discarded an odd frame count in the fade");
    expect(first_odd, "usbdrop2: premise: a rig discarded two fade transfers, the first with an odd frame count");
    expect(prefix, "usbdrop2: premise: a discard kept a sent prefix");
    expect(sums, "usbdrop2: premise: every discarded delivery's actual sum equals its kept bytes");
    expect(marks, "usbdrop2: every DoP frame alternates its marker in every rig, bad" + bads);
}

void a_missed_packet_before_a_discard_keeps_the_join()
{
    Discard d;
    for (int64_t k = 0; k < 8 && !d.run; k++)
        d = discard_at(k, true);
    expect(d.run, "usbdrop2b: premise: an offset gave a kept odd packet before the last kept one");
    if (d.run)
        expect(d.bad == 1, "usbdrop2b: the marker breaks only at the missed packet, bad " + std::to_string(d.bad));
}

struct Fade {
    bool opened = false, fired = false, two = false, cut = false, sums = false, lost = false;
    bool odd_prefix = false, odd_unsent = false;
    size_t bad = 0, marked = 0;
};

Fade fade_at(int64_t j)
{
    Fade d;
    std::vector<const uint8_t*> bufs;
    std::vector<uint64_t> sums;
    std::atomic<bool> armed{true};
    std::vector<uint32_t> lengths;
    const uint8_t* hooked = nullptr;
    Rig r(fp::sim_uac2_desc(false));
    if (!r.held())
        return d;
    fa::SinkInfo info;
    d.opened = r.sink->open(format(176400, true), info);
    if (!d.opened)
        return d;
    r.advance(200);
    size_t f = 0;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        for (fp::UsbXfer* x : r.bus->iso)
            if (!(x->endpoint & 0x80))
                f++;
        r.bus->before_done = [&](const fp::UsbXfer& x) {
            if ((x.endpoint & 0x80) || x.err != fp::UsbErr::Cancelled)
                return;
            uint64_t n = 0;
            for (uint32_t a : x.actual)
                n += a;
            std::lock_guard<std::mutex> g(r.bus->mu);
            bufs.push_back(x.buf.data());
            sums.push_back(n);
        };
        r.bus->on_submit = [&](const fp::UsbXfer& x) {
            if ((x.endpoint & 0x80) || x.lengths.size() != fp::kUsbMaxPackets || !armed.load())
                return;
            armed = false;
            lengths = x.lengths;
            hooked = x.buf.data();
            for (int64_t i = 0; i < j; i++)
                r.bus->advance(1000000);
        };
    }
    r.sink->flush();
    d.lost = r.sink->stalled();
    r.advance(50);
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->on_submit = nullptr;
        const std::vector<uint64_t>& u = r.bus->unsent;
        const std::vector<uint64_t>& k = r.bus->kept;
        uint32_t fb = std::max(1u, r.bus->frame_bytes);
        d.fired = !armed.load() && lengths.size() == fp::kUsbMaxPackets;
        d.two = bufs.size() == f + 2 && u.size() == f + 2 && k.size() == f + 2;
        d.sums = !sums.empty() && sums == k;
        if (d.fired && d.two) {
            size_t a = bufs[f] == hooked ? f : f + 1, b = a == f ? f + 1 : f;
            uint64_t head = 0, tail = 0;
            for (size_t i = 0; i < lengths.size(); i++)
                (int64_t(i) < 8 * j ? head : tail) += lengths[i];
            d.cut = bufs[a] == hooked && head > 0 && k[a] == head && u[a] == tail / fb && k[b] == 0;
            d.odd_prefix = d.cut && (head / fb) % 2 == 1;
            d.odd_unsent = d.cut && (u[a] + u[b]) % 2 == 1;
        }
    }
    during(r, [&]() { r.sink->close(); });
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->before_done = nullptr;
    }
    std::vector<uint8_t> wire = r.wire();
    d.bad = marker_breaks(wire, d.marked);
    return d;
}

void a_fade_discarded_mid_bus_keeps_the_dop_marker_at_the_join()
{
    bool runs = true, fired = true, two = true, cut = true, sums = true, lost = false, marks = true;
    bool odd_prefix = false, odd_unsent = false;
    int rigs = 0;
    std::string bads;
    for (int64_t j = 1; j <= 15 && (rigs < 2 || !odd_prefix || !odd_unsent); j++) {
        Fade d = fade_at(j);
        rigs++;
        runs = runs && d.opened;
        fired = fired && d.fired;
        two = two && d.two;
        cut = cut && d.cut;
        sums = sums && d.sums;
        lost = lost || d.lost;
        odd_prefix = odd_prefix || d.odd_prefix;
        odd_unsent = odd_unsent || d.odd_unsent;
        marks = marks && d.bad == 0 && d.marked > 17640;
        bads += " " + std::to_string(d.bad);
    }
    std::string n = std::to_string(rigs) + " rigs";
    expect(runs, "usbdrop2c: premise: every rig opened its stream");
    expect(fired, "usbdrop2c: premise: the hook fired once, on a 128 packet transfer");
    expect(two, "usbdrop2c: premise: two fades were discarded after quiet's");
    expect(cut, "usbdrop2c: premise: the hooked fade was cut mid bus with a kept prefix");
    expect(sums, "usbdrop2c: premise: every discarded delivery's actual sum equals its kept bytes");
    expect(!lost, "usbdrop2c: premise: the sink is not lost after the flush");
    expect(odd_prefix, "usbdrop2c: premise: a rig kept an odd frame prefix, " + n);
    expect(odd_unsent, "usbdrop2c: premise: a rig cut a fade mid bus with an odd unsent total, " + n);
    expect(marks, "usbdrop2c: every DoP frame alternates its marker in every rig, bad" + bads);
}

void abort_returns_fast()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "abort held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "abort opens");
    Writer w;
    w.run(*r.sink, 0, 48000 * 10);
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    int64_t t0 = now_ms();
    r.sink->abort();
    w.join();
    expect(now_ms() - t0 < 400, "a write blocked on a full ring returns within 400 ms of the abort");
    Rig q(fp::sim_uac2_desc(false));
    expect(q.held(), "abort open held");
    q.bus->hang = 1;
    std::atomic<bool> back{false};
    std::thread t([&]() {
        fa::SinkInfo i2;
        q.sink->open(format(48000), i2);
        back = true;
    });
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    t0 = now_ms();
    q.sink->abort();
    t.join();
    expect(back && now_ms() - t0 < 400, "an open waiting on a control request returns within 400 ms of the abort");
}

void teardowns()
{
    {
        Rig r(fp::sim_uac2_desc(false));
        expect(r.held(), "forced held");
        fa::SinkInfo info;
        expect(r.sink->open(format(48000), info), "forced opens");
        r.sink->close();
        r.slot->release();
        expect(wait_until([&]() { return r.slot->state() == fp::DacState::None; }, 3000) && r.host.releases == 1,
               "a release during the event pump ends at none with one release upcall");
    }
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "stick held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "stick opens");
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        r.bus->stick = true;
    }
    r.advance(30);
    r.slot->gone(r.host.name);
    expect(wait_until([&]() { return r.slot->leaks() == 1; }, 3000), "a completion that never comes leaks the hold");
    expect(wait_until([&]() { return r.slot->state() == fp::DacState::None; }, 1000), "then the slot is none");
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        expect(!r.bus->closed && fcntl(r.bus->fd, F_GETFD) >= 0, "the leaked context alive and its dup open");
    }
    expect(r.host.releases == 0 && r.host.closes == 0, "no Kotlin release for a leak");
    int holds = r.host.holds;
    uint64_t id = r.slot->hold();
    int64_t at = -1;
    std::string why;
    expect(wait_until([&]() { return r.slot->poll(id, at, why) == fp::DacSlot::Wait::Failed; }, 2000) &&
               why == fp::kDacError && r.host.holds == holds,
           "a second hold of the leaked device answers dac error with no upcall");
    r.sink->close();
    r.host.name = "/dev/bus/usb/001/003";
    r.bus = std::make_shared<fp::SimBus>();
    r.bus->virtual_time = true;
    r.slot->probe();
    expect(wait_until(
               [&]() {
                   std::lock_guard<std::mutex> l(r.nmu);
                   return std::any_of(r.notes.begin(), r.notes.end(),
                                      [](const fp::DacNote& n) { return n.kind == fp::DacNote::Probed; });
               },
               2000),
           "another DAC probed");
    expect(r.held(), "a hold of another DAC claims it");
    fp::DacSlot::Use u = r.slot->enter(true);
    expect(u.ok() && u.hold->users == 1 && u.hold->alt_open, "the new hold counts from zero");
    r.slot->alt_closed(u);
    r.slot->leave(u);
}

void release_during_open()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "busy held");
    r.bus->hang = 1;
    std::atomic<bool> opened{true};
    std::thread t([&]() {
        fa::SinkInfo info;
        opened = r.sink->open(format(48000), info);
    });
    expect(wait_until([&]() { return r.seen("alt 1 0") == 1; }, 1000), "the open sent its first request");
    fp::DacSlot::Use u = r.slot->enter();
    bool busy = u.ok() && u.hold->alt_open;
    r.slot->leave(u);
    expect(busy, "the busy mark set before the first control request");
    r.slot->release();
    t.join();
    expect(!opened, "the open waiting at the release fails");
    expect(wait_until([&]() { return r.slot->state() == fp::DacState::None; }, 3000), "released");
    uint64_t calls;
    {
        std::lock_guard<std::mutex> l(r.bus->mu);
        calls = r.bus->calls;
    }
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    std::lock_guard<std::mutex> l(r.bus->mu);
    expect(r.bus->calls == calls, "no UsbIo call after the teardown");
}

void nice_comes_back()
{
    int tid = int(syscall(SYS_gettid));
    int before = getpriority(PRIO_PROCESS, tid);
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "nice held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "nice opens");
    r.sink->close();
    expect(getpriority(PRIO_PROCESS, tid) == before, "nice back after close");
    r.bus->stall_clock = true;
    expect(!r.sink->open(format(48000), info), "a failing open");
    expect(getpriority(PRIO_PROCESS, tid) == before, "nice back after a failed open");
}

void reopen_after_gone()
{
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "reopen held");
    fa::SinkInfo info;
    expect(r.sink->open(format(48000), info), "reopen opens");
    Writer w;
    w.run(*r.sink, 0, 48000 * 10);
    r.advance(20);
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    r.slot->gone(r.host.name);
    expect(wait_until([&]() { return r.slot->state() == fp::DacState::None; }, 3000), "the gone teardown ends");
    w.join();
    r.sink->close();
    expect(r.held(), "a new hold after the gone");
    r.sink->set_level(255);
    expect(r.sink->open(format(48000), info), "the sink opens on the new hold");
    Writer v;
    v.run(*r.sink, 0, 48000);
    play(r, v, 2000, 48000);
    v.join();
    expect(v.result == 0 && !r.sink->stalled(), "1 s of play on the new hold");
    during(r, [&]() { r.sink->close(); });
}

void a_unit_reset_at_the_alt_is_set_again()
{
    {
        Rig r(fp::sim_uac2_desc(true));
        r.bus->reset_unit_at_alt = true;
        expect(r.held(), "reset held");
        r.sink->set_level(fp::kNewDacLevel);
        fa::SinkInfo info;
        expect(r.sink->open(format(176400, true), info) && !r.sink->unit_dead(), "a dop open with a unit reset at alt 1");
        std::vector<std::string> l = r.log();
        long a1 = r.find("alt 1 1"), out = r.find("first out"), again = -1;
        for (long i = a1 + 1; i >= 1 && i < long(l.size()); i++)
            if (l[size_t(i)] == "set vol -7680 0") {
                again = i;
                break;
            }
        expect(a1 >= 0 && again > a1 && again < out, "the unit set again to the level before the first out packet");
        during(r, [&]() { r.sink->close(); });
    }
    Rig r(fp::sim_uac2_desc(true));
    r.bus->reset_unit_at_alt = true;
    r.bus->unit_stuck = true;
    expect(r.held(), "stuck held");
    r.sink->set_level(fp::kNewDacLevel);
    fa::SinkInfo info;
    expect(!r.sink->open(format(176400, true), info) && !strcmp(r.sink->error(), fp::kUnitDead),
           "a dop open on a unit that stays at 0 dB fails with unit dead");
    expect(r.find("first out") < 0, "no out packet");
}

void retunes()
{
    std::vector<uint32_t> four = {44100, 48000, 88200, 96000};
    std::vector<uint32_t> two = {44100, 48000};
    {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->rates = four;
        expect(r.held(), "retune held");
        fa::SinkInfo info;
        expect(r.sink->open(format(96000), info) && info.buffer == 10500,
               "96000 opens with buffer 10500, " + std::to_string(info.buffer));
        expect(!r.sink->retune(format(192000), info), "192000 into 96000 refused");
        expect(!r.sink->retune(format(384000), info), "384000 into 96000 refused");
        info.buffer = 0;
        expect(r.sink->retune(format(96000), info) && info.buffer == 10500,
               "a same rate retune keeps buffer 10500, " + std::to_string(info.buffer));
        expect(!r.sink->retune(format(44100), info), "44100 reopens");
        during(r, [&]() { r.sink->close(); });
    }
    {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->rates = four;
        expect(r.held(), "192000 retune held");
        fa::SinkInfo info;
        expect(r.sink->open(format(192000), info) && r.sink->resampled() && info.buffer == 13440,
               "192000 opens staged, buffer 13440, " + std::to_string(info.buffer));
        bool kept = r.sink->retune(format(96000), info);
        expect(kept && !r.sink->resampled() && info.buffer == 6720,
               "192000 retuned to 96000 kept, not resampled, buffer 6720, " + std::to_string(info.buffer));
        during(r, [&]() { r.sink->close(); });
    }
    {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->rates = four;
        expect(r.held(), "bound retune held");
        fa::SinkInfo info;
        expect(r.sink->open(format(192000), info), "bound retune opens at 192000");
        bool kept = r.sink->retune(format(192000), info);
        expect(kept && info.buffer == 13440,
               "192000 retuned at 192000 kept at the bound, buffer 13440, " + std::to_string(info.buffer));
        during(r, [&]() { r.sink->close(); });
    }
    {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->rates = four;
        expect(r.held(), "384000 retune held");
        fa::SinkInfo info;
        bool up = r.sink->open(format(384000), info);
        expect(up && r.sink->resampled() && r.sink->out_rate() == 96000,
               "premise: 384000 opens staged at 96000, " + std::to_string(r.sink->out_rate()));
        expect(up && info.buffer == 13440,
               "384000 opens staged at 96000, buffer 13440, " + std::to_string(info.buffer));
        bool kept = r.sink->retune(format(192000), info);
        expect(kept && info.buffer == 6720,
               "384000 retuned to 192000 kept, buffer 6720, " + std::to_string(info.buffer));
        kept = r.sink->retune(format(96000), info);
        expect(kept && info.buffer == 3360, "then 96000 kept, buffer 3360, " + std::to_string(info.buffer));
        during(r, [&]() { r.sink->close(); });
    }
    {
        fp::UacDevice d;
        const char* why = nullptr;
        std::vector<uint8_t> desc = fp::sim_uac2_desc(false);
        bool parsed = fp::uac_parse(desc.data(), desc.size(), -1, d, why);
        fp::UacPlan p96 = fp::uac_plan(d, fp::UsbSpeed::High, format(96000), two, false);
        fp::UacPlan p192 = fp::uac_plan(d, fp::UsbSpeed::High, format(192000), two, false);
        expect(parsed && p96.ok() && p96.staged && p96.rate == 48000,
               "premise: 96000 plans staged into 48000, " + std::to_string(p96.rate));
        expect(parsed && p192.ok() && p192.staged && p192.rate == 48000,
               "premise: 192000 plans staged into 48000, " + std::to_string(p192.rate));
    }
    {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->rates = two;
        expect(r.held(), "rising retune held");
        fa::SinkInfo info;
        expect(r.sink->open(format(48000), info) && info.buffer == 5208,
               "48000 opens with buffer 5208, " + std::to_string(info.buffer));
        bool kept = r.sink->retune(format(96000), info);
        expect(kept && info.buffer == 10416,
               "48000 retuned to 96000 kept, buffer 10416, " + std::to_string(info.buffer));
        during(r, [&]() { r.sink->close(); });
    }
    {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->rates = two;
        expect(r.held(), "rising refusal held");
        fa::SinkInfo info;
        expect(r.sink->open(format(48000), info), "rising refusal opens at 48000");
        expect(!r.sink->retune(format(192000), info), "48000 retuned to 192000 refused");
        during(r, [&]() { r.sink->close(); });
    }
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "dop retune held");
    fa::SinkInfo info;
    expect(r.sink->open(format(176400, true), info), "a dop open");
    expect(!r.sink->retune(format(176400, true), info), "a DoP stream never retunes");
    during(r, [&]() { r.sink->close(); });
}

void uac1_open()
{
    Rig r(fp::sim_uac1_desc(true), false);
    expect(r.held(), "uac1 held");
    fa::PcmFormat f = format(48000);
    f.bits = 16;
    f.bytes = 2;
    fa::SinkInfo info;
    expect(r.sink->open(f, info), std::string("uac1 opens, ") + r.sink->error());
    long a0 = r.find("alt 1 0"), sv = r.find("set vol -7680 0"), a1 = r.find("alt 1 1"), sf = r.find("set freq 48000"),
         gf = r.find("get freq"), out = r.find("first out");
    expect(a0 >= 0 && a0 < sv && sv < a1 && a1 < sf && sf < gf && gf < out,
           "uac1 alt 0, the unit, alt 1, the endpoint rate set and read, then the first out packet");
    expect(r.seen("stall endpoint at alt 0") == 0, "no endpoint request at alt 0");
    expect(r.find("bound vol 0") >= 0, "uac1 unit range read with GET_MIN, GET_MAX and GET_RES at the hold");
    r.sink->close();
}

void a_hold_racing_a_release()
{
    for (int point = 0; point < 2; point++) {
        Rig r(fp::sim_uac2_desc(false));
        std::string n = point ? "after the pop" : "before the pop";
        expect(r.held(), "race held " + n);
        int holds = r.host.holds;
        expect(r.slot->hold() == 0 && r.host.holds == holds, "a second hold while held makes no upcall");
        std::mutex m;
        std::condition_variable cv;
        bool at = false, go = false;
        r.slot->pop_hook = [&](int p) {
            std::unique_lock<std::mutex> l(m);
            if (p != point || go)
                return;
            at = true;
            cv.notify_all();
            cv.wait(l, [&]() { return go; });
        };
        r.slot->release();
        {
            std::unique_lock<std::mutex> l(m);
            cv.wait_for(l, std::chrono::seconds(2), [&]() { return at; });
        }
        uint64_t id = r.slot->hold();
        {
            std::lock_guard<std::mutex> l(m);
            go = true;
        }
        cv.notify_all();
        if (!point) {
            std::this_thread::sleep_for(std::chrono::milliseconds(100));
            expect(id == 0 && r.slot->held_ready() && r.host.releases == 0,
                   "a hold posted before the pop cancels the queued release, no teardown");
            continue;
        }
        expect(id != 0, "a hold posted after the pop queues behind the started release");
        expect(r.held() && r.host.releases == 1 && r.host.holds == holds + 1,
               "the release runs, then the hold, never held with no hold");
    }
}

void superspeed()
{
    {
        fp::UacDevice d;
        const char* why = nullptr;
        std::vector<uint8_t> desc = fp::sim_uac2_desc(false, 1024, true, 200);
        bool parsed = fp::uac_parse(desc.data(), desc.size(), -1, d, why);
        fp::UacPlan p = fp::uac_plan(d, fp::UsbSpeed::Super, format(192000), {192000}, false);
        expect(parsed && p.ok() && p.max_packet == 200 && p.feedback_bytes == 4,
               "super: the plan takes 200 bytes and 4 feedback bytes from the companions");
    }
    {
        Rig r(fp::sim_uac2_desc(false, 1024, true, 200));
        r.bus->speed = fp::UsbSpeed::Super;
        expect(r.held(), "super held");
        r.sink->set_level(255);
        fa::SinkInfo info;
        bool up = r.sink->open(format(192000), info);
        expect(up, std::string("super 192000 opens, ") + r.sink->error());
        if (up) {
            Writer w;
            w.run(*r.sink, 0, 192000);
            play(r, w, 2000, 192000);
            w.join();
            expect(w.result == 0, "super every write taken");
            during(r, [&]() { r.sink->close(); });
            expect(r.bus->biggest <= 200,
                   "super: every OUT packet at most 200 bytes, " + std::to_string(r.bus->biggest));
            std::vector<uint8_t> wire = r.wire();
            uint32_t ramp = 192000 * 30 / 1000;
            long s = data_start(wire, ramp + 10);
            size_t bad = 0;
            uint32_t checked = 0;
            size_t end = s >= 0 ? wire.size() / 8 - size_t(s) : 0;
            for (uint32_t i = ramp; i < 192000 && i < end; i++, checked++)
                for (uint32_t c = 0; c < 2; c++)
                    if (wire_at(wire, size_t(s) + i, c) != int32_t(uint32_t(sample(i, c)) << 8))
                        bad++;
            expect(s >= 0 && bad == 0 && checked + ramp + 1500 >= 192000,
                   "super: frames at unity equal their input outside the ramp, bad " + std::to_string(bad));
        }
    }
    {
        Rig r(fp::sim_uac2_desc(false, 1024, true, 200));
        r.bus->speed = fp::UsbSpeed::Super;
        r.bus->zero_readback = true;
        r.bus->ratio = 1.02;
        expect(r.held(), "super lock held");
        fa::SinkInfo info;
        expect(r.sink->open(format(192000), info), "super lock opens");
        r.advance(200);
        expect(r.sink->stalled() && r.sink->error() && !strcmp(r.sink->error(), "rate refined away"),
               "super: the feedback reaches the pump, the pump locked 2% off, rate refined away");
        during(r, [&]() { r.sink->close(); });
    }
    {
        Rig r(fp::sim_uac2_desc(false, 1024, true, 200));
        r.bus->speed = fp::UsbSpeed::Super;
        r.bus->zero_readback = true;
        r.bus->ratio = 1.0;
        expect(r.held(), "super lock at the rate held");
        fa::SinkInfo info;
        expect(r.sink->open(format(192000), info), "super lock at the rate opens");
        r.advance(200);
        expect(!r.sink->stalled(), "super: a feedback at the asked rate keeps the stream open");
        during(r, [&]() { r.sink->close(); });
    }
    {
        Rig r(fp::sim_uac2_desc(false, 200));
        expect(r.held(), "staged at high speed held");
        fa::SinkInfo info;
        bool up = r.sink->open(format(352800), info);
        expect(up && r.sink->out_rate() == 176400 && r.sink->resampled() && info.buffer == 23444,
               "staged at high speed, info.buffer 23444, got " + std::to_string(info.buffer));
        if (up)
            during(r, [&]() { r.sink->close(); });
    }
    {
        Rig r(fp::sim_uac2_desc(false, 1024, true, 200));
        r.bus->speed = fp::UsbSpeed::Super;
        expect(r.held(), "staged at Super held");
        fa::SinkInfo info;
        bool up = r.sink->open(format(352800), info);
        expect(up && r.sink->out_rate() == 176400 && r.sink->resampled() && info.buffer == 23828,
               "staged at Super, info.buffer 23828, got " + std::to_string(info.buffer));
        if (up) {
            Writer w;
            w.run(*r.sink, 0, 352800 / 2);
            play(r, w, 1500, 352800);
            w.join();
            during(r, [&]() { r.sink->close(); });
            expect(r.bus->biggest <= 192,
                   "staged at Super: every OUT packet at most 192 bytes, " + std::to_string(r.bus->biggest));
        }
    }
}

std::vector<uint8_t> unhex(const std::string& h)
{
    std::vector<uint8_t> b;
    for (size_t i = 0; i + 1 < h.size(); i += 2)
        b.push_back(uint8_t(std::stoi(h.substr(i, 2), nullptr, 16)));
    return b;
}

void answers_decode()
{
    fp::DacProbe p;
    expect(fp::decode_probe(unhex("00000000020000002f6434120000785600000100000053ffffffff0300000001020300000000"), p) &&
               p.why.empty() && p.name == "/d" && p.dac.vendor == 0x1234 && p.dac.product == 0x5678 &&
               p.dac.serial == "S" && p.desc == std::vector<uint8_t>({1, 2, 3}),
           "the probe answer bytes of JniCodecTest decode");
    fp::DacGrant g;
    expect(fp::decode_grant(unhex("00000000020000002f64341200007856000000000000070000000100000009020000000000000001000000"),
                            g) &&
               g.fd == 7 && g.desc == std::vector<uint8_t>({9}) && g.ifaces == std::vector<uint8_t>({0, 1}) &&
               g.dac.serial.empty(),
           "the hold answer bytes of JniCodecTest decode");
    fp::DacProbe n;
    expect(fp::decode_probe(unhex("0d0000006e6f207065726d697373696f6e020000002f64000000000000000000000000ffffffff0000000000000000"),
                            n) &&
               n.why == fp::kNoPermission,
           "a refusal decodes with its word");
    fp::DacProbe bad;
    expect(!fp::decode_probe(unhex("0000000002000000"), bad), "short answer bytes refused");
}

}

void open_refused_follows_each_refusal()
{
    fa::SinkInfo info;
    {
        Rig r(fp::sim_uac2_desc(false));
        expect(!r.sink->open(format(48000), info) && !strcmp(r.sink->error(), fp::kNoDac) && !r.sink->open_refused(),
               "refused: no dac is the route's");
    }
    {
        Rig r(fp::sim_uac2_desc(false));
        r.bus->rates = {32000};
        expect(r.held(), "refused: held at 32000");
        expect(!r.sink->open(format(48000), info) && !strcmp(r.sink->error(), "rate not offered") &&
                   r.sink->open_refused(),
               "refused: a rate not offered is the track's");
        fa::PcmFormat none = format(48000);
        none.channels = 0;
        expect(!r.sink->open(none, info) && !strcmp(r.sink->error(), "channels not supported") &&
                   r.sink->open_refused(),
               "refused: channels not supported is the track's");
    }
    Rig r(fp::sim_uac2_desc(false));
    expect(r.held(), "refused: held");
    expect(r.sink->open(format(48000), info) && !r.sink->open_refused(), "refused: false after a good open");
    during(r, [&]() { r.sink->close(); });
    r.sink->abort();
    expect(!r.sink->open(format(48000), info) && !strcmp(r.sink->error(), "aborted") && !r.sink->open_refused(),
           "refused: aborted is the route's");
}

int main()
{
    rates_play_at_unity();
    unit_before_alt_and_split();
    glide_sends_each_value_once();
    refined_rates();
    control_errors();
    no_device_mid_transfer_is_lost();
    loss_sequence_makes_no_call_after_the_teardown();
    late_packets_count_xruns();
    a_failed_submit_retries_at_the_next_interval();
    pause_replays_the_fade_window();
    drain_ends_unramped();
    dop_markers_hold();
    submits_keep_the_cut_order();
    a_failed_submit_keeps_the_cut_order();
    a_stale_completion_leaves_a_resubmitted_transfer_alone();
    a_stale_feedback_leaves_a_resubmitted_transfer_alone();
    a_flush_drops_a_pending_cut_and_keeps_the_dop_markers();
    a_refused_fade_keeps_the_dop_markers();
    a_pause_with_a_pending_cut_counts_only_frames_on_the_bus();
    a_pending_cut_at_a_drain_sends_the_tail();
    a_refused_submit_past_the_fail_bound_loses_the_sink();
    a_refused_write_adds_nothing_to_the_delay();
    an_aborted_write_counts_nothing();
    a_refusal_that_ends_at_400_ms_is_no_loss();
    a_dac_that_stops_completing_loses_after_the_move_bound();
    a_dac_that_never_completes_loses_after_the_start_bound();
    a_dac_that_completes_one_transfer_and_hangs_loses_at_the_start_bound();
    a_flush_rearms_the_bound();
    completions_with_packet_errors_are_no_loss();
    an_accepted_submit_restarts_the_fail_clock();
    a_transfer_discarded_mid_bus_keeps_the_dop_marker_at_the_join();
    a_missed_packet_before_a_discard_keeps_the_join();
    a_fade_discarded_mid_bus_keeps_the_dop_marker_at_the_join();
    abort_returns_fast();
    teardowns();
    release_during_open();
    nice_comes_back();
    reopen_after_gone();
    a_unit_reset_at_the_alt_is_set_again();
    retunes();
    uac1_open();
    a_hold_racing_a_release();
    answers_decode();
    superspeed();
    open_refused_follows_each_refusal();
    if (!failed)
        printf("usbsink: ok\n");
    return failed;
}
