#include "uac_desc.h"

#include <algorithm>
#include <array>
#include <utility>

#include "../../funeos/player/core/log.h"
#include "uac_plan.h"

namespace fp {

namespace {

constexpr uint8_t kDevice = 1, kConfig = 2, kInterface = 4, kEndpoint = 5, kAssoc = 11;
constexpr uint8_t kCsInterface = 0x24, kCsEndpoint = 0x25, kSsCompanion = 0x30, kSspCompanion = 0x31;
constexpr uint8_t kAudio = 1, kControl = 1, kStreaming = 2, kMidi = 3;
constexpr uint8_t kUac1 = 0x00, kUac2 = 0x20, kUac3 = 0x30;
constexpr size_t kPasses = 8;

enum class Kind : uint8_t { None, Input, Output, Mixer, Selector, Feature, Processing, Clock, ClockSel, ClockMul };

struct Entity {
    Kind kind = Kind::None;
    uint16_t type = 0;
    uint8_t clock = 0;
    uint8_t controls = 0;
    std::vector<uint8_t> sources;
    UacUnit unit;
};

uint16_t u16(const uint8_t* p)
{
    return uint16_t(p[0] | p[1] << 8);
}

uint32_t u24(const uint8_t* p)
{
    return uint32_t(p[0]) | uint32_t(p[1]) << 8 | uint32_t(p[2]) << 16;
}

uint32_t u32(const uint8_t* p)
{
    return u24(p) | uint32_t(p[3]) << 24;
}

struct Iad {
    uint8_t first = 0;
    uint8_t count = 0;
    uint8_t protocol = 0;
    bool holds(int n) const { return n >= first && n < first + count; }
};

struct Parser {
    UacDevice& dev;
    size_t pick;
    std::vector<uint8_t> acs;
    std::vector<Iad> iads;
    std::vector<uint8_t> listed;
    std::array<Entity, 256> ents{};
    std::vector<uint8_t> outputs;
    int ac_proto = -1;
    bool uac3 = false;
    int iface = -1, alt = -1, cls = -1, sub = -1, proto = -1;
    UacAlt cur;
    bool cur_type_i = false;
    std::vector<UacEndpoint> eps;
    bool iso = false;
    int prev = -1;
    bool companion = false;

    Parser(UacDevice& d, size_t k) : dev(d), pick(k) {}

    UacIface* find(int number)
    {
        for (UacIface& f : dev.ifaces)
            if (f.number == number)
                return &f;
        return nullptr;
    }

    void sources(Entity& e, const uint8_t* p, uint8_t len, uint8_t at)
    {
        if (len <= at)
            return;
        uint8_t n = p[at];
        for (uint8_t i = 0; i < n && at + 1 + i < len; i++)
            e.sources.push_back(p[at + 1 + i]);
    }

    void feature(Entity& e, const uint8_t* p, uint8_t len, bool v2)
    {
        e.kind = Kind::Feature;
        e.sources.push_back(p[4]);
        UacUnit& u = e.unit;
        u.id = p[3];
        if (v2) {
            uint32_t n = len >= 6 ? (len - 6u) / 4u : 0;
            u.channels = uint8_t(n ? n - 1 : 0);
            for (uint32_t c = 0; c < n && c < 32; c++) {
                uint32_t m = u32(p + 5 + 4 * c);
                if ((m & 3) == 3)
                    u.mute |= 1u << c;
                if ((m >> 2 & 3) == 3)
                    u.volume |= 1u << c;
            }
        } else {
            uint8_t size = len > 5 ? p[5] : 0;
            uint32_t n = size && len >= 7 ? (len - 7u) / size : 0;
            u.channels = uint8_t(n ? n - 1 : 0);
            for (uint32_t c = 0; c < n && c < 32; c++) {
                uint8_t m = p[6 + c * size];
                if (m & 1)
                    u.mute |= 1u << c;
                if (m & 2)
                    u.volume |= 1u << c;
            }
        }
        u.present = u.volume != 0;
    }

