#include "usb_sink.h"

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <thread>
#include <unistd.h>

#include "../../funeos/player/audio/src/engine.h"
#include "../../funeos/player/audio/src/thread.h"
#include "../../funeos/player/core/log.h"
#include "../sinkramp.h"
#include "uac_ctl.h"

namespace fp {

namespace {

constexpr int kOutputNice = -16;
constexpr int64_t kSecNs = 1000000000;
constexpr int64_t kMsNs = 1000000;
constexpr int64_t kSlackMs = 10;
constexpr int64_t kDrainSlackMs = 200;
constexpr int64_t kValidPollMs = 10;
constexpr int kRefineTries = 8;

bool track_word(const char* why)
{
    for (const char* x : {"channels not supported", "no playback", "rate not offered", "rate refined away",
                          "rate stage refused"})
        if (!strcmp(why, x))
            return true;
    return false;
}

int64_t steady_ms()
{
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

int64_t mono_ns()
{
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return int64_t(ts.tv_sec) * kSecNs + ts.tv_nsec;
}

int tid()
{
    return int(syscall(SYS_gettid));
}

uint32_t le(const uint8_t* p, uint32_t n)
{
    uint32_t v = 0;
    for (uint32_t i = 0; i < n; i++)
        v |= uint32_t(p[i]) << (8 * i);
    return v;
}

void put_le(uint8_t* p, uint32_t v, uint32_t n)
{
    for (uint32_t i = 0; i < n; i++)
        p[i] = uint8_t(v >> (8 * i));
}

}

UsbSink::Entered::Entered(DacSlot& s, uint64_t gen, bool open) : slot(s), use(s.enter(open))
{
    ok = use.ok() && (!gen || use.gen == gen);
}

UsbSink::UsbSink(DacSlot& slot) : slot_(slot) {}

UsbSink::~UsbSink()
{
    close();
    guard_->alive = false;
    int64_t until = steady_ms() + kSlackMs * 100;
    while (guard_->calls.load() && steady_ms() < until)
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
}

void UsbSink::hook(UsbXfer& x)
{
    if (x.on_done)
        return;
    std::shared_ptr<Guard> g = guard_;
    x.on_done = [this, g](UsbXfer& t) {
        g->calls++;
        if (g->alive.load())
            on_iso(t);
        g->calls--;
    };
}

void UsbSink::abort()
{
    abort_ = true;
    {
        std::lock_guard<std::mutex> l(wmu_);
    }
    wcv_.notify_all();
}

bool UsbSink::refusal() const
{
    return track_word(error_.load());
}

void UsbSink::lose(const char* why)
{
    if (why && !lost_.load())
        error_ = why;
    lost_ = true;
    {
        std::lock_guard<std::mutex> l(wmu_);
    }
    wcv_.notify_all();
}

void UsbSink::set_level(int index)
{
    int app, left, right;
    {
        std::lock_guard<std::mutex> l(lmu_);
        level_ = std::clamp(index, 0, kUnityIndex);
        gains(app, left, right);
    }
    ring_.aim(app);
    ring_.offsets(left, right);
}

void UsbSink::set_balance(int half_db)
{
    int app, left, right;
    {
        std::lock_guard<std::mutex> l(lmu_);
        if (half_db == bal_)
            return;
        bal_ = half_db;
        gains(app, left, right);
        if (hold_.load())
            balance_line(app, left, right);
    }
    ring_.aim(app);
    ring_.offsets(left, right);
}

void UsbSink::set_duck(bool on)
{
    {
        std::lock_guard<std::mutex> l(lmu_);
        duck_ = on;
    }
    ring_.duck(on);
}

int UsbSink::unit_index() const
{
    int floor = unit_.present ? std::max(0, uac::index_of(unit_.min)) : 0;
    if (duck_ && unit_dop_ && level_ > 0)
        return std::max(level_ - kDuckIndex, std::max(1, floor));
    return std::max(level_, floor);
}

int UsbSink::channel_index(int index, uint8_t c) const
{
    if (!split())
        return index;
    if (c == 0)
        return kUnityIndex;
    if (c != 1 && c != 2)
        return index;
    int off = std::max(0, c == 1 ? bal_ : -bal_);
    return std::max(index - off, std::max(0, uac::index_of(unit_.min)));
}

void UsbSink::gains(int& app, int& left, int& right) const
{
    int l = std::max(0, bal_), r = std::max(0, -bal_);
    if (!unit_live_) {
        app = level_;
        left = l;
        right = r;
        return;
    }
    int floor = std::max(0, uac::index_of(unit_.min));
    auto at = [floor](int v) { return v >= floor ? kUnityIndex : kUnityIndex - (floor - v); };
    if (!split()) {
        app = at(level_);
        left = l;
        right = r;
        return;
    }
    int a = at(level_ - l), b = at(level_ - r);
    app = std::max(a, b);
    left = app - a;
    right = app - b;
}

void UsbSink::balance_line(int app, int left, int right) const
{
    bool per = unit_live_ && split();
    int idx = unit_index();
    log_balance(std::max(0, bal_), std::max(0, -bal_), per ? channel_index(idx, 1) : -1, per ? channel_index(idx, 2) : -1,
                kUnityIndex - app + left, kUnityIndex - app + right);
}

int16_t UsbSink::unit_value(int index) const
{
    int d = std::clamp<int>(uac::db256(index), unit_.min, unit_.max);
    int res = std::max(1, unit_.res);
    int v = unit_.min + (d - unit_.min) / res * res;
    return int16_t(std::min(v, unit_.max));
}

void UsbSink::restore_nice()
{
    if (!niced_)
        return;
    niced_ = false;
    errno = 0;
    int r = setpriority(PRIO_PROCESS, tid(), nice_before_);
    fd::log_info("funeplayer: fd-output nice back to %d %s\n", nice_before_, r == 0 ? "set" : strerror(errno));
}

bool UsbSink::fail(const char* why, const DacSlot::Use& use, bool alt_set)
{
    error_ = why;
    refused_ = track_word(why);
    if (alt_set && hold_.load() && hold_.load()->io_ok.load() && strcmp(why, kNoDac) != 0) {
        restore_unit();
        hold_.load()->io->set_alt(plan_.iface, 0);
        if (plan_.feedback == UacFeedback::Implicit)
            hold_.load()->io->set_alt(plan_.feedback_iface, 0);
    }
    if (mode_.load() != Mode::Off) {
        quiet(kSlackMs);
        std::lock_guard<std::mutex> l(hold_.load()->tmu);
        hold_.load()->service = nullptr;
    }
    release_xfers();
    slot_.alt_closed(use);
    restore_nice();
    stream_++;
    mode_ = Mode::Off;
    hold_ = nullptr;
    return false;
}

bool UsbSink::set_rate(DacHold& h, const UacPlan& p, bool& refined, bool& absent)
{
    refined = false;
    absent = false;
    auto err = [&](UsbErr e) {
        error_ = e == UsbErr::NoDevice ? kNoDac : kDacError;
        return false;
    };
    UsbErr e = h.io->set_alt(p.iface, 0);
    if (e != UsbErr::Ok)
        return err(e);
    uint32_t got = 0;
    if (h.dev.uac2()) {
        uint8_t want[4];
        put_le(want, p.rate, 4);
        uint8_t src = h.dev.clock.source, ac = h.dev.control_iface;
        UsbSetup set = uac::entity(false, uac::kCur, uac::kSamFreq, 0, src, ac);
        UsbSetup get = uac::entity(true, uac::kCur, uac::kSamFreq, 0, src, ac);
        for (int i = 0; i < 2; i++) {
            e = h.control(set, want, 4, nullptr, &abort_);
            if (e != UsbErr::Ok)
                return err(e);
            uint8_t b[4] = {};
            e = h.control(get, b, 4, &got, &abort_);
            if (e != UsbErr::Ok)
                return err(e);
            uint32_t back = got >= 4 ? le(b, 4) : 0;
            refined = back != p.rate;
            absent = !back;
            if (!refined)
                break;
        }
        if (h.dev.clock.controls >> 2 & 1) {
            int64_t until = steady_ms() + kClockValidMs;
            for (;;) {
                uint8_t v = 0;
                e = h.control(uac::entity(true, uac::kCur, uac::kClockValid, 0, src, ac), &v, 1, &got, &abort_);
                if (e != UsbErr::Ok)
                    return err(e);
                if (v)
                    break;
                if (steady_ms() >= until) {
                    error_ = kDacError;
                    return false;
                }
                std::this_thread::sleep_for(std::chrono::milliseconds(kValidPollMs));
            }
        }
    }
    return true;
}

bool UsbSink::endpoint_rate(DacHold& h, const UacPlan& p, bool& refined, bool& absent)
{
    refined = false;
    absent = false;
    if (!alt_ || !alt_->data.freq_control)
        return true;
    uint8_t want[3];
    put_le(want, p.rate, 3);
    for (int i = 0; i < 2; i++) {
        UsbErr e = h.control(uac::endpoint(false, p.endpoint), want, 3, nullptr, &abort_);
        if (e != UsbErr::Ok) {
            error_ = e == UsbErr::NoDevice ? kNoDac : kDacError;
            return false;
        }
        uint8_t b[3] = {};
        uint32_t got = 0;
        e = h.control(uac::endpoint(true, p.endpoint), b, 3, &got, &abort_);
        if (e == UsbErr::NoDevice) {
            error_ = kNoDac;
            return false;
        }
        uint32_t back = e == UsbErr::Ok && got >= 3 ? le(b, 3) : 0;
        absent = !back;
        refined = back && back != p.rate;
        if (!refined)
            break;
    }
    return true;
}

void UsbSink::mute_send(DacHold& h, bool on)
{
    uint8_t v = on ? 1 : 0;
    for (uint8_t c = 0; c < 32; c++)
        if (unit_.mute >> c & 1)
            h.send(uac::entity(false, uac::kCur, uac::kMute, c, unit_.id, h.dev.control_iface), &v, 1);
}

void UsbSink::unit_send(DacHold& h, int index)
{
    int16_t v = unit_value(index);
    bool was_mute = sent_index_ == 0;
    bool same = sent_index_ >= 0 && v == unit_value(sent_index_) && sent_bal_ == bal_;
    if (same && was_mute == (index == 0)) {
        sent_index_ = index;
        return;
    }
    if (index == 0 && !was_mute)
        mute_send(h, true);
    if (!same) {
        for (uint8_t c = 0; c < 32; c++) {
            if (!(unit_.volume >> c & 1))
                continue;
            uint8_t b[2];
            put_le(b, uint16_t(unit_value(channel_index(index, c))), 2);
            h.send(uac::entity(false, uac::kCur, uac::kVolume, c, unit_.id, h.dev.control_iface), b, 2);
        }
    }
    if (index > 0 && was_mute)
        mute_send(h, false);
    sent_index_ = index;
    sent_bal_ = bal_;
}

void UsbSink::restore_unit()
{
    std::lock_guard<std::mutex> l(lmu_);
    bool dop = unit_dop_;
    unit_dop_ = false;
    int idx = unit_index();
    if (sent_index_ < 0 || sent_index_ == idx || !(unit_live_ || dop))
        return;
    uglide_.reset(idx);
    unit_send(*hold_.load(), idx);
}

bool UsbSink::set_unit(DacHold& h)
{
    std::unique_lock<std::mutex> l(lmu_);
    unit_ = h.unit;
    unit_live_ = false;
    sent_index_ = -1;
    if (!unit_.present)
        return true;
    int idx = unit_index();
    int bal = bal_;
    int16_t vs[32];
    for (uint8_t c = 0; c < 32; c++)
        vs[c] = unit_value(channel_index(idx, c));
    UnitRange u = unit_;
    l.unlock();
    uint8_t ac = h.dev.control_iface;
    uint8_t get_cur = h.dev.uac2() ? uac::kCur : uac::kGetCur;
    bool dead = false;
    auto set = [&](uint8_t sel, uint8_t c, const uint8_t* data, uint16_t n) {
        UsbErr e = h.control(uac::entity(false, uac::kCur, sel, c, u.id, ac), const_cast<uint8_t*>(data), n, nullptr,
                             &abort_);
        if (e == UsbErr::NoDevice)
            return false;
        dead = dead || e != UsbErr::Ok;
        return true;
    };
    uint8_t on = 1, off = 0;
    if (idx == 0)
        for (uint8_t c = 0; c < 32; c++)
            if ((u.mute >> c & 1) && !set(uac::kMute, c, &on, 1))
                return false;
    for (uint8_t c = 0; c < 32 && !dead; c++) {
        if (!(u.volume >> c & 1))
            continue;
        uint8_t b[2];
        put_le(b, uint16_t(vs[c]), 2);
        if (!set(uac::kVolume, c, b, 2))
            return false;
        uint8_t r[2] = {};
        uint32_t got = 0;
        UsbErr e = h.control(uac::entity(true, get_cur, uac::kVolume, c, u.id, ac), r, 2, &got, &abort_);
        if (e == UsbErr::NoDevice)
            return false;
        int back = int16_t(uint16_t(le(r, 2)));
        dead = dead || e != UsbErr::Ok || got < 2 || std::abs(back - vs[c]) > std::max(1, u.res);
    }
    if (idx > 0 && !dead)
        for (uint8_t c = 0; c < 32; c++)
            if ((u.mute >> c & 1) && !set(uac::kMute, c, &off, 1))
                return false;
    l.lock();
    unit_live_ = !dead;
    unit_dead_ = dead;
    uglide_.reset(idx);
    sent_index_ = idx;
    sent_bal_ = bal;
    if (dead)
        fd::log_info("funeplayer: usb unit %u did not read back, the app gain takes the level\n", unsigned(u.id));
    return true;
}

bool UsbSink::check_unit(DacHold& h)
{
    std::unique_lock<std::mutex> l(lmu_);
    if (!unit_live_)
        return true;
    UnitRange u = unit_;
    int idx = unit_index();
    int16_t vs[32];
    for (uint8_t c = 0; c < 32; c++)
        vs[c] = unit_value(channel_index(idx, c));
    l.unlock();
    uint8_t get_cur = h.dev.uac2() ? uac::kCur : uac::kGetCur;
    bool dead = false;
    for (uint8_t c = 0; c < 32 && !dead; c++) {
        if (!(u.volume >> c & 1))
            continue;
        int16_t v = vs[c];
        uint8_t b[2];
        put_le(b, uint16_t(v), 2);
        for (int i = 0; i < 2; i++) {
            uint8_t r[2] = {};
            uint32_t got = 0;
            UsbErr e = h.control(uac::entity(true, get_cur, uac::kVolume, c, u.id, h.dev.control_iface), r, 2, &got,
                                 &abort_);
            if (e == UsbErr::NoDevice)
                return false;
            int back = int16_t(uint16_t(le(r, 2)));
            dead = e != UsbErr::Ok || got < 2 || std::abs(back - v) > std::max(1, u.res);
            if (!dead || i)
                break;
            e = h.control(uac::entity(false, uac::kCur, uac::kVolume, c, u.id, h.dev.control_iface), b, 2, nullptr,
                          &abort_);
            if (e == UsbErr::NoDevice)
                return false;
        }
    }
    if (dead) {
        l.lock();
        unit_live_ = false;
        unit_dead_ = true;
        fd::log_info("funeplayer: usb unit %u changed at the alt, the app gain takes the level\n", unsigned(u.id));
    }
    return true;
}

int64_t UsbSink::xfer_ns() const
{
    return plan_.service_hz ? int64_t(geo_.packets) * kSecNs / plan_.service_hz : kSlackMs * kMsNs;
}

uint32_t UsbSink::inflight()
{
    uint32_t n = guard_->calls.load() > 0 ? 1 : 0;
    for (UsbXfer* x : outs_)
        n += x->flying.load() ? 1 : 0;
    for (UsbXfer* x : ins_)
        n += x->flying.load() ? 1 : 0;
    for (UsbXfer* x : fades_)
        n += x->flying.load() ? 1 : 0;
    return n;
}

uint32_t UsbSink::count_submitted(uint32_t wire)
{
    std::lock_guard<std::mutex> l(pmu_);
    int64_t take = std::min<int64_t>(old_wire_, wire);
    old_wire_ -= take;
    int64_t a = take * old_num_ + old_rem_;
    old_rem_ = a % old_den_;
    int64_t b = (int64_t(wire) - take) * num_ + rem_;
    rem_ = b % den_;
    int64_t in = a / old_den_ + b / den_;
    submitted_ += in;
    sent_wire_ += wire;
    queued_ += in;
    queued_wire_ += wire;
    return uint32_t(in);
}

void UsbSink::accepted(const UsbXfer& x)
{
    std::lock_guard<std::mutex> l(pmu_);
    queued_ -= x.in;
    queued_wire_ -= x.data;
    if (x.data)
        taken_++;
}

bool UsbSink::cut_pending()
{
    std::lock_guard<std::mutex> l(rmu_);
    return pending_ != nullptr;
}

uint64_t UsbSink::unsent_frames(std::vector<UsbXfer*> set)
{
    std::sort(set.begin(), set.end(), [](const UsbXfer* a, const UsbXfer* b) { return a->seq < b->seq; });
    uint64_t wire = std::max(1u, ring_.wire_bytes());
    uint64_t n = 0;
    for (size_t k = set.size(); k-- > 0;) {
        const UsbXfer& x = *set[k];
        size_t last = x.lengths.size();
        for (size_t i = x.lengths.size(); i-- > 0;)
            if (x.lengths[i] && i < x.actual.size() && x.actual[i] >= x.lengths[i]) {
                last = i;
                break;
            }
        if (last == x.lengths.size()) {
            n += x.frames;
            continue;
        }
        for (size_t j = last + 1; j < x.lengths.size(); j++)
            n += x.lengths[j] / wire;
        break;
    }
    return n;
}

void UsbSink::prefill(UsbXfer& x)
{
    uint32_t wire = ring_.wire_bytes();
    uint32_t off = 0, data = 0, frames = 0;
    bool shorted = false;
    for (size_t i = 0; i < x.lengths.size(); i++) {
        uint32_t n = pump_->next();
        uint32_t got = ring_.cut(n, x.buf.data() + off);
        shorted = shorted || got < n;
        x.lengths[i] = n * wire;
        off += n * wire;
        data += got;
        frames += n;
    }
    x.frames = frames;
    x.data = data;
    x.seq = ++seq_;
    frames_sent_ += frames;
    if (shorted && fed_.load() && !draining_.load())
        xruns_++;
    if (out_tap_ && off)
        out_tap_->add(x.buf.data(), off);
    x.in = count_submitted(data);
}

void UsbSink::on_iso(UsbXfer& x)
{
    uint64_t tag = x.tag.load();
    if (x.flying.load() && x.endpoint != plan_.endpoint)
        return;
    if (!tag) {
        x.taken = false;
        return;
    }
    if (tag != stream_.load())
        return;
    if (x.endpoint == plan_.endpoint)
        on_out(x, tag);
    else if (plan_.feedback == UacFeedback::Explicit)
        on_feedback(x);
    else
        on_implicit(x);
}

void UsbSink::on_out(UsbXfer& x, uint64_t tag)
{
    DacHold* h = hold_.load();
    if (!h)
        return;
    std::unique_lock<std::mutex> c(xmu_);
    if (x.flying.load() || tag != stream_.load())
        return;
    bool gone = x.err == UsbErr::NoDevice;
    bool late = false;
    for (UsbErr e : x.errs) {
        gone = gone || e == UsbErr::NoDevice;
        late = late || (e != UsbErr::Ok && e != UsbErr::NoDevice);
    }
    int64_t now = h->io->now_ns();
    {
        std::lock_guard<std::mutex> l(pmu_);
        completed_ += x.data;
        last_end_ns_ = now;
        if (based_)
            moved_ns_ = now;
        based_ = true;
    }
    if (gone) {
        lose(kNoDac);
        return;
    }
    if (late)
        xruns_++;
    if (x.err == UsbErr::Cancelled) {
        c.unlock();
        wcv_.notify_all();
        return;
    }
    if (x.err != UsbErr::Ok) {
        int64_t since = fail_since_.load();
        if (since < 0) {
            fail_since_ = now;
        } else if (now - since >= kUsbFailMs * kMsNs) {
            lose(kDacError);
            return;
        }
    } else {
        fail_since_ = -1;
    }
    if (mode_.load() == Mode::Run) {
        bool behind = false;
        {
            std::lock_guard<std::mutex> l(rmu_);
            behind = pending_ || !idle_.empty();
            if (behind)
                idle_.push_back(&x);
        }
        if (!behind) {
            prefill(x);
            UsbErr e = h->io->submit(x);
            if (e == UsbErr::Ok) {
                accepted(x);
            } else if (e == UsbErr::NoDevice) {
                lose(kNoDac);
            } else {
                std::lock_guard<std::mutex> l(rmu_);
                pending_ = &x;
                h->hurry = true;
            }
        }
    }
    c.unlock();
    wcv_.notify_all();
}

void UsbSink::on_feedback(UsbXfer& x)
{
    DacHold* h = hold_.load();
    if (!h)
        return;
    if (x.err == UsbErr::NoDevice) {
        lose(kNoDac);
        return;
    }
    if (x.err == UsbErr::Cancelled || mode_.load() != Mode::Run)
        return;
    if (x.err == UsbErr::Pipe) {
        pump_->feedback_stalled();
        return;
    }
    uint32_t each = plan_.feedback_bytes;
    for (size_t i = 0; i < x.actual.size(); i++)
        if (x.errs[i] == UsbErr::Ok && x.actual[i])
            pump_->feedback(x.buf.data() + i * each, std::min(x.actual[i], each));
    if (check_feedback_.load() && pump_->locked()) {
        check_feedback_ = false;
        uint32_t c = pump_->current16(), n = pump_->nominal16();
        uint64_t d = c > n ? c - n : n - c;
        if (d * 100 > n) {
            lose("rate refined away");
            return;
        }
        fd::log_info("funeplayer: usb rate refined, locked feedback within 1%% of %u\n", plan_.rate);
    }
    UsbErr e = h->io->submit(x);
    if (e == UsbErr::NoDevice)
        lose(kNoDac);
}

void UsbSink::on_implicit(UsbXfer& x)
{
    DacHold* h = hold_.load();
    if (!h)
        return;
    if (x.err == UsbErr::NoDevice) {
        lose(kNoDac);
        return;
    }
    if (x.err == UsbErr::Cancelled || mode_.load() != Mode::Run)
        return;
    for (size_t i = 0; i < x.actual.size(); i++)
        if (x.errs[i] == UsbErr::Ok && in_frame_)
            pump_->implicit(x.actual[i] / in_frame_);
    UsbErr e = h->io->submit(x);
    if (e == UsbErr::NoDevice)
        lose(kNoDac);
}

void UsbSink::service(int64_t now)
{
    DacHold* h = hold_.load();
    if (mode_.load() == Mode::Off || !h)
        return;
    bool pending = false;
    {
        std::lock_guard<std::mutex> l(rmu_);
        pending = pending_ != nullptr;
        if (!pending)
            h->hurry = false;
    }
    if (pending) {
        std::lock_guard<std::mutex> c(xmu_);
        UsbXfer* x = nullptr;
        if (mode_.load() == Mode::Run) {
            std::lock_guard<std::mutex> l(rmu_);
            x = pending_;
        }
        while (x) {
            UsbErr e = h->io->submit(*x);
            if (e == UsbErr::NoDevice) {
                lose(kNoDac);
                break;
            }
            if (e != UsbErr::Ok) {
                if (!lost_.load() && !abort_.load()) {
                    int64_t since = refused_since_.load();
                    if (since < 0)
                        refused_since_ = now;
                    else if (now - since >= kUsbFailMs * kMsNs)
                        lose(kDacError);
                }
                break;
            }
            accepted(*x);
            refused_since_ = -1;
            {
                std::lock_guard<std::mutex> l(rmu_);
                pending_ = nullptr;
                x = nullptr;
                if (!idle_.empty()) {
                    x = idle_.front();
                    idle_.erase(idle_.begin());
                    pending_ = x;
                }
            }
            if (x)
                prefill(*x);
        }
        std::lock_guard<std::mutex> l(rmu_);
        h->hurry = pending_ != nullptr;
    }
    if (now - tick_at_ < kUsbTickMs * kMsNs)
        return;
    tick_at_ = now;
    std::lock_guard<std::mutex> l(lmu_);
    if (!unit_live_)
        return;
    uglide_.aim(unit_index());
    if (uglide_.tick() || sent_bal_ != bal_)
        unit_send(*h, uglide_.at());
}

void UsbSink::release_xfers()
{
    for (std::vector<UsbXfer*>* v : {&outs_, &ins_, &fades_})
        for (UsbXfer* x : *v)
            x->taken = false;
    forget();
}

void UsbSink::forget()
{
    outs_.clear();
    ins_.clear();
    fades_.clear();
    std::lock_guard<std::mutex> l(rmu_);
    pending_ = nullptr;
    idle_.clear();
}

void UsbSink::renew(DacHold& h)
{
    for (std::vector<UsbXfer*>* v : {&outs_, &ins_})
        for (UsbXfer*& x : *v) {
            if (!x->flying.load())
                continue;
            UsbXfer* n = h.iso();
            n->control = false;
            n->endpoint = x->endpoint;
            n->buf.assign(x->buf.size(), 0);
            n->lengths = x->lengths;
            n->actual.assign(x->actual.size(), 0);
            n->errs.assign(x->errs.size(), UsbErr::Ok);
            hook(*n);
            x->tag = 0;
            x = n;
        }
}

bool UsbSink::submit_all()
{
    for (UsbXfer* x : outs_)
        prefill(*x);
    mode_ = Mode::Run;
    for (std::vector<UsbXfer*>* v : {&ins_, &outs_})
        for (UsbXfer* x : *v) {
            UsbErr e = hold_.load()->io->submit(*x);
            if (e != UsbErr::Ok) {
                error_ = e == UsbErr::NoDevice ? kNoDac : kDacError;
                return false;
            }
            if (v == &outs_)
                accepted(*x);
        }
    return true;
}

void UsbSink::quiet(int64_t extra_ms)
{
    std::vector<UsbXfer*> dropped;
    {
        std::lock_guard<std::mutex> c(xmu_);
        mode_ = Mode::Hold;
        UsbXfer* p = nullptr;
        {
            std::lock_guard<std::mutex> l(rmu_);
            p = pending_;
            pending_ = nullptr;
            idle_.clear();
        }
        refused_since_ = -1;
        if (p) {
            {
                std::lock_guard<std::mutex> l(pmu_);
                submitted_ -= p->in;
                queued_ -= p->in;
                sent_wire_ -= p->data;
                queued_wire_ -= p->data;
            }
            frames_sent_ -= p->frames;
            p->actual.assign(p->actual.size(), 0);
            dropped.push_back(p);
        }
    }
    int64_t until = steady_ms() + (xfer_ns() * int64_t(kUsbTransfers)) / kMsNs + extra_ms;
    while (inflight() && steady_ms() < until && !lost_.load()) {
        std::unique_lock<std::mutex> l(wmu_);
        wcv_.wait_for(l, std::chrono::milliseconds(1));
    }
    if (inflight() && hold_.load()->io_ok.load()) {
        std::vector<UsbXfer*> cut;
        for (UsbXfer* x : outs_)
            if (x->flying.load())
                cut.push_back(x);
        std::sort(cut.begin(), cut.end(), [](const UsbXfer* a, const UsbXfer* b) { return a->seq > b->seq; });
        for (UsbXfer* x : cut)
            hold_.load()->io->cancel(*x);
        for (std::vector<UsbXfer*>* v : {&ins_, &fades_})
            for (UsbXfer* x : *v)
                if (x->flying.load())
                    hold_.load()->io->cancel(*x);
        until = steady_ms() + kSlackMs;
        while (inflight() && steady_ms() < until)
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        for (UsbXfer* x : cut)
            if (!x->flying.load())
                dropped.push_back(x);
    }
    ring_.skip(unsent_frames(dropped));
}

void UsbSink::fade_window(DacHold& h)
{
    if (!pump_ || inflight())
        return;
    uint32_t total = std::max<uint32_t>(1, uint32_t(uint64_t(plan_.rate) * kSinkRampMs / 1000));
    uint32_t packets = uint32_t((uint64_t(plan_.service_hz) * kSinkRampMs + 999) / 1000);
    uint32_t wire = ring_.wire_bytes();
    uint32_t at = 0;
    stream_++;
    uint64_t tag = stream_.load();
    UsbXfer* refused = nullptr;
    while (packets) {
        uint32_t n = std::min(packets, kUsbMaxPackets);
        packets -= n;
        UsbXfer* x = h.iso();
        fades_.push_back(x);
        x->control = false;
        x->endpoint = plan_.endpoint;
        x->tag = tag;
        x->buf.assign(size_t(n) * plan_.max_packet, 0);
        x->lengths.assign(n, 0);
        x->actual.assign(n, 0);
        x->errs.assign(n, UsbErr::Ok);
        hook(*x);
        uint32_t from = at;
        uint32_t off = 0;
        for (uint32_t i = 0; i < n; i++) {
            uint32_t f = pump_->next();
            ring_.fade(f, total, at, x->buf.data() + off);
            at += f;
            x->lengths[i] = f * wire;
            off += f * wire;
        }
        x->frames = at - from;
        x->data = 0;
        x->seq = ++seq_;
        if (out_tap_ && off)
            out_tap_->add(x->buf.data(), off);
        if (h.io->submit(*x) != UsbErr::Ok) {
            refused = x;
            break;
        }
    }
    int64_t until = steady_ms() + int64_t(kSinkRampMs) + (xfer_ns() * int64_t(kUsbTransfers)) / kMsNs + kSlackMs;
    while (inflight() && steady_ms() < until)
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    std::vector<UsbXfer*> cut;
    for (size_t i = fades_.size(); i-- > 0;)
        if (fades_[i]->flying.load())
            cut.push_back(fades_[i]);
    std::vector<UsbXfer*> faded;
    if (!cut.empty() && h.io_ok.load()) {
        for (UsbXfer* x : cut)
            h.io->cancel(*x);
        auto flying = [&]() {
            return std::any_of(cut.begin(), cut.end(), [](const UsbXfer* x) { return x->flying.load(); });
        };
        until = steady_ms() + kSlackMs;
        while (flying() && steady_ms() < until)
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        for (UsbXfer* x : cut)
            if (!x->flying.load())
                faded.push_back(x);
    }
    if (refused)
        faded.push_back(refused);
    ring_.skip(unsent_frames(faded));
}

bool UsbSink::open(const fa::PcmFormat& in, fa::SinkInfo& info, const fa::SinkRequest& req)
{
    close();
    forget();
    error_ = "";
    refused_ = false;
    lost_ = false;
    unit_dead_ = false;
    drained_ = false;
    draining_ = false;
    fed_ = false;
    fail_since_ = -1;
    refused_since_ = -1;
    if (abort_) {
        error_ = "aborted";
        return false;
    }
    if (!in.rate || !in.channels) {
        error_ = "channels not supported";
        refused_ = true;
        return false;
    }
    Entered e(slot_, 0, true);
    if (!e.ok) {
        error_ = kNoDac;
        slot_.alt_closed(e.use);
        return false;
    }
    DacHold& h = *e.use.hold;
    hold_ = &h;
    {
        std::lock_guard<std::mutex> l(lmu_);
        sent_index_ = -1;
        unit_dop_ = false;
    }
    gen_ = e.use.gen;
    stream_++;
    errno = 0;
    nice_before_ = getpriority(PRIO_PROCESS, tid());
    niced_ = true;
    int r = setpriority(PRIO_PROCESS, tid(), kOutputNice);
    fd::log_info("funeplayer: fd-output nice %d from %d %s\n", kOutputNice, nice_before_,
                 r == 0 ? "set" : strerror(errno));
    std::vector<uint32_t> rates = h.rates;
    bool alt_set = false;
    bool dop = in.pad & fa::kDopFlag;
    check_feedback_ = false;
    auto keep = [&](bool refined, bool absent) {
        if (!refined)
            return true;
        if (absent && plan_.feedback == UacFeedback::Explicit) {
            check_feedback_ = true;
            return true;
        }
        fd::log_info("funeplayer: usb rate %u refined away\n", plan_.rate);
        return false;
    };
    for (int tries = 0;; tries++) {
        plan_ = uac_plan(h.dev, h.speed, in, rates, dsp_);
        if (!plan_.ok())
            return fail(plan_.why, e.use, alt_set);
        alt_ = nullptr;
        for (const UacAlt& a : h.dev.alts)
            if (a.iface == plan_.iface && a.alt == plan_.alt)
                alt_ = &a;
        alt_set = true;
        bool refined = false, absent = false;
        if (!set_rate(h, plan_, refined, absent))
            return fail(error_.load(), e.use, alt_set);
        if (keep(refined, absent))
            break;
        if (tries >= kRefineTries)
            return fail("rate refined away", e.use, alt_set);
        rates.erase(std::remove(rates.begin(), rates.end(), plan_.rate), rates.end());
    }
    {
        std::lock_guard<std::mutex> l(lmu_);
        unit_dop_ = dop;
    }
    if (!set_unit(h))
        return fail(kNoDac, e.use, alt_set);
    if (dop && unit_dead_)
        return fail(kUnitDead, e.use, alt_set);
    UsbErr ae = h.io->set_alt(plan_.iface, plan_.alt);
    if (ae == UsbErr::Ok && plan_.feedback == UacFeedback::Implicit)
        ae = h.io->set_alt(plan_.feedback_iface, plan_.feedback_alt);
    if (ae != UsbErr::Ok)
        return fail(ae == UsbErr::NoDevice ? kNoDac : kDacError, e.use, alt_set);
    if (!h.dev.uac2()) {
        bool refined = false, absent = false;
        if (!endpoint_rate(h, plan_, refined, absent))
            return fail(error_.load(), e.use, alt_set);
        if (!keep(refined, absent))
            return fail("rate refined away", e.use, alt_set);
    }
    if (!check_unit(h))
        return fail(kNoDac, e.use, alt_set);
    if (dop && unit_dead_)
        return fail(kUnitDead, e.use, alt_set);
    dop_ = dop;
    in_rate_ = in.rate;
    num_ = plan_.staged ? in.rate : 1;
    den_ = plan_.staged ? plan_.rate : 1;
    fmt_ = plan_.format;
    frame_bytes_ = plan_.channels * fa::out_bytes(fmt_);
    if (plan_.staged) {
        if (!stage_.setup(in.rate, plan_.rate))
            return fail("rate stage refused", e.use, alt_set);
    } else {
        stage_.off();
    }
    block_ = usb_block(in.rate, req);
    pump_ = std::make_unique<UsbPump>(plan_.service_hz, plan_.rate, plan_.frame_bytes, plan_.max_packet, plan_.speed,
                                      plan_.feedback);
    geo_ = usb_geometry(in.rate, plan_.service_hz, block_, usb_cap_in(pump_->cap(), in.rate, plan_.rate));
    uint32_t ring = uint32_t(std::max<uint64_t>(uint64_t(geo_.ring) * den_ / num_, uint64_t(block_) * den_ / num_ + 1));
    int app, left, right;
    {
        std::lock_guard<std::mutex> l(lmu_);
        gains(app, left, right);
        balance_line(app, left, right);
    }
    ring_.open(fmt_, plan_.channels, plan_.rate, ring, plan_.enc, dop_, app);
    ring_.offsets(left, right);
    in_frame_ = 0;
    if (plan_.feedback == UacFeedback::Implicit)
        for (const UacAlt& a : h.dev.alts)
            if (a.iface == plan_.feedback_iface && a.alt == plan_.feedback_alt)
                in_frame_ = uint32_t(a.channels) * a.subslot;
    uint64_t tag = stream_.load();
    auto make = [&](uint8_t ep, uint32_t packets, uint32_t each, std::vector<UsbXfer*>& into) {
        UsbXfer* x = h.iso();
        into.push_back(x);
        x->control = false;
        x->endpoint = ep;
        x->tag = tag;
        x->buf.assign(size_t(packets) * each, 0);
        x->lengths.assign(packets, ep & 0x80 ? each : 0);
        x->actual.assign(packets, 0);
        x->errs.assign(packets, UsbErr::Ok);
        hook(*x);
    };
    for (uint32_t i = 0; i < geo_.transfers; i++)
        make(plan_.endpoint, geo_.packets, plan_.max_packet, outs_);
    if (plan_.feedback == UacFeedback::Explicit)
        make(plan_.feedback_endpoint, kUsbFeedbackPackets, plan_.feedback_bytes, ins_);
    else if (plan_.feedback == UacFeedback::Implicit)
        for (uint32_t i = 0; i < 2; i++)
            make(plan_.feedback_endpoint, geo_.packets, plan_.feedback_bytes, ins_);
    {
        std::lock_guard<std::mutex> l(pmu_);
        handed_ = submitted_ = sent_wire_ = completed_ = old_wire_ = 0;
        queued_ = queued_wire_ = 0;
        old_num_ = num_;
        old_den_ = den_;
        rem_ = old_rem_ = 0;
        last_end_ns_ = 0;
        last_delay_ = 0;
        armed_ns_ = h.io->now_ns();
        moved_ns_ = 0;
        based_ = false;
    }
    tick_at_ = h.io->now_ns();
    {
        std::lock_guard<std::mutex> l(h.tmu);
        h.service = [this](int64_t now) { service(now); };
    }
    bool sent;
    {
        std::lock_guard<std::mutex> c(xmu_);
        sent = submit_all();
    }
    if (!sent)
        return fail(error_.load(), e.use, alt_set);
    shown_rate_ = plan_.rate;
    shown_resampled_ = plan_.staged;
    open_ = true;
    info.format = fmt_;
    info.channels = plan_.channels;
    info.period = block_;
    info.buffer = uint32_t(uint64_t(ring) * num_ / den_) + geo_.in_flight;
    fd::log_info("funeplayer: usb open %u hz alt %u.%u, %u packets x %u, ring %u\n", plan_.rate, plan_.iface,
                 plan_.alt, geo_.packets, geo_.transfers, ring);
    return true;
}

bool UsbSink::retune(const fa::PcmFormat& in, fa::SinkInfo& info)
{
    if (!open_ || drained_ || dop_ || (in.pad & fa::kDopFlag) || lost_ || abort_)
        return false;
    Entered e(slot_, gen_);
    if (!e.ok)
        return false;
    UacPlan p = uac_plan(hold_.load()->dev, hold_.load()->speed, in, hold_.load()->rates, dsp_);
    if (!p.ok() || p.iface != plan_.iface || p.alt != plan_.alt || p.enc != plan_.enc || p.rate != plan_.rate ||
        p.channels != plan_.channels)
        return false;
    {
        std::lock_guard<std::mutex> l(pmu_);
        if (old_wire_)
            return false;
    }
    uint32_t num = p.staged ? in.rate : 1;
    uint32_t den = p.staged ? p.rate : 1;
    uint32_t ring_wire = ring_.capacity();
    if (!usb_kept_fits(ring_wire, num, den, geo_.transfers, geo_.packets, usb_cap_in(pump_->cap(), in.rate, p.rate)))
        return false;
    if (stage_.active() && !stage_.flush(fmt_, put, this))
        return false;
    if (p.staged) {
        if (!stage_.setup(in.rate, p.rate))
            return false;
    } else {
        stage_.off();
    }
    {
        std::lock_guard<std::mutex> l(pmu_);
        old_wire_ = ring_.level();
        old_num_ = num_;
        old_den_ = den_;
        old_rem_ = rem_;
        rem_ = 0;
        num_ = num;
        den_ = den;
    }
    in_rate_ = in.rate;
    plan_.staged = p.staged;
    shown_resampled_ = p.staged;
    block_ = usb_block(in.rate);
    geo_.in_flight = usb_in_flight(geo_.transfers, geo_.packets, in.rate, plan_.service_hz);
    info.format = fmt_;
    info.channels = plan_.channels;
    info.period = block_;
    info.buffer = uint32_t(uint64_t(ring_wire) * num_ / den_) + geo_.in_flight;
    return true;
}

bool UsbSink::put(void* ctx, const uint8_t* bytes, uint32_t frames)
{
    return static_cast<UsbSink*>(ctx)->push(bytes, frames);
}

bool UsbSink::push(const uint8_t* p, uint32_t frames)
{
    left_ = frames;
    while (left_) {
        uint32_t n = ring_.write(p, left_);
        p += size_t(n) * frame_bytes_;
        left_ -= n;
        if (!left_)
            break;
        if (lost_.load() || abort_.load() || !hold_.load()->io_ok.load()) {
            if (!abort_.load())
                lose();
            return false;
        }
        int64_t now = hold_.load()->io->now_ns(), armed = 0, moved = 0;
        {
            std::lock_guard<std::mutex> g(pmu_);
            armed = armed_ns_;
            moved = moved_ns_;
        }
        int64_t idle = now - (moved ? moved : armed);
        if (idle > int64_t(moved ? fa::Engine::kStuckMoveMs : fa::Engine::kStuckStartMs) * kMsNs) {
            fd::log_info("funeplayer: usb no move for %lld ms, dac error\n", static_cast<long long>(idle / kMsNs));
            lose(kDacError);
            return false;
        }
        std::unique_lock<std::mutex> l(wmu_);
        wcv_.wait_for(l, std::chrono::nanoseconds(std::max<int64_t>(xfer_ns(), kMsNs)));
    }
    return true;
}

int UsbSink::write(const void* data, uint32_t frames)
{
    if (!open_ || abort_)
        return -1;
    Entered e(slot_, gen_);
    if (!e.ok || lost_.load() || drained_) {
        if (!e.ok)
            lose();
        fa::sleep_us(long(uint64_t(frames) * 1000000 / std::max(1u, in_rate_)));
        return -1;
    }
    if (in_tap_)
        in_tap_->add(data, size_t(frames) * frame_bytes_);
    fed_ = true;
    const uint8_t* p = static_cast<const uint8_t*>(data);
    uint32_t used = frames;
    left_ = 0;
    bool ok = stage_.active() ? stage_.run(p, frames, fmt_, put, this, &used) : push(p, frames);
    uint32_t back = stage_.active() ? uint32_t(uint64_t(left_) * num_ / den_) : left_;
    uint32_t took = ok ? frames : used > back && lost_.load() ? used - back : 0;
    int64_t flying = 0;
    {
        std::lock_guard<std::mutex> l(pmu_);
        handed_ += took;
        flying = std::max<int64_t>(0, sent_wire_ - completed_);
    }
    ahead_ms_ = plan_.rate ? uint32_t((ring_.level() + flying) * 1000 / plan_.rate) : 0;
    if (ok)
        return int(frames);
    return took ? int(took) : -1;
}

bool UsbSink::position(uint32_t& delay, timespec& ts)
{
    if (!open_)
        return false;
    Entered e(slot_, gen_);
    std::lock_guard<std::mutex> l(pmu_);
    int64_t now;
    if (!e.ok) {
        now = mono_ns();
        delay = uint32_t(std::min<int64_t>(last_delay_, UINT32_MAX));
        ts = timespec{time_t(now / kSecNs), long(now % kSecNs)};
        return true;
    }
    now = hold_.load()->io->now_ns();
    int64_t d = std::max<int64_t>(0, handed_ - submitted_ + queued_);
    last_delay_ = d;
    delay = uint32_t(std::min<int64_t>(d, UINT32_MAX));
    int64_t ahead = std::max<int64_t>(0, sent_wire_ - queued_wire_ - completed_);
    if (last_end_ns_ > 0 && plan_.rate) {
        int64_t played = (now - last_end_ns_) * plan_.rate / kSecNs;
        ahead = std::max<int64_t>(0, ahead - played);
    }
    int64_t at = now + (plan_.rate ? ahead * kSecNs / plan_.rate : 0);
    ts = timespec{time_t(at / kSecNs), long(at % kSecNs)};
    return true;
}

bool UsbSink::restart()
{
    std::lock_guard<std::mutex> l(pmu_);
    handed_ = submitted_ = sent_wire_ = completed_ = old_wire_ = 0;
    queued_ = queued_wire_ = 0;
    old_num_ = num_;
    old_den_ = den_;
    rem_ = old_rem_ = 0;
    last_end_ns_ = 0;
    last_delay_ = 0;
    armed_ns_ = hold_.load()->io->now_ns();
    moved_ns_ = 0;
    based_ = false;
    return true;
}

bool UsbSink::flush()
{
    if (!open_ || drained_)
        return true;
    Entered e(slot_, gen_);
    if (!e.ok)
        return false;
    quiet(kSlackMs);
    if (!lost_.load() && !abort_.load())
        fade_window(*hold_.load());
    ring_.flush();
    stage_.reset();
    fed_ = false;
    for (UsbXfer* x : fades_)
        x->taken = false;
    fades_.clear();
    bool sent = true;
    {
        std::lock_guard<std::mutex> c(xmu_);
        restart();
        stream_++;
        uint64_t tag = stream_.load();
        renew(*hold_.load());
        for (std::vector<UsbXfer*>* v : {&outs_, &ins_})
            for (UsbXfer* x : *v)
                x->tag = tag;
        if (!lost_.load() && !abort_.load())
            sent = submit_all();
    }
    if (!sent)
        lose(error_.load());
    return sent;
}

void UsbSink::drain()
{
    if (!open_ || drained_ || lost_.load() || abort_.load())
        return;
    Entered e(slot_, gen_);
    if (!e.ok)
        return;
    if (stage_.active())
        stage_.flush(fmt_, put, this);
    draining_ = true;
    int64_t ring_ms = plan_.rate ? int64_t(ring_.level()) * 1000 / plan_.rate : 0;
    int64_t until = steady_ms() + ring_ms + kDrainSlackMs;
    bool was = false;
    uint64_t seen = taken_.load();
    for (;;) {
        bool held = cut_pending();
        uint64_t took = taken_.load();
        if (was && (!held || took != seen)) {
            ring_ms = plan_.rate ? int64_t(ring_.level()) * 1000 / plan_.rate : 0;
            until = steady_ms() + ring_ms + kDrainSlackMs;
        }
        seen = took;
        was = held;
        if (!(ring_.level() || held) || steady_ms() >= until || lost_.load() || abort_.load())
            break;
        std::unique_lock<std::mutex> l(wmu_);
        wcv_.wait_for(l, std::chrono::milliseconds(1));
    }
    if (dop_) {
        uint64_t mark = frames_sent_.load() + uint64_t(plan_.rate) * kSinkRampMs / 1000;
        until = steady_ms() + int64_t(kSinkRampMs) + kDrainSlackMs;
        while (frames_sent_.load() < mark && steady_ms() < until && !lost_.load() && !abort_.load()) {
            std::unique_lock<std::mutex> l(wmu_);
            wcv_.wait_for(l, std::chrono::milliseconds(1));
        }
    }
    quiet(kSlackMs);
    if (!lost_.load() && hold_.load()->io_ok.load()) {
        restore_unit();
        hold_.load()->io->set_alt(plan_.iface, 0);
        if (plan_.feedback == UacFeedback::Implicit)
            hold_.load()->io->set_alt(plan_.feedback_iface, 0);
    }
    slot_.alt_closed(e.use);
    restore_nice();
    draining_ = false;
    drained_ = true;
    ahead_ms_ = 0;
}

void UsbSink::close()
{
    if (!open_)
        return;
    Entered e(slot_, gen_);
    if (e.ok) {
        if (!drained_) {
            quiet(kSlackMs);
            if (!lost_.load() && !abort_.load())
                fade_window(*hold_.load());
            if (!lost_.load() && hold_.load()->io_ok.load()) {
                restore_unit();
                hold_.load()->io->set_alt(plan_.iface, 0);
                if (plan_.feedback == UacFeedback::Implicit)
                    hold_.load()->io->set_alt(plan_.feedback_iface, 0);
            }
            slot_.alt_closed(e.use);
        }
        {
            std::lock_guard<std::mutex> l(hold_.load()->tmu);
            hold_.load()->service = nullptr;
        }
        release_xfers();
    } else {
        forget();
    }
    restore_nice();
    {
        std::lock_guard<std::mutex> l(pmu_);
        fd::log_info("funeplayer: usb close presented %lld of %lld\n", static_cast<long long>(submitted_),
                     static_cast<long long>(handed_));
    }
    stream_++;
    mode_ = Mode::Off;
    open_ = false;
    hold_ = nullptr;
    ahead_ms_ = 0;
    stage_.reset();
    stage_.off();
    shown_resampled_ = false;
}

}
