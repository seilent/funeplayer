#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <memory>
#include <string>
#include <thread>
#include <vector>

#include "aaudio_convert.h"
#include "aaudio_sink.h"
#include "sinkgain.h"

namespace {

int failed = 0;

void fail(const std::string& what)
{
    printf("sink: FAIL %s\n", what.c_str());
    failed = 1;
}

void expect(bool ok, const std::string& what)
{
    if (!ok)
        fail(what);
}

std::string num(int64_t v)
{
    return std::to_string(v);
}

uint32_t lcg(uint32_t& s)
{
    s = s * 1664525u + 1013904223u;
    return s;
}

bool wait_until(const std::function<bool()>& p, int ms)
{
    auto until = std::chrono::steady_clock::now() + std::chrono::milliseconds(ms);
    while (!p()) {
        if (std::chrono::steady_clock::now() >= until)
            return false;
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    return true;
}

int64_t ramped(int64_t x, int64_t num_, int64_t den)
{
    double v = double(x) * double(num_) / double(den);
    return int64_t(std::llround(v));
}

class VecTap : public fp::Tap {
public:
    void add(const void* data, size_t bytes) override
    {
        const uint8_t* p = static_cast<const uint8_t*>(data);
        b.insert(b.end(), p, p + bytes);
    }
    std::vector<uint8_t> b;
};

constexpr int64_t kSliceNs = 10000000;
constexpr int64_t kBoundNs = 4000000000;

class FakeClock : public fp::StreamClock {
public:
    std::atomic<int64_t> t{0}, waited{0};
    std::atomic<int> frozen{0}, waits{0};
    std::atomic<bool> runs{true};

    int64_t now_ns() const override { return t; }
    void wait(int64_t ns) override
    {
        waits++;
        waited += ns;
        if (runs)
            t += ns;
    }
    void wait_on(std::condition_variable& cv, std::unique_lock<std::mutex>& l, int64_t ns) override
    {
        if (frozen > 0)
            t += std::min(ns, kSliceNs);
        cv.wait_for(l, std::chrono::milliseconds(1));
    }
};

struct Tally {
    std::atomic<int> opens{0}, closes{0};
    std::atomic<bool> ended{false};
};

class FakeStream : public fp::OutStream {
public:
    uint32_t max_rate = 384000;
    bool i32 = true;
    uint32_t burst_frames = 192;
    uint32_t cap = 32768;
    int32_t dev = 3;
    int64_t latency = 0;
    int64_t transient = 0, transient_ns = 0;
    bool stuck = false;
    bool fail_next = false;
    bool refuse = false;
    bool hang = false;
    int64_t gone_at = -1;
    int64_t stall_at = -1;
    int64_t idle_ns = 0;
    bool legacy = false, stale = false;
    int64_t block_ns = 5000000000;
    uint32_t xrun = 0;
    int64_t max_timeout = 0;
    int empty = 0, spins = 0;
    int64_t dies_ns = -1;
    bool dies_fail = false;
    int open_ms = 0;
    std::atomic<bool> frozen{false}, fires{false};
    mutable std::atomic<int> touched{0};
    std::shared_ptr<FakeClock> clk = std::make_shared<FakeClock>();
    std::shared_ptr<Tally> tally = std::make_shared<Tally>();

    fp::StreamConfig cfg;
    bool is_open = false, started = false;
    uint32_t got_rate = 0, buf = 0;
    int64_t w = 0, started_at = 0;
    mutable int64_t r = 0, read_at = 0, stall_clock = -1, seen = 0;
    int pauses = 0, flushes = 0, stops = 0, starts = 0;
    std::shared_ptr<std::atomic<bool>> gone;
    std::vector<uint8_t> wire;

    ~FakeStream() override { tally->ended = true; }

    uint32_t fb() const { return cfg.channels * fp::enc_bytes(cfg.enc); }

    int64_t now() const { return clk->t; }

    int64_t lag() const { return now() - started_at < transient_ns ? transient : latency; }

    void catch_up() const
    {
        int64_t at = now();
        int64_t ns = at - seen;
        seen = at;
        if (ns <= 0 || frozen || !started || stuck || at - started_at < idle_ns)
            return;
        int64_t was = r;
        r = std::min(w, r + ns * int64_t(got_rate) / 1000000000);
        if (stall_at >= 0)
            r = std::min(r, stall_at);
        if (r != was)
            read_at = at;
        if (stall_at >= 0 && r == stall_at && stall_clock < 0)
            stall_clock = at;
    }

    void advance(int64_t ns)
    {
        if (clk->runs)
            clk->t += ns;
        catch_up();
    }

    void touch() const
    {
        if (inside_ > 0)
            touched++;
        catch_up();
    }

    bool held(int64_t dies = -1)
    {
        if (!frozen && dies < 0)
            return true;
        int64_t until = dies >= 0 ? now() + dies : -1;
        auto cap_at = std::chrono::steady_clock::now() + std::chrono::seconds(10);
        clk->frozen++;
        inside_++;
        while ((dies >= 0 ? now() < until : frozen.load()) && std::chrono::steady_clock::now() < cap_at)
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        inside_--;
        clk->frozen--;
        seen = now();
        if (fires && gone)
            gone->store(true);
        return dies < 0 || !dies_fail;
    }

    bool open(const fp::StreamConfig& c, std::shared_ptr<std::atomic<bool>> g) override
    {
        touch();
        tally->opens++;
        held();
        if (open_ms)
            std::this_thread::sleep_for(std::chrono::milliseconds(open_ms));
        if (refuse)
            return false;
        cfg = c;
        got_rate = std::min(c.rate, max_rate);
        is_open = true;
        started = false;
        buf = burst_frames * 2;
        w = r = 0;
        gone = std::move(g);
        return true;
    }
    void close() override
    {
        touch();
        held();
        if (is_open)
            tally->closes++;
        is_open = false;
    }
    uint32_t rate() const override
    {
        touch();
        return got_rate;
    }
    int32_t device() const override
    {
        touch();
        return dev;
    }
    uint32_t burst() const override
    {
        touch();
        return burst_frames;
    }
    uint32_t capacity() const override
    {
        touch();
        return cap;
    }
    uint32_t set_buffer(uint32_t frames) override
    {
        touch();
        buf = std::clamp(frames, burst_frames, cap);
        return buf;
    }
    int32_t write(const void* data, uint32_t frames, int64_t timeout_ns) override
    {
        touch();
        if (fail_next) {
            fail_next = false;
            return -1;
        }
        max_timeout = std::max(max_timeout, timeout_ns);
        int64_t room = int64_t(buf) - (w - r);
        if (room <= 0 && timeout_ns > 0 && started) {
            if (stuck)
                std::this_thread::sleep_for(std::chrono::nanoseconds(std::min<int64_t>(timeout_ns, 1000000)));
            advance(legacy && (stuck || (stall_at >= 0 && r == stall_at)) ? block_ns : timeout_ns);
            room = int64_t(buf) - (w - r);
        }
        uint32_t m = uint32_t(std::min<int64_t>(std::max<int64_t>(room, 0), frames));
        if (clk->waits != waits_seen_) {
            waits_seen_ = clk->waits;
            empty = 0;
        }
        if (m == 0 && frames > 0 && started && ++empty > 4) {
            spins++;
            advance(1000000);
        }
        if (m > 0)
            empty = 0;
        if (gone_at >= 0 && w + m >= gone_at) {
            m = uint32_t(std::max<int64_t>(0, gone_at - w));
            gone_at = -1;
            if (gone)
                gone->store(true);
        }
        const uint8_t* p = static_cast<const uint8_t*>(data);
        wire.insert(wire.end(), p, p + size_t(m) * fb());
        w += m;
        return int32_t(m);
    }
    bool start() override
    {
        touch();
        starts++;
        bool ok = held(dies_ns);
        dies_ns = -1;
        if (!ok)
            return false;
        started = true;
        started_at = now();
        seen = started_at;
        return true;
    }
    bool hold(const std::atomic<bool>* quit)
    {
        for (int i = 0; hang && i < 5000 && !(quit && quit->load()); i++)
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        return !hang;
    }
    bool pause(int64_t, const std::atomic<bool>* quit) override
    {
        touch();
        pauses++;
        held();
        started = false;
        return hold(quit);
    }
    bool flush(int64_t, const std::atomic<bool>* quit) override
    {
        touch();
        flushes++;
        held();
        r = w;
        return hold(quit);
    }
    bool stop(int64_t, const std::atomic<bool>* quit) override
    {
        touch();
        stops++;
        held();
        r = w;
        started = false;
        return hold(quit);
    }
    int64_t written() const override
    {
        touch();
        return w;
    }
    int64_t read() const override
    {
        touch();
        return r;
    }
    bool timestamp(int64_t& frame, int64_t& ns) const override
    {
        touch();
        if (!started || r - lag() <= 0)
            return false;
        frame = r - lag();
        ns = stale ? read_at : now();
        return true;
    }
    uint32_t xruns() const override
    {
        touch();
        return xrun;
    }
    bool has_i32() const override { return i32; }
    std::shared_ptr<fp::StreamClock> clock() const override { return clk; }

private:
    std::atomic<int> inside_{0};
    int waits_seen_ = 0;
};

struct Rig {
    FakeStream* s;
    fp::AAudioSink sink;
    Rig() : Rig(new FakeStream()) {}
    explicit Rig(FakeStream* f) : s(f), sink(std::unique_ptr<fp::OutStream>(f)) {}
};

fa::PcmFormat pcm(uint32_t rate, uint8_t channels, uint8_t bits)
{
    fa::PcmFormat f;
    f.rate = rate;
    f.channels = channels;
    f.bits = bits;
    f.bytes = bits <= 16 ? 2 : 4;
    return f;
}

std::vector<int16_t> tone16(uint32_t frames, uint32_t channels, uint32_t seed)
{
    std::vector<int16_t> v(size_t(frames) * channels);
    for (auto& x : v)
        x = int16_t(int32_t(lcg(seed) >> 16) - 32768);
    return v;
}

int16_t s16_at(const std::vector<uint8_t>& b, size_t i)
{
    int16_t v;
    memcpy(&v, b.data() + i * 2, 2);
    return v;
}

void convert_round_trips()
{
    struct Pair {
        fa::OutFormat f;
        fp::Enc e;
        const char* name;
    };
    const Pair pairs[] = {
        {fa::OutFormat::S16, fp::Enc::I16, "S16 to I16"},     {fa::OutFormat::S24, fp::Enc::Float, "S24 to FLOAT"},
        {fa::OutFormat::S24, fp::Enc::I32, "S24 to I32"},     {fa::OutFormat::S24, fp::Enc::I24Packed, "S24 to I24"},
        {fa::OutFormat::S32, fp::Enc::I32, "S32 to I32"},     {fa::OutFormat::S32, fp::Enc::I24Packed, "S32 to I24"},
    };
    uint32_t seed = 7;
    for (const Pair& p : pairs) {
        std::vector<int32_t> in(4096);
        for (size_t i = 0; i < in.size(); i++) {
            int32_t v = int32_t(lcg(seed));
            in[i] = p.f == fa::OutFormat::S16 ? int16_t(v >> 16) : p.f == fa::OutFormat::S24 ? v >> 8 : v;
        }
        int32_t lo = p.f == fa::OutFormat::S16 ? -32768 : p.f == fa::OutFormat::S24 ? -(1 << 23) : INT32_MIN;
        int32_t hi = p.f == fa::OutFormat::S16 ? 32767 : p.f == fa::OutFormat::S24 ? (1 << 23) - 1 : INT32_MAX;
        in[0] = lo;
        in[1] = hi;
        in[2] = 0;
        in[3] = -1;
        in[4] = 1;
        std::vector<uint8_t> src(in.size() * 4), enc(in.size() * 4), back(in.size() * 4);
        for (size_t i = 0; i < in.size(); i++) {
            if (p.f == fa::OutFormat::S16) {
                int16_t v = int16_t(in[i]);
                memcpy(src.data() + i * 2, &v, 2);
            } else {
                memcpy(src.data() + i * 4, &in[i], 4);
            }
        }
        fp::to_enc(src.data(), p.f, uint32_t(in.size()), p.e, enc.data());
        fp::from_enc(enc.data(), p.e, uint32_t(in.size()), p.f, back.data());
        for (size_t i = 0; i < in.size(); i++) {
            int32_t got;
            if (p.f == fa::OutFormat::S16)
                got = s16_at(back, i);
            else
                memcpy(&got, back.data() + i * 4, 4);
            int32_t want = in[i];
            if (p.f == fa::OutFormat::S32 && p.e == fp::Enc::I24Packed)
                want = int32_t(uint32_t(in[i]) & 0xffffff00u);
            if (got != want) {
                fail(std::string(p.name) + ": sample " + num(int64_t(i)) + " " + num(in[i]) + " back " + num(got) +
                     ", want " + num(want));
                break;
            }
        }
    }
    struct Typed {
        int32_t in, back;
    };
    const Typed floats[] = {
        {2147483647, 2147483647},   {2147483584, 2147483647}, {2147483520, 2147483520}, {1073741825, 1073741824},
        {16777215, 16777215},       {16777217, 16777216},     {16777219, 16777220},     {0, 0},
        {-1, -1},                   {-16777217, -16777216},   {INT32_MIN, INT32_MIN},
    };
    for (const Typed& t : floats) {
        float f = 0;
        int32_t back = 0;
        fp::to_enc(&t.in, fa::OutFormat::S32, 1, fp::Enc::Float, &f);
        fp::from_enc(&f, fp::Enc::Float, 1, fa::OutFormat::S32, &back);
        expect(back == t.back, "S32 to FLOAT: " + num(t.in) + " back " + num(back) + ", want " + num(t.back));
    }
    int32_t top = (1 << 23) - 1, neg = -1;
    uint8_t packed[6];
    int32_t two[2] = {top, neg};
    fp::to_enc(two, fa::OutFormat::S24, 2, fp::Enc::I24Packed, packed);
    expect(packed[0] == 0xff && packed[1] == 0xff && packed[2] == 0x7f && packed[3] == 0xff && packed[4] == 0xff &&
               packed[5] == 0xff,
           "I24 packs little endian");
    float fl[2];
    fp::to_enc(two, fa::OutFormat::S24, 2, fp::Enc::Float, fl);
    expect(fl[0] == float(8388607.0 / 8388608.0) && fl[1] == float(-1.0 / 8388608.0), "S24 to FLOAT scale");
}

void gain_math()
{
    expect(fp::gain_q29(255) == (1 << 29), "unity index is 1 << 29");
    expect(std::abs(int64_t(fp::gain_q29(215)) * 10 - (int64_t(1) << 29)) <= 10, "40 indexes are 20 dB");
    expect(fp::gain_q29(300) == fp::gain_q29(255) && fp::gain_q29(-3) == fp::gain_q29(0), "index clamped");
    for (int i = 1; i <= 255; i++)
        if (fp::gain_q29(i) <= fp::gain_q29(i - 1)) {
            fail("gain rises with the index at " + num(i));
            break;
        }

    fp::Glide g;
    g.reset(255);
    g.aim(195);
    int ticks = 0;
    while (g.tick()) {
        ticks++;
        if (g.at() != 255 - 4 * ticks) {
            fail("glide 255 to 195 at tick " + num(ticks) + ": " + num(g.at()));
            break;
        }
    }
    expect(ticks == 15 && g.at() == 195, "glide 255 to 195 takes 15 ticks of 4, took " + num(ticks));
    g.aim(205);
    ticks = 0;
    while (g.tick())
        ticks++;
    expect(ticks == 10 && g.at() == 205, "glide 195 to 205 takes 10 ticks of 1, took " + num(ticks));
}

void gain_ramp_in()
{
    fp::Gain g;
    g.setup(1000, 255);
    expect(!g.unity(), "a new gain ramps in");
    std::vector<int16_t> v(60 * 2, 10000);
    g.run(v.data(), fa::OutFormat::S16, 60, 2);
    for (uint32_t k = 0; k < 60; k++) {
        int64_t want = k < 30 ? ramped(10000, k, 30) : 10000;
        if (std::abs(v[k * 2] - want) > 1 || v[k * 2] != v[k * 2 + 1]) {
            fail("ramp in frame " + num(k) + ": " + num(v[k * 2]) + ", want " + num(want));
            break;
        }
    }
    expect(v[0] == 0, "the ramp starts from silence");
    expect(g.unity(), "unity after 30 ms");
    std::vector<int16_t> u(16, 1234);
    g.run(u.data(), fa::OutFormat::S16, 8, 2);
    expect(std::all_of(u.begin(), u.end(), [](int16_t x) { return x == 1234; }), "unity leaves frames untouched");
    g.restart();
    expect(!g.unity(), "a restart ramps in again");
}

void gain_glides()
{
    fp::Gain g;
    g.setup(1000, 255);
    std::vector<int32_t> skip(30 * 2, 0);
    g.run(skip.data(), fa::OutFormat::S32, 30, 2);
    g.aim(251);
    const int32_t x = 1 << 30;
    std::vector<int32_t> v(100 * 2, x);
    g.run(v.data(), fa::OutFormat::S32, 100, 2);
    for (int t = 0; t <= 4; t++) {
        int64_t want = (int64_t(x) * fp::gain_q29(255 - t) + (int64_t(1) << 28)) >> 29;
        uint32_t k = uint32_t(t * 20);
        if (std::abs(v[k * 2] - want) > 1)
            fail("glide frame " + num(k) + ": " + num(v[k * 2]) + ", want " + num(want));
    }
    for (uint32_t k = 1; k < 100; k++)
        if (v[k * 2] > v[(k - 1) * 2]) {
            fail("glide falls at frame " + num(k));
            break;
        }
    expect(g.index() == 251, "glide lands at 251, at " + num(g.index()));
    int64_t land = (int64_t(x) * fp::gain_q29(251) + (int64_t(1) << 28)) >> 29;
    expect(v[99 * 2] == land, "glide holds the target level");
}

void gain_fades()
{
    fp::Gain g;
    g.setup(1000, 255);
    std::vector<int16_t> skip(30, 0);
    g.run(skip.data(), fa::OutFormat::S16, 30, 1);
    std::vector<int16_t> v(10, -20000);
    g.run(v.data(), fa::OutFormat::S16, 4, 1, 10, 0);
    g.run(v.data() + 4, fa::OutFormat::S16, 6, 1, 10, 4);
    for (int64_t k = 0; k < 10; k++)
        if (std::abs(v[size_t(k)] - ramped(-20000, 9 - k, 10)) > 1)
            fail("fade frame " + num(k) + ": " + num(v[size_t(k)]));
    expect(v[9] == 0, "a fade ends in silence");
}

void opens_formats()
{
    struct Case {
        uint8_t bits;
        bool dsp, i32, packed;
        fa::OutFormat f;
        fp::Enc e;
        const char* name;
    };
    const Case cases[] = {
        {16, false, true, false, fa::OutFormat::S16, fp::Enc::I16, "16 bit, dsp off"},
        {16, true, true, false, fa::OutFormat::S32, fp::Enc::I32, "16 bit, dsp on"},
        {24, false, true, false, fa::OutFormat::S32, fp::Enc::I32, "24 bit, api 31"},
        {24, false, false, false, fa::OutFormat::S24, fp::Enc::Float, "24 bit, before api 31"},
        {16, true, false, false, fa::OutFormat::S24, fp::Enc::Float, "16 bit, dsp on, before api 31"},
        {24, false, true, true, fa::OutFormat::S24, fp::Enc::I24Packed, "24 bit, packed mixer attributes"},
    };
    for (const Case& c : cases) {
        Rig r;
        r.s->i32 = c.i32;
        r.sink.set_dsp(c.dsp);
        r.sink.set_copy_ramp(c.packed);
        r.sink.set_route_enc(c.packed, fp::Enc::I24Packed);
        fa::SinkInfo info;
        if (!r.sink.open(pcm(44100, 2, c.bits), info)) {
            fail(std::string(c.name) + ": open failed");
            continue;
        }
        expect(info.format == c.f && r.sink.encoding() == c.e && r.s->cfg.enc == c.e, std::string(c.name) + ": format");
        expect(info.channels == 2 && r.sink.out_rate() == 44100 && !r.sink.resampled(), std::string(c.name) + ": rate");
    }
    Rig r;
    fa::SinkInfo info;
    expect(r.sink.open(pcm(44100, 1, 16), info) && info.channels == 2 && r.s->cfg.channels == 2,
           "a mono input opens 2 channels");
    fa::PcmFormat dop = pcm(176400, 2, 24);
    dop.pad = fa::kDopFlag;
    expect(!r.sink.open(dop, info), "DoP never opens on an Android route");

    FakeStream* f = new FakeStream();
    f->max_rate = 96000;
    Rig b(f);
    b.sink.set_copy_ramp(true);
    b.sink.set_route_enc(true, fp::Enc::I32);
    expect(b.sink.open(pcm(44100, 1, 16), info) && info.channels == 1 && f->cfg.channels == 1 && f->tally->opens == 1,
           "bit perfect: a mono input opens mono with no probe");
    expect(b.sink.open(pcm(96000, 2, 24), info) && b.sink.out_rate() == 96000 && !b.sink.resampled(),
           "bit perfect: the input rate opens as it is");
    expect(!b.sink.open(pcm(192000, 2, 24), info) && std::string(b.sink.error()) == "rate refined away",
           "bit perfect: an input the stream cannot open fails, never downsampled");

    FakeStream* m = new FakeStream();
    m->max_rate = 96000;
    Rig x(m);
    x.sink.set_copy_ramp(true);
    expect(x.sink.open(pcm(44100, 1, 16), info) && info.channels == 2 && m->cfg.enc == fp::Enc::I16,
           "bit perfect with no route encoding: a mono input opens 2 channels as on the system route");
    int opens = m->tally->opens;
    expect(x.sink.open(pcm(192000, 2, 24), info) && m->tally->opens > opens + 1 && x.sink.out_rate() == 96000 &&
               x.sink.resampled(),
           "bit perfect with no route encoding: the ceiling probed and the stage on above it");
    x.sink.set_route_enc(true, fp::Enc::I24Packed);
    expect(x.sink.open(pcm(44100, 2, 16), info) && m->cfg.enc == fp::Enc::I24Packed && info.format == fa::OutFormat::S24,
           "bit perfect with a route encoding: a 16 bit source widened to it");
}

void ceiling_rules()
{
    struct Case {
        uint32_t in, out;
    };
    const Case cases[] = {{44100, 44100}, {96000, 96000}, {176400, 88200}, {192000, 96000},
                          {352800, 88200}, {384000, 96000}};
    for (const Case& c : cases) {
        FakeStream* f = new FakeStream();
        f->max_rate = 96000;
        Rig r(f);
        fa::SinkInfo info;
        if (!r.sink.open(pcm(c.in, 2, 24), info)) {
            fail("ceiling 96000: " + num(c.in) + " refused");
            continue;
        }
        expect(r.sink.out_rate() == c.out && r.sink.resampled() == (c.out != c.in),
               "ceiling 96000: " + num(c.in) + " opens " + num(r.sink.out_rate()) + ", want " + num(c.out));
        uint32_t down = c.in / c.out;
        expect(info.buffer == r.sink.buffer_frames() * down, "ceiling 96000: " + num(c.in) + " buffer in input frames");
    }
    FakeStream* f = new FakeStream();
    f->max_rate = 48000;
    Rig r(f);
    fa::SinkInfo info;
    expect(r.sink.open(pcm(44100, 2, 16), info) && f->tally->opens == 1 && r.sink.out_rate() == 44100,
           "48000 and under open with no probe");
    expect(r.sink.open(pcm(192000, 2, 24), info) && r.sink.out_rate() == 48000, "ceiling 48000: 192000 opens 48000");
    int opens = f->tally->opens;
    r.sink.close();
    expect(r.sink.open(pcm(176400, 2, 24), info) && r.sink.out_rate() == 44100 && f->tally->opens == opens + 2,
           "the ceiling is kept per device: one open at the input rate, one at the quarter");
    expect(!r.sink.open(pcm(384000, 2, 24), info) && std::string(r.sink.error()) == "rate above the ceiling",
           "ceiling 48000: 384000 has no standard rate at a half or a quarter under it");
    expect(!r.sink.resampled(), "a refused open leaves the stage off");
    expect(r.sink.open(pcm(88200, 2, 24), info) && r.sink.out_rate() == 44100, "ceiling 48000: 88200 halves");
    f->dev = 4;
    f->max_rate = 384000;
    int before = f->tally->opens;
    expect(r.sink.open(pcm(192000, 2, 24), info) && r.sink.out_rate() == 192000 && f->tally->opens > before + 1,
           "another device is probed again");
}

void ramps_in_on_the_system_route()
{
    Rig r;
    VecTap in, out;
    r.sink.set_taps(&in, &out);
    fa::SinkInfo info;
    if (!r.sink.open(pcm(48000, 2, 16), info)) {
        fail("system route: open failed");
        return;
    }
    std::vector<int16_t> t = tone16(4096, 2, 11);
    expect(r.sink.write(t.data(), 4096) == 4096, "system route: write");
    expect(r.s->wire.size() == size_t(4096) * 4, "system route: every frame reaches the stream");
    const uint32_t ramp = 48000 * 30 / 1000;
    for (uint32_t k = 0; k < 4096 && k * 4 < r.s->wire.size(); k++)
        for (uint32_t c = 0; c < 2; c++) {
            int64_t x = t[k * 2 + c], got = s16_at(r.s->wire, k * 2 + c);
            bool ok = k < ramp ? std::abs(got - ramped(x, k, ramp)) <= 1 : got == x;
            if (!ok) {
                fail("system route frame " + num(k) + ": " + num(got) + " from " + num(x));
                k = 4096;
                break;
            }
        }
    expect(in.b.size() == t.size() * 2 && !memcmp(in.b.data(), t.data(), in.b.size()), "InTap holds the engine bytes");
    expect(out.b == r.s->wire, "OutTap holds the stream bytes");
    expect(r.s->starts == 1 && r.s->started, "the stream starts once its buffer is full");
    r.sink.flush();
    expect(r.s->pauses == 1 && r.s->flushes == 1 && r.s->stops == 0 && !r.s->started && r.s->starts == 1,
           "system flush pauses and flushes and leaves the stream unstarted");
    size_t at = r.s->wire.size();
    expect(r.sink.write(t.data(), 64) == 64 && s16_at(r.s->wire, at / 2) == 0, "a flush ramps in again");
    expect(!r.s->started, "a write that fits the buffer does not start the stream");
    r.sink.close();
    expect(r.s->pauses == 2 && r.s->flushes == 2 && r.s->stops == 0 && !r.s->is_open, "system close pauses and flushes");
}

void holds_back_on_the_copy_route()
{
    Rig r;
    r.sink.set_copy_ramp(true);
    r.sink.set_route_enc(true, fp::Enc::I16);
    VecTap out;
    r.sink.set_taps(nullptr, &out);
    fa::SinkInfo info;
    if (!r.sink.open(pcm(48000, 2, 16), info)) {
        fail("copy route: open failed");
        return;
    }
    const uint32_t hold = 48000 * 30 / 1000;
    std::vector<int16_t> t = tone16(4096, 2, 23);
    for (uint32_t done = 0; done < 4096; done += 512)
        r.sink.write(t.data() + done * 2, 512);
    expect(r.s->wire.size() == size_t(4096 - hold) * 4 && r.sink.held_frames() == hold,
           "copy route: the newest 30 ms are held, wire " + num(int64_t(r.s->wire.size() / 4)));
    uint32_t delay = 0;
    timespec ts{};
    r.sink.position(delay, ts);
    int64_t presented = r.s->r - r.s->latency;
    expect(int64_t(delay) == r.s->w - std::max<int64_t>(0, std::min(presented, r.s->w)) + hold,
           "copy route: the delay counts the held frames, " + num(delay));
    r.sink.close();
    expect(r.s->wire.size() == size_t(4096) * 4, "copy route: a close plays every frame once");
    for (uint32_t k = 0; k < 4096; k++) {
        int64_t x = t[k * 2], got = s16_at(r.s->wire, k * 2);
        uint32_t f = k - (4096 - hold);
        bool ok = k < 4096 - hold ? (k < hold ? std::abs(got - ramped(x, k, hold)) <= 1 : got == x)
                                  : std::abs(got - ramped(x, hold - 1 - f, hold)) <= 1;
        if (!ok) {
            fail("copy route frame " + num(k) + ": " + num(got) + " from " + num(x));
            break;
        }
    }
    expect(s16_at(r.s->wire, 4095 * 2) == 0, "copy route: the close fades to silence");
    expect(r.s->stops == 1 && r.s->pauses == 0 && r.s->flushes == 0, "copy route: a close stops, never pauses");
    expect(out.b == r.s->wire, "copy route: OutTap holds the stream bytes");
}

void drains()
{
    for (bool copy : {false, true}) {
        Rig r;
        r.sink.set_copy_ramp(copy);
        r.sink.set_route_enc(copy, fp::Enc::I16);
        fa::SinkInfo info;
        r.sink.open(pcm(48000, 2, 16), info);
        std::vector<int16_t> t = tone16(4096, 2, 31);
        r.sink.write(t.data(), 4096);
        r.sink.drain();
        std::string name = copy ? "copy route drain" : "system route drain";
        expect(r.s->wire.size() == size_t(4096) * 4, name + ": every frame written");
        expect(s16_at(r.s->wire, 4095 * 2) == t[4095 * 2], name + ": the track ends on its last frame");
        expect(r.s->stops == 1, name + ": stops after the held frames");
        r.sink.close();
        expect(r.s->stops == 1 && r.s->pauses == 0 && r.s->wire.size() == size_t(4096) * 4,
               name + ": a close after a drain writes nothing more");
    }
}

void loses_output()
{
    Rig r;
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(48, 2, 41);
    expect(r.sink.write(t.data(), 48) == 48 && !r.sink.stalled(), "lost: plays first");
    r.s->gone->store(true);
    expect(r.sink.stalled() && !r.sink.rerouted(), "lost: a disconnect stalls the sink");
    expect(r.sink.disconnected(), "lost: a disconnect says disconnected");
    size_t wire = r.s->wire.size();
    expect(r.sink.write(t.data(), 48) == -1 && r.s->wire.size() == wire, "lost: a write while lost writes nothing");
    expect(r.sink.open(pcm(48000, 2, 16), info) && !r.sink.stalled(), "lost: open clears the flag");
    expect(!r.sink.disconnected(), "lost: open clears disconnected");
    r.s->fail_next = true;
    expect(r.sink.write(t.data(), 48) == -1 && r.sink.stalled() && !r.sink.rerouted(),
           "lost: a write error stalls the sink");
    expect(!r.sink.disconnected(), "lost: a write error is no disconnect");

    r.sink.open(pcm(48000, 2, 16), info);
    r.sink.set_reroute(true);
    r.s->gone->store(true);
    expect(r.sink.stalled() && r.sink.rerouted(), "reroute: a disconnect inside a tagged reroute stalls and says so");
    uint32_t delay = 0;
    timespec ts{};
    r.sink.position(delay, ts);
    r.sink.set_reroute(false);
    expect(r.sink.rerouted(), "reroute: position latches the reroute at the loss");
    r.sink.open(pcm(48000, 2, 16), info);
    expect(!r.sink.stalled() && !r.sink.rerouted(), "reroute: open clears both");
}

void reroutes_mid_chunk()
{
    Rig r;
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> warm = tone16(4096, 2, 43);
    r.sink.write(warm.data(), 4096);
    r.sink.set_reroute(true);
    int opens = r.s->tally->opens;
    size_t at = r.s->wire.size();
    r.s->gone_at = r.s->w + 100;
    std::vector<int16_t> loud(1024 * 2, 20000);
    expect(r.sink.write(loud.data(), 1024) == 100,
           "reroute: the write that meets the disconnect returns the 100 frames the stream took");
    expect(r.sink.stalled() && r.sink.rerouted() && r.s->tally->opens == opens,
           "reroute: the sink stalls and reports the reroute, it never reopens itself");
    expect(r.s->wire.size() == at + size_t(100) * 4, "reroute: only the frames before the disconnect were written");
    uint32_t delay = 0;
    timespec ts{};
    r.sink.position(delay, ts);
    int64_t unplayed = r.s->w - r.s->r;
    expect(int64_t(delay) == unplayed,
           "reroute: the delay holds only the frames the stream took, " + num(delay) + " for " + num(unplayed));
    size_t lost = r.s->wire.size();
    expect(r.sink.write(loud.data(), 1024) == -1 && r.s->wire.size() == lost,
           "reroute: no frame of the chunk reaches any stream after it");
    r.sink.position(delay, ts);
    expect(int64_t(delay) == unplayed, "reroute: a write while stalled adds nothing, " + num(delay));
    r.sink.set_reroute(false);
    expect(r.sink.open(pcm(48000, 2, 16), info) && r.s->tally->opens == opens + 1 && !r.sink.stalled(),
           "reroute: the next open is the new stream");
    size_t fresh = r.s->wire.size();
    expect(r.sink.write(loud.data(), 64) == 64 && r.s->wire.size() == fresh + size_t(64) * 4,
           "reroute: the new stream takes the next frames");
    expect(s16_at(r.s->wire, fresh / 2) == 0 && s16_at(r.s->wire, fresh / 2 + 2) > 0 &&
               s16_at(r.s->wire, fresh / 2 + 2) < 20000,
           "reroute: the new stream ramps in from 0");
}

void stalls()
{
    FakeStream* f = new FakeStream();
    f->stall_at = 2000;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(8192, 2, 47);
    int took = r.sink.write(t.data(), 8192);
    expect(took > 0 && took < 8192 && int64_t(took) == f->w && r.sink.stalled() && !r.sink.rerouted(),
           "stall: a stream that stops consuming sets the sink lost, the write returns the " + num(took) +
               " frames it took");
    expect(!r.sink.disconnected(), "stall: a stall is no disconnect");
    int64_t still = f->now() - f->stall_clock;
    expect(still > 2000000000 && still <= 2000000000 + 20000000,
           "stall: lost once the 2 s floor passed with no progress, after " + num(still) + " ns");

    FakeStream* g = new FakeStream();
    g->idle_ns = 300000000;
    Rig q(g);
    q.sink.open(pcm(48000, 2, 16), info);
    expect(q.sink.write(t.data(), 8192) == 8192 && !q.sink.stalled() && g->now() >= 300000000,
           "stall: a stream that takes 300 ms to start consuming is no loss");

    FakeStream* k = new FakeStream();
    k->latency = 1000;
    Rig m(k);
    m.sink.open(pcm(32000, 2, 16), info);
    std::vector<int16_t> c = tone16(1024, 2, 49);
    for (int i = 0; i < 64; i++)
        m.sink.write(c.data(), 1024);
    expect(m.sink.latency_frames() == 1000 && m.sink.buffer_frames() == 32768 - 512 - 1000,
           "stall: L kept at 32000, B " + num(m.sink.buffer_frames()));
    k->stall_at = k->r;
    k->stall_clock = k->now();
    int64_t t0 = k->now();
    int n = 0;
    while (n++ < 200 && m.sink.write(c.data(), 1024) == 1024) {
    }
    int64_t gap = k->now() - t0;
    expect(m.sink.stalled() && gap > 2000000000 && gap <= 2000000000 + 20000000,
           "stall: with L kept the 1108 ms bound is under the 2 s floor, lost after " + num(gap) + " ns");
}

void writes_without_blocking()
{
    for (bool legacy : {false, true}) {
        const std::string tag = legacy ? "legacy: " : "plain: ";
        FakeStream* f = new FakeStream();
        f->legacy = legacy;
        f->stall_at = 4000;
        Rig r(f);
        fa::SinkInfo info;
        r.sink.open(pcm(48000, 2, 16), info);
        std::vector<int16_t> t = tone16(8192, 2, 91);
        int took = r.sink.write(t.data(), 8192);
        int64_t wait = int64_t(f->burst_frames) * 1000000000 / 48000;
        int64_t lost = f->now() - f->stall_clock;
        expect(took > 0 && took < 8192 && int64_t(took) == f->w && r.sink.stalled(),
               tag + "a stream that stops reading is lost, the write returns the " + num(took) + " frames it took");
        expect(lost > 2000000000 && lost <= 2000000000 + 2 * wait,
               tag + "lost 2 s plus at most two waits after the last frame read, after " + num(lost) + " ns");
        expect(f->max_timeout == 0, tag + "every write takes timeout 0, the most given " + num(f->max_timeout));
    }
}

void waits_between_empty_writes()
{
    FakeStream* f = new FakeStream();
    f->stall_at = 2000;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(8192, 2, 93);
    r.sink.write(t.data(), 8192);
    int64_t wait = int64_t(f->burst_frames) * 1000000000 / 48000;
    expect(r.sink.stalled() && f->clk->waits > 0, "spin: the stall is lost after " + num(f->clk->waits) + " waits");
    expect(f->spins == 0, "spin: every empty write is followed by a wait, " + num(f->spins) + " in a row past four");
    expect(f->clk->waited == int64_t(f->clk->waits) * wait,
           "spin: each wait is one burst, " + num(f->clk->waited) + " ns over " + num(f->clk->waits) + " waits");
}

void a_stall_keeps_the_unread_frames()
{
    FakeStream* f = new FakeStream();
    f->stale = true;
    f->stall_at = 2000;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(8192, 2, 95);
    r.sink.write(t.data(), 8192);
    uint32_t delay = 0;
    timespec ts{};
    r.sink.position(delay, ts);
    int64_t unread = f->w - f->r;
    expect(r.sink.stalled() && unread > 0 && int64_t(delay) == unread,
           "stale: after the loss the delay is the frames never read, " + num(delay) + " for " + num(unread));
}

void a_refused_write_adds_nothing_to_the_delay()
{
    FakeStream* f = new FakeStream();
    f->stall_at = 2000;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(8192, 2, 59);
    int took = r.sink.write(t.data(), 8192);
    uint32_t delay = 0;
    timespec ts{};
    r.sink.position(delay, ts);
    int64_t unplayed = f->w - f->r;
    expect(r.sink.stalled() && unplayed > 0 && int64_t(delay) == unplayed,
           "refused: the delay is the taken frames less what played, " + num(delay) + " for " + num(unplayed));
    expect(r.sink.write(t.data(), 1024) == -1 && f->w == int64_t(took),
           "refused: a write after the loss takes nothing");
    r.sink.position(delay, ts);
    expect(int64_t(delay) == unplayed,
           "refused: and adds nothing to the delay, " + num(delay) + " for " + num(unplayed));
}

void waits_end_on_abort()
{
    for (bool drain : {true, false}) {
        FakeStream* f = new FakeStream();
        Rig r(f);
        fa::SinkInfo info;
        r.sink.open(pcm(48000, 2, 16), info);
        std::vector<int16_t> t = tone16(4096, 2, 61);
        r.sink.write(t.data(), 4096);
        f->hang = true;
        auto t0 = std::chrono::steady_clock::now();
        std::thread w([&]() {
            if (drain)
                r.sink.drain();
            else
                r.sink.flush();
        });
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
        r.sink.abort();
        w.join();
        auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
        expect(ms < 200 && !r.sink.stalled(),
               std::string(drain ? "drain" : "flush") + ": abort ends the wait at once and marks no job out, " +
                   num(ms) + " ms");
    }
}

void aborts()
{
    FakeStream* f = new FakeStream();
    f->stuck = true;
    f->clk->runs = false;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(8192, 2, 53);
    std::atomic<int> got{1};
    std::thread w([&]() { got = r.sink.write(t.data(), 8192); });
    std::this_thread::sleep_for(std::chrono::milliseconds(30));
    auto t0 = std::chrono::steady_clock::now();
    r.sink.abort();
    w.join();
    auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
    uint32_t delay = 1;
    timespec ts{};
    r.sink.position(delay, ts);
    expect(got == -1 && delay == 0, "abort: a blocked write fails and counts nothing, delay " + num(delay));
    expect(ms < 100, "abort: the write returns within one timeout, " + num(ms) + " ms");
    expect(!r.sink.stalled(), "abort: no job is marked out");
    expect(!r.sink.open(pcm(48000, 2, 16), info), "abort: a later open fails at once");

    FakeStream* g = new FakeStream();
    g->frozen = true;
    Rig q(g);
    fa::SinkInfo late;
    std::atomic<bool> opened{true};
    std::thread o([&]() { opened = q.sink.open(pcm(48000, 2, 16), late); });
    bool frozen = wait_until([&]() { return g->clk->frozen > 0; }, 1000);
    t0 = std::chrono::steady_clock::now();
    q.sink.abort();
    o.join();
    ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
    expect(frozen && !opened && ms < 100 && std::string(q.sink.error()) == "aborted" && !q.sink.stalled(),
           "abort: an open waiting on a frozen server ends at once and marks no job out, " + num(ms) + " ms");
    g->frozen = false;
}

void server_calls_end_at_their_bound()
{
    FakeStream* f = new FakeStream();
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(1024, 2, 97);
    for (int i = 0; i < 48; i++)
        r.sink.write(t.data(), 1024);
    expect(r.sink.buffer_frames() == 32768 - 1024, "bound: premise, L kept, B " + num(r.sink.buffer_frames()));
    f->xrun = 3;
    expect(r.sink.xruns() == 3, "bound: premise, xruns reads the stream's 3 while it is home");
    int64_t state = (f->w - f->r) * 1000000000 / 48000 + 100000000;
    f->frozen = true;
    int64_t t0 = f->now();
    bool flushed = r.sink.flush();
    int64_t took = f->now() - t0;
    expect(flushed && r.sink.stalled() && took >= kBoundNs + state && took < kBoundNs + state + kSliceNs,
           "bound: a frozen flush returns 4 s plus its state wait later with the sink lost, after " + num(took) +
               " ns");
    int64_t t1 = f->now();
    uint32_t delay = 0;
    timespec ts{};
    r.sink.flush();
    uint32_t away = r.sink.xruns();
    r.sink.position(delay, ts);
    int32_t dev = r.sink.device();
    r.sink.close();
    uint32_t closed = r.sink.xruns();
    expect(f->now() == t1 && dev == 3 && away == 3 && closed == 3 && f->touched == 0,
           "bound: a second flush, xruns, position, device and close answer at once with no stream call, " +
               num(f->touched) + " calls, xruns " + num(away) + " and " + num(closed) + " after the close");
    f->frozen = false;
    expect(wait_until([&]() { return f->tally->closes == 1; }, 2000), "bound: thawed, the keeper closes the stream");
    int opens = f->tally->opens;
    expect(wait_until([&]() { return r.sink.open(pcm(48000, 2, 16), info); }, 2000) && f->tally->opens == opens + 1,
           "bound: and the next open opens");
}

void a_stalled_close_does_not_wait()
{
    FakeStream* f = new FakeStream();
    f->stall_at = 2000;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(8192, 2, 99);
    r.sink.write(t.data(), 8192);
    expect(r.sink.stalled(), "stalled close: premise, the stall is a loss");
    f->frozen = true;
    int opens = f->tally->opens;
    int64_t t0 = f->now();
    r.sink.close();
    expect(f->now() == t0, "stalled close: close returns at once while frozen");
    bool opened = r.sink.open(pcm(48000, 2, 16), info);
    int64_t took = f->now() - t0;
    expect(!opened && std::string(r.sink.error()) == "output did not answer" && !r.sink.open_refused() &&
               took >= kBoundNs && took < kBoundNs + kSliceNs,
           "stalled close: an open queued behind it refuses as the route's at 4 s, after " + num(took) + " ns");
    int64_t t1 = f->now();
    opened = r.sink.open(pcm(48000, 2, 16), info);
    expect(!opened && std::string(r.sink.error()) == "output did not answer" && f->now() == t1,
           "stalled close: a second open refuses at once");
    f->frozen = false;
    expect(wait_until([&]() { return f->tally->closes == 1; }, 2000),
           "stalled close: thawed, the stub counts the close");
    expect(wait_until([&]() { return r.sink.open(pcm(48000, 2, 16), info); }, 2000) && f->tally->opens == opens + 1,
           "stalled close: the queued open never ran, and once the queue drains the next open opens");
}

void a_late_open_is_closed_by_the_keeper()
{
    FakeStream* f = new FakeStream();
    f->frozen = true;
    Rig r(f);
    fa::SinkInfo info;
    expect(!r.sink.open(pcm(48000, 2, 16), info) && std::string(r.sink.error()) == "output did not answer",
           "late open: an open past its bound refuses");
    f->frozen = false;
    expect(wait_until([&]() { return f->tally->closes == 1; }, 2000) && f->tally->opens == 1,
           "late open: thawed, the stub counts its open and close");
}

void a_death_android_restores_shows_nothing()
{
    for (bool fails : {false, true}) {
        const std::string tag = fails ? "death, start fails: " : "death, start back: ";
        FakeStream* f = new FakeStream();
        f->dies_ns = 2700000000;
        f->dies_fail = fails;
        f->fires = fails;
        Rig r(f);
        fa::SinkInfo info;
        r.sink.open(pcm(48000, 2, 16), info);
        std::vector<int16_t> t = tone16(4096, 2, 103);
        int64_t t0 = f->now();
        int took = r.sink.write(t.data(), 4096);
        int64_t at = f->now() - t0;
        if (!fails)
            expect(took == 4096 && !r.sink.stalled() && f->started && at >= 2700000000 && at < kBoundNs,
                   tag + "a start back at 2.7 s ends done with no loss, after " + num(at) + " ns");
        else
            expect(r.sink.stalled() && r.sink.disconnected() && at < kBoundNs,
                   tag + "a start failing at 2.7 s with the error callback is a disconnect");
    }
}

void a_sink_destroyed_with_a_job_out()
{
    FakeStream* f = new FakeStream();
    std::shared_ptr<FakeClock> clk = f->clk;
    std::shared_ptr<Tally> tally = f->tally;
    fp::AAudioSink* sink = new fp::AAudioSink(std::unique_ptr<fp::OutStream>(f));
    fa::SinkInfo info;
    sink->open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(4096, 2, 105);
    sink->write(t.data(), 4096);
    int64_t state = 2 * int64_t(sink->buffer_frames()) * 1000000000 / 48000 + 200000000;
    f->frozen = true;
    f->fires = true;
    int64_t t0 = clk->t;
    delete sink;
    int64_t took = clk->t - t0;
    expect(took >= kBoundNs + state && took < kBoundNs + state + kSliceNs && tally->closes == 0,
           "destroyed: back at the pause's bound with its close handed off, after " + num(took) + " ns");
    f->frozen = false;
    expect(wait_until([&]() { return tally->ended.load(); }, 2000) && tally->opens == 1 && tally->closes == 1,
           "destroyed: thawed, the close job ends the stream after one open and one close");

    FakeStream* h = new FakeStream();
    h->stall_at = 2000;
    std::shared_ptr<FakeClock> hc = h->clk;
    std::shared_ptr<Tally> two = h->tally;
    fp::AAudioSink* d = new fp::AAudioSink(std::unique_ptr<fp::OutStream>(h));
    d->open(pcm(48000, 2, 16), info);
    std::vector<int16_t> u = tone16(8192, 2, 107);
    d->write(u.data(), 8192);
    expect(d->stalled(), "stalled destroyed: premise, the stall is a loss");
    h->frozen = true;
    d->close();
    expect(wait_until([&]() { return hc->frozen > 0; }, 1000), "stalled destroyed: premise, the close is frozen");
    delete d;
    expect(two->closes == 0 && !two->ended, "stalled destroyed: the sink is gone with both closes queued");
    h->frozen = false;
    expect(wait_until([&]() { return two->ended.load(); }, 2000) && two->closes == 1,
           "stalled destroyed: thawed, the stream ends after its one close");

    FakeStream* g = new FakeStream();
    g->open_ms = 30;
    std::shared_ptr<Tally> live = g->tally;
    fp::AAudioSink* s = new fp::AAudioSink(std::unique_ptr<fp::OutStream>(g));
    fa::SinkInfo late;
    std::thread o([&]() { s->open(pcm(48000, 2, 16), late); });
    expect(wait_until([&]() { return live->opens == 1; }, 1000), "aborted: premise, the open is live in the stub");
    s->abort();
    o.join();
    delete s;
    expect(live->opens == 1 && live->closes == 1,
           "aborted: a sink destroyed during a live open returns after the stub counted its open and close");
    expect(wait_until([&]() { return live->ended.load(); }, 2000), "aborted: the stream ends");
}

void waits()
{
    Rig r;
    std::atomic<bool> answered{false};
    auto t0 = std::chrono::steady_clock::now();
    std::thread a([&]() {
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
        answered = true;
        r.sink.signal();
    });
    bool ok = r.sink.wait_for([&]() { return answered.load(); }, 10000000000);
    a.join();
    auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
    expect(ok && ms < 1000, "wait: an answer ends the wait, " + num(ms) + " ms");
    expect(!r.sink.wait_for([]() { return false; }, 20000000), "wait: a timeout ends the wait unanswered");

    std::atomic<bool> got{true};
    t0 = std::chrono::steady_clock::now();
    std::thread w([&]() { got = r.sink.wait_for([]() { return false; }, 10000000000); });
    std::this_thread::sleep_for(std::chrono::milliseconds(20));
    r.sink.abort();
    w.join();
    ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
    expect(!got && ms < 1000, "wait: abort ends a wait, " + num(ms) + " ms");
    expect(!r.sink.wait_for([]() { return true; }, 10000000), "wait: an aborted sink waits for nothing");
}

void measures_latency()
{
    FakeStream* f = new FakeStream();
    f->latency = 1000;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    expect(r.sink.buffer_frames() == 384, "latency: opens at two bursts, " + num(r.sink.buffer_frames()));
    std::vector<int16_t> t = tone16(1024, 2, 61);
    for (int i = 0; i < 8; i++)
        r.sink.write(t.data(), 1024);
    expect(r.sink.latency_frames() == 0 && r.sink.buffer_frames() == 384, "latency: nothing kept inside 500 ms");
    for (int i = 0; i < 40; i++)
        r.sink.write(t.data(), 1024);
    const uint32_t want = 32768 - 1024 - 1000;
    expect(r.sink.latency_frames() == 1000, "latency: L after 500 ms, " + num(r.sink.latency_frames()));
    expect(r.sink.buffer_frames() == want, "latency: B + L + one block fits the history, B " + num(r.sink.buffer_frames()));
    uint32_t delay = 0;
    timespec ts{};
    r.sink.position(delay, ts);
    expect(int64_t(delay) == f->w - (f->r - f->latency), "latency: the delay counts the frames not yet presented");
    r.sink.close();
    r.sink.open(pcm(48000, 2, 16), info);
    expect(r.sink.buffer_frames() == want && info.buffer == want, "latency: kept per route, device and rate");
    r.sink.close();
    r.sink.set_copy_ramp(true);
    r.sink.set_route_enc(true, fp::Enc::I16);
    r.sink.open(pcm(48000, 2, 16), info);
    for (int i = 0; i < 48; i++)
        r.sink.write(t.data(), 1024);
    expect(r.sink.latency_frames() == 1000 && r.sink.buffer_frames() == 384,
           "latency: the copy route measures its own L and keeps B at two bursts, B " + num(r.sink.buffer_frames()));
    r.sink.close();

    FakeStream* g = new FakeStream();
    g->latency = 32000;
    Rig s(g);
    s.sink.open(pcm(48000, 2, 16), info);
    for (int i = 0; i < 60; i++)
        s.sink.write(t.data(), 1024);
    expect(s.sink.latency_frames() == 32000 && s.sink.buffer_frames() == 384,
           "latency: a short history keeps two bursts, B " + num(s.sink.buffer_frames()));
}

void settles_latency()
{
    FakeStream* f = new FakeStream();
    f->latency = 1000;
    f->transient = 3000;
    f->transient_ns = 200000000;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(1024, 2, 67);
    for (int i = 0; i < 48; i++)
        r.sink.write(t.data(), 1024);
    expect(r.sink.latency_frames() == 3000 && r.sink.buffer_frames() == 32768 - 1024 - 3000,
           "settle: L is the largest over the first 500 ms, L " + num(r.sink.latency_frames()) + " B " +
               num(r.sink.buffer_frames()));
    f->latency = 4000;
    r.sink.write(t.data(), 1024);
    expect(r.sink.latency_frames() == 4000 && r.sink.buffer_frames() == 32768 - 1024 - 4000,
           "settle: a larger L later sets B again, L " + num(r.sink.latency_frames()) + " B " +
               num(r.sink.buffer_frames()));
    f->latency = 1000;
    r.sink.write(t.data(), 1024);
    expect(r.sink.latency_frames() == 4000, "settle: a smaller L later keeps the larger");
}

void retunes()
{
    FakeStream* f = new FakeStream();
    f->max_rate = 96000;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(192000, 2, 24), info);
    std::vector<int32_t> t(size_t(4096) * 2, 1 << 20);
    r.sink.write(t.data(), 4095);
    int opens = f->tally->opens;
    fa::SinkInfo si;
    expect(r.sink.retune(pcm(96000, 2, 24), si) && f->tally->opens == opens && !r.sink.resampled() &&
               si.format == info.format,
           "retune: 192000 to 96000 drops the stage and keeps the stream");
    int64_t bound1 = f->w;
    uint32_t delay = 0;
    timespec ts{};
    r.sink.position(delay, ts);
    int64_t q = f->w - f->r;
    expect(q > 0 && int64_t(delay) == 4095 - 2 * f->r && int64_t(delay) != 2 * q,
           "retune: the 4095 frames handed less those presented at factor 2, not twice the queue, " + num(delay));
    expect(r.sink.retune(pcm(192000, 2, 24), si) == false, "retune: refused until the bound has played");
    for (int i = 0; i < 8; i++)
        r.sink.write(t.data(), 4096);
    r.sink.position(delay, ts);
    int64_t handed = 4095 + 8 * 4096;
    expect(f->r >= bound1 && int64_t(delay) == handed - (4095 + (f->r - bound1)),
           "retune: past the bound the frames count at factor 1, " + num(delay));
    expect(r.sink.retune(pcm(192000, 2, 24), si) && r.sink.resampled() && f->tally->opens == opens,
           "retune: 96000 to 192000 takes the stage on the same stream");
    int64_t bound2 = f->w;
    r.sink.write(t.data(), 4096);
    r.sink.position(delay, ts);
    int64_t want = f->r < bound2 ? handed + 4096 - std::min(handed, 4095 + (f->r - bound1))
                                 : 4096 - (f->r - bound2) * 2;
    expect(int64_t(delay) == want, "retune: into the stage the queued frames count at factor 1 and the new ones at 2, " +
                                       num(delay) + ", want " + num(want));
    expect(!r.sink.retune(pcm(44100, 2, 24), si), "retune: another output rate reopens");
    expect(!r.sink.retune(pcm(192000, 2, 16), si) || r.sink.encoding() == fp::Enc::I32,
           "retune: the encoding stays");

    FakeStream* g = new FakeStream();
    g->max_rate = 96000;
    g->latency = 1000;
    Rig b(g);
    b.sink.open(pcm(96000, 2, 24), info);
    for (int i = 0; i < 24; i++)
        b.sink.write(t.data(), 4096);
    const uint32_t one = 32768 - 2048 - 1000, two = (32768 - 4096) / 2 - 1000;
    expect(b.sink.latency_frames() == 1000 && b.sink.buffer_frames() == one,
           "retune: B at factor 1, " + num(b.sink.buffer_frames()));
    expect(b.sink.retune(pcm(192000, 2, 24), si) && b.sink.buffer_frames() == two && si.buffer == two * 2,
           "retune: a factor of 2 sets the smaller B at once, " + num(b.sink.buffer_frames()));
    for (int i = 0; i < 12; i++)
        b.sink.write(t.data(), 4096);
    expect(b.sink.retune(pcm(96000, 2, 24), si) && b.sink.buffer_frames() == two,
           "retune: 2 to 1 keeps the smaller B while frames at factor 2 are queued, " + num(b.sink.buffer_frames()));
    int64_t bound3 = g->w;
    for (int i = 0; i < 12; i++)
        b.sink.write(t.data(), 4096);
    b.sink.position(delay, ts);
    expect(g->r >= bound3 && b.sink.buffer_frames() == one,
           "retune: the larger B once the bound has played, " + num(b.sink.buffer_frames()));

    Rig c;
    c.sink.set_copy_ramp(true);
    c.sink.set_route_enc(true, fp::Enc::I32);
    c.sink.open(pcm(96000, 2, 24), info);
    expect(!c.sink.retune(pcm(48000, 2, 24), si), "retune: the bit perfect route never retunes");
}

void never_reads()
{
    FakeStream* f = new FakeStream();
    f->stuck = true;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(4096, 2, 73);
    int took = r.sink.write(t.data(), 4096);
    expect(took > 0 && took < 4096 && int64_t(took) == f->w && r.sink.stalled(),
           "never reads: a started stream that never reads is lost, the write returns the " + num(took) +
               " frames it took");
    expect(f->now() > 2000000000 && f->now() <= 2020000000,
           "never reads: armed 2 s after the start, lost at " + num(f->now()) + " ns");
}

void positions_across_flush()
{
    Rig r;
    fa::SinkInfo info;
    r.sink.open(pcm(48000, 2, 16), info);
    std::vector<int16_t> t = tone16(4096, 2, 71);
    r.sink.write(t.data(), 4096);
    r.sink.flush();
    uint32_t delay = 1;
    timespec ts{};
    expect(r.sink.position(delay, ts) && delay == 0, "flush: the delay starts again at 0, " + num(delay));
    int64_t w0 = r.s->w, r0 = r.s->r;
    r.sink.write(t.data(), 4096);
    r.sink.position(delay, ts);
    expect(int64_t(delay) == (r.s->w - w0) - (r.s->r - r0),
           "flush: the delay counts the frames since the flush, " + num(delay));
}

void downsamples_with_delay()
{
    FakeStream* f = new FakeStream();
    f->max_rate = 96000;
    Rig r(f);
    fa::SinkInfo info;
    r.sink.open(pcm(192000, 2, 24), info);
    std::vector<int32_t> t(size_t(4096) * 2, 1 << 20);
    for (int i = 0; i < 4; i++)
        expect(r.sink.write(t.data(), 4096) == 4096, "downsample: write");
    uint32_t delay = 0;
    timespec ts{};
    r.sink.position(delay, ts);
    int64_t out = f->w - std::min(f->w, f->r);
    expect(int64_t(delay) >= out * 2 && int64_t(delay) <= out * 2 + 4096,
           "downsample: the delay is in input frames, " + num(delay) + " for " + num(out) + " at 96000");
    expect(f->wire.size() / 8 > 4096 * 2 - 4096 && f->wire.size() / 8 <= 4096 * 2,
           "downsample: half the frames reach the stream");
}

}

