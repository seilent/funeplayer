#include "sim_dac.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <ctime>
#include <initializer_list>

namespace fp {

SimDac::SimDac(const SimDacSpec& spec)
    : spec_(spec), cap_(int64_t(spec.rate) * spec.fifo_ms / 1000), fill_(cap_ / 2)
{
}

double SimDac::ratio_now() const
{
    if (spec_.sweep_s <= 0)
        return spec_.ratio;
    double t = std::min(1.0, seconds() / spec_.sweep_s);
    return spec_.ratio + (spec_.ratio_end - spec_.ratio) * t;
}

void SimDac::receive(uint32_t frames)
{
    received_ += frames;
    fill_ += frames;
    if (fill_ > cap_)
        over_ = true;
}

bool SimDac::step()
{
    steps_++;
    acc_ += double(spec_.rate) * ratio_now() / spec_.service_hz;
    int64_t take = int64_t(std::floor(acc_));
    acc_ -= double(take);
    if (take > fill_) {
        under_ = true;
        take = fill_;
    }
    fill_ -= take;
    consumed_ += uint64_t(take);
    captured_ = uint32_t(take);
    return !under_ && !over_;
}

bool SimDac::feedback(uint8_t out[4], uint32_t& n)
{
    if (spec_.feed == SimFeed::Implicit || spec_.feed == SimFeed::None || steps_ % spec_.feedback_every)
        return false;
    n = 0;
    if (spec_.feed == SimFeed::Stall)
        return true;
    double bus_hz = spec_.high_speed ? 8000 : 1000;
    double per = double(spec_.rate) * ratio_now() / bus_hz * 65536;
    if (spec_.feed == SimFeed::Steered) {
        double half = double(cap_) / 2;
        per += (half - double(fill_)) / half * (double(spec_.rate) / bus_hz * 65536) / 256;
    }
    uint32_t v = uint32_t(std::llround(std::ldexp(per, spec_.fb_log2)));
    if (sent_ < spec_.garbage)
        v = sent_ % 2 ? 0x7fffffu : 0;
    sent_++;
    n = spec_.high_speed ? 4 : 3;
    for (uint32_t i = 0; i < 4; i++)
        out[i] = i < n ? uint8_t(v >> (8 * i)) : 0;
    return true;
}

}

namespace fp {

namespace {

constexpr int64_t kSecNs = 1000000000;
constexpr int64_t kForever = INT64_MAX;

int64_t mono_now()
{
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return int64_t(ts.tv_sec) * kSecNs + ts.tv_nsec;
}

uint32_t le(const uint8_t* p, uint32_t n)
{
    uint32_t v = 0;
    for (uint32_t i = 0; i < n; i++)
        v |= uint32_t(p[i]) << (8 * i);
    return v;
}

void put(std::vector<uint8_t>& b, uint32_t at, uint32_t v, uint32_t n)
{
    for (uint32_t i = 0; i < n && at + i < b.size(); i++)
        b[at + i] = uint8_t(v >> (8 * i));
}

struct Desc {
    std::vector<uint8_t> body;
    uint8_t ifaces = 0;

