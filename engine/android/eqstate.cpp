#include "eqstate.h"

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <dirent.h>
#include <fcntl.h>
#include <pthread.h>
#include <sys/stat.h>
#include <unistd.h>

#include "../funeos/player/core/log.h"
#include "../funeos/player/lib/persist.h"
#include "../funeos/player/lib/util.h"
#include "shelf.h"
#include "tokens_android.h"
#include "wire.h"

namespace fp {

namespace {

constexpr int kPreampMin = (fd::tok::eq_preampMin * 10) >> 16, kPreampMax = (fd::tok::eq_preampMax * 10) >> 16;
constexpr int kGainMin = (fd::tok::eq_gainMin * 10) >> 16, kGainMax = (fd::tok::eq_gainMax * 10) >> 16;
constexpr int kQMin = (fd::tok::eq_qMin * 100 + 32768) >> 16, kQMax = (fd::tok::eq_qMax * 100) >> 16;
constexpr int32_t kFreqMin = int32_t(int64_t(fd::tok::eq_freqMin) * 1000 >> 16);
constexpr int32_t kFreqMax = int32_t(int64_t(fd::tok::eq_freqMax) * 1000 >> 16);
constexpr int64_t kDelay = fd::tok::settings_writeDelay >> 16;
constexpr size_t kFileCap = size_t(fd::tok::eq_fileMaxKib >> 16) << 10;
constexpr char kBoost[] = "boost over 24 db";
const fa::BandType kTypes[] = {fa::BandType::Off, fa::BandType::Peak, fa::BandType::LowShelf, fa::BandType::HighShelf};

EqResult answer(EqAnswer a)
{
    EqResult r;
    r.answer = a;
    return r;
}

std::string lower(std::string s)
{
    for (char& c : s)
        if (c >= 'A' && c <= 'Z')
            c = char(c - 'A' + 'a');
    return s;
}

bool digit(char c) { return c >= '0' && c <= '9'; }

char fold(char c) { return c >= 'A' && c <= 'Z' ? char(c - 'A' + 'a') : c; }

bool name_ok(const std::string& name)
{
    if (name.empty() || name.size() > 64 || !fd::utf8_valid(name.data(), name.size()) || name.front() == ' ' ||
        name.back() == ' ' || name.front() == '.')
        return false;
    for (char ch : name) {
        uint8_t c = uint8_t(ch);
        if (c < 0x20 || c == 0x7f || c == '/')
            return false;
    }
    for (const std::string& tail : {std::string(" ParametricEQ"), std::string(" GraphicEQ")})
        if (name.size() >= tail.size() && name.compare(name.size() - tail.size(), tail.size(), tail) == 0)
            return false;
    std::string l = lower(name);
    return l != "off" && l != "flat" && l != "custom";
}

bool name_less(const std::string& a, const std::string& b)
{
    size_t i = 0, j = 0;
    while (i < a.size() && j < b.size()) {
        if (digit(a[i]) && digit(b[j])) {
            size_t ie = i, je = j;
            while (ie < a.size() && digit(a[ie]))
                ie++;
            while (je < b.size() && digit(b[je]))
                je++;
            while (i + 1 < ie && a[i] == '0')
                i++;
            while (j + 1 < je && b[j] == '0')
                j++;
            if (ie - i != je - j)
                return ie - i < je - j;
            int c = a.compare(i, ie - i, b, j, je - j);
            if (c)
                return c < 0;
            i = ie;
            j = je;
            continue;
        }
        char x = fold(a[i]), y = fold(b[j]);
        if (x != y)
            return uint8_t(x) < uint8_t(y);
        i++;
        j++;
    }
    if (a.size() - i != b.size() - j)
        return a.size() - i < b.size() - j;
    return a < b;
}

bool preset_less(const std::string& a, const std::string& b) { return name_less(a + ".txt", b + ".txt"); }

std::string cut(std::string n, const std::string& tail)
{
    if (n.size() > 4 && lower(n.substr(n.size() - 4)) == ".txt")
        n.resize(n.size() - 4);
    if (n.size() > tail.size() && n.compare(n.size() - tail.size(), tail.size(), tail) == 0)
        n.resize(n.size() - tail.size());
    return n;
}

EqCurve fresh()
{
    EqCurve c;
    c.filters.push_back({fa::BandType::Peak, 1000000, 0, 140});
    return c;
}

EqFilter clamped(EqFilter f)
{
    f.type = kTypes[std::clamp(int(f.type), 0, 3)];
    f.milli_hz = std::clamp(f.milli_hz, kFreqMin, kFreqMax);
    f.gain10 = std::clamp(f.gain10, kGainMin, kGainMax);
    f.q100 = std::clamp(f.q100, kQMin, kQMax);
    return f;
}

int64_t scaled(double v, double k) { return int64_t(v * k + (v < 0 ? -0.5 : 0.5)); }

EqCurve curve_of(const fa::EqProfile& p)
{
    EqCurve c;
    c.preamp10 = std::clamp(int(scaled(p.preamp, 10)), kPreampMin, kPreampMax);
    for (int i = 0; i < std::clamp(p.count, 1, fa::kEqStageBands); i++) {
        const fa::EqBand& b = p.bands[i];
        c.filters.push_back(
            clamped({b.type, int32_t(scaled(b.freq, 1000)), int(scaled(b.gain, 10)), int(scaled(b.q, 100))}));
    }
    return c;
}

fa::EqProfile profile_of(const EqCurve& c)
{
    fa::EqProfile p;
    p.preamp = c.preamp10 / 10.0;
    p.count = int(c.filters.size());
    for (size_t i = 0; i < c.filters.size(); i++) {
        const EqFilter& f = c.filters[i];
        p.bands[i].type = f.type;
        p.bands[i].freq = f.milli_hz / 1000.0;
        p.bands[i].gain = f.gain10 / 10.0;
        p.bands[i].q = f.q100 / 100.0;
    }
    return p;
}

EqCurve normal(const fa::EqProfile& p)
{
    fa::EqProfile back;
    return curve_of(fa::parse_autoeq(eq_text(p), back, nullptr) ? back : p);
}

EqSlot blank()
{
    EqSlot t;
    t.custom = fresh();
    return t;
}

EqSlot read_slot(w::Reader& in)
{
    EqSlot t;
    t.on = in.flag();
    t.key = in.str();
    t.custom.preamp10 = std::clamp(int(in.i32()), kPreampMin, kPreampMax);
    int32_t n = in.i32();
    if (n < 1 || n > fa::kEqStageBands)
        in.fail();
    for (int32_t i = 0; i < n && in.ok(); i++) {
        EqFilter f;
        f.type = kTypes[in.tag(4)];
        f.milli_hz = in.i32();
        f.gain10 = in.i32();
        f.q100 = in.i32();
        t.custom.filters.push_back(clamped(f));
    }
    t.origin = in.str();
    return t;
}

void put_slot(w::Writer& o, const EqSlot& t)
{
    o.flag(t.on);
    o.str(t.key);
    o.i32(t.custom.preamp10);
    o.i32(int32_t(t.custom.filters.size()));
    for (const EqFilter& f : t.custom.filters) {
        o.i32(int32_t(f.type));
        o.i32(f.milli_hz);
        o.i32(f.gain10);
        o.i32(f.q100);
    }
    o.str(t.origin);
}

}

EqStore::EqStore(EqStoreConfig c) : c_(std::move(c)), slots_{blank(), blank()}
{
    if (!c_.fit)
        c_.fit = [](const std::string& text, const std::atomic<bool>* cancel) { return eq_import(text, cancel); };
    if (!c_.scan)
        c_.scan = [](const fa::EqProfile& set, bool two, fa::EqPeaks& out) { fa::eq_scan_peaks(set, two, out); };
    if (!c_.rename_at)
        c_.rename_at = fd::rename_list;
}

EqStore::~EqStore() { end_worker(); }

void EqStore::load()
{
    std::vector<uint8_t> b;
    if (read_store(c_.dir + "/" + kEqStateFile, b)) {
        w::Reader in(b.data(), b.size());
        EqSlot user = read_slot(in), corr = blank();
        if (in.ok() && !in.done())
            corr = read_slot(in);
        if (in.done() && !user.key.empty() && !corr.key.empty()) {
            slots_[kEqUser] = user;
            slots_[kEqCorrection] = corr;
        }
    }
    std::vector<std::string> names;
    if (DIR* d = opendir((c_.dir + "/eq").c_str())) {
        while (dirent* e = readdir(d)) {
            std::string n = e->d_name;
            if (n.size() > 4 && n.compare(n.size() - 4, 4, ".txt") == 0 && name_ok(n.substr(0, n.size() - 4)))
                names.push_back(n.substr(0, n.size() - 4));
        }
        closedir(d);
    }
    std::sort(names.begin(), names.end(), preset_less);
    for (const std::string& n : names) {
        if (full())
            break;
        std::vector<uint8_t> raw;
        fa::EqProfile p;
        if (fd::read_file(preset_path(n), raw, kFileCap) &&
            fa::parse_autoeq(std::string(raw.begin(), raw.end()), p, nullptr))
            presets_.push_back({n, curve_of(p)});
    }
    refresh(true);
}

std::vector<std::string> EqStore::presets() const
{
    std::vector<std::string> out;
    for (const Preset& p : presets_)
        out.push_back(p.name);
    return out;
}

const EqStore::Preset* EqStore::find(const std::string& name) const
{
    for (const Preset& p : presets_)
        if (p.name == name)
            return &p;
    return nullptr;
}

const EqStore::Preset* EqStore::named(const std::string& name) const
{
    std::string l = lower(name);
    for (const Preset& p : presets_)
        if (lower(p.name) == l)
            return &p;
    return nullptr;
}

std::string EqStore::origin(int s) const
{
    const EqSlot& t = slots_[size_t(s)];
    return t.key == kEqCustom && find(t.origin) ? t.origin : std::string();
}

bool EqStore::missing(int s) const
{
    const std::string& k = key(s);
    return k != kEqOff && k != kEqCustom && !find(k);
}

const EqCurve* EqStore::shown(int s) const
{
    const EqSlot& t = slots_[size_t(s)];
    if (t.key == kEqCustom)
        return &t.custom;
    const Preset* p = find(t.key);
    return p ? &p->curve : nullptr;
}

bool EqStore::full() const { return presets_.size() >= size_t(c_.cap); }

bool EqStore::taken(const std::string& name) const
{
    return named(name) || access(preset_path(name).c_str(), F_OK) == 0;
}

std::string EqStore::next_name() const
{
    for (int n = 1;; n++) {
        std::string name = "Preset " + std::to_string(n);
        if (!taken(name))
            return name;
    }
}

std::string EqStore::import_name(const std::string& base) const
{
    for (int n = 1; n <= c_.cap + 1; n++) {
        std::string tail = n == 1 ? "" : " " + std::to_string(n), b = base;
        if (b.size() + tail.size() > 64) {
            b.resize(64 - tail.size());
            while (!b.empty() && (uint8_t(b.back()) & 0xc0) == 0x80)
                b.pop_back();
            if (!b.empty() && uint8_t(b.back()) >= 0xc0)
                b.pop_back();
        }
        while (!b.empty() && b.back() == ' ')
            b.pop_back();
        std::string name = b + tail;
        if (name_ok(name) && !taken(name))
            return name;
    }
    return "";
}

std::string EqStore::preset_path(const std::string& name) const { return c_.dir + "/eq/" + name + ".txt"; }

bool EqStore::unsaved(const EqCurve& c) const
{
    bool silent = c.preamp10 == 0;
    for (size_t i = 0; i < c.filters.size() && silent; i++)
        silent = c.filters[i].type == fa::BandType::Off || c.filters[i].gain10 == 0;
    EqCurve n = normal(profile_of(c));
    return !silent && std::none_of(presets_.begin(), presets_.end(), [&](const Preset& p) { return p.curve == n; });
}

void EqStore::add(const std::string& name, const EqCurve& c)
{
    auto at = std::upper_bound(presets_.begin(), presets_.end(), name,
                               [](const std::string& n, const Preset& p) { return preset_less(n, p.name); });
    presets_.insert(at, Preset{name, c});
}

bool EqStore::write_preset(const std::string& name, const EqCurve& c) const
{
    std::string d = c_.dir + "/eq", path = preset_path(name), t = eq_text(profile_of(c));
    bool made = access(d.c_str(), F_OK) != 0;
    if (fd::mkdirs(d) && (!made || fd::fsync_dir(c_.dir)) && fd::write_atomic(path, t.data(), t.size()))
        return true;
    ::unlink(path.c_str());
    return false;
}

EqStore::Undo EqStore::point() const { return {slots_, presets_}; }

void EqStore::undo(Undo u)
{
    slots_ = std::move(u.slots);
    presets_ = std::move(u.presets);
}

EqCurve* EqStore::editable(int s, EqResult& r)
{
    EqSlot& t = slots_[size_t(s)];
    if (t.key == kEqCustom)
        return &t.custom;
    Undo was;
    std::string kept;
    if (unsaved(t.custom)) {
        if (full()) {
            r.answer = EqAnswer::NoSpace;
            return nullptr;
        }
        was = point();
        kept = next_name();
        add(kept, normal(profile_of(t.custom)));
    }
    t.origin = t.key;
    t.custom = find(t.key)->curve;
    t.key = kEqCustom;
    if (!kept.empty()) {
        r.name = kept;
        if (!write_preset(kept, find(kept)->curve)) {
            undo(std::move(was));
            r.answer = EqAnswer::Failed;
            return nullptr;
        }
    }
    return &t.custom;
}

EqResult EqStore::set_on(int s, bool on, int64_t now)
{
    EqSlot& t = slots_[size_t(s)];
    if (on != t.on) {
        t.on = on;
        changed(now);
    }
    return {};
}

EqResult EqStore::pick(int s, const std::string& key, int64_t now)
{
    EqSlot& t = slots_[size_t(s)];
    if (key == t.key)
        return {};
    if (key != kEqOff && key != kEqCustom && !find(key))
        return answer(EqAnswer::Refused);
    t.key = key;
    changed(now);
    return {};
}

EqResult EqStore::set_preamp(int s, int preamp10, int64_t now)
{
    const EqCurve* was = shown(s);
    if (!was)
        return answer(EqAnswer::Refused);
    int v = std::clamp(preamp10, kPreampMin, kPreampMax);
    if (v == was->preamp10)
        return {};
    EqResult r;
    EqCurve* c = editable(s, r);
    if (!c)
        return r;
    c->preamp10 = v;
    changed(now);
    return r;
}

EqResult EqStore::set_filter(int s, int index, EqPart part, int value, int64_t now)
{
    const EqCurve* was = shown(s);
    if (!was || index < 0 || size_t(index) >= was->filters.size())
        return answer(EqAnswer::Refused);
    EqFilter f = was->filters[size_t(index)];
    switch (part) {
    case EqPart::Type:
        f.type = kTypes[std::clamp(value, 0, 3)];
        break;
    case EqPart::Freq:
        f.milli_hz = value;
        break;
    case EqPart::Gain:
        f.gain10 = value;
        break;
    case EqPart::Q:
        f.q100 = value;
        break;
    }
    f = clamped(f);
    if (f == was->filters[size_t(index)])
        return {};
    EqResult r;
    EqCurve* c = editable(s, r);
    if (!c)
        return r;
    c->filters[size_t(index)] = f;
    changed(now);
    return r;
}

EqResult EqStore::add_filter(int s, const EqFilter& f, int64_t now)
{
    const EqCurve* was = shown(s);
    if (!was || was->filters.size() >= size_t(fa::kEqStageBands))
        return answer(EqAnswer::Refused);
    EqResult r;
    EqCurve* c = editable(s, r);
    if (!c)
        return r;
    c->filters.push_back(clamped(f));
    changed(now);
    return r;
}

EqResult EqStore::remove_filter(int s, int64_t now)
{
    const EqCurve* was = shown(s);
    if (!was || was->filters.size() <= 1)
        return answer(EqAnswer::Refused);
    EqResult r;
    EqCurve* c = editable(s, r);
    if (!c)
        return r;
    c->filters.pop_back();
    changed(now);
    return r;
}

EqResult EqStore::save_preset(int s, int64_t now)
{
    EqSlot& t = slots_[size_t(s)];
    if (t.key != kEqCustom)
        return answer(EqAnswer::Refused);
    if (full())
        return answer(EqAnswer::NoSpace);
    EqResult r;
    r.name = next_name();
    Undo was = point();
    add(r.name, normal(profile_of(t.custom)));
    t.key = r.name;
    if (!write_preset(r.name, find(r.name)->curve)) {
        undo(std::move(was));
        r.answer = EqAnswer::Failed;
        return r;
    }
    changed(now);
    return r;
}

EqResult EqStore::reset_custom(int s, int64_t now)
{
    EqSlot& t = slots_[size_t(s)];
    if (t.key != kEqCustom)
        return answer(EqAnswer::Refused);
    EqCurve f = fresh();
    if (t.custom == f && t.origin.empty())
        return {};
    t.custom = f;
    t.origin.clear();
    changed(now);
    return {};
}

EqResult EqStore::delete_preset(const std::string& key, int64_t now)
{
    std::string name = key;
    if (!find(name))
        return answer(EqAnswer::Refused);
    EqResult r;
    r.name = name;
    Undo was = point();
    presets_.erase(std::find_if(presets_.begin(), presets_.end(), [&](const Preset& p) { return p.name == name; }));
    bool moved = false;
    for (EqSlot& t : slots_) {
        if (t.key == name) {
            t.key = kEqOff;
            moved = true;
        }
        if (t.origin == name) {
            t.origin.clear();
            moved = true;
        }
    }
    if (::unlink(preset_path(name).c_str()) != 0 && errno != ENOENT) {
        undo(std::move(was));
        r.answer = EqAnswer::Failed;
        return r;
    }
    fd::fsync_dir(c_.dir + "/eq");
    if (moved)
        changed(now);
    return r;
}

EqResult EqStore::update_preset(int s, const std::string& name, int64_t now)
{
    EqSlot& t = slots_[size_t(s)];
    if (t.key != kEqCustom || t.origin != name || !find(name))
        return answer(EqAnswer::Refused);
    EqResult r;
    r.name = name;
    EqCurve c = normal(profile_of(t.custom));
    std::string path = preset_path(name), text = eq_text(profile_of(c));
    fd::write_atomic(path, text.data(), text.size());
    std::vector<uint8_t> raw;
    fa::EqProfile back;
    if (!fd::read_file(path, raw, kFileCap) || !fa::parse_autoeq(std::string(raw.begin(), raw.end()), back, nullptr) ||
        !(curve_of(back) == c)) {
        r.answer = EqAnswer::Failed;
        return r;
    }
    for (Preset& p : presets_)
        if (p.name == name)
            p.curve = c;
    t.key = name;
    changed(now);
    return r;
}

EqResult EqStore::rename_preset(const std::string& key, const std::string& name, int64_t now)
{
    if (!find(key))
        return answer(EqAnswer::Refused);
    EqResult r;
    r.name = key;
    if (name == key)
        return r;
    if (!name_ok(name))
        return answer(EqAnswer::Refused);
    bool other = lower(name) != lower(key);
    for (const Preset& p : presets_)
        if (p.name != key && lower(p.name) == lower(name))
            return answer(EqAnswer::Taken);
    if (other && access(preset_path(name).c_str(), F_OK) == 0)
        return answer(EqAnswer::Taken);
    struct stat from {}, to {};
    if (!other && stat(preset_path(name).c_str(), &to) == 0 &&
        (stat(preset_path(key).c_str(), &from) != 0 || from.st_dev != to.st_dev || from.st_ino != to.st_ino))
        return answer(EqAnswer::Taken);
    if (c_.rename_at(AT_FDCWD, preset_path(key).c_str(), preset_path(name).c_str(), other) != 0) {
        if (errno == EEXIST)
            return answer(EqAnswer::Taken);
        r.answer = EqAnswer::Failed;
        return r;
    }
    fd::fsync_dir(c_.dir + "/eq");
    EqCurve c = find(key)->curve;
    presets_.erase(std::find_if(presets_.begin(), presets_.end(), [&](const Preset& p) { return p.name == key; }));
    add(name, c);
    r.name = name;
    bool moved = false;
    for (EqSlot& t : slots_) {
        if (t.key == key) {
            t.key = name;
            moved = true;
        }
        if (t.origin == key) {
            t.origin = name;
            moved = true;
        }
    }
    if (!moved)
        return r;
    changed(now);
    if (write_state())
        dirty_ = false;
    else
        stuck_ = true;
    return r;
}

void EqStore::mark(int s, int64_t id) { marks_[size_t(s)] = {id, slots_[size_t(s)]}; }

EqResult EqStore::restore(int s, int64_t id, int64_t now)
{
    const Mark& m = marks_[size_t(s)];
    if (id == 0 || id != m.id)
        return answer(EqAnswer::Refused);
    EqSlot& t = slots_[size_t(s)];
    if (t == m.slot)
        return {};
    t = m.slot;
    changed(now);
    return {};
}

EqResult EqStore::export_text(const std::string& key) const
{
    const Preset* p = find(key);
    if (!p)
        return answer(EqAnswer::Refused);
    EqResult r;
    for (char ch : key)
        r.name += std::string("\\:*?\"<>|").find(ch) == std::string::npos ? ch : '_';
    r.name += " ParametricEQ.txt";
    r.text = eq_text(profile_of(p->curve));
    return r;
}

bool EqStore::import(int64_t id, int s, const std::string& name, const std::string& text, int64_t now, EqResult& r)
{
    r = EqResult();
    if (fitting_) {
        r.answer = EqAnswer::Fitting;
        return true;
    }
    if (text.size() > kFileCap) {
        r.answer = EqAnswer::Refused;
        r.name = cut(name, " ParametricEQ");
        return true;
    }
    fa::EqProfile p;
    if (fa::parse_autoeq(text, p, &r.log)) {
        adopt(s, cut(name, " ParametricEQ"), normal(p), true, now, r);
        return true;
    }
    std::vector<double> fq, gn;
    std::vector<std::string> log;
    if (!fa::parse_graphiceq(text, fq, gn, &log)) {
        r.log.insert(r.log.end(), log.begin(), log.end());
        r.answer = EqAnswer::Refused;
        r.name = cut(name, " ParametricEQ");
        return true;
    }
    if (full()) {
        r.answer = EqAnswer::NoSpace;
        return true;
    }
    start_worker();
    fitting_ = true;
    fit_id_ = id;
    fit_slot_ = s;
    fit_name_ = cut(name, " GraphicEQ");
    fit_key_ = key(s);
    {
        std::lock_guard<std::mutex> l(mu_);
        fit_text_ = text;
        fit_want_ = true;
    }
    cv_.notify_all();
    return false;
}

void EqStore::adopt(int s, const std::string& name, const EqCurve& c, bool move, int64_t now, EqResult& r)
{
    r.answer = EqAnswer::Done;
    EqSlot& t = slots_[size_t(s)];
    const Preset* same = named(name);
    if (same && same->curve == c) {
        r.name = same->name;
        if (move && t.key != r.name) {
            t.key = r.name;
            changed(now);
        }
        return;
    }
    if (full()) {
        r.answer = EqAnswer::NoSpace;
        return;
    }
    r.name = import_name(name);
    if (r.name.empty()) {
        r.answer = EqAnswer::Refused;
        r.name = name;
        return;
    }
    Undo was = point();
    add(r.name, c);
    if (move)
        t.key = r.name;
    if (!write_preset(r.name, c)) {
        undo(std::move(was));
        r.answer = EqAnswer::Failed;
        return;
    }
    if (t.key != was.slots[size_t(s)].key)
        changed(now);
    else
        refresh();
}

void EqStore::fitted(const EqImport& got, int64_t now)
{
    fitting_ = false;
    EqResult r;
    r.log = got.log;
    fa::EqProfile p;
    if (got.end == fa::EqFitEnd::Boost) {
        r.answer = EqAnswer::Refused;
        r.name = kBoost;
    } else if (!got.ok || !fa::parse_autoeq(got.profile, p, nullptr)) {
        r.answer = EqAnswer::Refused;
        r.name = fit_name_;
    } else {
        adopt(fit_slot_, fit_name_, normal(p), key(fit_slot_) == fit_key_, now, r);
    }
    reply_.id = fit_id_;
    reply_.result = std::move(r);
    owed_ = true;
}

bool EqStore::set_output(uint32_t cap, bool dop_now, int dsd, int trim)
{
    bool dop = dop_now && dsd > 0;
    uint32_t c = dop ? 0 : cap;
    EqLevels v = levels_;
    v.level = int(c & 3);
    v.rate = fa::eq_cap_rate(c);
    v.dsd = fa::eq_cap_dsd(c);
    v.dop = dop;
    v.dop_trim = dop ? trim : 0;
    bool moved = v.level != levels_.level || v.rate != levels_.rate || v.dsd != levels_.dsd || v.dop != levels_.dop ||
                 v.dop_trim != levels_.dop_trim;
    levels_ = v;
    return moved;
}

void EqStore::changed(int64_t now)
{
    dirty_ = true;
    stuck_ = false;
    changed_ = now;
    refresh();
}

void EqStore::refresh(bool here)
{
    bool moved = false;
    for (int s = 0; s < kEqStages; s++) {
        const EqCurve* c = on(s) ? shown(s) : nullptr;
        if (c ? wanted_on_[s] && *c == wanted_[s] : !wanted_on_[s])
            continue;
        wanted_on_[s] = c != nullptr;
        wanted_[s] = c ? *c : EqCurve();
        want_.stage[s] = wanted_on_[s];
        want_.curve[s] = c ? profile_of(*c) : fa::EqProfile();
        moved = true;
    }
    levels_.corrected = wanted_on_[kEqCorrection];
    if (!moved)
        return;
    want_gen_++;
    if (fits(want_)) {
        apply(want_, want_gen_);
        return;
    }
    fa::EqProfile set;
    fa::eq_merge(&want_.curve[kEqCorrection], &want_.curve[kEqUser], set);
    if (!here) {
        queue(kPair, want_gen_, set, want_);
        return;
    }
    c_.scan(set, true, pair_);
    apply(want_, want_gen_);
}

bool EqStore::fits(const Want& w) const
{
    if (!w.stage[kEqCorrection] || !w.stage[kEqUser])
        return true;
    fa::EqProfile set;
    fa::EqStages s = fa::eq_merge(&w.curve[kEqCorrection], &w.curve[kEqUser], set);
    return !s.two() || pair_.fits(set, true);
}

void EqStore::apply(const Want& w, uint32_t gen)
{
    const fa::EqProfile* c = w.stage[kEqCorrection] ? &w.curve[kEqCorrection] : nullptr;
    const fa::EqProfile* u = w.stage[kEqUser] ? &w.curve[kEqUser] : nullptr;
    fa::EqStages s = fa::combine_eq(c, u, set_, &pair_);
    applied_ = w;
    applied_gen_ = gen;
    has_set_ = c || u;
    two_ = s.two();
    alone_ = fa::EqProfile();
    if (two_)
        fa::combine_eq(c, nullptr, alone_);
    gen_++;
    levels_.has_preamp = has_set_;
    levels_.preamp10 = int(std::lround(set_.preamp * 10));
    if (!two_)
        levels_.has_alone = false;
    if (!has_set_)
        return;
    if (!two_) {
        queue(kSet, gen, set_, w);
        return;
    }
    levels_.peak10 = fa::eq_tenths_up(set_.preamp + pair_.tp);
    levels_.has_peak = true;
    if (!alone_peaks_.fits(alone_, false)) {
        queue(kAlone, gen, alone_, w);
        return;
    }
    levels_.alone_peak10 = fa::eq_tenths_up(alone_.preamp + alone_peaks_.tp);
    levels_.has_alone = true;
}

void EqStore::queue(Kind k, uint32_t gen, const fa::EqProfile& set, const Want& w)
{
    {
        std::lock_guard<std::mutex> l(mu_);
        ScanJob& j = jobs_[k];
        j.want = true;
        j.gen = gen;
        j.set = set;
        j.from = w;
    }
    start_worker();
    cv_.notify_all();
}

std::unique_ptr<fa::EqSet> EqStore::make_set() const
{
    return std::unique_ptr<fa::EqSet>(fa::build_eq_set(has_set_ ? &set_ : nullptr, two_ ? &alone_ : nullptr));
}

bool EqStore::land(int64_t now)
{
    bool fit = false;
    EqImport got;
    ScanDone d[kKinds];
    {
        std::lock_guard<std::mutex> l(mu_);
        if (fit_done_) {
            fit_done_ = false;
            fit = true;
            got = std::move(fit_got_);
        }
        for (int k = 0; k < kKinds; k++) {
            if (!dones_[k].done)
                continue;
            d[k] = dones_[k];
            dones_[k].done = false;
        }
    }
    bool moved = false;
    if (d[kPair].done) {
        pair_ = d[kPair].peaks;
        if (d[kPair].gen > applied_gen_)
            apply(d[kPair].from, d[kPair].gen);
        if (want_gen_ > applied_gen_ && fits(want_))
            apply(want_, want_gen_);
        moved = true;
    }
    if (d[kAlone].done) {
        alone_peaks_ = d[kAlone].peaks;
        if (two_ && d[kAlone].gen == applied_gen_) {
            levels_.alone_peak10 = fa::eq_tenths_up(alone_.preamp + alone_peaks_.tp);
            levels_.has_alone = true;
            moved = true;
        }
    }
    if (d[kSet].done && !two_ && d[kSet].gen == applied_gen_) {
        levels_.peak10 = fa::eq_tenths_up(set_.preamp + d[kSet].peaks.tp);
        levels_.has_peak = true;
        moved = true;
    }
    if (fit && fitting_) {
        fitted(got, now);
        moved = true;
    }
    return moved;
}

bool EqStore::take_reply(EqReply& out)
{
    if (!owed_)
        return false;
    owed_ = false;
    out = std::move(reply_);
    return true;
}

bool EqStore::write_state() const
{
    w::Writer o;
    put_slot(o, slots_[kEqUser]);
    put_slot(o, slots_[kEqCorrection]);
    std::vector<uint8_t> b = seal_store(o);
    if (fd::write_atomic(c_.dir + "/" + kEqStateFile, b.data(), b.size()))
        return true;
    fd::log_info("funeplayer: eq state not written to %s/%s\n", c_.dir.c_str(), kEqStateFile);
    return false;
}

int64_t EqStore::due() const { return dirty_ && !stuck_ ? changed_ + kDelay : -1; }

bool EqStore::tick(int64_t now)
{
    if (!dirty_ || stuck_ || now < changed_ + kDelay)
        return false;
    if (!write_state()) {
        stuck_ = true;
        return false;
    }
    dirty_ = false;
    return true;
}

void EqStore::flush()
{
    if (dirty_ && write_state())
        dirty_ = false;
}

void EqStore::stop()
{
    end_worker();
    if (fitting_) {
        fitting_ = false;
        reply_.id = fit_id_;
        reply_.result = answer(EqAnswer::Failed);
        reply_.result.name = fit_name_;
        owed_ = true;
    }
    flush();
}

void EqStore::start_worker()
{
    if (!th_.joinable()) {
        th_ = std::thread([this] { run(); });
        pthread_setname_np(th_.native_handle(), "fp-eq");
    }
}

void EqStore::end_worker()
{
    {
        std::lock_guard<std::mutex> l(mu_);
        quit_ = true;
    }
    cancel_ = true;
    cv_.notify_all();
    if (th_.joinable())
        th_.join();
}

void EqStore::run()
{
    fd::lower_priority(10, true);
    std::unique_lock<std::mutex> l(mu_);
    for (;;) {
        cv_.wait(l, [this] { return quit_ || fit_want_ || jobs_[kPair].want || jobs_[kAlone].want || jobs_[kSet].want; });
        if (quit_)
            return;
        int k = 0;
        while (k < kKinds && !jobs_[k].want)
            k++;
        if (k == kKinds) {
            fit_want_ = false;
            std::string text = std::move(fit_text_);
            l.unlock();
            EqImport got = c_.fit(text, &cancel_);
            l.lock();
            fit_got_ = std::move(got);
            fit_done_ = true;
        } else {
            ScanJob j = jobs_[k];
            jobs_[k].want = false;
            l.unlock();
            fa::EqPeaks p;
            c_.scan(j.set, k == kPair, p);
            l.lock();
            ScanDone& d = dones_[k];
            d.done = true;
            d.gen = j.gen;
            d.from = j.from;
            d.peaks = p;
        }
        l.unlock();
        if (c_.wake)
            c_.wake();
        l.lock();
    }
}

}
