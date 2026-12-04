#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <functional>
#include <initializer_list>
#include <iterator>
#include <memory>
#include <string>
#include <unistd.h>
#include <vector>

#include "../funeos/player/core/log.h"
#include "usb/uac_desc.h"
#include "usb/uac_plan.h"

namespace {

int failed = 0;

void fail(const std::string& what)
{
    printf("uacdesc: FAIL %s\n", what.c_str());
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
    std::string path = std::string(tmp && *tmp ? tmp : "/tmp") + "/uacdesc_log.XXXXXX";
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

const std::vector<uint32_t> kKernelRates = {44100, 48000, 88200, 96000, 176400, 192000};

fa::PcmFormat pcm(uint32_t rate, uint8_t channels, uint8_t bits)
{
    fa::PcmFormat f;
    f.rate = rate;
    f.channels = channels;
    f.bits = bits;
    f.bytes = bits <= 16 ? 2 : bits <= 24 ? 3 : 4;
    return f;
}

struct Config {
    std::vector<uint8_t> body;
    uint8_t ifaces = 0;
    uint8_t value = 1;

    Config& add(std::initializer_list<int> d)
    {
        body.push_back(uint8_t(d.size() + 1));
        for (int v : d)
            body.push_back(uint8_t(v));
        return *this;
    }

    Config& addv(const std::vector<int>& d)
    {
        body.push_back(uint8_t(d.size() + 1));
        for (int v : d)
            body.push_back(uint8_t(v));
        return *this;
    }

    Config& iface(int number, int alt, int eps, int sub, int proto)
    {
        if (!alt)
            ifaces++;
        return add({4, number, alt, eps, 1, sub, proto, 0});
    }

    std::vector<uint8_t> bytes() const
    {
        std::vector<uint8_t> b = {18, 1, 0x00, 0x02, 0xef, 0x02, 0x01, 0x40, 0, 0, 0, 0, 0x00, 0x01, 1, 2, 0, 1};
        uint16_t total = uint16_t(9 + body.size());
        std::vector<uint8_t> c = {9, 2, uint8_t(total), uint8_t(total >> 8), ifaces, value, 0, 0x80, 50};
        b.insert(b.end(), c.begin(), c.end());
        b.insert(b.end(), body.begin(), body.end());
        return b;
    }
};

bool parse(const std::vector<uint8_t>& b, fp::UacDevice& dev, const char*& why, int config = -1)
{
    std::unique_ptr<uint8_t[]> exact(new uint8_t[b.size()]);
    if (!b.empty())
        memcpy(exact.get(), b.data(), b.size());
    return fp::uac_parse(exact.get(), b.size(), config, dev, why);
}

std::vector<uint8_t> read_file(const std::string& path)
{
    std::ifstream f(path, std::ios::binary);
    return std::vector<uint8_t>(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
}

const fp::UacAlt* find_alt(const fp::UacDevice& d, uint8_t iface, uint8_t alt)
{
    for (const fp::UacAlt& a : d.alts)
        if (a.iface == iface && a.alt == alt)
            return &a;
    return nullptr;
}

const fp::UacIface* find_iface(const fp::UacDevice& d, uint8_t number)
{
    for (const fp::UacIface& f : d.ifaces)
        if (f.number == number)
            return &f;
    return nullptr;
}

void direct(const char* name, const fp::UacDevice& d, fp::UsbSpeed speed, const fa::PcmFormat& in,
            const std::vector<uint32_t>& rates, uint32_t want_rate, bool staged, fa::OutFormat fmt, fp::Enc enc,
            uint32_t channels)
{
    fp::UacPlan p = fp::uac_plan(d, speed, in, rates, false);
    std::string at = std::string(name) + " " + num(in.rate) + " ch " + num(in.channels) + " bits " + num(in.bits);
    if (!p.ok()) {
        fail(at + ": refused " + p.why);
        return;
    }
    expect(p.rate == want_rate, at + ": wire rate " + num(p.rate));
    expect(p.staged == staged, at + ": staged " + num(p.staged));
    expect(p.format == fmt, at + ": format " + num(int(p.format)));
    expect(p.enc == enc, at + ": encoding " + num(int(p.enc)));
    expect(p.channels == channels, at + ": channels " + num(p.channels));
}

void refused(const char* name, const fp::UacDevice& d, fp::UsbSpeed speed, const fa::PcmFormat& in,
             const std::vector<uint32_t>& rates, const char* word)
{
    fp::UacPlan p = fp::uac_plan(d, speed, in, rates, false);
    std::string got = p.why ? p.why : "a plan";
    expect(!p.ok() && got == word, std::string(name) + ": want " + word + ", got " + got);
}

void captured(const std::string& dir)
{
    std::vector<uint8_t> b = read_file(dir + "/usb/uac2-async-fb.desc");
    expect(b.size() == 295, "captured file size " + num(int64_t(b.size())));
    fp::UacDevice d;
    const char* why = nullptr;
    if (!parse(b, d, why, 1)) {
        fail(std::string("captured file refused: ") + why);
        return;
    }
    expect(d.uac2() && d.bcd_adc == 0x0200, "captured bcdADC " + num(d.bcd_adc));
    expect(d.config == 1 && d.control_iface == 0, "captured config and control interface");
    expect(d.first_iface == 0 && d.iface_count == 3, "captured IAD 0 count " + num(d.iface_count));
    const fp::UacIface* cap = find_iface(d, 2);
    const fp::UacIface* midi = find_iface(d, 3);
    expect(cap && cap->in_function && cap->capture, "captured interface 2 is capture in the function");
    expect(midi && midi->midi && !midi->in_function, "captured MIDI interface 3 outside the IAD and not driven");
    expect(find_iface(d, 1) && find_iface(d, 1)->in_function && !find_iface(d, 1)->capture, "captured interface 1");
    expect(d.alts.size() == 2, "captured alts " + num(int64_t(d.alts.size())));
    const fp::UacAlt* a = find_alt(d, 1, 1);
    if (!a) {
        fail("captured interface 1 alt 1 missing");
        return;
    }
    expect(a->out() && a->pcm && a->channels == 2 && a->subslot == 4 && a->bits == 24, "captured alt format");
    expect(a->terminal == 1 && a->clock == 0x29, "captured alt terminal and clock");
    expect(a->data.address == 0x01 && a->data.sync == fp::UacSync::Async && a->data.max_packet == 200 &&
               a->data.interval == 1,
           "captured OUT endpoint");
    expect(a->has_feedback && a->feedback.address == 0x81 && a->feedback.usage == fp::UacUsage::Feedback &&
               a->feedback.max_packet == 4 && a->feedback.interval == 8,
           "captured feedback endpoint");
    const fp::UacAlt* in = find_alt(d, 2, 1);
    expect(in && !in->out() && in->data.address == 0x82, "captured capture endpoint");
    expect(d.clock.source == 0x29 && d.clock.controls == 0x07 && !d.clock.selector && d.clock.path.size() == 1,
           "captured clock 41 controls 7");
    expect(d.streaming_terminal == 1 && d.path == std::vector<uint8_t>({0x12, 0x01}), "captured path");
    expect(!d.unit.present, "captured has no feature unit");
    expect(!fp::uac_dop_rates(d, fp::UsbSpeed::High, kKernelRates), "captured dop_rates false with no 352800");

    for (uint32_t r : kKernelRates)
        direct("captured", d, fp::UsbSpeed::High, pcm(r, 2, 24), kKernelRates, r, false, fa::OutFormat::S24,
               fp::Enc::I32, 2);
    direct("captured", d, fp::UsbSpeed::High, pcm(352800, 2, 24), kKernelRates, 176400, true, fa::OutFormat::S24,
           fp::Enc::I32, 2);
    direct("captured", d, fp::UsbSpeed::High, pcm(32000, 2, 24), kKernelRates, 96000, true, fa::OutFormat::S24,
           fp::Enc::I32, 2);
    direct("captured mono", d, fp::UsbSpeed::High, pcm(44100, 1, 16), kKernelRates, 44100, false,
           fa::OutFormat::S24, fp::Enc::I32, 2);
    direct("captured 16 bit", d, fp::UsbSpeed::High, pcm(44100, 2, 16), kKernelRates, 44100, false,
           fa::OutFormat::S24, fp::Enc::I32, 2);
    refused("captured 6 channels", d, fp::UsbSpeed::High, pcm(192000, 6, 24), kKernelRates, "channels not supported");

    fp::UacPlan p = fp::uac_plan(d, fp::UsbSpeed::High, pcm(48000, 2, 24), kKernelRates, false);
    expect(p.ok() && p.service_hz == 8000 && p.iface == 1 && p.alt == 1 && p.endpoint == 0x01,
           "captured plan alt and service rate");
    expect(p.feedback == fp::UacFeedback::Explicit && p.feedback_endpoint == 0x81 && p.feedback_bytes == 4 &&
               p.feedback_interval == 8,
           "captured plan feedback");
    expect(p.frame_bytes == 8 && p.max_packet == 200 && p.subslot == 4, "captured plan frame and packet");
    fp::UacPlan u = fp::uac_plan(d, fp::UsbSpeed::Unknown, pcm(48000, 2, 24), kKernelRates, false);
    expect(u.ok() && u.speed == fp::UsbSpeed::High && u.service_hz == 8000, "captured speed unknown read as high");
}

Config uac1(int sync_attr, int sync_address, bool feedback, bool mixer, bool loop = false)
{
    Config c;
    c.iface(0, 0, 0, 1, 0x00);
    c.add({0x24, 0x01, 0x00, 0x01, 0x28, 0x00, 1, 1});
    c.add({0x24, 0x02, 0x01, 0x01, 0x01, 0x00, 2, 0x03, 0x00, 0, 0});
    if (mixer) {
        c.add({0x24, 0x02, 0x02, 0x01, 0x02, 0x00, 2, 0x03, 0x00, 0, 0});
        c.add({0x24, 0x06, 0x04, 0x01, 1, 0x03, 0x00, 0x00, 0});
        c.add({0x24, 0x04, 0x05, 2, 0x04, 0x02, 2, 0x03, 0x00, 0, 0x00, 0});
        c.add({0x24, 0x03, 0x06, 0x01, 0x03, 0x00, 0x05, 0});
    } else {
        if (loop)
            c.add({0x24, 0x06, 0x04, 0x04, 1, 0x03, 0x00, 0x00, 0});
        c.add({0x24, 0x03, 0x06, 0x01, 0x03, 0x00, loop ? 0x04 : 0x01, 0});
    }
    c.iface(1, 0, 0, 2, 0x00);
    c.iface(1, 1, feedback ? 2 : 1, 2, 0x00);
    c.add({0x24, 0x01, 0x01, 1, 0x01, 0x00});
    c.add({0x24, 0x02, 0x01, 2, 2, 16, 2, 0x44, 0xac, 0x00, 0x80, 0xbb, 0x00});
    c.add({0x05, 0x01, sync_attr, 200, 0, 1, 0, sync_address});
    c.add({0x25, 0x01, 0x01, 0, 0, 0});
    if (feedback)
        c.add({0x05, 0x81, 0x01, 3, 0, 1, 5, 0});
    return c;
}

void synthetic_uac1()
{
    fp::UacDevice d;
    const char* why = nullptr;
    if (!parse(uac1(0x09, 0, false, true).bytes(), d, why)) {
        fail(std::string("uac1 adaptive refused: ") + why);
    } else {
        expect(!d.uac2() && d.bcd_adc == 0x0100, "uac1 bcdADC");
        const fp::UacAlt* a = find_alt(d, 1, 1);
        expect(a && a->data.sync == fp::UacSync::Adaptive && !a->has_feedback && a->data.sync_address == 0,
               "uac1 adaptive endpoint");
        expect(a && a->rates == std::vector<uint32_t>({44100, 48000}) && a->subslot == 2 && a->bits == 16,
               "uac1 discrete rates and subframe");
        expect(a && a->data.freq_control, "uac1 sampling frequency control");
        expect(d.path == std::vector<uint8_t>({6, 5, 4, 1}), "uac1 path through the mixer");
        expect(d.unit.present && d.unit.id == 4 && d.unit.channels == 2 && d.unit.volume == 1 && d.unit.mute == 1,
               "uac1 feature unit behind the mixer with master volume and mute");
        direct("uac1 adaptive", d, fp::UsbSpeed::Full, pcm(44100, 2, 16), {}, 44100, false, fa::OutFormat::S16,
               fp::Enc::I16, 2);
        direct("uac1 adaptive", d, fp::UsbSpeed::Full, pcm(96000, 2, 16), {}, 48000, true, fa::OutFormat::S16,
               fp::Enc::I16, 2);
        direct("uac1 adaptive", d, fp::UsbSpeed::Full, pcm(88200, 2, 16), {}, 44100, true, fa::OutFormat::S16,
               fp::Enc::I16, 2);
        fp::UacPlan p = fp::uac_plan(d, fp::UsbSpeed::Unknown, pcm(44100, 2, 16), {}, false);
        expect(p.ok() && p.speed == fp::UsbSpeed::Full && p.service_hz == 1000 && p.feedback == fp::UacFeedback::None,
               "uac1 adaptive speed unknown read as full, no feedback");
    }
    if (!parse(uac1(0x05, 0x81, true, false).bytes(), d, why)) {
        fail(std::string("uac1 async refused: ") + why);
        return;
    }
    const fp::UacAlt* a = find_alt(d, 1, 1);
    expect(a && a->has_feedback && a->feedback.address == 0x81 && a->feedback.max_packet == 3,
           "uac1 async feedback paired by bSynchAddress");
    fp::UacPlan p = fp::uac_plan(d, fp::UsbSpeed::Unknown, pcm(48000, 2, 16), {}, false);
    expect(p.ok() && p.speed == fp::UsbSpeed::Full && p.service_hz == 1000, "uac1 async speed unknown read as full");
    expect(p.feedback == fp::UacFeedback::Explicit && p.feedback_endpoint == 0x81 && p.feedback_bytes == 3,
           "uac1 async explicit feedback");
}

Config uac2(int subslot, int bits, int interval, int max_packet, bool selector, int channels = 2, bool self = false,
            int ss = 0)
{
    Config c;
    c.add({0x0b, 0, 2, 1, 0, 0x20, 0});
    c.iface(0, 0, 0, 1, 0x20);
    c.add({0x24, 0x01, 0x00, 0x02, 0x08, 0x40, 0x00, 0x00});
    c.add({0x24, 0x0a, 0x10, 0x03, 0x07, 0, 0});
    if (selector) {
        c.add({0x24, 0x0a, 0x11, 0x01, 0x01, 0, 0});
        c.add({0x24, 0x0b, 0x20, 2, self ? 0x20 : 0x10, 0x11, 0x03, 0});
    }
    int clock = selector ? 0x20 : 0x10;
    c.add({0x24, 0x02, 0x01, 0x01, 0x01, 0x00, clock, 2, 0, 0, 0, 0, 0, 0x00, 0x00, 0});
    c.add({0x24, 0x06, 0x02, 0x01, 0x0f, 0, 0, 0, 0x00, 0, 0, 0, 0x00, 0, 0, 0, 0});
    c.add({0x24, 0x03, 0x03, 0x01, 0x03, 0x00, 0x02, clock, 0x00, 0x00, 0});
    c.iface(1, 0, 0, 2, 0x20);
    c.iface(1, 1, 2, 2, 0x20);
    c.add({0x24, 0x01, 0x01, 0x00, 0x01, 0x01, 0, 0, 0, channels, 0, 0, 0, 0, 0});
    c.add({0x24, 0x02, 0x01, subslot, bits});
    c.add({0x05, 0x01, 0x05, max_packet & 0xff, max_packet >> 8, interval});
    if (ss)
        c.add({0x30, 0, 0, ss & 0xff, ss >> 8});
    c.add({0x25, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00});
    c.add({0x05, 0x81, 0x11, 4, 0, interval + 3});
    if (ss)
        c.add({0x30, 0, 0, 4, 0});
    return c;
}

void synthetic_uac2()
{
    fp::UacDevice d;
    const char* why = nullptr;
    if (!parse(uac2(4, 24, 4, 512, true).bytes(), d, why)) {
        fail(std::string("uac2 selector refused: ") + why);
    } else {
        expect(d.clock.selector == 0x20 && d.clock.choices == std::vector<uint8_t>({0x10, 0x11}),
               "uac2 clock selector of two sources");
        expect(d.clock.path == std::vector<uint8_t>({0x20, 0x10}) && d.clock.source == 0x10 && d.clock.controls == 0x07,
               "uac2 path to the terminal's clock");
        expect(d.unit.present && d.unit.id == 2 && d.unit.volume == 1 && d.unit.mute == 1 && d.unit.channels == 2,
               "uac2 feature unit master volume and mute");
        fp::UacPlan p = fp::uac_plan(d, fp::UsbSpeed::High, pcm(48000, 2, 24), {48000}, false);
        expect(p.ok() && p.service_hz == 1000, "uac2 bInterval 4 serves at 1000 Hz, got " + num(p.service_hz));
    }
    std::vector<uint32_t> dop = {44100, 88200, 176400, 352800};
    if (!parse(uac2(4, 24, 1, 1024, false).bytes(), d, why)) {
        fail(std::string("uac2 24 bit refused: ") + why);
    } else {
        expect(fp::uac_dop_rates(d, fp::UsbSpeed::High, dop), "uac2 24 bit listing 176400 and 352800: dop_rates");
        expect(!fp::uac_dop_rates(d, fp::UsbSpeed::High, {44100, 176400}), "uac2 24 bit without 352800: no dop_rates");
        direct("uac2 768000", d, fp::UsbSpeed::High, pcm(768000, 2, 24), {44100, 768000}, 768000, false,
               fa::OutFormat::S24, fp::Enc::I32, 2);
        direct("uac2 32 bit source", d, fp::UsbSpeed::High, pcm(44100, 2, 32), dop, 44100, false, fa::OutFormat::S24,
               fp::Enc::I32, 2);
    }
    if (!parse(uac2(4, 24, 1, 200, false).bytes(), d, why))
        fail(std::string("uac2 24 bit at 200 bytes refused: ") + why);
    else
        expect(!fp::uac_dop_rates(d, fp::UsbSpeed::High, dop), "uac2 200 bytes cannot carry 352800: no dop_rates");
    if (!parse(uac2(2, 16, 1, 1024, false).bytes(), d, why)) {
        fail(std::string("uac2 16 bit refused: ") + why);
    } else {
        expect(!fp::uac_dop_rates(d, fp::UsbSpeed::High, dop), "uac2 16 bit only: no dop_rates");
        direct("uac2 16 bit", d, fp::UsbSpeed::High, pcm(44100, 2, 24), dop, 44100, false, fa::OutFormat::S16,
               fp::Enc::I16, 2);
    }
    if (!parse(uac2(4, 32, 1, 1024, false).bytes(), d, why)) {
        fail(std::string("uac2 32 bit refused: ") + why);
    } else {
        direct("uac2 subslot 4 at 32 bits", d, fp::UsbSpeed::High, pcm(44100, 2, 24), dop, 44100, false,
               fa::OutFormat::S32, fp::Enc::I32, 2);
        fp::UacPlan p = fp::uac_plan(d, fp::UsbSpeed::Unknown, pcm(44100, 2, 24), {44100}, false);
        expect(p.ok() && p.speed == fp::UsbSpeed::High, "uac2 4 byte feedback reads as high speed");
    }
    if (!parse(uac2(3, 24, 1, 1024, false).bytes(), d, why))
        fail(std::string("uac2 subslot 3 refused: ") + why);
    else
        direct("uac2 subslot 3", d, fp::UsbSpeed::High, pcm(44100, 2, 24), dop, 44100, false, fa::OutFormat::S24,
               fp::Enc::I24Packed, 2);
}

void control2(Config& c, int ac, bool play, int controls, int type, bool loop = false)
{
    c.iface(ac, 0, 0, 1, 0x20);
    c.add({0x24, 0x01, 0x00, 0x02, 0x08, 0x40, 0x00, 0x00});
    c.add({0x24, 0x0a, 0x10, 0x03, controls, 0, 0});
    if (play) {
        c.add({0x24, 0x02, 0x01, 0x01, 0x01, 0x00, 0x10, 2, 0, 0, 0, 0, 0, 0x00, 0x00, 0});
        c.add({0x24, 0x06, 0x02, loop ? 0x02 : 0x01, 0x0f, 0, 0, 0, 0x00, 0, 0, 0, 0x00, 0, 0, 0, 0});
        c.add({0x24, 0x03, 0x03, type & 0xff, type >> 8, 0x00, 0x02, 0x10, 0x00, 0x00, 0});
    } else {
        c.add({0x24, 0x02, 0x01, type & 0xff, type >> 8, 0x00, 0x10, 2, 0, 0, 0, 0, 0, 0x00, 0x00, 0});
        c.add({0x24, 0x03, 0x03, 0x01, 0x01, 0x00, 0x01, 0x10, 0x00, 0x00, 0});
    }
}

void stream2(Config& c, int as, bool play, int terminal, int subslot, int bits, int max_packet, int ep,
             bool pcm = true)
{
    c.iface(as, 0, 0, 2, 0x20);
    c.iface(as, 1, play ? 2 : 1, 2, 0x20);
    c.add({0x24, 0x01, terminal, 0x00, 0x01, pcm ? 0x01 : 0x02, 0, 0, 0, 2, 0, 0, 0, 0, 0});
    c.add({0x24, 0x02, 0x01, subslot, bits});
    c.add({0x05, play ? ep : ep | 0x80, 0x05, max_packet & 0xff, max_packet >> 8, 1});
    c.add({0x25, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00});
    if (play)
        c.add({0x05, ep | 0x80, 0x11, 4, 0, 4});
}

void iad(Config& c, int first, int count, int protocol = 0x20)
{
    c.add({0x0b, first, count, 1, 0, protocol, 0});
}

void control1(Config& c, int ac, const std::vector<int>& list, int channels)
{
    c.iface(ac, 0, 0, 1, 0x00);
    std::vector<int> head = {0x24, 0x01, 0x00, 0x01, 0x28, 0x00, int(list.size())};
    head.insert(head.end(), list.begin(), list.end());
    c.addv(head);
    c.add({0x24, 0x02, 0x01, 0x01, 0x01, 0x00, channels, 0x03, 0x00, 0, 0});
    c.add({0x24, 0x03, 0x06, 0x01, 0x03, 0x00, 0x01, 0});
}

void stream1(Config& c, int as, int channels, int max_packet, int ep)
{
    c.iface(as, 0, 0, 2, 0x00);
    c.iface(as, 1, 1, 2, 0x00);
    c.add({0x24, 0x01, 0x01, 1, 0x01, 0x00});
    c.add({0x24, 0x02, 0x01, channels, 2, 16, 2, 0x44, 0xac, 0x00, 0x80, 0xbb, 0x00});
    c.add({0x05, ep, 0x09, max_packet & 0xff, max_packet >> 8, 1, 0, 0});
    c.add({0x25, 0x01, 0x01, 0, 0, 0});
}

bool only(const fp::UacDevice& d, uint8_t iface)
{
    if (d.alts.empty())
        return false;
    for (const fp::UacAlt& a : d.alts)
        if (a.iface != iface)
            return false;
    return true;
}

bool outside(const fp::UacDevice& d, uint8_t number)
{
    const fp::UacIface* f = find_iface(d, number);
    return f && !f->in_function;
}

void functions()
{
    fp::UacDevice d;
    const char* why = nullptr;
    {
        Config c;
        iad(c, 0, 2);
        control2(c, 0, false, 0x03, 0x0201);
        stream2(c, 1, false, 0x03, 4, 24, 200, 0x02);
        iad(c, 2, 2);
        control2(c, 2, true, 0x07, 0x0302);
        stream2(c, 3, true, 0x01, 4, 24, 200, 0x03);
        if (!parse(c.bytes(), d, why)) {
            fail(std::string("functions A refused: ") + why);
        } else {
            expect(d.control_iface == 2 && d.first_iface == 2 && d.iface_count == 2 && only(d, 3),
                   "functions A: the second function's playback is chosen");
            expect(d.clock.source == 0x10 && d.clock.controls == 0x07, "functions A: the second function's clock");
            expect(d.path == std::vector<uint8_t>({0x03, 0x02, 0x01}) && d.unit.present && d.unit.id == 0x02,
                   "functions A: the second function's path");
            fp::UacPlan p = fp::uac_plan(d, fp::UsbSpeed::High, pcm(48000, 2, 24), kKernelRates, false);
            expect(p.ok() && p.iface == 3 && p.rate == 48000, "functions A: a 48000 plan on interface 3");
        }
    }
    {
        Config c;
        iad(c, 0, 2);
        control2(c, 0, true, 0x03, 0x0301, true);
        stream2(c, 1, true, 0x01, 4, 24, 200, 0x01);
        iad(c, 2, 2);
        control2(c, 2, true, 0x07, 0x0302);
        stream2(c, 3, true, 0x01, 4, 24, 200, 0x03);
        expect(parse(c.bytes(), d, why) && d.control_iface == 2 && only(d, 3),
               "functions A2: a first function with a unit loop, the second chosen");
    }
    {
        Config c;
        iad(c, 0, 2);
        control2(c, 0, true, 0x03, 0x0301);
        stream2(c, 1, true, 0x01, 4, 24, 200, 0x01);
        iad(c, 2, 2);
        control2(c, 2, true, 0x07, 0x0302);
        stream2(c, 3, true, 0x01, 4, 24, 200, 0x03);
        expect(parse(c.bytes(), d, why) && d.control_iface == 0 && only(d, 1),
               "functions B: both play, the first chosen");
    }
    {
        Config c;
        control1(c, 0, {1}, 2);
        stream1(c, 1, 2, 200, 0x01);
        control1(c, 2, {3}, 6);
        stream1(c, 3, 6, 600, 0x03);
        if (!parse(c.bytes(), d, why)) {
            fail(std::string("functions C refused: ") + why);
        } else {
            expect(d.control_iface == 0 && only(d, 1), "functions C: uac1 header list, alts of interface 1 only");
            expect(outside(d, 3), "functions C: interface 3 outside the function");
            refused("functions C 6 channels", d, fp::UsbSpeed::Full, pcm(48000, 6, 16), {}, "channels not supported");
        }
    }
    {
        Config c;
        control1(c, 0, {}, 2);
        stream1(c, 1, 2, 200, 0x01);
        bool ok = false;
        std::vector<std::string> lines = logged([&]() { ok = parse(c.bytes(), d, why); });
        expect(ok && d.alts.empty(), "functions C2: a uac1 header listing nothing gives no alts");
        refused("functions C2", d, fp::UsbSpeed::Full, pcm(48000, 2, 16), {}, "no playback");
        expect(lines == std::vector<std::string>({"funeplayer: uac1 control interface 0 lists no streaming interface"}),
               "functions C2: the empty list logged, " + num(int64_t(lines.size())) + " lines");
    }
    for (int protocol : {0x20, 0x00}) {
        Config c;
        control2(c, 0, true, 0x03, 0x0301);
        iad(c, 1, 1, protocol);
        stream2(c, 1, true, 0x01, 4, 24, 200, 0x01);
        iad(c, 2, 2);
        control2(c, 2, true, 0x07, 0x0302);
        stream2(c, 3, true, 0x01, 4, 24, 200, 0x03);
        std::string at = protocol ? "functions D: " : "functions D2: ";
        if (!parse(c.bytes(), d, why)) {
            fail(at + "refused " + why);
            continue;
        }
        expect(d.control_iface == 0 && only(d, 1), at + "control interface 0, alts of interface 1 only");
        expect(outside(d, 3), at + "interface 3 outside the function");
        if (protocol)
            expect(d.first_iface == 1 && d.iface_count == 1, at + "the ctrlif + 1 IAD taken, first_iface 1 count 1");
        else
            expect(d.first_iface == 0 && d.iface_count == 0, at + "no IAD chosen");
    }
    {
        Config c;
        control2(c, 0, true, 0x07, 0x0301);
        stream2(c, 1, true, 0x01, 4, 24, 200, 0x01);
        stream2(c, 2, false, 0x03, 4, 24, 200, 0x02);
        if (!parse(c.bytes(), d, why)) {
            fail(std::string("functions E refused: ") + why);
        } else {
            const fp::UacIface* cap = find_iface(d, 2);
            expect(d.control_iface == 0 && d.first_iface == 0 && d.iface_count == 0 && find_alt(d, 1, 1) &&
                       cap && cap->in_function && cap->capture,
                   "functions E: one function with no IAD takes every class 1 interface");
        }
    }
    {
        Config c;
        control2(c, 0, false, 0x03, 0x0201);
        stream2(c, 1, false, 0x03, 4, 24, 200, 0x02);
        control2(c, 2, true, 0x07, 0x0302);
        stream2(c, 3, true, 0x01, 4, 24, 200, 0x03);
        if (!parse(c.bytes(), d, why)) {
            fail(std::string("functions F refused: ") + why);
        } else {
            expect(d.control_iface == 2 && only(d, 3), "functions F: control_iface 2");
            expect(outside(d, 1), "functions F: interface 1 outside the function");
        }
    }
}

Config two_terminals(bool first_pcm)
{
    Config c;
    iad(c, 0, 3);
    c.iface(0, 0, 0, 1, 0x20);
    c.add({0x24, 0x01, 0x00, 0x02, 0x08, 0x40, 0x00, 0x00});
    c.add({0x24, 0x0a, 0x10, 0x03, 0x07, 0, 0});
    c.add({0x24, 0x0a, 0x11, 0x03, 0x03, 0, 0});
    c.add({0x24, 0x02, 0x01, 0x01, 0x01, 0x00, 0x10, 2, 0, 0, 0, 0, 0, 0x00, 0x00, 0});
    c.add({0x24, 0x02, 0x04, 0x01, 0x01, 0x00, 0x11, 2, 0, 0, 0, 0, 0, 0x00, 0x00, 0});
    c.add({0x24, 0x03, 0x03, 0x01, 0x03, 0x00, 0x01, 0x10, 0x00, 0x00, 0});
    c.add({0x24, 0x03, 0x06, 0x02, 0x03, 0x00, 0x04, 0x11, 0x00, 0x00, 0});
    if (first_pcm) {
        stream2(c, 1, true, 0x01, 2, 16, 200, 0x01);
        stream2(c, 2, true, 0x04, 4, 24, 400, 0x02);
    } else {
        stream2(c, 1, true, 0x04, 4, 24, 400, 0x01, false);
        stream2(c, 2, true, 0x01, 4, 24, 400, 0x02);
    }
    return c;
}

void terminals()
{
    fp::UacDevice d;
    const char* why = nullptr;
    const std::vector<uint32_t> rates = {44100, 176400, 352800};
    if (!parse(two_terminals(true).bytes(), d, why)) {
        fail(std::string("terminals refused: ") + why);
    } else {
        expect(d.streaming_terminal == 1 && d.clock.source == 0x10, "terminals: streaming_terminal 1 on clock 0x10");
        fp::UacPlan a = fp::uac_plan(d, fp::UsbSpeed::High, pcm(44100, 2, 16), rates, false);
        expect(a.ok() && a.iface == 1 && a.format == fa::OutFormat::S16,
               "terminals: a 16 bit 44100 plan on interface 1");
        fp::UacPlan b = fp::uac_plan(d, fp::UsbSpeed::High, pcm(176400, 2, 24), rates, false);
        expect(b.ok() && b.iface == 1 && b.format == fa::OutFormat::S16,
               "terminals: a 24 bit 176400 plan stays on interface 1, iface " + num(b.iface));
        expect(!fp::uac_dop_rates(d, fp::UsbSpeed::High, rates), "terminals: uac_dop_rates reads interface 1 only");
    }
    if (!parse(two_terminals(false).bytes(), d, why)) {
        fail(std::string("terminals T2 refused: ") + why);
    } else {
        expect(d.streaming_terminal == 1 && d.clock.source == 0x10,
               "terminals T2: streaming_terminal 1 from the first plannable alt, got " + num(d.streaming_terminal));
        fp::UacPlan p = fp::uac_plan(d, fp::UsbSpeed::High, pcm(44100, 2, 24), rates, false);
        expect(p.ok() && p.iface == 2, "terminals T2: a plan on interface 2");
    }
}

struct Ss {
    int ss = 200;
    int ssp = 0;
    int fb = 4;
    int interval = 1;
    int channels = 2;
    int len = 6;
    bool late = false;
    bool interrupt = false;
    bool implicit = false;
    int fbssp = 0;
    int imssp = 0;
};

Config ss2(const Ss& o)
{
    Config c;
    c.add({0x0b, 0, o.implicit ? 3 : 2, 1, 0, 0x20, 0});
    c.iface(0, 0, 0, 1, 0x20);
    c.add({0x24, 0x01, 0x00, 0x02, 0x08, 0x40, 0x00, 0x00});
    c.add({0x24, 0x0a, 0x10, 0x03, 0x07, 0, 0});
    c.add({0x24, 0x02, 0x01, 0x01, 0x01, 0x00, 0x10, o.channels, 0, 0, 0, 0, 0, 0x00, 0x00, 0});
    c.add({0x24, 0x03, 0x03, 0x01, 0x03, 0x00, 0x01, 0x10, 0x00, 0x00, 0});
    c.iface(1, 0, 0, 2, 0x20);
    c.iface(1, 1, (o.implicit ? 1 : 2) + (o.interrupt ? 1 : 0), 2, 0x20);
    c.add({0x24, 0x01, 0x01, 0x00, 0x01, 0x01, 0, 0, 0, o.channels, 0, 0, 0, 0, 0});
    c.add({0x24, 0x02, 0x01, 4, 32});
    c.add({0x05, 0x01, 0x05, 0x00, 0x04, o.interval});
    auto companion = [&](int bytes) {
        if (o.len == 5)
            c.add({0x30, 0, 0, bytes & 0xff});
        else
            c.add({0x30, 0, o.ssp ? 0x80 : 0, bytes & 0xff, bytes >> 8});
    };
    if (o.ss && !o.late)
        companion(o.ss);
    if (o.ssp)
        c.add({0x31, 0, 0, o.ssp & 0xff, o.ssp >> 8 & 0xff, o.ssp >> 16 & 0xff, o.ssp >> 24 & 0xff});
    c.add({0x25, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00});
    if (o.ss && o.late)
        companion(o.ss);
    if (!o.implicit) {
        c.add({0x05, 0x81, 0x11, 4, 0, o.interval + 3});
        if (o.fb)
            c.add({0x30, 0, o.fbssp ? 0x80 : 0, o.fb, 0});
        if (o.fbssp)
            c.add({0x31, 0, 0, o.fbssp & 0xff, o.fbssp >> 8 & 0xff, o.fbssp >> 16 & 0xff, o.fbssp >> 24 & 0xff});
    }
    if (o.interrupt) {
        c.add({0x05, 0x82, 0x03, 8, 0, 4});
        c.add({0x30, 0, 0, 100, 0});
    }
    if (o.implicit) {
        c.iface(2, 0, 0, 2, 0x20);
        c.iface(2, 1, 1, 2, 0x20);
        c.add({0x24, 0x01, 0x03, 0x00, 0x01, 0x01, 0, 0, 0, o.channels, 0, 0, 0, 0, 0});
        c.add({0x24, 0x02, 0x01, 4, 32});
        c.add({0x05, 0x82, 0x25, 0x00, 0x04, o.interval});
        c.add({0x30, 0, o.imssp ? 0x80 : 0, 12, 0});
        if (o.imssp)
            c.add({0x31, 0, 0, o.imssp & 0xff, o.imssp >> 8 & 0xff, o.imssp >> 16 & 0xff, o.imssp >> 24 & 0xff});
        c.add({0x25, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00});
    }
    return c;
}

fp::UacPlan ss_plan(const Ss& o, fp::UsbSpeed speed, uint32_t rate, const std::vector<uint32_t>& rates,
                    uint8_t channels = 2)
{
    fp::UacDevice d;
    const char* why = nullptr;
    if (!parse(ss2(o).bytes(), d, why)) {
        fp::UacPlan p;
        p.why = why;
        return p;
    }
    return fp::uac_plan(d, speed, pcm(rate, channels, 32), rates, false);
}

bool same(const fp::UacPlan& a, const fp::UacPlan& b)
{
    return a.ok() && b.ok() && a.iface == b.iface && a.alt == b.alt && a.endpoint == b.endpoint && a.rate == b.rate &&
           a.staged == b.staged && a.format == b.format && a.max_packet == b.max_packet &&
           a.service_hz == b.service_hz && a.feedback == b.feedback && a.feedback_bytes == b.feedback_bytes;
}

std::string got(const fp::UacPlan& p)
{
    return p.ok() ? "max_packet " + num(p.max_packet) : std::string(p.why);
}

void superspeed()
{
    fp::UacDevice d, h;
    const char* why = nullptr;
    if (!parse(uac2(4, 32, 1, 1024, false, 2, false, 200).bytes(), d, why) ||
        !parse(uac2(4, 32, 1, 1024, false).bytes(), h, why)) {
        fail(std::string("superspeed builders refused: ") + why);
        return;
    }
    fp::UacPlan s = fp::uac_plan(d, fp::UsbSpeed::Super, pcm(192000, 2, 32), kKernelRates, false);
    expect(s.ok() && s.max_packet == 200, "SuperSpeed max packet from wBytesPerInterval, " + got(s));
    expect(s.ok() && s.service_hz == 8000, "SuperSpeed serves at 8000, " + num(s.service_hz));
    expect(s.ok() && s.max_packet / s.frame_bytes == 25 && s.feedback_bytes == 4,
           "SuperSpeed cap 25 frames and 4 feedback bytes");
    fp::UacPlan a = fp::uac_plan(d, fp::UsbSpeed::High, pcm(192000, 2, 32), kKernelRates, false);
    fp::UacPlan b = fp::uac_plan(h, fp::UsbSpeed::High, pcm(192000, 2, 32), kKernelRates, false);
    expect(a.ok() && a.max_packet == 1024 && same(a, b), "the companions ignored off a super speed");

    Ss o;
    o.ssp = 400;
    fp::UacPlan sp = ss_plan(o, fp::UsbSpeed::SuperPlus, 192000, kKernelRates);
    expect(sp.ok() && sp.max_packet == 208, "SuperPlus max packet 208 from dwBytesPerInterval, " + got(sp));
    fp::UacPlan sq = ss_plan(o, fp::UsbSpeed::Super, 192000, kKernelRates);
    expect(sq.ok() && sq.max_packet == 200, "Super with an SSP companion max packet 200, " + got(sq));

    o = Ss();
    o.ss = 0;
    fp::UacPlan none = ss_plan(o, fp::UsbSpeed::Super, 192000, kKernelRates);
    expect(!none.ok() && !strcmp(none.why, "usb speed unknown"), "no data companion refused, " + got(none));
    o = Ss();
    o.fb = 0;
    fp::UacPlan fb = ss_plan(o, fp::UsbSpeed::Super, 192000, kKernelRates);
    expect(fb.ok() && fb.feedback == fp::UacFeedback::Explicit && fb.feedback_bytes == 4,
           "feedback_bytes 4 from wMaxPacketSize, " + num(fb.feedback_bytes));
    o = Ss();
    o.late = true;
    fp::UacPlan late = ss_plan(o, fp::UsbSpeed::Super, 192000, kKernelRates);
    expect(!late.ok() && !strcmp(late.why, "usb speed unknown"),
           "a data companion one descriptor late is not taken, " + got(late));
    o = Ss();
    fp::UacPlan unknown = ss_plan(o, fp::UsbSpeed::Unknown, 192000, kKernelRates);
    expect(unknown.ok() && unknown.speed == fp::UsbSpeed::Super && unknown.max_packet == 200,
           "speed unknown with a companion reads as Super, " + got(unknown));
    o = Ss();
    o.len = 5;
    fp::UacPlan five = ss_plan(o, fp::UsbSpeed::Super, 192000, kKernelRates);
    expect(!five.ok() && !strcmp(five.why, "usb speed unknown"), "a companion of length 5 is skipped, " + got(five));
    o = Ss();
    o.implicit = true;
    fp::UacPlan im = ss_plan(o, fp::UsbSpeed::Super, 192000, kKernelRates);
    expect(im.ok() && im.feedback == fp::UacFeedback::Implicit && im.feedback_iface == 2 && im.feedback_bytes == 12,
           "an implicit IN alt with its own companion: feedback_bytes 12, " + num(im.feedback_bytes));
    o = Ss();
    o.fbssp = 200000;
    fp::UacPlan fbwide = ss_plan(o, fp::UsbSpeed::SuperPlus, 192000, kKernelRates);
    expect(fbwide.ok() && fbwide.feedback == fp::UacFeedback::Explicit && fbwide.feedback_bytes == 4,
           "an SSP feedback companion of 200000 keeps the 4 bytes of wMaxPacketSize, " + num(fbwide.feedback_bytes));
    o = Ss();
    o.implicit = true;
    o.imssp = 200000;
    fp::UacPlan imwide = ss_plan(o, fp::UsbSpeed::SuperPlus, 192000, kKernelRates);
    expect(imwide.ok() && imwide.feedback == fp::UacFeedback::Implicit && imwide.feedback_bytes == 98304,
           "an SSP implicit IN companion of 200000 clamped to 98304, " + num(imwide.feedback_bytes));
    o = Ss();
    o.interrupt = true;
    fp::UacPlan irq = ss_plan(o, fp::UsbSpeed::Super, 192000, kKernelRates);
    expect(irq.ok() && irq.max_packet == 200 && irq.feedback_bytes == 4,
           "a companion after an interrupt endpoint is not taken, feedback_bytes " + num(irq.feedback_bytes));

    const std::vector<uint32_t> to384 = {44100, 48000, 96000, 192000, 384000};
    o = Ss();
    o.ss = 49152;
    fp::UacPlan wide = ss_plan(o, fp::UsbSpeed::Super, 192000, kKernelRates);
    expect(wide.ok() && wide.max_packet == 208, "49152 plans 208, " + got(wide));
    o.interval = 8;
    fp::UacPlan slow = ss_plan(o, fp::UsbSpeed::Super, 384000, to384);
    expect(!slow.ok() && !strcmp(slow.why, "rate not offered"),
           "49152 at 62 Hz carries no 384000, " + got(slow));
    fp::UacPlan half = ss_plan(o, fp::UsbSpeed::Super, 192000, to384);
    expect(half.ok() && half.rate == 192000 && half.service_hz == 62 && half.max_packet == 25280,
           "192000 on the 384000 clock at 62 Hz planned with 25280, " + got(half));
    o.ssp = 200000;
    fp::UacPlan term = ss_plan(o, fp::UsbSpeed::SuperPlus, 384000, to384);
    expect(!term.ok() && !strcmp(term.why, "rate not offered"),
           "SSP 200000 at 62 Hz, 384000 refused by the term alone, " + got(term));
    o.channels = 8;
    o.interval = 6;
    fp::UacPlan eight = ss_plan(o, fp::UsbSpeed::SuperPlus, 768000, {768000}, 8);
    expect(eight.ok() && eight.service_hz == 250 && eight.max_packet == 98304,
           "8 channel 768000 at 250 Hz plans max_packet 98304, " + got(eight));
}

void loops()
{
    fp::UacDevice d;
    const char* why = nullptr;
    expect(!parse(uac1(0x09, 0, false, false, true).bytes(), d, why) && why && !strcmp(why, "unit loop"),
           "a feature unit naming itself as its source refused");
    expect(!parse(uac2(4, 24, 1, 1024, true, 2, true).bytes(), d, why) && why && !strcmp(why, "clock loop"),
           "a clock selector naming itself refused");
}

void multichannel()
{
    fp::UacDevice d;
    const char* why = nullptr;
    if (!parse(uac2(4, 24, 1, 1024, false, 6).bytes(), d, why)) {
        fail(std::string("uac2 6 channels refused: ") + why);
        return;
    }
    direct("uac2 6 channels", d, fp::UsbSpeed::High, pcm(48000, 6, 24), {48000, 96000}, 48000, false,
           fa::OutFormat::S24, fp::Enc::I32, 6);
    refused("uac2 6 channels under the lowest", d, fp::UsbSpeed::High, pcm(44100, 6, 24), {48000, 96000},
            "rate not offered");
}

void uac3_only()
{
    Config c;
    c.iface(0, 0, 0, 1, 0x30);
    c.add({0x24, 0x01, 0x00, 0x03});
    fp::UacDevice d;
    const char* why = nullptr;
    expect(!parse(c.bytes(), d, why) && why && !strcmp(why, "uac3 only"), "uac3 only refused");
}

void malformed(const std::string& dir)
{
    std::vector<uint8_t> b = read_file(dir + "/usb/uac2-async-fb.desc");
    fp::UacDevice d;
    const char* why = nullptr;
    for (size_t i = 0; i < b.size(); i++) {
        std::vector<uint8_t> f = b;
        f[i] ^= 0xff;
        parse(f, d, why);
    }
    for (size_t n = 0; n < b.size(); n++) {
        std::vector<uint8_t> f(b.begin(), b.begin() + n);
        expect(!parse(f, d, why), "prefix " + num(int64_t(n)) + " accepted");
        if (n >= 27) {
            uint16_t total = uint16_t(n - 18);
            f[20] = uint8_t(total);
            f[21] = uint8_t(total >> 8);
            parse(f, d, why);
        }
    }
    std::vector<uint8_t> z = Config().bytes();
    z.push_back(0);
    z.push_back(0x24);
    z[20] = uint8_t(z.size() - 18);
    expect(!parse(z, d, why) && why && !strcmp(why, "descriptor length 0"), "zero length descriptor refused");
    std::vector<uint8_t> t = Config().bytes();
    t[20] = 0x40;
    expect(!parse(t, d, why) && why && !strcmp(why, "config past the end"), "wTotalLength past the end refused");
    Config e;
    e.add({0x05, 0x01, 0x05, 200, 0, 1});
    expect(!parse(e.bytes(), d, why) && why && !strcmp(why, "endpoint before any interface"),
           "endpoint before any interface refused");
    std::vector<uint8_t> empty;
    expect(!parse(empty, d, why), "empty bytes refused");
}

}

int main(int argc, char** argv)
{
    if (argc < 2) {
        printf("uacdesc: usage: uacdesc_test <fixtures dir>\n");
        return 2;
    }
    captured(argv[1]);
    synthetic_uac1();
    synthetic_uac2();
    uac3_only();
    loops();
    multichannel();
    functions();
    terminals();
    superspeed();
    malformed(argv[1]);
    if (!failed)
        printf("uacdesc: ok\n");
    return failed;
}
