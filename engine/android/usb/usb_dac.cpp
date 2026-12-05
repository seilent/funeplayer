#include "usb_dac.h"

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cstring>
#include <fcntl.h>
#include <pthread.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <unistd.h>

#include "../../funeos/player/audio/src/sink.h"
#include "../../funeos/player/core/log.h"
#include "../wire.h"
#include "uac_ctl.h"

namespace fp {

namespace {

constexpr int kUsbNice = -16;
constexpr int64_t kPumpIdleNs = 10000000;
constexpr int64_t kPumpHurryNs = 1000000;
constexpr int64_t kSliceMs = 10;
constexpr int64_t kReapPollMs = 5;
constexpr uint16_t kVolumeRange = 8;
constexpr uint16_t kRangeHead = 2;
constexpr uint16_t kFreqRange = 12;
constexpr uint16_t kMaxFreqRanges = 16;
constexpr uint32_t kHighRates[] = {705600, 768000};

int64_t steady_ms()
{
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

int16_t s16(const uint8_t* p)
{
    return int16_t(uint16_t(p[0] | p[1] << 8));
}

uint32_t u32(const uint8_t* p)
{
    return uint32_t(p[0]) | uint32_t(p[1]) << 8 | uint32_t(p[2]) << 16 | uint32_t(p[3]) << 24;
}

bool in_range(uint32_t r, uint32_t lo, uint32_t hi, uint32_t res)
{
    return r >= lo && r <= hi && (!res || (r - lo) % res == 0);
}

}

bool decode_probe(const std::vector<uint8_t>& b, DacProbe& out)
{
    w::Reader in(b.data(), b.size());
    out.why = in.str();
    out.name = in.str();
    out.dac.vendor = uint16_t(in.i32());
    out.dac.product = uint16_t(in.i32());
    out.dac.serial = in.str();
    in.i32();
    std::string d = in.str();
    out.desc.assign(d.begin(), d.end());
    int32_t n = in.i32();
    for (int32_t i = 0; i < n && in.ok(); i++)
        in.i32();
    return in.done();
}

bool decode_grant(const std::vector<uint8_t>& b, DacGrant& out)
{
    w::Reader in(b.data(), b.size());
    out.why = in.str();
    out.name = in.str();
    out.dac.vendor = uint16_t(in.i32());
    out.dac.product = uint16_t(in.i32());
    out.dac.serial = in.str();
    out.fd = in.i32();
    std::string d = in.str();
    out.desc.assign(d.begin(), d.end());
    int32_t n = in.i32();
    out.ifaces.clear();
    for (int32_t i = 0; i < n && in.ok(); i++)
        out.ifaces.push_back(uint8_t(in.i32()));
    return in.done();
}

DacPend* DacHold::pend()
{
    std::lock_guard<std::mutex> l(pmu);
    for (auto& p : pends)
        if (!p->owned.load() && p->reaped.load()) {
            p->owned = true;
            p->reaped = false;
            return p.get();
        }
    pends.push_back(std::make_unique<DacPend>());
    DacPend* p = pends.back().get();
    p->owned = true;
    p->reaped = false;
    p->x.on_done = [p](UsbXfer&) {
        {
            std::lock_guard<std::mutex> g(p->mu);
            p->done = true;
        }
        p->cv.notify_all();
        p->reaped = true;
    };
    return p;
}

UsbErr DacHold::control(const UsbSetup& s, uint8_t* data, uint16_t len, uint32_t* got, const std::atomic<bool>* stop,
                        int64_t ms)
{
    if (!io_ok)
        return UsbErr::Cancelled;
    DacPend* p = pend();
    {
        std::lock_guard<std::mutex> l(p->mu);
        p->done = false;
    }
    bool in = s.type & 0x80;
    p->x.control = true;
    p->x.setup = s;
    p->x.buf.assign(len, 0);
    if (!in && data && len)
        memcpy(p->x.buf.data(), data, len);
    p->x.done = 0;
    p->x.err = UsbErr::Ok;
    UsbErr e = io->submit(p->x);
    if (e != UsbErr::Ok) {
        p->reaped = true;
        p->owned = false;
        return e;
    }
    int64_t until = steady_ms() + ms;
    bool fin = false;
    bool quit = false;
    {
        std::unique_lock<std::mutex> l(p->mu);
        for (;;) {
            if (p->done)
                break;
            quit = (stop && stop->load()) || !io_ok.load();
            int64_t left = until - steady_ms();
            if (quit || left <= 0)
                break;
            p->cv.wait_for(l, std::chrono::milliseconds(std::min(left, kSliceMs)));
        }
        fin = p->done;
    }
    if (!fin) {
        if (io_ok)
            io->cancel(p->x);
        p->owned = false;
        return quit ? UsbErr::Cancelled : UsbErr::Timeout;
    }
    UsbErr r = p->x.err;
    if (r == UsbErr::Ok) {
        if (got)
            *got = p->x.done;
        if (in && data)
            memcpy(data, p->x.buf.data(), std::min<size_t>(len, p->x.done));
    }
    p->owned = false;
    return r;
}

void DacHold::send(const UsbSetup& s, const uint8_t* data, uint16_t len)
{
    if (!io_ok)
        return;
    DacPend* p = pend();
    {
        std::lock_guard<std::mutex> l(p->mu);
        p->done = false;
    }
    p->owned = false;
    p->x.control = true;
    p->x.setup = s;
    p->x.buf.assign(data, data + len);
    p->x.done = 0;
    p->x.err = UsbErr::Ok;
    if (io->submit(p->x) != UsbErr::Ok)
        p->reaped = true;
}

UsbXfer* DacHold::iso()
{
    std::lock_guard<std::mutex> l(pmu);
    for (auto& x : isos)
        if (!x->taken.load() && !x->flying.load()) {
            x->taken = true;
            return x.get();
        }
    isos.push_back(std::make_unique<UsbXfer>());
    isos.back()->taken = true;
    return isos.back().get();
}

void DacHold::cancel_all()
{
    std::lock_guard<std::mutex> l(pmu);
    for (auto& p : pends)
        if (!p->reaped.load())
            io->cancel(p->x);
    for (auto& x : isos)
        if (x->flying.load())
            io->cancel(*x);
}

bool DacHold::reaped()
{
    std::lock_guard<std::mutex> l(pmu);
    for (auto& p : pends)
        if (!p->reaped.load())
            return false;
    for (auto& x : isos)
        if (x->flying.load())
            return false;
    return true;
}

void DacHold::run_pump()
{
    errno = 0;
    int r = setpriority(PRIO_PROCESS, int(syscall(SYS_gettid)), kUsbNice);
    fd::log_info("funeplayer: fp-usb nice %d %s\n", kUsbNice, r == 0 ? "set" : strerror(errno));
    while (!quit.load()) {
        io->events(hurry.load() ? kPumpHurryNs : kPumpIdleNs);
        int64_t now = io->now_ns();
        std::lock_guard<std::mutex> l(tmu);
        if (service)
            service(now);
    }
    {
        std::lock_guard<std::mutex> l(emu);
        exited = true;
        ecv.notify_all();
    }
}

DacSlot::DacSlot(UsbConfig cfg, std::function<void(std::function<void()>)> lane, std::function<void(DacNote)> note,
                 std::function<int64_t()> now_ms)
    : cfg_(std::move(cfg)), lane_(std::move(lane)), note_(std::move(note)), now_ms_(std::move(now_ms))
{
}

DacSlot::~DacSlot()
{
    shutdown();
    for (auto& x : leaked_)
        (void)x.release();
}

void DacSlot::shutdown()
{
    std::unique_ptr<DacHold> h;
    {
        std::lock_guard<std::mutex> l(mu_);
        h = std::move(hold_);
    }
    if (h)
        teardown(std::move(h), true, true);
}

void DacSlot::signal()
{
    {
        std::lock_guard<std::mutex> l(wmu_);
    }
    wcv_.notify_all();
}

bool DacSlot::wait_for(const std::function<bool()>& done, int64_t timeout_ns)
{
    int64_t until = steady_ms() + timeout_ns / 1000000;
    while (!done()) {
        int64_t left = until - steady_ms();
        if (left <= 0)
            return false;
        std::unique_lock<std::mutex> l(wmu_);
        wcv_.wait_for(l, std::chrono::milliseconds(std::min(left, kSliceMs)));
    }
    return true;
}

bool DacSlot::queued(Job j) const
{
    return std::any_of(jobs_.begin(), jobs_.end(), [j](const Queued& q) { return q.job == j; });
}

void DacSlot::post(Job j, std::unique_lock<std::mutex>&, uint64_t id, const std::string& name)
{
    jobs_.push_back(Queued{j, id, name});
    lane_([this]() { run_next(); });
}

void DacSlot::failed(uint64_t id, const char* why)
{
    if (!id)
        return;
    hold_done_ = std::max(hold_done_, id);
    hold_ok_ = false;
    hold_why_ = why;
}

void DacSlot::use(const std::string& name)
{
    std::lock_guard<std::mutex> l(mu_);
    use_ = name;
}

void DacSlot::probe()
{
    std::unique_lock<std::mutex> l(mu_);
    if (!usable() || queued(Job::Probe))
        return;
    post(Job::Probe, l);
}

uint64_t DacSlot::hold()
{
    uint64_t id = 0;
    {
        std::unique_lock<std::mutex> l(mu_);
        auto it = std::find_if(jobs_.begin(), jobs_.end(), [](const Queued& q) { return q.job == Job::Release; });
        if (it != jobs_.end()) {
            jobs_.erase(it);
            if (state_ == DacState::Releasing)
                state_ = DacState::Held;
        }
        if (state_ == DacState::Held && ready_)
            return 0;
        if (state_ == DacState::Held || state_ == DacState::Holding)
            return hold_id_;
        for (const Queued& q : jobs_)
            if (q.job == Job::Hold)
                return q.id;
        id = next_id_++;
        post(Job::Hold, l, id);
    }
    signal();
    return id;
}

void DacSlot::release()
{
    std::unique_lock<std::mutex> l(mu_);
    if (queued(Job::Release))
        return;
    if (state_ == DacState::None && !queued(Job::Hold))
        return;
    if (state_ == DacState::Held)
        state_ = DacState::Releasing;
    post(Job::Release, l);
}

void DacSlot::reattach()
{
    std::unique_lock<std::mutex> l(mu_);
    if (!usable() || queued(Job::Reattach))
        return;
    post(Job::Reattach, l);
}

void DacSlot::gone(const std::string& name)
{
    {
        std::unique_lock<std::mutex> l(mu_);
        if (std::find(gone_.begin(), gone_.end(), name) == gone_.end())
            gone_.push_back(name);
        bool ours = hold_ && hold_->name == name;
        if (ours) {
            hold_->lost = true;
            ready_ = false;
            jobs_.erase(std::remove_if(jobs_.begin(), jobs_.end(), [](const Queued& q) { return q.job == Job::Release; }),
                        jobs_.end());
        }
        bool posted = std::any_of(jobs_.begin(), jobs_.end(),
                                  [&](const Queued& q) { return q.job == Job::Gone && q.name == name; });
        if (!posted)
            post(Job::Gone, l, 0, name);
    }
    cv_.notify_all();
    signal();
}

void DacSlot::ready(uint64_t gen)
{
    {
        std::lock_guard<std::mutex> l(mu_);
        if (hold_ && hold_->gen == gen && (state_ == DacState::Held || state_ == DacState::Releasing))
            ready_ = true;
    }
    signal();
}

DacSlot::Wait DacSlot::poll(uint64_t id, int64_t& started, std::string& why)
{
    std::lock_guard<std::mutex> l(mu_);
    if (id && hold_done_ >= id) {
        if (!hold_ok_) {
            why = hold_why_;
            return Wait::Failed;
        }
        if (state_ == DacState::Held && ready_)
            return Wait::Ready;
        if (state_ == DacState::None) {
            why = kNoDac;
            return Wait::Failed;
        }
        started = hold_start_ms_;
        return Wait::Running;
    }
    if (id && hold_id_ == id && state_ == DacState::Holding) {
        started = hold_start_ms_;
        return Wait::Running;
    }
    return Wait::Queued;
}

DacState DacSlot::state() const
{
    std::lock_guard<std::mutex> l(mu_);
    return state_;
}

std::string DacSlot::device_name() const
{
    std::lock_guard<std::mutex> l(mu_);
    return name_;
}

bool DacSlot::held_ready() const
{
    std::lock_guard<std::mutex> l(mu_);
    return state_ == DacState::Held && ready_;
}

bool DacSlot::stuck(int64_t ms) const
{
    std::lock_guard<std::mutex> l(mu_);
    return busy_since_ >= 0 && now_ms_() - busy_since_ >= ms;
}

int64_t DacSlot::landed_ms() const
{
    std::lock_guard<std::mutex> l(mu_);
    return state_ == DacState::Held && ready_ ? landed_ms_ : -1;
}

int DacSlot::free_leaks()
{
    std::vector<std::unique_ptr<DacHold>> keep, gone;
    {
        std::lock_guard<std::mutex> l(mu_);
        gone.swap(leaked_);
    }
    int freed = 0;
    for (auto& h : gone) {
        h->quit = true;
        if (h->io)
            h->io->interrupt();
        std::unique_lock<std::mutex> l(h->emu);
        bool out = h->ecv.wait_for(l, std::chrono::milliseconds(kReapMs), [&]() { return h->exited.load(); });
        l.unlock();
        if (!out) {
            keep.push_back(std::move(h));
            continue;
        }
        h->io.reset();
        if (h->fd >= 0)
            ::close(h->fd);
        h->fd = -1;
        h.reset();
        freed++;
    }
    std::lock_guard<std::mutex> l(mu_);
    for (auto& h : keep)
        leaked_.push_back(std::move(h));
    return freed;
}

int DacSlot::leaks() const
{
    std::lock_guard<std::mutex> l(mu_);
    return int(leaked_.size());
}

bool DacSlot::refused(const std::string& name) const
{
    std::lock_guard<std::mutex> l(mu_);
    return std::find(refused_.begin(), refused_.end(), name) != refused_.end();
}

bool DacSlot::queued_release() const
{
    std::lock_guard<std::mutex> l(mu_);
    return queued(Job::Release);
}

DacSlot::Use DacSlot::enter(bool open)
{
    std::lock_guard<std::mutex> l(mu_);
    Use u;
    if (!hold_ || !hold_->io_ok.load())
        return u;
    if (open && (state_ != DacState::Held || !ready_))
        return u;
    hold_->users++;
    if (open)
        hold_->alt_open = true;
    u.gen = hold_->gen;
    u.hold = hold_.get();
    return u;
}

void DacSlot::leave(const Use& u)
{
    if (!u.hold)
        return;
    {
        std::lock_guard<std::mutex> l(mu_);
        u.hold->users--;
    }
    cv_.notify_all();
}

void DacSlot::alt_closed(const Use& u)
{
    if (!u.hold)
        return;
    {
        std::lock_guard<std::mutex> l(mu_);
        u.hold->alt_open = false;
    }
    cv_.notify_all();
}

void DacSlot::to_none()
{
    hold_.reset();
    state_ = DacState::None;
    ready_ = false;
    landed_ms_ = -1;
    gen_++;
}

void DacSlot::run_next()
{
    if (pop_hook)
        pop_hook(0);
    Queued q;
    {
        std::lock_guard<std::mutex> l(mu_);
        if (jobs_.empty())
            return;
        q = jobs_.front();
        jobs_.pop_front();
        busy_since_ = now_ms_();
    }
    if (pop_hook)
        pop_hook(1);
    switch (q.job) {
    case Job::Probe:
        do_probe();
        break;
    case Job::Hold:
        do_hold(q.id);
        break;
    case Job::Release:
        do_release();
        break;
    case Job::Gone:
        do_gone(q.name);
        break;
    case Job::Reattach: {
        DacNote n;
        n.kind = DacNote::Reattached;
        n.name = cfg_.host->reattach(n.out);
        if (!n.name.empty())
            note_(n);
        break;
    }
    }
    {
        std::lock_guard<std::mutex> l(mu_);
        busy_since_ = -1;
    }
    cv_.notify_all();
    signal();
}

void DacSlot::do_probe()
{
    DacProbe p;
    std::string use;
    {
        std::lock_guard<std::mutex> l(mu_);
        use = use_;
    }
    cfg_.host->probe(use, p);
    DacNote n;
    n.kind = DacNote::Probed;
    if (!p.why.empty()) {
        n.why = p.why;
        note_(n);
        return;
    }
    UacDevice dev;
    const char* why = nullptr;
    if (!uac_parse(p.desc.data(), p.desc.size(), -1, dev, why)) {
        fd::log_info("funeplayer: usb probe refused, %s\n", why ? why : "?");
        n.why = kDacError;
        note_(n);
        return;
    }
    {
        std::lock_guard<std::mutex> l(mu_);
        name_ = p.name;
    }
    n.name = p.name;
    n.dac = p.dac;
    n.unit.present = dev.unit.present;
    n.unit.id = dev.unit.id;
    n.unit.volume = dev.unit.volume;
    n.unit.mute = dev.unit.mute;
    n.rates_read = !dev.uac2();
    n.dop_rates = n.rates_read && uac_dop_rates(dev, UsbSpeed::Unknown, {});
    note_(n);
}

bool DacSlot::read_rates(DacHold& h)
{
    h.rates.clear();
    if (!h.dev.uac2())
        return true;
    uint8_t head[kRangeHead] = {};
    uint32_t got = 0;
    UsbSetup s = uac::entity(true, uac::kRange, uac::kSamFreq, 0, h.dev.clock.source, h.dev.control_iface);
    UsbErr e = h.control(s, head, kRangeHead, &got, nullptr);
    if (e == UsbErr::NoDevice)
        return false;
    if (e != UsbErr::Ok || got < kRangeHead)
        return true;
    uint16_t n = std::min<uint16_t>(uint16_t(head[0] | head[1] << 8), kMaxFreqRanges);
    if (!n)
        return true;
    std::vector<uint8_t> b(size_t(kRangeHead + kFreqRange * n), 0);
    e = h.control(s, b.data(), uint16_t(b.size()), &got, nullptr);
    if (e == UsbErr::NoDevice)
        return false;
    if (e != UsbErr::Ok)
        return true;
    uint32_t have = std::min<uint32_t>(n, got > kRangeHead ? (got - kRangeHead) / kFreqRange : 0);
    for (uint32_t i = 0; i < have; i++) {
        const uint8_t* p = b.data() + kRangeHead + kFreqRange * i;
        uint32_t lo = u32(p), hi = u32(p + 4), res = u32(p + 8);
        if (!lo || hi < lo)
            continue;
        for (uint32_t r : fa::kStdRates)
            if (in_range(r, lo, hi, res))
                h.rates.push_back(r);
        for (uint32_t r : kHighRates)
            if (in_range(r, lo, hi, res))
                h.rates.push_back(r);
        if (lo == hi)
            h.rates.push_back(lo);
    }
    std::sort(h.rates.begin(), h.rates.end());
    h.rates.erase(std::unique(h.rates.begin(), h.rates.end()), h.rates.end());
    return true;
}

bool DacSlot::read_unit(DacHold& h)
{
    h.unit = UnitRange{};
    const UacUnit& u = h.dev.unit;
    if (!u.present)
        return true;
    UnitRange r;
    r.present = true;
    r.id = u.id;
    r.volume = u.volume;
    r.mute = u.mute;
    bool first = true;
    for (uint8_t c = 0; c < 32; c++) {
        if (!(u.volume >> c & 1))
            continue;
        int lo = 0, hi = 0, res = 0;
        if (h.dev.uac2()) {
            uint8_t b[kVolumeRange] = {};
            uint32_t got = 0;
            UsbErr e = h.control(uac::entity(true, uac::kRange, uac::kVolume, c, u.id, h.dev.control_iface), b,
                                 kVolumeRange, &got, nullptr);
            if (e == UsbErr::NoDevice)
                return false;
            if (e != UsbErr::Ok || got < kVolumeRange || !(b[0] | b[1]))
                return true;
            lo = s16(b + 2);
            hi = s16(b + 4);
            res = s16(b + 6);
        } else {
            int* out[3] = {&lo, &hi, &res};
            const uint8_t reqs[3] = {uac::kGetMin, uac::kGetMax, uac::kGetRes};
            for (int i = 0; i < 3; i++) {
                uint8_t b[2] = {};
                uint32_t got = 0;
                UsbErr e = h.control(uac::entity(true, reqs[i], uac::kVolume, c, u.id, h.dev.control_iface), b, 2,
                                     &got, nullptr);
                if (e == UsbErr::NoDevice)
                    return false;
                if (e != UsbErr::Ok || got < 2)
                    return true;
                *out[i] = s16(b);
            }
        }
        if (hi <= lo || res <= 0 || lo <= -32768)
            return true;
        r.min = first ? lo : std::max(r.min, lo);
        r.max = first ? hi : std::min(r.max, hi);
        r.res = first ? res : std::max(r.res, res);
        first = false;
    }
    if (!first && r.min < r.max)
        h.unit = r;
    return true;
}

void DacSlot::do_hold(uint64_t id)
{
    std::vector<std::string> skip;
    std::string use;
    {
        std::lock_guard<std::mutex> l(mu_);
        if (state_ != DacState::None) {
            if (state_ == DacState::Held) {
                hold_done_ = std::max(hold_done_, id);
                hold_ok_ = true;
            }
            return;
        }
        if (!name_.empty() && std::find(refused_.begin(), refused_.end(), name_) != refused_.end()) {
            failed(id, kDacError);
            return;
        }
        skip = refused_;
        use = use_;
        state_ = DacState::Holding;
        hold_id_ = id;
        hold_start_ms_ = now_ms_();
        ready_ = false;
    }
    signal();
    DacGrant g;
    cfg_.host->hold(use, g, skip);
    if (!g.why.empty()) {
        {
            std::lock_guard<std::mutex> l(mu_);
            state_ = DacState::None;
            failed(id, g.why.c_str());
        }
        signal();
        hold_failed(g.name, g.why, g.why != kNoPermission && g.why != kNoDac && g.why != kNotOffered);
        return;
    }
    auto h = std::make_unique<DacHold>();
    h->name = g.name;
    h->dac = g.dac;
    h->ifaces = g.ifaces;
    const char* why = kDacError;
    bool ok = !refused(g.name);
    h->fd = ok && g.fd >= 0 ? fcntl(g.fd, F_DUPFD_CLOEXEC, 0) : -1;
    ok = ok && h->fd >= 0;
    if (ok)
        h->io = cfg_.wrap(h->fd);
    ok = ok && h->io;
    if (ok) {
        h->io_ok = true;
        DacHold* raw = h.get();
        h->pump = std::thread([raw]() { raw->run_pump(); });
        pthread_setname_np(h->pump.native_handle(), "fp-usb");
        for (uint8_t i : h->ifaces) {
            UsbErr e = h->io->claim(i);
            if (e != UsbErr::Ok) {
                why = e == UsbErr::NoDevice ? kNoDac : kDacError;
                ok = false;
                break;
            }
        }
    }
    int config = ok ? h->io->config() : -1;
    if (ok && config < 0) {
        why = kNoDac;
        ok = false;
    }
    const char* parse_why = nullptr;
    if (ok && !uac_parse(g.desc.data(), g.desc.size(), config, h->dev, parse_why)) {
        fd::log_info("funeplayer: usb hold refused, %s\n", parse_why ? parse_why : "?");
        ok = false;
    }
    if (ok) {
        h->speed = h->io->speed();
        if (!read_rates(*h) || !read_unit(*h)) {
            why = kNoDac;
            ok = false;
        }
    }
    if (ok && (h->lost.load() || gone_now(g.name))) {
        why = kNoDac;
        ok = false;
    }
    if (!ok) {
        teardown(std::move(h), true, false);
        {
            std::lock_guard<std::mutex> l(mu_);
            state_ = DacState::None;
            failed(id, why);
        }
        signal();
        hold_failed(g.name, why, true);
        return;
    }
    DacNote n;
    n.kind = DacNote::Held;
    n.name = h->name;
    n.dac = h->dac;
    n.unit = h->unit;
    n.unit_read = true;
    n.rates_read = true;
    n.dop_rates = uac_dop_rates(h->dev, h->speed, h->rates);
    {
        std::lock_guard<std::mutex> l(mu_);
        h->gen = gen_;
        n.gen = gen_;
        name_ = h->name;
        hold_ = std::move(h);
        state_ = DacState::Held;
        hold_done_ = std::max(hold_done_, id);
        hold_ok_ = true;
        hold_why_.clear();
        landed_ms_ = now_ms_();
    }
    signal();
    note_(n);
}

bool DacSlot::gone_now(const std::string& name)
{
    std::lock_guard<std::mutex> l(mu_);
    return std::find(gone_.begin(), gone_.end(), name) != gone_.end();
}

void DacSlot::stop_pump(DacHold& h)
{
    h.quit = true;
    if (h.io && h.pump.joinable())
        h.io->interrupt();
}

bool DacSlot::reap(DacHold& h, int64_t until)
{
    {
        std::unique_lock<std::mutex> l(mu_);
        while (h.users > 0) {
            int64_t left = until - steady_ms();
            if (left <= 0)
                return false;
            cv_.wait_for(l, std::chrono::milliseconds(std::min(left, kSliceMs)));
        }
    }
    while (!h.reaped()) {
        if (steady_ms() >= until)
            return false;
        std::this_thread::sleep_for(std::chrono::milliseconds(kReapPollMs));
    }
    stop_pump(h);
    if (!h.pump.joinable())
        return true;
    std::unique_lock<std::mutex> l(h.emu);
    while (!h.exited.load()) {
        int64_t left = until - steady_ms();
        if (left <= 0)
            return false;
        if (h.io)
            h.io->interrupt();
        h.ecv.wait_for(l, std::chrono::milliseconds(std::min(left, kSliceMs)));
    }
    return true;
}

void DacSlot::teardown(std::unique_ptr<DacHold> h, bool closed, bool slot_owned)
{
    {
        std::lock_guard<std::mutex> l(mu_);
        h->io_ok = false;
        h->lost = true;
        {
            std::lock_guard<std::mutex> t(h->tmu);
            h->service = nullptr;
        }
        if (h->io)
            h->cancel_all();
    }
    cv_.notify_all();
    signal();
    bool clean = reap(*h, steady_ms() + kReapMs);
    if (!clean) {
        h->quit = true;
        if (h->io)
            h->io->interrupt();
        if (h->pump.joinable())
            h->pump.detach();
        std::string name = h->name;
        int count = 0;
        {
            std::lock_guard<std::mutex> l(mu_);
            if (std::find(refused_.begin(), refused_.end(), name) == refused_.end())
                refused_.push_back(name);
            leaked_.push_back(std::move(h));
            count = int(leaked_.size());
            if (slot_owned)
                to_none();
        }
        fd::log_info("funeplayer: usb teardown passed its bound, %d leaked, %s refused, the connection kept\n",
                     count, name.c_str());
        cfg_.host->leaked(name);
        signal();
        return;
    }
    if (h->pump.joinable())
        h->pump.join();
    h->io.reset();
    if (h->fd >= 0)
        ::close(h->fd);
    h->fd = -1;
    int64_t t0 = steady_ms();
    if (closed)
        cfg_.host->closed(h->name);
    else
        released_out_ = cfg_.host->release(h->name);
    int64_t took = steady_ms() - t0;
    if (took > kUpcallLateMs)
        fd::log_info("funeplayer: usb %s upcall late, %lld ms\n", closed ? "closed" : "release",
                     static_cast<long long>(took));
    if (slot_owned) {
        std::lock_guard<std::mutex> l(mu_);
        to_none();
    }
    signal();
}

bool DacSlot::end_hold(bool closed, int64_t wait_ms)
{
    std::unique_ptr<DacHold> h;
    {
        std::unique_lock<std::mutex> l(mu_);
        if (!hold_)
            return false;
        int64_t until = steady_ms() + wait_ms;
        while (hold_->users > 0 || hold_->alt_open) {
            int64_t left = until - steady_ms();
            if (left <= 0)
                break;
            cv_.wait_for(l, std::chrono::milliseconds(std::min(left, kSliceMs)));
        }
        state_ = DacState::Releasing;
        ready_ = false;
        h = std::move(hold_);
    }
    teardown(std::move(h), closed, true);
    return true;
}

void DacSlot::hold_failed(const std::string& name, const std::string& why, bool claimed)
{
    DacNote n;
    n.kind = DacNote::Failed;
    n.name = name;
    n.why = why;
    n.claimed = claimed;
    note_(n);
}

void DacSlot::do_release()
{
    released_out_ = -1;
    if (!end_hold(false, kAltCloseMs))
        return;
    DacNote n;
    n.kind = DacNote::Released;
    n.out = released_out_;
    note_(n);
}

void DacSlot::do_gone(const std::string& name)
{
    bool ours;
    {
        std::lock_guard<std::mutex> l(mu_);
        ours = hold_ && hold_->name == name;
    }
    if (ours)
        end_hold(true, kGoneWaitMs);
    {
        std::lock_guard<std::mutex> l(mu_);
        gone_.erase(std::remove(gone_.begin(), gone_.end(), name), gone_.end());
    }
    DacNote n;
    n.kind = DacNote::Gone;
    n.name = name;
    note_(n);
}

}