void open_refused_follows_each_refusal()
{
    fa::SinkInfo info;
    fa::PcmFormat dop = pcm(176400, 2, 24);
    dop.pad = fa::kDopFlag;
    {
        Rig r;
        expect(!r.sink.open(dop, info) && r.sink.open_refused(), "refused: a DoP input is the track's");
        expect(r.sink.open(pcm(44100, 2, 16), info) && !r.sink.open_refused(), "refused: false after a good open");
        r.s->refuse = true;
        expect(!r.sink.open(pcm(44100, 2, 16), info) && std::string(r.sink.error()) == "stream open failed" &&
                   !r.sink.open_refused(),
               "refused: stream open failed is the route's");
    }
    {
        FakeStream* f = new FakeStream();
        f->max_rate = 48000;
        Rig r(f);
        expect(!r.sink.open(pcm(384000, 2, 24), info) && std::string(r.sink.error()) == "rate above the ceiling" &&
                   r.sink.open_refused(),
               "refused: a rate above the ceiling is the track's");
    }
    {
        FakeStream* f = new FakeStream();
        f->max_rate = 96000;
        Rig r(f);
        r.sink.set_copy_ramp(true);
        r.sink.set_route_enc(true, fp::Enc::I32);
        expect(!r.sink.open(pcm(192000, 2, 24), info) && std::string(r.sink.error()) == "rate refined away" &&
                   r.sink.open_refused(),
               "refused: a rate refined away is the track's");
    }
    Rig r;
    r.sink.abort();
    expect(!r.sink.open(pcm(44100, 2, 16), info) && std::string(r.sink.error()) == "aborted" && !r.sink.open_refused(),
           "refused: aborted is the route's");
}

int main()
{
    convert_round_trips();
    gain_math();
    gain_ramp_in();
    gain_glides();
    gain_fades();
    opens_formats();
    ceiling_rules();
    ramps_in_on_the_system_route();
    holds_back_on_the_copy_route();
    drains();
    loses_output();
    reroutes_mid_chunk();
    stalls();
    writes_without_blocking();
    waits_between_empty_writes();
    a_stall_keeps_the_unread_frames();
    a_refused_write_adds_nothing_to_the_delay();
    aborts();
    waits_end_on_abort();
    server_calls_end_at_their_bound();
    a_stalled_close_does_not_wait();
    a_late_open_is_closed_by_the_keeper();
    a_death_android_restores_shows_nothing();
    a_sink_destroyed_with_a_job_out();
    waits();
    measures_latency();
    settles_latency();
    retunes();
    never_reads();
    positions_across_flush();
    downsamples_with_delay();
    open_refused_follows_each_refusal();
    if (!failed)
        printf("sink: ok\n");
    return failed;
}
