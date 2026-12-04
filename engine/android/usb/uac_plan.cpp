#include "uac_plan.h"

#include <algorithm>
#include <iterator>

#include "../../funeos/player/audio/src/ratestage.h"
#include "uac_pump.h"

namespace fp {

namespace {

constexpr uint64_t kUsbfsIsoMax = 98304;

fa::OutFormat alt_format(const UacAlt& a)
{
    if (a.subslot == 2)
        return fa::OutFormat::S16;
    return a.subslot == 4 && a.bits > 24 ? fa::OutFormat::S32 : fa::OutFormat::S24;
}

Enc alt_enc(const UacAlt& a)
{
    return a.subslot == 2 ? Enc::I16 : a.subslot == 3 ? Enc::I24Packed : Enc::I32;
}

uint32_t highest(const UacAlt& a, const std::vector<uint32_t>& clock)
{
    const std::vector<uint32_t>& r = a.rates.empty() ? clock : a.rates;
    if (a.rates.empty() && a.rate_hi)
        return a.rate_hi;
    return r.empty() ? 0 : *std::max_element(r.begin(), r.end());
}

uint32_t lowest(const UacAlt& a, const std::vector<uint32_t>& clock)
{
    const std::vector<uint32_t>& r = a.rates.empty() ? clock : a.rates;
    if (a.rates.empty() && a.rate_hi)
        return a.rate_lo;
    return r.empty() ? 0 : *std::min_element(r.begin(), r.end());
}

uint32_t small_bytes(const UacEndpoint& e, UsbSpeed speed)
{
    uint32_t b = e.bytes(speed);
    return uint32_t(std::min<uint64_t>(b ? b : e.max_packet, kUsbfsIsoMax));
}

UsbSpeed guess(const UacDevice& dev, const std::vector<const UacAlt*>& alts, const std::vector<uint32_t>& clock)
{
    for (const UacAlt* a : alts)
        if (a->data.ss_bytes)
            return UsbSpeed::Super;
    for (const UacAlt* a : alts) {
        uint64_t per_ms = (uint64_t(highest(*a, clock)) * a->channels * a->subslot + 999) / 1000;
        if (per_ms > a->data.max_packet)
            return UsbSpeed::High;
        if (dev.uac2() && a->has_feedback && a->feedback.max_packet == 4)
            return UsbSpeed::High;
    }
    if (dev.uac2())
        return UsbSpeed::Unknown;
    for (const UacAlt* a : alts)
        if (a->has_feedback && a->feedback.max_packet != 3)
            return UsbSpeed::Unknown;
    return UsbSpeed::Full;
}

}

uint32_t uac_service_hz(UsbSpeed speed, uint8_t interval)
{
    if (!uac_high_timing(speed))
        return 1000;
    uint32_t shift = std::min<uint32_t>(std::max<uint8_t>(interval, 1) - 1u, 13);
    return std::max(1u, 8000u >> shift);
}

UacPlan uac_plan(const UacDevice& dev, UsbSpeed speed, const fa::PcmFormat& in, const std::vector<uint32_t>& rates,
                 bool dsp)
{
    UacPlan p;
    bool dop = in.pad & fa::kDopFlag;
    uint32_t want = in.channels == 1 ? 2 : in.channels;
    std::vector<const UacAlt*> outs;
    for (const UacAlt& a : dev.alts)
        if (a.plannable() && a.terminal == dev.streaming_terminal)
            outs.push_back(&a);
    if (outs.empty()) {
        p.why = "no playback";
        return p;
    }
    std::vector<const UacAlt*> alts;
    for (const UacAlt* a : outs)
        if (a->channels == want && (!dop || (a->subslot >= 3 && a->bits >= 24)))
            alts.push_back(a);
    if (alts.empty()) {
        p.why = dop && std::any_of(outs.begin(), outs.end(), [&](const UacAlt* a) { return a->channels == want; })
                    ? "rate not offered"
                    : "channels not supported";
        return p;
    }
    if (speed == UsbSpeed::Unknown)
        speed = guess(dev, alts, rates);
    bool super = speed == UsbSpeed::Super || speed == UsbSpeed::SuperPlus;
    if (super)
        alts.erase(std::remove_if(alts.begin(), alts.end(), [&](const UacAlt* a) { return !a->data.bytes(speed); }),
                   alts.end());
    if (speed == UsbSpeed::Unknown || alts.empty()) {
        p.why = "usb speed unknown";
        return p;
    }
    auto payload = [&](const UacAlt& a, uint32_t rate) {
        if (!super)
            return uint64_t(a.data.max_packet);
        uint64_t hz = uac_service_hz(speed, a.data.interval);
        uint64_t need = ((uint64_t(rate) * 102 + 100 * hz - 1) / (100 * hz) + 1) * want * a.subslot;
        return std::min({uint64_t(a.data.bytes(speed)), kUsbfsIsoMax, need});
    };
    auto carries = [&](const UacAlt& a, uint32_t rate) {
        uint32_t hz = uac_service_hz(speed, a.data.interval);
        uint64_t frames = (uint64_t(rate) + hz - 1) / hz;
        uint64_t bytes = payload(a, rate);
        uint32_t frame = want * a.subslot;
        return a.offers(rate, rates) && frames * frame <= bytes &&
               usb_cap_in(uint32_t(bytes / frame), in.rate, rate) <= kUsbCapMax;
    };
    auto offered = [&](uint32_t rate) {
        return std::any_of(alts.begin(), alts.end(), [&](const UacAlt* a) { return carries(*a, rate); });
    };
    uint32_t lo = UINT32_MAX, hi = 0;
    for (const UacAlt* a : alts) {
        lo = std::min(lo, lowest(*a, rates));
        hi = std::max(hi, highest(*a, rates));
    }
    uint32_t wire = 0;
    if (offered(in.rate)) {
        wire = in.rate;
    } else if (!dop && want == 2 && in.rate < hi) {
        uint32_t up[fa::kStdRateCount];
        auto fits = [](uint32_t a, uint32_t b) { return fa::RateStage::fits(a, b); };
        uint32_t n = fa::up_rates(in.rate, lo, hi, fits, up);
        for (uint32_t i = 0; i < n && !wire; i++)
            if (offered(up[i]))
                wire = up[i];
    } else if (!dop && want == 2) {
        for (uint32_t s = 1; s <= 2 && !wire; s++) {
            uint32_t t = in.rate >> s;
            bool std_rate = std::find(std::begin(fa::kStdRates), std::end(fa::kStdRates), t) != std::end(fa::kStdRates);
            if (t << s == in.rate && std_rate && fa::RateStage::fits(in.rate, t) && offered(t))
                wire = t;
        }
    }
    if (!wire) {
        p.why = "rate not offered";
        return p;
    }
    fa::OutFormat order[4];
    int n = 0;
    if (in.bits <= 16 && !dsp && !dop)
        order[n++] = fa::OutFormat::S16;
    n += fa::out_candidates(in, order + n);
    const UacAlt* pick = nullptr;
    for (int i = 0; i < n && !pick; i++)
        for (const UacAlt* a : alts)
            if (!pick && alt_format(*a) == order[i] && carries(*a, wire))
                pick = a;
    if (!pick) {
        p.why = "rate not offered";
        return p;
    }
    p.iface = pick->iface;
    p.alt = pick->alt;
    p.endpoint = pick->data.address;
    p.subslot = pick->subslot;
    p.bits = pick->bits;
    p.format = alt_format(*pick);
    p.enc = alt_enc(*pick);
    p.channels = want;
    p.rate = wire;
    p.staged = wire != in.rate;
    p.frame_bytes = want * pick->subslot;
    p.max_packet = uint32_t(payload(*pick, wire));
    p.speed = speed;
    p.service_hz = uac_service_hz(speed, pick->data.interval);
    if (pick->data.sync == UacSync::Async && pick->has_feedback) {
        p.feedback = UacFeedback::Explicit;
        p.feedback_endpoint = pick->feedback.address;
        p.feedback_iface = pick->iface;
        p.feedback_alt = pick->alt;
        p.feedback_bytes = pick->feedback.max_packet
                               ? uint32_t(std::min<uint64_t>(pick->feedback.max_packet, kUsbfsIsoMax))
                               : small_bytes(pick->feedback, speed);
        p.feedback_interval = pick->feedback.interval;
    } else if (pick->data.sync == UacSync::Async) {
        if (const UacAlt* im = dev.implicit_for(*pick)) {
            p.feedback = UacFeedback::Implicit;
            p.feedback_endpoint = im->data.address;
            p.feedback_iface = im->iface;
            p.feedback_alt = im->alt;
            p.feedback_bytes = small_bytes(im->data, speed);
            p.feedback_interval = im->data.interval;
        }
    }
    return p;
}

bool uac_dop_rates(const UacDevice& dev, UsbSpeed speed, const std::vector<uint32_t>& rates)
{
    for (uint32_t rate : {176400u, 352800u}) {
        fa::PcmFormat in;
        in.rate = rate;
        in.channels = 2;
        in.bytes = 4;
        in.bits = 24;
        in.pad = fa::kDopFlag;
        UacPlan p = uac_plan(dev, speed, in, rates, false);
        if (!p.ok() || p.staged)
            return false;
    }
    return true;
}

}