    void control(const uint8_t* p, uint8_t len)
    {
        if (len < 4)
            return;
        bool v2 = ac_proto == kUac2;
        uint8_t st = p[2];
        if (st == 1) {
            if (len >= 5)
                dev.bcd_adc = u16(p + 3);
            if (!v2 && len >= 8 && len >= 8 + p[7])
                listed.assign(p + 8, p + 8 + p[7]);
            return;
        }
        uint8_t id = p[3];
        Entity e;
        if (st == 2 && len >= (v2 ? 17 : 12)) {
            e.kind = Kind::Input;
            e.type = u16(p + 4);
            e.clock = v2 ? p[7] : 0;
        } else if (st == 3 && len >= (v2 ? 12 : 9)) {
            e.kind = Kind::Output;
            e.type = u16(p + 4);
            e.sources.push_back(p[7]);
            e.clock = v2 ? p[8] : 0;
            outputs.push_back(id);
        } else if ((st == 4 || st == 5) && len >= 5) {
            e.kind = st == 4 ? Kind::Mixer : Kind::Selector;
            sources(e, p, len, 4);
        } else if (st == 6 && len >= (v2 ? 10 : 7)) {
            feature(e, p, len, v2);
        } else if (v2 && st == 7 && len >= 7) {
            e.kind = Kind::Processing;
            e.sources.push_back(p[6]);
        } else if (((v2 && (st == 8 || st == 9)) || (!v2 && (st == 7 || st == 8))) && len >= 7) {
            e.kind = Kind::Processing;
            sources(e, p, len, 6);
        } else if (v2 && st == 0x0a && len >= 8) {
            e.kind = Kind::Clock;
            e.controls = p[5];
        } else if (v2 && st == 0x0b && len >= 5) {
            e.kind = Kind::ClockSel;
            sources(e, p, len, 4);
        } else if (v2 && st == 0x0c && len >= 5) {
            e.kind = Kind::ClockMul;
            e.sources.push_back(p[4]);
        } else if (v2 && st == 0x0d && len >= 8) {
            e.kind = Kind::Processing;
            e.sources.push_back(p[4]);
        } else {
            return;
        }
        ents[id] = std::move(e);
    }

    void streaming(const uint8_t* p, uint8_t len)
    {
        if (len < 4)
            return;
        bool v2 = proto == kUac2;
        uint8_t st = p[2];
        if (st == 1) {
            if (v2 && len >= 16) {
                cur.terminal = p[3];
                cur.pcm = p[5] == 1 && (u32(p + 6) & 1);
                cur.channels = p[10];
            } else if (!v2 && len >= 7) {
                cur.terminal = p[3];
                cur.pcm = u16(p + 5) == 1;
            }
        } else if (st == 2 && len >= 4 && p[3] == 1) {
            if (v2 && len >= 6) {
                cur.subslot = p[4];
                cur.bits = p[5];
                cur_type_i = true;
            } else if (!v2 && len >= 8) {
                cur.channels = p[4];
                cur.subslot = p[5];
                cur.bits = p[6];
                uint8_t k = p[7];
                if (k == 0 && len >= 14) {
                    cur.rate_lo = u24(p + 8);
                    cur.rate_hi = u24(p + 11);
                    cur_type_i = true;
                } else if (k && len >= 8 + 3 * k) {
                    for (uint8_t i = 0; i < k; i++)
                        cur.rates.push_back(u24(p + 8 + 3 * i));
                    cur_type_i = true;
                }
            }
        }
    }

