#pragma once
#include <array>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "../funeos/player/audio/src/eq.h"
#include "eqimport.h"
#include "wire.h"

namespace fp {

constexpr char kEqOff[] = "off";
constexpr char kEqCustom[] = "custom";
constexpr char kEqStateFile[] = "eqs.bin";
constexpr int kEqUser = 0, kEqCorrection = 1, kEqStages = 2;

using w::EqAnswer;
using w::EqPart;

struct EqFilter {
    fa::BandType type = fa::BandType::Peak;
    int32_t milli_hz = 1000000;
    int gain10 = 0;
    int q100 = 140;
    bool operator==(const EqFilter& o) const
    {
        return type == o.type && milli_hz == o.milli_hz && gain10 == o.gain10 && q100 == o.q100;
    }
};

struct EqCurve {
    int preamp10 = 0;
    std::vector<EqFilter> filters;
    bool operator==(const EqCurve& o) const { return preamp10 == o.preamp10 && filters == o.filters; }
};

struct EqLevels {
    int level = 0;
    uint32_t rate = 0;
    int dsd = 0;
    bool dop = false;
    int dop_trim = 0;
    bool has_peak = false;
    int peak10 = 0;
    bool has_preamp = false;
    int preamp10 = 0;
    bool has_alone = false;
    int alone_peak10 = 0;
    bool corrected = false;
};

struct EqResult {
    EqAnswer answer = EqAnswer::Done;
    std::string name;
    std::vector<std::string> log;
    std::string text;
};

struct EqSlot {
    bool on = true;
    std::string key = kEqOff;
    EqCurve custom;
    std::string origin;
    bool operator==(const EqSlot& o) const
    {
        return on == o.on && key == o.key && custom == o.custom && origin == o.origin;
    }
};

struct EqReply {
    int64_t id = 0;
    EqResult result;
};

struct EqStoreConfig {
    std::string dir;
    int cap = 0;
    std::function<void()> wake;
    std::function<EqImport(const std::string&, const std::atomic<bool>*)> fit;
    std::function<void(const fa::EqProfile&, bool, fa::EqPeaks&)> scan;
    std::function<int(int, const char*, const char*, bool)> rename_at;
};

class EqStore {
public:
    explicit EqStore(EqStoreConfig c);
    ~EqStore();
    EqStore(const EqStore&) = delete;
    EqStore& operator=(const EqStore&) = delete;

    void load();
    bool on(int s) const { return slots_[size_t(s)].on; }
    const std::string& key(int s) const { return slots_[size_t(s)].key; }
    std::string origin(int s) const;
    std::vector<std::string> presets() const;
    bool missing(int s) const;
    const EqCurve* shown(int s) const;
    const fa::EqProfile* applied(int s) const { return applied_.stage[s] ? &applied_.curve[s] : nullptr; }
    std::unique_ptr<fa::EqSet> make_set() const;
    uint32_t generation() const { return gen_; }
    const EqLevels& levels() const { return levels_; }

    EqResult set_on(int s, bool on, int64_t now);
    EqResult pick(int s, const std::string& key, int64_t now);
    EqResult set_preamp(int s, int preamp10, int64_t now);
    EqResult set_filter(int s, int index, EqPart part, int value, int64_t now);
    EqResult add_filter(int s, const EqFilter& f, int64_t now);
    EqResult remove_filter(int s, int64_t now);
    EqResult save_preset(int s, int64_t now);
    EqResult reset_custom(int s, int64_t now);
    EqResult delete_preset(const std::string& key, int64_t now);
    EqResult update_preset(int s, const std::string& name, int64_t now);
    EqResult rename_preset(const std::string& key, const std::string& name, int64_t now);
    void mark(int s, int64_t id);
    EqResult restore(int s, int64_t id, int64_t now);
    EqResult export_text(const std::string& key) const;
    bool import(int64_t id, int s, const std::string& name, const std::string& text, int64_t now, EqResult& r);
    bool set_output(uint32_t cap, bool dop_now, int dsd, int trim);

    bool land(int64_t now);
    bool take_reply(EqReply& out);
    int64_t due() const;
    bool tick(int64_t now);
    void flush();
    void stop();

private:
    struct Preset {
        std::string name;
        EqCurve curve;
    };

    struct Undo {
        std::array<EqSlot, kEqStages> slots;
        std::vector<Preset> presets;
    };

    struct Mark {
        int64_t id = 0;
        EqSlot slot;
    };

    struct Want {
        bool stage[kEqStages] = {false, false};
        fa::EqProfile curve[kEqStages];
    };

    enum Kind { kPair, kAlone, kSet, kKinds };

    struct ScanJob {
        bool want = false;
        uint32_t gen = 0;
        fa::EqProfile set;
        Want from;
    };

    struct ScanDone {
        bool done = false;
        uint32_t gen = 0;
        Want from;
        fa::EqPeaks peaks;
    };

    const Preset* find(const std::string& name) const;
    const Preset* named(const std::string& name) const;
    bool full() const;
    bool taken(const std::string& name) const;
    std::string next_name() const;
    std::string import_name(const std::string& base) const;
    std::string preset_path(const std::string& name) const;
    bool unsaved(const EqCurve& c) const;
    void add(const std::string& name, const EqCurve& c);
    bool write_preset(const std::string& name, const EqCurve& c) const;
    Undo point() const;
    void undo(Undo u);
    EqCurve* editable(int s, EqResult& r);
    void adopt(int s, const std::string& name, const EqCurve& c, bool move, int64_t now, EqResult& r);
    void fitted(const EqImport& got, int64_t now);
    void changed(int64_t now);
    void refresh(bool here = false);
    bool fits(const Want& w) const;
    void apply(const Want& w, uint32_t gen);
    void queue(Kind k, uint32_t gen, const fa::EqProfile& set, const Want& w);
    bool write_state() const;
    void start_worker();
    void end_worker();
    void run();

    EqStoreConfig c_;
    std::array<EqSlot, kEqStages> slots_;
    std::array<Mark, kEqStages> marks_;
    std::vector<Preset> presets_;
    EqLevels levels_;
    bool wanted_on_[kEqStages] = {false, false};
    EqCurve wanted_[kEqStages];
    Want want_, applied_;
    uint32_t want_gen_ = 0, applied_gen_ = 0, gen_ = 0;
    bool has_set_ = false, two_ = false;
    fa::EqProfile set_, alone_;
    fa::EqPeaks pair_, alone_peaks_;
    bool dirty_ = false, stuck_ = false;
    int64_t changed_ = 0;
    bool fitting_ = false;
    int64_t fit_id_ = 0;
    int fit_slot_ = kEqUser;
    std::string fit_name_, fit_key_;
    bool owed_ = false;
    EqReply reply_;

    std::thread th_;
    std::mutex mu_;
    std::condition_variable cv_;
    bool quit_ = false, fit_want_ = false, fit_done_ = false;
    std::string fit_text_;
    EqImport fit_got_;
    ScanJob jobs_[kKinds];
    ScanDone dones_[kKinds];
    std::atomic<bool> cancel_{false};
};

}