    Desc& add(std::initializer_list<int> d)
    {
        body.push_back(uint8_t(d.size() + 1));
        for (int v : d)
            body.push_back(uint8_t(v));
        return *this;
    }
    Desc& iface(int number, int alt, int eps, int sub, int proto)
    {
        if (!alt)
            ifaces++;
        return add({4, number, alt, eps, 1, sub, proto, 0});
    }
    std::vector<uint8_t> bytes() const
    {
        std::vector<uint8_t> b = {18, 1, 0x00, 0x02, 0xef, 0x02, 0x01, 0x40, 0, 0, 0, 0, 0x00, 0x01, 1, 2, 0, 1};
        uint16_t total = uint16_t(9 + body.size());
        std::vector<uint8_t> c = {9, 2, uint8_t(total), uint8_t(total >> 8), ifaces, 1, 0, 0x80, 50};
        b.insert(b.end(), c.begin(), c.end());
        b.insert(b.end(), body.begin(), body.end());
        return b;
    }
};

}

void SimBus::note(const std::string& s)
{
    log.push_back(s);
}

std::vector<std::string> SimBus::calls_seen()
{
    std::lock_guard<std::mutex> l(mu);
    return log;
}

bool SimBus::advance(int64_t ns)
{
    std::unique_lock<std::mutex> l(mu);
    now += ns;
    cv.notify_all();
    auto caught = [&]() {
        if (delivering)
            return false;
        for (UsbXfer* x : iso) {
            auto d = due.find(x);
            if (d != due.end() && d->second <= now && !stick)
                return false;
        }
        return true;
    };
    return cv.wait_for(l, std::chrono::seconds(2), caught);
}

SimUsb::~SimUsb()
{
    std::lock_guard<std::mutex> l(bus_->mu);
    bus_->closed = true;
}

uint32_t SimBus::sent_by(UsbXfer* x, int64_t at)
{
    auto d = due.find(x);
    if (d == due.end() || d->second < 0 || x->lengths.empty())
        return 0;
    int64_t n = int64_t(x->lengths.size());
    int64_t span = n * kSecNs / std::max<uint32_t>(1, service_hz);
    int64_t start = d->second - span;
    uint32_t k = 0;
    while (k < n && start + (int64_t(k) + 1) * span / n <= at)
        k++;
    return k;
}

int64_t SimUsb::clock() const
{
    return bus_->virtual_time ? bus_->now : mono_now();
}

int64_t SimUsb::now_ns() const
{
    std::lock_guard<std::mutex> l(bus_->mu);
    return clock();
}

UsbErr SimUsb::claim(uint8_t iface)
{
    std::lock_guard<std::mutex> l(bus_->mu);
    bus_->calls++;
    bus_->note("claim " + std::to_string(iface));
    return bus_->unplug_at >= 0 && clock() >= bus_->unplug_at ? UsbErr::NoDevice : UsbErr::Ok;
}

UsbErr SimUsb::set_alt(uint8_t iface, uint8_t alt)
{
    std::lock_guard<std::mutex> l(bus_->mu);
    bus_->calls++;
    if (bus_->unplug_at >= 0 && clock() >= bus_->unplug_at)
        return UsbErr::NoDevice;
    bus_->note("alt " + std::to_string(iface) + " " + std::to_string(alt));
    bus_->alts[iface] = alt;
    if (alt && bus_->reset_unit_at_alt)
        bus_->vol = 0;
    return UsbErr::Ok;
}

int SimUsb::config()
{
    std::lock_guard<std::mutex> l(bus_->mu);
    bus_->calls++;
    return bus_->unplug_at >= 0 && clock() >= bus_->unplug_at ? -1 : 1;
}

void SimUsb::answer(UsbXfer& x)
{
    SimBus& b = *bus_;
    const UsbSetup& s = x.setup;
    uint8_t sel = uint8_t(s.value >> 8), ch = uint8_t(s.value);
    uint8_t id = uint8_t(s.index >> 8);
    bool clock_req = b.uac2 && id == b.clock_id;
    bool unit_req = id == b.unit_id && (s.type & 0x1f) == 1;
    std::string c = " " + std::to_string(ch);
    x.err = UsbErr::Ok;
    x.done = 0;
    auto give = [&](uint32_t v, uint32_t n) {
        put(x.buf, 0, v, n);
        x.done = uint32_t(std::min<size_t>(n, x.buf.size()));
    };
    uint32_t back = b.zero_readback ? 0 : b.rate == b.refuse_rate ? b.rate / 2 : b.rate;
    bool ep_req = (s.type == 0x22 || s.type == 0xa2) && sel == 0x01;
    if (ep_req && !b.alts[b.ep_iface]) {
        b.note("stall endpoint at alt 0");
        x.err = UsbErr::Pipe;
        return;
    }
    if (s.type == 0x21 && s.request == 0x01 && clock_req && sel == 0x01) {
        if (b.unplug_at_freq) {
            b.unplug_at = clock();
            x.err = UsbErr::NoDevice;
            return;
        }
        b.rate = le(x.buf.data(), 4);
        b.note("set freq " + std::to_string(b.rate));
    } else if (s.type == 0x22 && s.request == 0x01 && sel == 0x01) {
        b.rate = le(x.buf.data(), 3);
        b.note("set freq " + std::to_string(b.rate));
    } else if (s.type == 0xa2 && s.request == 0x81 && sel == 0x01) {
        b.note("get freq");
        give(back, 3);
    } else if (s.type == 0xa1 && s.request == 0x01 && clock_req && sel == 0x01) {
        b.note("get freq");
        if (b.stall_clock) {
            x.err = UsbErr::Pipe;
            return;
        }
        give(back, 4);
    } else if (s.type == 0xa1 && s.request == 0x01 && clock_req && sel == 0x02) {
        b.note("get valid");
        give(b.never_valid ? 0 : 1, 1);
    } else if (s.type == 0xa1 && s.request == 0x02 && clock_req && sel == 0x01) {
        b.note("range freq");
        uint32_t n = uint32_t(b.rates.size());
        std::vector<uint8_t> r(2 + 12 * n, 0);
        put(r, 0, n, 2);
        for (uint32_t i = 0; i < n; i++) {
            put(r, 2 + 12 * i, b.rates[i], 4);
            put(r, 6 + 12 * i, b.rates[i], 4);
        }
        x.done = uint32_t(std::min(r.size(), x.buf.size()));
        std::copy(r.begin(), r.begin() + x.done, x.buf.begin());
    } else if (unit_req && s.type == 0x21 && s.request == 0x01 && sel == 0x02) {
        int16_t v = int16_t(uint16_t(le(x.buf.data(), 2)));
        if (!(b.unit_stuck && b.alts[b.ep_iface]))
            b.vol = v;
        b.note("set vol " + std::to_string(v) + c);
    } else if (unit_req && s.type == 0x21 && s.request == 0x01 && sel == 0x01) {
        b.muted = x.buf.size() && x.buf[0];
        b.note("set mute " + std::to_string(b.muted ? 1 : 0) + c);
    } else if (unit_req && s.type == 0xa1 && (s.request == 0x01 || s.request == 0x81) && sel == 0x02) {
        b.note("get vol" + c);
        if (b.stall_unit_get) {
            x.err = UsbErr::Pipe;
            return;
        }
        give(uint16_t(b.vol), 2);
    } else if (unit_req && s.type == 0xa1 && s.request == 0x02 && sel == 0x02) {
        b.note("range vol" + c);
        std::vector<uint8_t> r(8, 0);
        put(r, 0, 1, 2);
        put(r, 2, uint16_t(b.vol_min), 2);
        put(r, 4, uint16_t(b.vol_max), 2);
        put(r, 6, uint16_t(b.vol_res), 2);
        x.done = uint32_t(std::min(r.size(), x.buf.size()));
        std::copy(r.begin(), r.begin() + x.done, x.buf.begin());
    } else if (unit_req && s.type == 0xa1 && s.request >= 0x82 && s.request <= 0x84 && sel == 0x02) {
        b.note("bound vol" + c);
        int16_t v = s.request == 0x82 ? b.vol_min : s.request == 0x83 ? b.vol_max : b.vol_res;
        give(uint16_t(v), 2);
    } else {
        b.note("refused " + std::to_string(s.type) + " " + std::to_string(s.request));
        x.err = UsbErr::Pipe;
    }
}

UsbErr SimUsb::submit(UsbXfer& x)
{
    std::unique_lock<std::mutex> l(bus_->mu);
    SimBus& b = *bus_;
    b.calls++;
    int64_t now = clock();
    if (b.unplug_at >= 0 && now >= b.unplug_at)
        return UsbErr::NoDevice;
    if (x.control) {
        answer(x);
        if (x.err == UsbErr::NoDevice)
            return UsbErr::NoDevice;
        x.flying = true;
        b.ctl.push_back(&x);
        if (b.hang > 0) {
            b.hang--;
            b.due[&x] = kForever;
        } else {
            b.due[&x] = now;
        }
        b.cv.notify_all();
        return UsbErr::Ok;
    }
    if (x.flying.load()) {
        b.busy_submits++;
        return UsbErr::Io;
    }
    if (b.fail_submits > 0 && !(x.endpoint & 0x80)) {
        b.fail_submits--;
        b.submit_fails++;
        return UsbErr::Io;
    }
    if (!(x.endpoint & 0x80) && b.refuse && b.refuse(x)) {
        b.submit_fails++;
        return UsbErr::Io;
    }
    int64_t span = int64_t(x.lengths.size()) * kSecNs / std::max<uint32_t>(1, b.service_hz);
    int64_t start = std::max(now, b.ep_end[x.endpoint]);
    b.ep_end[x.endpoint] = start + span;
    b.due[&x] = start + span;
    if (!(x.endpoint & 0x80)) {
        if (++b.out_submits == 1)
            b.note("first out");
        b.out_order.push_back(x.buf.data());
    }
    x.flying = true;
    b.iso.push_back(&x);
    b.cv.notify_all();
    std::function<void(const UsbXfer&)> hook = b.on_submit;
    l.unlock();
    if (hook)
        hook(x);
    return UsbErr::Ok;
}

void SimUsb::cancel(UsbXfer& x)
{
    std::lock_guard<std::mutex> l(bus_->mu);
    bus_->calls++;
    if (bus_->stick && !x.control)
        return;
    SimBus& b = *bus_;
    auto d = b.due.find(&x);
    if (d == b.due.end())
        return;
    if (!x.control) {
        int64_t now = clock();
        if (d->second <= now)
            return;
        b.cut_at[&x] = b.sent_by(&x, now);
        d->second = -1;
        int64_t end = now;
        for (UsbXfer* y : b.iso) {
            auto q = b.due.find(y);
            if (y != &x && y->endpoint == x.endpoint && q != b.due.end() && q->second >= 0)
                end = std::max(end, q->second);
        }
        b.ep_end[x.endpoint] = end;
    } else {
        d->second = -1;
    }
    b.cv.notify_all();
}

void SimUsb::finish(UsbXfer& x)
{
    SimBus& b = *bus_;
    int64_t at = b.due[&x];
    b.due.erase(&x);
    if (at < 0) {
        x.err = UsbErr::Cancelled;
        uint32_t k = 0;
        auto c = b.cut_at.find(&x);
        if (c != b.cut_at.end()) {
            k = c->second;
            b.cut_at.erase(c);
        }
        if (x.control || (x.endpoint & 0x80))
            return;
        size_t n = x.lengths.size();
        x.actual.assign(n, 0);
        x.errs.assign(n, UsbErr::Io);
        uint32_t off = 0;
        uint64_t kept = 0;
        size_t last = n;
        for (size_t i = 0; i < n; i++) {
            if (i < k && !(b.miss && b.miss(x, i))) {
                b.wire.insert(b.wire.end(), x.buf.begin() + off, x.buf.begin() + off + x.lengths[i]);
                x.actual[i] = x.lengths[i];
                x.errs[i] = UsbErr::Ok;
                kept += x.lengths[i];
                last = i;
            }
            off += x.lengths[i];
        }
        uint64_t left = 0;
        for (size_t j = last == n ? 0 : last + 1; j < n; j++)
            left += x.lengths[j];
        b.unsent.push_back(left / std::max(1u, b.frame_bytes));
        b.kept.push_back(kept);
        return;
    }
    if (x.control)
        return;
    bool gone = b.unplug_at >= 0 && at >= b.unplug_at;
    x.err = gone ? UsbErr::NoDevice : UsbErr::Ok;
    bool late = b.late_from >= 0 && at >= b.late_from && at < b.late_until;
    x.actual.assign(x.lengths.size(), 0);
    x.errs.assign(x.lengths.size(), late ? UsbErr::Io : UsbErr::Ok);
    if (gone)
        return;
    if (x.endpoint & 0x80) {
        bool high = uac_high_timing(b.speed);
        double per = double(b.rate) * b.ratio / (high ? 8000.0 : 1000.0) * 65536.0;
        uint32_t v = uint32_t(std::llround(high ? per : per / 4));
        uint32_t n = high ? 4 : 3;
        for (size_t i = 0; i < x.lengths.size(); i++) {
            if (x.endpoint != b.feedback_ep || (i + 1) * x.lengths[i] > x.buf.size())
                continue;
            put(x.buf, uint32_t(i * x.lengths[i]), v, n);
            x.actual[i] = n;
        }
        return;
    }
    b.out_done++;
    uint32_t off = 0;
    for (size_t i = 0; i < x.lengths.size(); i++) {
        b.biggest = std::max(b.biggest, x.lengths[i]);
        bool gap = late || (b.miss && b.miss(x, i));
        if (!gap)
            b.wire.insert(b.wire.end(), x.buf.begin() + off, x.buf.begin() + off + x.lengths[i]);
        x.actual[i] = gap ? 0 : x.lengths[i];
        if (gap)
            x.errs[i] = UsbErr::Io;
        off += x.lengths[i];
    }
}

void SimUsb::events(int64_t timeout_ns)
{
    std::vector<UsbXfer*> out;
    std::function<void(const UsbXfer&)> hook;
    {
        std::unique_lock<std::mutex> l(bus_->mu);
        SimBus& b = *bus_;
        int64_t until = mono_now() + timeout_ns;
        for (;;) {
            int64_t now = clock();
            for (std::deque<UsbXfer*>* q : {&b.ctl, &b.iso})
                for (auto it = q->begin(); it != q->end();) {
                    int64_t at = b.due[*it];
                    bool cancelled = at < 0;
                    bool ready = cancelled || (at != kForever && at <= now);
                    if (ready && !(b.stick && !(*it)->control && !cancelled)) {
                        finish(**it);
                        out.push_back(*it);
                        it = q->erase(it);
                    } else {
                        ++it;
                    }
                }
            if (!out.empty() || b.interrupted)
                break;
            int64_t left = until - mono_now();
            if (left <= 0)
                break;
            b.cv.wait_for(l, std::chrono::nanoseconds(std::min<int64_t>(left, 1000000)));
        }
        b.interrupted = false;
        b.delivering += int(out.size());
        hook = b.before_done;
    }
    for (UsbXfer* x : out) {
        x->flying = false;
        if (hook)
            hook(*x);
        x->on_done(*x);
    }
    {
        std::lock_guard<std::mutex> l(bus_->mu);
        bus_->delivering -= int(out.size());
    }
    bus_->cv.notify_all();
}

void SimUsb::interrupt()
{
    std::lock_guard<std::mutex> l(bus_->mu);
    bus_->interrupted = true;
    bus_->cv.notify_all();
}

std::vector<uint8_t> sim_uac2_desc(bool unit, uint16_t max_packet, bool feedback, uint16_t ss)
{
    Desc c;
    c.add({0x0b, 0, 2, 1, 0, 0x20, 0});
    c.iface(0, 0, 0, 1, 0x20);
    c.add({0x24, 0x01, 0x00, 0x02, 0x08, 0x40, 0x00, 0x00});
    c.add({0x24, 0x0a, 0x10, 0x03, 0x07, 0, 0});
    c.add({0x24, 0x02, 0x01, 0x01, 0x01, 0x00, 0x10, 2, 0, 0, 0, 0, 0, 0x00, 0x00, 0});
    if (unit)
        c.add({0x24, 0x06, 0x02, 0x01, 0x0f, 0, 0, 0, 0x00, 0, 0, 0, 0x00, 0, 0, 0, 0});
    c.add({0x24, 0x03, 0x03, 0x01, 0x03, 0x00, unit ? 0x02 : 0x01, 0x10, 0x00, 0x00, 0});
    c.iface(1, 0, 0, 2, 0x20);
    c.iface(1, 1, feedback ? 2 : 1, 2, 0x20);
    c.add({0x24, 0x01, 0x01, 0x00, 0x01, 0x01, 0, 0, 0, 2, 0, 0, 0, 0, 0});
    c.add({0x24, 0x02, 0x01, 4, 24});
    c.add({0x05, 0x01, feedback ? 0x05 : 0x0d, max_packet & 0xff, max_packet >> 8, 1});
    if (ss)
        c.add({0x30, 0, 0, ss & 0xff, ss >> 8});
    c.add({0x25, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00});
    if (feedback)
        c.add({0x05, 0x81, 0x11, 4, 0, 4});
    if (feedback && ss)
        c.add({0x30, 0, 0, 4, 0});
    return c.bytes();
}

std::vector<uint8_t> sim_uac1_desc(bool unit)
{
    Desc c;
    c.iface(0, 0, 0, 1, 0x00);
    c.add({0x24, 0x01, 0x00, 0x01, 0x28, 0x00, 1, 1});
    c.add({0x24, 0x02, 0x01, 0x01, 0x01, 0x00, 2, 0x03, 0x00, 0, 0});
    if (unit)
        c.add({0x24, 0x06, 0x02, 0x01, 1, 0x03, 0x00, 0x00, 0});
    c.add({0x24, 0x03, 0x06, 0x01, 0x03, 0x00, unit ? 0x02 : 0x01, 0});
    c.iface(1, 0, 0, 2, 0x00);
    c.iface(1, 1, 1, 2, 0x00);
    c.add({0x24, 0x01, 0x01, 1, 0x01, 0x00});
    c.add({0x24, 0x02, 0x01, 2, 2, 16, 2, 0x44, 0xac, 0x00, 0x80, 0xbb, 0x00});
    c.add({0x05, 0x01, 0x09, 200, 0, 1, 0, 0});
    c.add({0x25, 0x01, 0x01, 0, 0, 0});
    return c.bytes();
}

}