    void endpoint(const uint8_t* p, uint8_t len)
    {
        iso = (p[3] & 3) == 1;
        if (!iso)
            return;
        UacEndpoint e;
        e.address = p[2];
        e.sync = UacSync(p[3] >> 2 & 3);
        uint8_t use = p[3] >> 4 & 3;
        e.usage = use == 1 ? UacUsage::Feedback : use == 2 ? UacUsage::Implicit : UacUsage::Data;
        uint16_t w = u16(p + 4);
        e.max_packet = uint32_t(w & 0x7ff) * (1 + (w >> 11 & 3));
        e.interval = p[6];
        e.sync_address = len >= 9 ? p[8] : 0;
        eps.push_back(e);
    }

    void ss_companion(const uint8_t* p, uint8_t len)
    {
        companion = false;
        if (len < 6 || prev != kEndpoint || !iso || eps.empty())
            return;
        eps.back().ss_bytes = u16(p + 4);
        eps.back().ssp_follows = p[3] & 0x80;
        companion = true;
    }

    void ssp_companion(const uint8_t* p, uint8_t len)
    {
        if (len < 8 || !companion || !eps.back().ssp_follows)
            return;
        eps.back().ssp_bytes = u32(p + 4);
    }

    void cs_endpoint(const uint8_t* p, uint8_t len)
    {
        if (!iso || eps.empty() || len < 4 || p[2] != 1)
            return;
        if (proto != kUac2)
            eps.back().freq_control = p[3] & 1;
    }

    void finish_alt()
    {
        if (iface >= 0 && cls == kAudio && sub == kStreaming && proto != kUac3 && cur_type_i && !eps.empty()) {
            const UacEndpoint* data = nullptr;
            for (const UacEndpoint& e : eps)
                if (!data && !e.in() && e.usage == UacUsage::Data)
                    data = &e;
            for (const UacEndpoint& e : eps)
                if (!data && e.usage != UacUsage::Feedback)
                    data = &e;
            if (data) {
                cur.data = *data;
                for (const UacEndpoint& e : eps) {
                    if (&e == data || !e.in() || data->in())
                        continue;
                    bool named = data->sync_address && e.address == data->sync_address && e.usage != UacUsage::Implicit;
                    if (e.usage == UacUsage::Feedback || named) {
                        cur.feedback = e;
                        cur.has_feedback = true;
                        break;
                    }
                }
                cur.iface = uint8_t(iface);
                cur.alt = uint8_t(alt);
                dev.alts.push_back(cur);
            }
        }
        cur = UacAlt{};
        cur_type_i = false;
        iso = false;
        eps.clear();
    }

    void interface(const uint8_t* p)
    {
        finish_alt();
        iface = p[2];
        alt = p[3];
        cls = p[5];
        sub = p[6];
        proto = p[7];
        if (cls != kAudio)
            return;
        if (sub == kControl) {
            if (proto == kUac3) {
                uac3 = true;
            } else if (alt == 0 && (proto == kUac1 || proto == kUac2)) {
                if (acs.size() == pick) {
                    ac_proto = proto;
                    dev.protocol = uint8_t(proto);
                    dev.control_iface = uint8_t(iface);
                    dev.bcd_adc = proto == kUac2 ? 0x0200 : 0x0100;
                }
                acs.push_back(uint8_t(iface));
            }
        }
        if (!find(iface)) {
            UacIface f;
            f.number = uint8_t(iface);
            f.subclass = uint8_t(sub);
            f.protocol = uint8_t(proto);
            f.midi = sub == kMidi;
            dev.ifaces.push_back(f);
        }
    }

    bool walk(uint8_t id, uint8_t target, std::array<uint8_t, 256>& mark, std::vector<uint8_t>& path, bool& loop)
    {
        if (mark[id] == 1) {
            loop = true;
            return false;
        }
        if (mark[id] == 2 || ents[id].kind == Kind::None)
            return false;
        path.push_back(id);
        if (id == target)
            return true;
        mark[id] = 1;
        for (uint8_t s : ents[id].sources) {
            if (walk(s, target, mark, path, loop))
                return true;
            if (loop)
                return false;
        }
        mark[id] = 2;
        path.pop_back();
        return false;
    }

