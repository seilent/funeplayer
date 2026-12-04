#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <functional>
#include <string>
#include <unistd.h>
#include <utility>
#include <vector>

#include "../funeos/player/core/log.h"
#include "sim_dac.h"
#include "usb/uac_pump.h"

namespace {

int failed = 0;

void fail(const std::string& what)
{
    printf("uacpump: FAIL %s\n", what.c_str());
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

std::vector<std::string> logged(const std::function<void()>& f)
{
    const char* tmp = getenv("TMPDIR");
    std::string path = std::string(tmp && *tmp ? tmp : "/tmp") + "/uacpump_log.XXXXXX";
    std::vector<char> name(path.begin(), path.end());
    name.push_back(0);
    std::vector<std::string> lines;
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
    std::ifstream in(name.data());
    for (std::string l; std::getline(in, l);)
        lines.push_back(l);
    unlink(name.data());
    return lines;
}

uint32_t lcg(uint32_t& s)
{
    s = s * 1664525u + 1013904223u;
    return s;
}

constexpr double kPpm = 1e-6;
constexpr double kFeedbackRatio = double(0x5fff2) / double(0x60000);
constexpr uint32_t kFrameBytes = 8;

uint32_t cap_frames(uint32_t rate, uint32_t hz)
{
    return (rate + hz - 1) / hz + 1;
}

struct Run {
    uint32_t rate;
    bool high;
    double ratio;
    fp::SimFeed feed;
    double seconds;
    double ratio_end = 0;
    double sweep_s = 0;
    uint32_t garbage = 0;
    int fb_log2 = 0;
    bool oracle = false;
};

std::string label(const Run& r)
{
    const char* feeds[] = {"clock", "steered", "implicit", "none", "stall"};
    char b[160];
    snprintf(b, sizeof b, "%u %s ratio %.6f%s %s %.0f s feedback 2^%d", r.rate, r.high ? "high" : "full", r.ratio,
             r.sweep_s > 0 ? " sweep" : "", feeds[int(r.feed)], r.seconds, r.fb_log2);
    return b;
}

void run(const Run& r)
{
    uint32_t hz = r.high ? 8000 : 1000;
    uint32_t cap = cap_frames(r.rate, hz);
    fp::UacFeedback kind = r.feed == fp::SimFeed::Implicit ? fp::UacFeedback::Implicit : fp::UacFeedback::Explicit;
    fp::UsbPump pump(hz, r.rate, kFrameBytes, cap * kFrameBytes, r.high ? fp::UsbSpeed::High : fp::UsbSpeed::Full,
                     kind);
    fp::SimDacSpec spec;
    spec.rate = r.rate;
    spec.service_hz = hz;
    spec.high_speed = r.high;
    spec.ratio = r.ratio;
    spec.ratio_end = r.ratio_end;
    spec.sweep_s = r.sweep_s;
    spec.feed = r.feed;
    spec.feedback_every = r.high ? 128 : 8;
    spec.garbage = r.garbage;
    spec.fb_log2 = r.high ? r.fb_log2 : r.fb_log2 - 2;
    fp::SimDac dac(spec);
    int64_t fill0 = dac.fill();
    uint64_t sent = 0, from_lock = 0;
    int64_t lock_at = -1;
    std::vector<std::pair<uint64_t, uint32_t>> values;
    uint64_t steps = uint64_t(r.seconds * hz);
    std::string at = label(r);
    for (uint64_t i = 0; i < steps; i++) {
        if (lock_at < 0 && pump.locked())
            lock_at = int64_t(i);
        uint32_t n = pump.next();
        if (n > cap) {
            fail(at + ": packet of " + num(n) + " frames over " + num(cap));
            return;
        }
        sent += n;
        if (lock_at >= 0)
            from_lock += n;
        dac.receive(n);
        if (!dac.step()) {
            fail(at + (dac.underflow() ? ": fifo under" : ": fifo over") + "flow at " + num(int64_t(i)));
            return;
        }
        uint8_t fb[4];
        uint32_t len = 0;
        if (dac.feedback(fb, len)) {
            if (len)
                pump.feedback(fb, len);
            else
                pump.feedback_stalled();
            if (len && r.oracle)
                values.push_back({i + 1, uint32_t(fb[0] | fb[1] << 8 | fb[2] << 16 | uint32_t(fb[3]) << 24)});
        }
        if (r.feed == fp::SimFeed::Implicit)
            pump.implicit(dac.captured());
    }
    expect(int64_t(sent) == int64_t(dac.consumed()) + dac.fill() - fill0, at + ": frames sent against consumed");
    if (r.feed == fp::SimFeed::Clock || r.feed == fp::SimFeed::Steered) {
        expect(pump.locked(), at + ": feedback never locked");
        expect(pump.shift() == -spec.fb_log2, at + ": locked at shift " + num(pump.shift()));
    }
    if (!r.oracle)
        return;
    uint64_t want = 0, last = 0;
    size_t k = 0;
    uint64_t per_packet = (r.high ? 8000 : 1000) / hz;
    for (uint64_t i = lock_at < 0 ? steps : uint64_t(lock_at); i < steps; i++) {
        while (k < values.size() && values[k].first <= i)
            last = values[k++].second;
        want += (last << (4 - spec.fb_log2)) * per_packet;
    }
    want >>= 20;
    int64_t off = int64_t(from_lock) - int64_t(want);
    expect(lock_at >= 0 && off >= -1 && off <= 1,
           at + ": frames sent from the lock packet " + num(int64_t(from_lock)) + " within 1 frame of the oracle " +
               num(int64_t(want)));
}

void matrix()
{
    const uint32_t high[] = {44100, 48000, 96000, 176400, 192000};
    const uint32_t full[] = {44100, 48000};
    const double ratios[] = {1.0, 1 + 500 * kPpm, 1 - 500 * kPpm};
    for (fp::SimFeed f : {fp::SimFeed::Clock, fp::SimFeed::Steered}) {
        for (double q : ratios) {
            for (uint32_t r : high)
                run({r, true, q, f, 60});
            for (uint32_t r : full)
                run({r, false, q, f, 60});
        }
        run({48000, true, kFeedbackRatio, f, 60});
        run({48000, false, kFeedbackRatio, f, 60});
    }
}

void drift()
{
    for (uint32_t r : {48000u, 192000u}) {
        run({r, true, 1 + 500 * kPpm, fp::SimFeed::Clock, 600});
        run({r, true, 1 - 500 * kPpm, fp::SimFeed::Clock, 600});
        run({r, true, 1 - 500 * kPpm, fp::SimFeed::Clock, 600, 1 + 500 * kPpm, 600});
    }
    run({48000, true, 1 + 500 * kPpm, fp::SimFeed::Clock, 60, 0, 0, 0, 3});
    run({192000, true, 1 + 500 * kPpm, fp::SimFeed::Clock, 600, 0, 0, 0, 3, true});
}

void put16(std::vector<uint8_t>& b, uint32_t v, uint32_t n)
{
    b.clear();
    for (uint32_t i = 0; i < n; i++)
        b.push_back(uint8_t(v >> (8 * i)));
}

void give(fp::UsbPump& p, uint32_t v, uint32_t n = 4)
{
    std::vector<uint8_t> b;
    put16(b, v, n);
    p.feedback(b.data(), n);
}

void packet_cap()
{
    fp::UsbPump p(8000, 192000, kFrameBytes, 200, fp::UsbSpeed::High, fp::UacFeedback::Explicit);
    expect(p.cap() == 25, "200 byte endpoint carries 25 frames, got " + num(p.cap()));
    uint32_t v = uint32_t(std::llround(25.4 * 65536));
    for (int i = 0; i < 8; i++)
        give(p, v);
    expect(p.locked() && p.shift() == 0 && p.current16() == 0 && p.ignored() == 4,
           "25.4 frames per microframe on a 24 frame nominal locks and is never taken");
    uint32_t most = 0;
    uint64_t sum = 0;
    for (int i = 0; i < 8000; i++) {
        uint32_t n = p.next();
        most = std::max(most, n);
        sum += n;
    }
    expect(most <= 25, "a packet of " + num(most) + " frames on the 200 byte endpoint");
    expect(sum == 8000 * 24, "every packet at the nominal 24 frames, " + num(int64_t(sum)) + " frames");

    fp::UsbPump q(8000, 48000, kFrameBytes, 6 * kFrameBytes, fp::UsbSpeed::High, fp::UacFeedback::Explicit);
    uint32_t fast = uint32_t(std::llround(6.09 * 65536));
    for (int i = 0; i < 4; i++)
        give(q, fast);
    expect(q.cap() == 6 && q.locked() && q.current16() == fast,
           "6.09 frames per microframe on a 6 frame nominal locks and is taken");
    most = 0;
    sum = 0;
    for (int i = 0; i < 8000; i++) {
        uint32_t n = q.next();
        most = std::max(most, n);
        sum += n;
    }
    expect(most <= 6, "a taken feedback over the cap: a packet of " + num(most) + " frames on the 48 byte endpoint");
    expect(sum == 8000 * 6, "every packet held at the 6 frame cap, " + num(int64_t(sum)) + " frames");
}

void detection()
{
    {
        fp::UsbPump p(8000, 48000, kFrameBytes, 56, fp::UsbSpeed::High, fp::UacFeedback::Explicit);
        expect(p.nominal16() == 6 * 65536, "48000 nominal 6.0 per microframe");
        for (int i = 0; i < 3; i++)
            give(p, 6 * 16384);
        expect(!p.locked(), "10.14 not locked after 3 values");
        give(p, 6 * 16384);
        expect(p.locked() && p.shift() == 2 && p.current16() == 6 * 65536, "high speed 10.14 found by its shift");
    }
    {
        fp::UsbPump p(8000, 48000, kFrameBytes, 56, fp::UsbSpeed::High, fp::UacFeedback::Explicit);
        for (int i = 0; i < 3; i++)
            give(p, 0);
        give(p, 0x00123456);
        give(p, 0xdeadbeef);
        for (int i = 0; i < 3; i++)
            give(p, 0x5fff2);
        expect(!p.locked(), "locked before 4 good values in a row");
        give(p, 0x5fff2);
        expect(p.locked() && p.shift() == 0 && p.current16() == 0x5fff2, "locked after 4 good values in a row");
        give(p, 7 * 65536);
        expect(p.ignored() == 1 && p.current16() == 0x5fff2, "a spike ignored and counted");
        give(p, 0x60010);
        expect(p.current16() == 0x60010 && p.ignored() == 1, "a value inside 2% taken after a spike");
        for (int i = 0; i < 15; i++)
            give(p, 7 * 65536);
        expect(p.locked() && p.ignored() == 16, "15 bad values in a row keep the lock");
        give(p, 7 * 65536);
        expect(!p.locked() && p.current16() == 0x60010, "16 bad values in a row start the detection again");
        for (int i = 0; i < 4; i++)
            give(p, 0x5fff2 >> 2);
        expect(p.locked() && p.shift() == 2 && p.current16() == 0x5fff0, "locked at +2 after the unlock");
        for (int i = 0; i < 16; i++)
            give(p, 0x5fff2);
        expect(!p.locked() && p.ignored() == 33, "16 values of the 16.16 form unlock the +2 lock");
        for (int i = 0; i < 4; i++)
            give(p, 0x5fff2);
        expect(p.locked() && p.shift() == 0 && p.current16() == 0x5fff2, "locked again at shift 0 after the +2 lock");
    }
    {
        fp::UsbPump p(8000, 44100, kFrameBytes, 56, fp::UsbSpeed::High, fp::UacFeedback::Explicit);
        uint32_t good = p.nominal16();
        for (int i = 0; i < 4; i++)
            give(p, good);
        expect(p.locked(), "44100 locked");
        give(p, 6 * 65536);
        expect(p.ignored() == 1 && p.current16() == good, "a 48000 value on a 44100 stream ignored after detection");
    }
    {
        fp::UsbPump p(1000, 48000, kFrameBytes, 400, fp::UsbSpeed::Full, fp::UacFeedback::Explicit);
        for (int i = 0; i < 4; i++)
            give(p, 48 * 16384, 3);
        expect(p.locked() && p.shift() == 2 && p.current16() == 48 * 65536, "full speed 10.14 in 3 bytes");
    }
}

fp::UsbPump high48()
{
    return fp::UsbPump(8000, 48000, kFrameBytes, 56, fp::UsbSpeed::High, fp::UacFeedback::Explicit);
}

void times(fp::UsbPump& p, uint32_t v, int n, uint32_t bytes = 4)
{
    for (int i = 0; i < n; i++)
        give(p, v, bytes);
}

void shifts()
{
    const uint32_t v6 = 6 * 65536;
    const char* forms[] = {"", "x2 locked at -1", "x4 locked at -2", "16.16 per 1 ms at high speed locked at -3",
                           "x16 locked at -4"};
    for (int k = 1; k <= 4; k++) {
        fp::UsbPump p = high48();
        times(p, v6 << k, 4);
        expect(p.locked() && p.shift() == -k && p.current20() == uint64_t(6) << 20, forms[k]);
    }
    {
        fp::UsbPump p = high48();
        times(p, v6 << 5, 4);
        expect(!p.locked() && p.current16() == 0, "x32 never locks");
    }
    {
        fp::UsbPump p(1000, 48000, kFrameBytes, 400, fp::UsbSpeed::Full, fp::UacFeedback::Explicit);
        times(p, 48 * 65536 * 8, 4);
        expect(p.locked() && p.shift() == -3 && p.current16() == 48 * 65536, "full speed x8 in 4 bytes locked at -3");
    }
    {
        fp::UsbPump p(8000, 44100, kFrameBytes, 56, fp::UsbSpeed::High, fp::UacFeedback::Explicit);
        uint32_t v = uint32_t(std::llround(5.5125 * 65536 * 8));
        times(p, v, 4);
        expect(p.locked() && p.shift() == -3 && p.current20() == uint64_t(v) * 2,
               "the 44100 value at -3 exact, " + num(int64_t(p.current20())));
    }
    {
        fp::UsbPump p = high48();
        times(p, 0xa0000000u | v6, 4);
        expect(p.locked() && p.shift() == 0 && p.current16() == v6, "a 4 byte value with its reserved bits set locks");
    }
    {
        fp::UsbPump p = high48();
        times(p, uint32_t(std::llround(v6 * 1.05)), 4);
        expect(p.locked() && p.shift() == 0 && p.current16() == 0, "a lock at +5 % takes nothing");
        uint32_t near = uint32_t(std::llround(v6 * 1.01));
        give(p, near);
        expect(p.current16() == near, "a value at +1 % after the lock taken");
    }
    {
        fp::UsbPump p = high48();
        times(p, v6 << 3, 4);
        uint32_t x8 = uint32_t(std::llround((v6 << 3) * 1.01));
        give(p, x8);
        expect(p.current20() == uint64_t(x8) * 2, "locked at -3, x8 plus 1 % taken");
        give(p, v6 << 2);
        expect(p.ignored() == 1 && p.current20() == uint64_t(x8) * 2,
               "locked at -3, a value at x4 ignored and counted");
    }
}

void relock()
{
    const uint32_t v6 = 6 * 65536;
    {
        fp::UsbPump p = high48();
        times(p, v6 << 1, 4);
        expect(p.locked() && p.shift() == -1 && p.current20() == uint64_t(6) << 20, "twice the nominal locked at -1");
        times(p, v6, 15);
        expect(p.locked() && p.ignored() == 15, "15 values at the nominal keep the -1 lock");
        give(p, v6);
        expect(!p.locked() && p.ignored() == 16, "16 values at the nominal unlock the -1 lock");
        times(p, v6, 4);
        expect(p.locked() && p.shift() == 0 && p.current16() == v6, "relock at shift 0");
    }
    {
        fp::UsbPump p = high48();
        times(p, v6 << 3, 4);
        expect(p.locked() && p.shift() == -3, "locked at -3");
        times(p, v6, 16);
        expect(!p.locked(), "16 values of the shift 0 form unlock the -3 lock");
        times(p, v6, 4);
        expect(p.locked() && p.shift() == 0 && p.current16() == v6, "relock at shift 0 from a lock at -3");
    }
}

void shift_log()
{
    const uint32_t v6 = 6 * 65536;
    fp::UsbPump p = high48();
    std::vector<std::string> first = logged([&]() {
        times(p, v6, 4);
        times(p, v6 << 1, 16);
        times(p, v6, 4);
    });
    expect(first == std::vector<std::string>({"funeplayer: usb feedback shift 0"}),
           "a relock on the logged shift logs nothing, " + num(int64_t(first.size())) + " lines");
    std::vector<std::string> second = logged([&]() {
        times(p, v6 << 1, 16);
        times(p, v6 << 1, 4);
    });
    expect(second == std::vector<std::string>({"funeplayer: usb feedback shift -1"}),
           "a relock on another shift logs it, " + num(int64_t(second.size())) + " lines");
    std::vector<std::string> third = logged([&]() {
        for (int i = 0; i < 200; i++) {
            times(p, v6, 16);
            times(p, v6 << 1, 4);
        }
    });
    expect(third.empty() && p.locked() && p.shift() == -1,
           "200 relocks at -1 log nothing, " + num(int64_t(third.size())) + " lines");
}

void cap_bound()
{
    expect(fp::kUsbCapMax == 5461, "kUsbCapMax " + num(fp::kUsbCapMax));
    expect(fp::usb_budgets(fp::kUsbCapMax), "the budget takes kUsbCapMax");
    expect(!fp::usb_budget(768000, 8000, fp::kUsbCapMax + 1), "the budget refuses kUsbCapMax plus 1 at 768000");
    expect(fp::usb_cap_in(25, 352800, 176400) == 50, "a 25 frame wire cap staged x2 is 50 input frames");
    expect(fp::usb_cap_in(25, 48000, 48000) == 25, "an unstaged cap is the cap");
    expect(fp::usb_cap_in(25, 48000, 96000) == 13, "a 25 frame wire cap staged up x2 rounds up to 13");
}

void retune_budget()
{
    expect(fp::usb_in_flight(3, 25, 192000, 8000) == 1800,
           "3 transfers of 25 packets at 192000 hold 1800, " + num(fp::usb_in_flight(3, 25, 192000, 8000)));
    expect(fp::usb_in_flight(3, 16, 96000, 8000) == 576,
           "3 transfers of 16 packets at 96000 hold 576, " + num(fp::usb_in_flight(3, 16, 96000, 8000)));
    expect(fp::usb_in_flight(3, 22, 44100, 8000) == 364,
           "3 transfers of 22 packets at 44100 hold 364 rounded up, " + num(fp::usb_in_flight(3, 22, 44100, 8000)));
    expect(fp::usb_kept_fits(6144, 2, 1, 3, 16, 256), "a kept stream fits at 32768");
    expect(!fp::usb_kept_fits(9600, 2, 1, 3, 25, 256), "a kept stream at 46592 does not fit");
}

void nominal_fallbacks()
{
    run({48000, true, 1 + 500 * kPpm, fp::SimFeed::Clock, 10, 0, 0, 6});
    for (fp::SimFeed f : {fp::SimFeed::None, fp::SimFeed::Stall})
        run({48000, true, 1.0, f, 5});
    fp::UsbPump p(8000, 48000, kFrameBytes, 56, fp::UsbSpeed::High, fp::UacFeedback::Explicit);
    bool even = true;
    for (int i = 0; i < 8000; i++)
        even = even && p.next() == 6;
    expect(even && p.missing() && !p.locked(), "no feedback: the nominal, logged after 1 s");
    fp::UsbPump s(8000, 48000, kFrameBytes, 56, fp::UsbSpeed::High, fp::UacFeedback::Explicit);
    for (int i = 0; i < 4; i++)
        give(s, 0x60800);
    s.feedback_stalled();
    give(s, 0x60800);
    bool nominal = true;
    for (int i = 0; i < 100; i++)
        nominal = nominal && s.next() == 6;
    expect(s.stalled() && !s.locked() && nominal, "a stalled feedback endpoint: the nominal");
}

void implicit()
{
    fp::UsbPump p(8000, 48000, kFrameBytes, 56, fp::UsbSpeed::High, fp::UacFeedback::Implicit);
    expect(p.next() == 6 && p.next() == 6, "implicit before the first IN: the nominal");
    p.implicit(5);
    p.implicit(7);
    p.implicit(6);
    uint32_t a = p.next(), b = p.next(), c = p.next();
    expect(a == 5 && b == 7 && c == 6, "implicit follows the IN sizes in order");
    p.implicit(9);
    expect(p.next() == 7, "an implicit IN size over the cap is held at the cap");
    p.implicit(0);
    expect(p.next() == 7, "an empty IN packet queues nothing, the last size repeats at the cap");
    run({48000, true, 1 + 500 * kPpm, fp::SimFeed::Implicit, 60});
}

void super_nominal()
{
    fp::UsbPump p(8000, 48000, kFrameBytes, 56, fp::UsbSpeed::Super, fp::UacFeedback::None);
    expect(p.nominal16() == 6 * 65536, "SuperSpeed nominal per microframe, " + num(p.nominal16()));
    uint64_t sum = 0;
    for (int i = 0; i < 8000; i++)
        sum += p.next();
    expect(sum == 48000, "SuperSpeed 8000 packets give 48000 frames, " + num(int64_t(sum)));
}

void nominal_44100()
{
    fp::UsbPump p(8000, 44100, kFrameBytes, 56, fp::UsbSpeed::High, fp::UacFeedback::None);
    uint64_t sum = 0;
    bool sizes = true;
    for (int i = 0; i < 8000; i++) {
        uint32_t n = p.next();
        sizes = sizes && (n == 5 || n == 6);
        sum += n;
    }
    expect(sizes, "44100 at 8000 Hz: every packet 5 or 6 frames");
    expect(sum == 44100, "44100 frames over 8000 packets, got " + num(int64_t(sum)));
}

void geometry()
{
    struct Want {
        uint32_t rate, total, packets, in_flight, ring, period;
    };
    const Want w[] = {
        {48000, 9600, 64, 1152, 8448, 1024},
        {384000, 24576, 64, 9216, 15360, 8192},
        {768000, 24576, 42, 12096, 12480, 8192},
        {705600, 24576, 46, 12172, 12404, 8192},
    };
    for (const Want& x : w) {
        fp::UsbGeometry g = fp::usb_geometry(x.rate, 8000, fp::usb_block(x.rate));
        std::string at = "geometry " + num(x.rate) + ": ";
        expect(g.total == x.total, at + "total " + num(g.total));
        expect(g.packets == x.packets && g.transfers == 3, at + "packets " + num(g.packets));
        expect(g.in_flight == x.in_flight, at + "in flight " + num(g.in_flight));
        expect(g.ring == x.ring, at + "ring " + num(g.ring));
        expect(g.period == x.period, at + "period " + num(g.period));
    }
    expect(fp::usb_geometry(48000, 8000, fp::usb_block(48000)).ring * 1000 / 48000 == 176, "48000 ring 176 ms");
    expect(fp::usb_geometry(384000, 8000, fp::usb_block(384000)).ring * 1000 / 384000 == 40, "384000 ring 40 ms");
    expect(fp::usb_geometry(768000, 8000, fp::usb_block(768000)).ring * 100000 / 768000 == 1625,
           "768000 ring 16.25 ms");
    fp::UsbGeometry c = fp::usb_geometry(48000, 8000, fp::usb_block(48000), 25);
    expect(c.packets == 64 && c.in_flight == 1152 && c.worst == 4800 && c.ring == 4800,
           "48000 on a 25 frame cap: the ring leaves room for full packets in flight");
    for (uint32_t r : {44100u, 352800u, 384000u, 705600u, 768000u}) {
        for (uint32_t hz : {8000u, 1000u}) {
            for (uint32_t cap : {0u, 25u, 128u, 3072u}) {
                uint32_t block = fp::usb_block(r);
                fp::UsbGeometry g = fp::usb_geometry(r, hz, block, cap);
                std::string at = "budget " + num(r) + " at " + num(hz) + " cap " + num(cap) + ": ";
                expect(g.worst >= g.in_flight && g.ring + g.worst + fa::kMaxBlock <= fa::kHistFrames,
                       at + "over the history");
                expect(g.ring >= block && block <= fa::kMaxBlock, at + "ring under one engine block");
                expect(g.packets >= 1 && g.packets <= fp::kUsbMaxPackets, at + "packets " + num(g.packets));
            }
        }
    }
}

std::vector<int32_t> frames24(uint32_t frames, uint32_t seed)
{
    std::vector<int32_t> v(size_t(frames) * 2);
    for (int32_t& s : v)
        s = int32_t(lcg(seed) >> 8) - (1 << 23);
    return v;
}

void ring_ramp()
{
    fp::UsbRing ring;
    ring.open(fa::OutFormat::S24, 2, 48000, 4096, fp::Enc::I32, false, fp::kUnityIndex);
    const uint32_t n = 3000, ramp = 48000 * 30 / 1000;
    std::vector<int32_t> in = frames24(n, 7);
    expect(ring.write(in.data(), n) == n && ring.level() == n, "ring takes the frames handed in");
    std::vector<int32_t> out(size_t(n) * 2);
    expect(ring.cut(n, reinterpret_cast<uint8_t*>(out.data())) == n, "ring cuts every frame");
    bool ramped = true, unity = true;
    for (uint32_t k = 0; k < n; k++) {
        for (uint32_t c = 0; c < 2; c++) {
            int64_t x = in[size_t(k) * 2 + c];
            int64_t got = int64_t(out[size_t(k) * 2 + c]) >> 8;
            if (k < ramp)
                ramped = ramped && std::llabs(got - std::llround(double(x) * k / ramp)) <= 1;
            else
                unity = unity && got == x && (out[size_t(k) * 2 + c] & 0xff) == 0;
        }
    }
    expect(ramped, "the ramp in within 1 LSB of x k / N");
    expect(unity, "at unity every frame after the ramp equals its input, shifted left 8");
    ring.flush();
    std::vector<int32_t> again = frames24(16, 9);
    ring.write(again.data(), 16);
    ring.cut(16, reinterpret_cast<uint8_t*>(out.data()));
    expect((out[0] >> 8) == 0 && (out[2] >> 8) != again[2], "a flush ramps in again");
}

void ring_dop()
{
    fp::UsbRing ring;
    ring.open(fa::OutFormat::S24, 2, 176400, 4096, fp::Enc::I32, true, fp::kUnityIndex);
    std::vector<int32_t> in(6);
    uint32_t seed = 3;
    for (uint32_t k = 0; k < 3; k++)
        for (uint32_t c = 0; c < 2; c++)
            in[k * 2 + c] = int32_t(uint32_t(k & 1 ? 0xfa : 0x05) << 16 | (lcg(seed) >> 16));
    ring.write(in.data(), 3);
    fp::UsbPump pump(8000, 176400, kFrameBytes, 200, fp::UsbSpeed::High, fp::UacFeedback::None);
    std::vector<int32_t> out;
    std::vector<uint32_t> sizes;
    for (int i = 0; i < 4; i++) {
        uint32_t m = pump.next();
        sizes.push_back(m);
        std::vector<int32_t> pkt(size_t(m) * 2);
        uint32_t real = ring.cut(m, reinterpret_cast<uint8_t*>(pkt.data()));
        expect(real == uint32_t(i ? 0 : 3), "packet " + num(i) + " real frames " + num(real));
        out.insert(out.end(), pkt.begin(), pkt.end());
    }
    bool same = true;
    for (uint32_t i = 0; i < 6; i++)
        same = same && out[i] == int32_t(uint32_t(in[i]) << 8);
    expect(same, "DoP bytes equal their input, no gain and no ramp");
    bool marks = true, idle = true;
    for (size_t k = 3; k < out.size() / 2; k++) {
        for (uint32_t c = 0; c < 2; c++) {
            uint32_t v = uint32_t(out[k * 2 + c]);
            marks = marks && (v >> 24) == (k & 1 ? 0xfau : 0x05u);
            idle = idle && ((v >> 8) & 0xffff) == 0x6969 && (v & 0xff) == 0;
        }
    }
    expect(marks, "an empty DoP ring continues the marker order");
    expect(idle, "an empty DoP ring sends DoP idle words");
    bool nominal = true;
    for (uint32_t m : sizes)
        nominal = nominal && (m == 22 || m == 23);
    expect(nominal, "an empty DoP ring sends nominal size packets");

    fp::UsbRing gap;
    gap.open(fa::OutFormat::S24, 2, 176400, 64, fp::Enc::I32, true, fp::kUnityIndex);
    gap.write(in.data(), 3);
    std::vector<int32_t> w(8 * 2);
    gap.cut(4, reinterpret_cast<uint8_t*>(w.data()));
    int32_t resumed[4] = {int32_t(0xfa1111), int32_t(0xfa2222), int32_t(0x053333), int32_t(0x054444)};
    gap.write(resumed, 2);
    gap.cut(2, reinterpret_cast<uint8_t*>(w.data() + 8));
    bool alternate = true, kept = true;
    for (uint32_t k = 0; k < 6; k++)
        for (uint32_t c = 0; c < 2; c++)
            alternate = alternate && (uint32_t(w[k * 2 + c]) >> 24) == (k & 1 ? 0xfau : 0x05u);
    for (uint32_t i = 0; i < 4; i++)
        kept = kept && ((uint32_t(w[8 + i]) >> 8) & 0xffff) == (uint32_t(resumed[i]) & 0xffff);
    expect(alternate, "frames after an odd idle gap continue the marker order");
    expect(kept, "the restamped frames keep their DSD bytes");
}

template <class Check>
void wrap(fp::UsbRing& ring, const std::vector<int32_t>& in, uint32_t n, Check check)
{
    std::vector<int32_t> out;
    uint32_t pos = 0;
    while (out.size() < size_t(n) * 2) {
        if (pos < n)
            pos += ring.write(in.data() + size_t(pos) * 2, std::min(41u, n - pos));
        uint32_t m = std::min(23u, ring.level());
        std::vector<int32_t> pkt(size_t(m) * 2);
        ring.cut(m, reinterpret_cast<uint8_t*>(pkt.data()));
        out.insert(out.end(), pkt.begin(), pkt.end());
    }
    check(out);
}

void ring_wraps()
{
    const uint32_t n = 1000;
    std::vector<int32_t> in = frames24(n, 11);
    fp::UsbRing pcm;
    pcm.open(fa::OutFormat::S24, 2, 48000, 64, fp::Enc::I32, false, fp::kUnityIndex);
    std::vector<int32_t> want = in;
    fp::Gain g;
    g.setup(48000, fp::kUnityIndex);
    g.run(want.data(), fa::OutFormat::S24, n, 2);
    wrap(pcm, in, n, [&](const std::vector<int32_t>& out) {
        bool same = true;
        for (size_t i = 0; i < want.size(); i++)
            same = same && out[i] == int32_t(uint32_t(want[i]) << 8);
        expect(same, "a 64 frame ring wrapped in 41 and 23 frame steps: the frames and the ramp unbroken");
    });
    fp::UsbRing dop;
    dop.open(fa::OutFormat::S24, 2, 176400, 64, fp::Enc::I32, true, fp::kUnityIndex);
    wrap(dop, in, n, [&](const std::vector<int32_t>& out) {
        bool marks = true, bytes = true;
        for (size_t k = 0; k < n; k++) {
            for (uint32_t c = 0; c < 2; c++) {
                uint32_t v = uint32_t(out[k * 2 + c]);
                marks = marks && (v >> 24) == (k & 1 ? 0xfau : 0x05u);
                bytes = bytes && ((v >> 8) & 0xffff) == (uint32_t(in[k * 2 + c]) & 0xffff);
            }
        }
        expect(marks, "a wrapped DoP ring alternates its markers");
        expect(bytes, "a wrapped DoP ring keeps every DSD byte");
    });
    fp::UsbRing narrow;
    narrow.open(fa::OutFormat::S16, 2, 44100, 64, fp::Enc::I16, true, fp::kUnityIndex);
    std::vector<int16_t> s16(32, 0x1234);
    narrow.write(s16.data(), 16);
    std::vector<int16_t> back(32);
    narrow.cut(16, reinterpret_cast<uint8_t*>(back.data()));
    expect(back[0] == 0 && back[30] >= 52 && back[30] <= 53, "DoP asked on S16 runs as PCM, ramped, with no stamp");
}

void ring_silence()
{
    fp::UsbRing ring;
    ring.open(fa::OutFormat::S16, 2, 44100, 1024, fp::Enc::I16, false, fp::kUnityIndex);
    std::vector<int16_t> out(12, 0x7777);
    expect(ring.cut(6, reinterpret_cast<uint8_t*>(out.data())) == 0, "an empty PCM ring gives no frames");
    bool zero = true;
    for (int16_t s : out)
        zero = zero && s == 0;
    expect(zero, "an empty PCM ring sends zeros");
    fp::UsbRing packed;
    packed.open(fa::OutFormat::S24, 2, 48000, 64, fp::Enc::I24Packed, true, fp::kUnityIndex);
    int32_t f[2] = {0x053456, 0x053456};
    packed.write(f, 1);
    uint8_t b[6];
    packed.cut(1, b);
    expect(b[0] == 0x56 && b[1] == 0x34 && b[2] == 0x05, "S24 on a 3 byte subslot packs the low 24 bits");
}

}

int main()
{
    geometry();
    nominal_44100();
    super_nominal();
    packet_cap();
    detection();
    shifts();
    relock();
    shift_log();
    cap_bound();
    retune_budget();
    nominal_fallbacks();
    implicit();
    ring_ramp();
    ring_dop();
    ring_wraps();
    ring_silence();
    matrix();
    drift();
    if (!failed)
        printf("uacpump: ok\n");
    return failed;
}