    const char* graph()
    {
        if (ac_proto == kUac2)
            for (UacAlt& a : dev.alts)
                a.clock = ents[a.terminal].clock;
        const UacAlt* out = nullptr;
        for (const UacAlt& a : dev.alts)
            if (!out && a.plannable())
                out = &a;
        if (!out)
            return nullptr;
        dev.streaming_terminal = out->terminal;
        for (uint8_t o : outputs) {
            if ((ents[o].type >> 8) == 0x01)
                continue;
            std::array<uint8_t, 256> mark{};
            std::vector<uint8_t> path;
            bool loop = false;
            if (walk(o, out->terminal, mark, path, loop)) {
                dev.path = path;
                break;
            }
            if (loop)
                return "unit loop";
        }
        for (uint8_t id : dev.path) {
            if (ents[id].kind == Kind::Feature && ents[id].unit.present) {
                dev.unit = ents[id].unit;
                break;
            }
        }
        if (ac_proto != kUac2)
            return nullptr;
        UacClock& c = dev.clock;
        c.terminal = out->terminal;
        std::array<bool, 256> seen{};
        uint8_t id = ents[out->terminal].clock;
        while (id && !seen[id]) {
            seen[id] = true;
            const Entity& e = ents[id];
            c.path.push_back(id);
            if (e.kind == Kind::Clock) {
                c.source = id;
                c.controls = e.controls;
                return nullptr;
            }
            if (e.kind == Kind::ClockSel && !c.selector) {
                c.selector = id;
                c.choices = e.sources;
            }
            if ((e.kind != Kind::ClockSel && e.kind != Kind::ClockMul) || e.sources.empty())
                return nullptr;
            id = e.sources[0];
        }
        return id ? "clock loop" : nullptr;
    }

    void function()
    {
        int ac = dev.control_iface;
        const Iad* iad = nullptr;
        if (ac_proto == kUac2) {
            for (const Iad& d : iads)
                if (!iad && d.holds(ac))
                    iad = &d;
            for (const Iad& d : iads)
                if (!iad && d.protocol == kUac2 && d.holds(ac + 1))
                    iad = &d;
        }
        int next = 256;
        for (uint8_t n : acs)
            if (n > ac && n < next)
                next = n;
        auto member = [&](int n) {
            if (ac_proto != kUac2)
                return n == ac || std::find(listed.begin(), listed.end(), n) != listed.end();
            if (iad)
                return iad->holds(n);
            return acs.size() == 1 || (n >= ac && n < next);
        };
        if (ac_proto != kUac2 && listed.empty())
            fd::log_info("funeplayer: uac1 control interface %d lists no streaming interface\n", ac);
        dev.first_iface = iad ? iad->first : 0;
        dev.iface_count = iad ? iad->count : 0;
        for (UacIface& f : dev.ifaces) {
            f.in_function = member(f.number);
            for (const UacAlt& a : dev.alts)
                if (a.iface == f.number && !a.out())
                    f.capture = true;
        }
        auto outside = [&](const UacAlt& a) {
            const UacIface* f = find(a.iface);
            return !f || !f->in_function;
        };
        dev.alts.erase(std::remove_if(dev.alts.begin(), dev.alts.end(), outside), dev.alts.end());
    }

    const char* run(const uint8_t* p, const uint8_t* end)
    {
        while (p < end) {
            uint8_t len = p[0];
            if (len < 2)
                return "descriptor length 0";
            if (len > end - p)
                return "descriptor past the end";
            uint8_t t = p[1];
            if (t == kInterface) {
                if (len < 9)
                    return "short interface descriptor";
                interface(p);
            } else if (t == kAssoc) {
                if (len >= 8 && p[4] == kAudio) {
                    Iad d;
                    d.first = p[2];
                    d.count = p[3];
                    d.protocol = p[6];
                    iads.push_back(d);
                }
            } else if (t == kEndpoint) {
                if (iface < 0)
                    return "endpoint before any interface";
                if (len < 7)
                    return "short endpoint descriptor";
                if (cls == kAudio && sub == kStreaming)
                    endpoint(p, len);
            } else if (t == kCsInterface && iface >= 0 && cls == kAudio) {
                if (sub == kControl && proto == ac_proto && iface == dev.control_iface)
                    control(p, len);
                else if (sub == kStreaming)
                    streaming(p, len);
            } else if (t == kCsEndpoint && iface >= 0 && cls == kAudio && sub == kStreaming) {
                cs_endpoint(p, len);
            } else if (t == kSsCompanion && iface >= 0 && cls == kAudio && sub == kStreaming) {
                ss_companion(p, len);
            } else if (t == kSspCompanion && iface >= 0 && cls == kAudio && sub == kStreaming) {
                ssp_companion(p, len);
            }
            if (t != kSsCompanion)
                companion = false;
            prev = t;
            p += len;
        }
        finish_alt();
        if (ac_proto < 0)
            return uac3 ? "uac3 only" : "no audio control";
        function();
        return graph();
    }
};

}

uint32_t UacEndpoint::bytes(UsbSpeed speed) const
{
    if (speed == UsbSpeed::Super)
        return ss_bytes;
    if (speed == UsbSpeed::SuperPlus)
        return ssp_bytes ? ssp_bytes : ss_bytes;
    return max_packet;
}

bool UacAlt::offers(uint32_t rate, const std::vector<uint32_t>& clock) const
{
    if (!rates.empty())
        return std::find(rates.begin(), rates.end(), rate) != rates.end();
    if (rate_hi)
        return rate >= rate_lo && rate <= rate_hi;
    return std::find(clock.begin(), clock.end(), rate) != clock.end();
}

const UacAlt* UacDevice::implicit_for(const UacAlt& out) const
{
    for (const UacAlt& a : alts) {
        if (a.out() || a.data.usage != UacUsage::Implicit || a.iface == out.iface || (uac2() && a.clock != out.clock))
            continue;
        return &a;
    }
    return nullptr;
}

bool uac_parse(const uint8_t* bytes, size_t n, int config, UacDevice& dev, const char*& why)
{
    dev = UacDevice{};
    why = nullptr;
    if (n < 18 || bytes[0] != 18 || bytes[1] != kDevice) {
        why = "no device descriptor";
        return false;
    }
    const uint8_t* p = bytes + 18;
    const uint8_t* end = bytes + n;
    const uint8_t* pick = nullptr;
    const uint8_t* pick_end = nullptr;
    while (p < end) {
        if (end - p < 9 || p[0] < 9 || p[1] != kConfig) {
            why = "no configuration";
            return false;
        }
        uint16_t total = u16(p + 2);
        if (total < p[0] || total > end - p) {
            why = "config past the end";
            return false;
        }
        if (!pick && (config < 0 || p[5] == config)) {
            pick = p;
            pick_end = p + total;
        }
        p += total;
    }
    if (!pick) {
        why = "no configuration";
        return false;
    }
    size_t controls = 0;
    for (size_t k = 0; k == 0 || k < std::min(controls, kPasses); k++) {
        UacDevice d;
        d.config = pick[5];
        Parser parser(d, k);
        const char* w = parser.run(pick + pick[0], pick_end);
        if (!k) {
            controls = parser.acs.size();
            if (controls > kPasses)
                fd::log_info("funeplayer: uac parse reads the first %zu of %zu audio control interfaces\n", kPasses,
                             controls);
        }
        bool plays = !w && std::any_of(d.alts.begin(), d.alts.end(), [](const UacAlt& a) { return a.plannable(); });
        if (plays || !k) {
            dev = std::move(d);
            why = w;
        }
        if (plays)
            return true;
    }
    if (why) {
        uint8_t keep = dev.config;
        dev = UacDevice{};
        dev.config = keep;
        return false;
    }
    return true;
}

}
