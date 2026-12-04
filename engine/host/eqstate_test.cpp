#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <climits>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <dirent.h>
#include <ftw.h>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <system_error>
#include <thread>
#include <unistd.h>
#include <vector>

#include "../funeos/player/lib/persist.h"
#include "../funeos/player/lib/util.h"
#include "eqgate.h"
#include "eqstate.h"
#include "shelf.h"

namespace {

using Names = std::vector<std::string>;
using fp::EqAnswer;
using fp::kEqCorrection;
using fp::kEqUser;

int failed = 0;

void expect(bool ok, const std::string& what)
{
    if (!ok) {
        printf("eqstate: FAIL %s\n", what.c_str());
        failed = 1;
    }
}

int remove_one(const char* path, const struct stat*, int, struct FTW*) { return ::remove(path); }

constexpr char kRoomOne[] = "Preamp: -3 dB\nFilter 1: ON PK Fc 1000 Hz Gain 2 dB Q 1.41\n";

std::string text_at(int hz)
{
    return "Preamp: -1 dB\nFilter 1: ON PK Fc " + std::to_string(hz) + " Hz Gain 1 dB Q 1.00\n";
}

std::string graphic()
{
    std::string text = "GraphicEQ:";
    for (int i = 0; i < 40; i++) {
        double f = 20 * std::pow(1000.0, i / 39.0);
        double o = std::log2(f / 1000);
        char b[64];
        snprintf(b, sizeof b, "%s %.1f %.2f", i ? ";" : "", f, -3 * std::exp(-o * o));
        text += b;
    }
    return text + "\n";
}

fp::EqImport fitted_tilt(const std::string&, const std::atomic<bool>*)
{
    fp::EqImport e;
    e.ok = true;
    e.profile = "Preamp: -1.0 dB\nFilter 1: ON PK Fc 1000.000 Hz Gain -2.0 dB Q 1.00\n";
    e.log = {"1 iterations, 1 trials, 0.10 db rms"};
    return e;
}

bool has(const std::vector<std::string>& log, const std::string& line)
{
    for (const std::string& l : log)
        if (l.find(line) != std::string::npos)
            return true;
    return false;
}

bool exists(const std::string& path) { return access(path.c_str(), F_OK) == 0; }

std::string read_text(const std::string& path)
{
    std::vector<uint8_t> b;
    return fd::read_file(path, b, 1u << 16) ? std::string(b.begin(), b.end()) : std::string();
}

bool write_text(const std::string& path, const std::string& t) { return fd::write_atomic(path, t.data(), t.size()); }

int files_in(const std::string& dir)
{
    int n = 0;
    if (DIR* d = opendir(dir.c_str())) {
        while (dirent* e = readdir(d))
            n += e->d_name[0] != '.';
        closedir(d);
    }
    return n;
}

int peak_of(const fa::EqProfile& user)
{
    fa::EqProfile both, set;
    fa::combine_eq(nullptr, &user, both);
    fa::EqPeaks p;
    fa::eq_scan_peaks(both, false, p);
    fa::EqStages s = fa::eq_merge(nullptr, &user, set);
    return fa::eq_tenths_up(fa::eq_level(s, p.tp, 0).peak);
}

struct Rig {
    std::string root, dir;
    EqGate fits, scans;
    std::function<fp::EqImport(const std::string&, const std::atomic<bool>*)> fit = fp::eq_import;
    std::function<int(int, const char*, const char*, bool)> move = fd::rename_list;
    int moves = 0;
    std::atomic<int> wakes{0};
    std::mutex seq_mu;
    std::vector<std::string> seq;
    std::unique_ptr<fp::EqStore> s;

    Rig()
    {
        const char* tmp = getenv("TMPDIR");
        std::string t = std::string(tmp && *tmp ? tmp : "/tmp") + "/eqstate.XXXXXX";
        std::vector<char> name(t.begin(), t.end());
        name.push_back(0);
        if (!mkdtemp(name.data())) {
            printf("eqstate: FAIL no temp dir from %s\n", t.c_str());
            std::exit(1);
        }
        root = name.data();
        dir = root + "/core";
        mkdir(dir.c_str(), 0755);
        open();
    }
    ~Rig()
    {
        fits.open();
        scans.open();
        s.reset();
        chmod(dir.c_str(), 0755);
        chmod((dir + "/eq").c_str(), 0755);
        nftw(root.c_str(), remove_one, 16, FTW_DEPTH | FTW_PHYS);
    }
    void log(const std::string& what)
    {
        std::lock_guard<std::mutex> l(seq_mu);
        seq.push_back(what);
    }
    bool ordered(const std::string& first, const std::string& then)
    {
        std::lock_guard<std::mutex> l(seq_mu);
        auto a = std::find(seq.begin(), seq.end(), first), b = std::find(seq.begin(), seq.end(), then);
        return a != seq.end() && b != seq.end() && a < b;
    }
    void open()
    {
        s.reset();
        fp::EqStoreConfig c;
        c.dir = dir;
        c.cap = 3;
        c.wake = [this] { wakes++; };
        c.fit = [this](const std::string& text, const std::atomic<bool>* cancel) {
            fits.pass(cancel);
            fp::EqImport e = fit(text, cancel);
            log("fit end");
            return e;
        };
        c.scan = [this](const fa::EqProfile& set, bool two, fa::EqPeaks& out) {
            log(two ? "pair scan" : "scan start");
            scans.pass(nullptr);
            fa::eq_scan_peaks(set, two, out);
        };
        c.rename_at = [this](int d, const char* from, const char* to, bool noreplace) {
            moves++;
            return move(d, from, to, noreplace);
        };
        s = std::make_unique<fp::EqStore>(std::move(c));
        s->load();
    }
};

fp::EqResult imported(Rig& r, const std::string& name, const std::string& text, int64_t now)
{
    fp::EqResult x;
    expect(r.s->import(0, kEqUser, name, text, now, x), name + " is answered at once");
    return x;
}

bool replied(Rig& r, fp::EqReply& out, int64_t now)
{
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    while (std::chrono::steady_clock::now() < until) {
        r.s->land(now);
        if (r.s->take_reply(out))
            return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    return false;
}

bool peaked(Rig& r, int64_t now)
{
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    while (std::chrono::steady_clock::now() < until) {
        r.s->land(now);
        if (r.s->levels().has_peak)
            return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    return false;
}

bool landed(Rig& r, const std::function<bool()>& p, int64_t now)
{
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    while (std::chrono::steady_clock::now() < until) {
        r.s->land(now);
        if (p())
            return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    return false;
}

bool moved(Rig& r, uint32_t g, int64_t now)
{
    return landed(r, [&] { return r.s->generation() != g; }, now);
}

int logged(Rig& r, const std::string& what)
{
    std::lock_guard<std::mutex> l(r.seq_mu);
    return int(std::count(r.seq.begin(), r.seq.end(), what));
}

bool corrected_set(Rig& r)
{
    std::unique_ptr<fa::EqSet> set = r.s->make_set();
    return set && set->has_correction;
}

fp::EqResult correction_import(Rig& r, const std::string& name, const std::string& text, int64_t now)
{
    fp::EqResult x;
    expect(r.s->import(0, kEqCorrection, name, text, now, x), name + " is answered at once on the correction stage");
    return x;
}

void two_stages(Rig& r)
{
    imported(r, "Room One", kRoomOne, 0);
    correction_import(r, "Corr", text_at(2000), 10);
    expect(landed(r, [&] { return r.s->applied(kEqCorrection) != nullptr; }, 20), "premise: the pair applies");
}

int pair_preamp10(const fa::EqProfile& c, const fa::EqProfile& u)
{
    fa::EqProfile both;
    fa::combine_eq(&c, &u, both);
    return int(std::lround(both.preamp * 10));
}

bool woken(Rig& r, int n)
{
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    while (r.wakes.load() < n && std::chrono::steady_clock::now() < until)
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    return r.wakes.load() >= n;
}

bool peak_is_the_scans(Rig& r)
{
    const fa::EqProfile* a = r.s->applied(kEqUser);
    return a && r.s->levels().has_peak && r.s->levels().peak10 == peak_of(*a);
}

void an_import_adds_a_preset_and_shows_it()
{
    Rig r;
    fp::EqResult x = imported(r, "Room One", kRoomOne, 0);
    expect(x.answer == EqAnswer::Done && x.name == "Room One", "the import answers done with its name");
    expect(r.s->key(kEqUser) == "Room One" && r.s->presets() == Names{"Room One"}, "the key and the list take the preset");
    const fp::EqCurve* c = r.s->shown(kEqUser);
    expect(c && c->preamp10 == -30 && c->filters.size() == 1, "the shown curve has preamp -30 and one filter");
    expect(c && c->filters.size() == 1 && c->filters[0] == fp::EqFilter{fa::BandType::Peak, 1000000, 20, 141},
           "the filter reads peak 1000000 mhz gain 20 q 141");
}

void an_import_of_a_known_name_and_curve_reuses_its_preset()
{
    Rig r;
    fp::EqResult a = imported(r, "Room One", kRoomOne, 0);
    fp::EqResult b = imported(r, "Room One", kRoomOne, 10);
    expect(a.answer == EqAnswer::Done && b.answer == EqAnswer::Done, "both imports answer done");
    expect(a.name == "Room One" && b.name == "Room One", "both imports name the one preset");
    expect(r.s->presets() == Names{"Room One"}, "one preset is listed");
    expect(files_in(r.dir + "/eq") == 1, "one file is written");
}

void a_refused_import_adds_nothing()
{
    Rig r;
    fp::EqResult x = imported(r, "Junk", "nothing here", 0);
    expect(x.answer == EqAnswer::Refused && !x.log.empty(), "nothing here is refused with a log line");
    expect(has(x.log, "no valid filters"), "the parser's lines come back");
    expect(r.s->key(kEqUser) == "off" && r.s->presets().empty() && !r.s->shown(kEqUser) && r.s->due() < 0, "the view is unchanged");
}

void off_keeps_the_key_and_plays_no_set()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    expect(r.s->applied(kEqUser) != nullptr, "the import plays");
    r.s->set_on(kEqUser, false, 10);
    expect(!r.s->on(kEqUser) && r.s->key(kEqUser) == "Room One" && r.s->shown(kEqUser), "off keeps the key and the shown curve");
    expect(!r.s->applied(kEqUser), "off plays no set");
    r.s->set_on(kEqUser, true, 20);
    expect(r.s->on(kEqUser) && r.s->key(kEqUser) == "Room One" && r.s->shown(kEqUser), "on shows the key again");
    const fa::EqProfile* a = r.s->applied(kEqUser);
    expect(a && a->count == 1 && a->preamp == -3 && a->bands[0].gain == 2, "on plays the curve again");
}

void the_bands_list_while_eq_is_off()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->set_on(kEqUser, false, 10);
    const fp::EqCurve* c = r.s->shown(kEqUser);
    expect(c && c->preamp10 == -30 && c->filters.size() == 1 && c->filters[0].gain10 == 20,
           "the imported curve shows while eq is off");
}

void an_edit_of_a_preset_forks_custom_from_its_curve()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    fp::EqResult x = r.s->set_preamp(kEqUser, -40, 10);
    expect(x.answer == EqAnswer::Done && x.name.empty(), "the edit answers done and keeps nothing");
    expect(r.s->key(kEqUser) == "custom", "the edit turns the key custom");
    const fp::EqCurve* c = r.s->shown(kEqUser);
    expect(c && c->preamp10 == -40 && c->filters.size() == 1 &&
               c->filters[0] == fp::EqFilter{fa::BandType::Peak, 1000000, 20, 141},
           "custom takes the edit over the preset's filters");
    expect(r.s->origin(kEqUser) == "Room One", "the preset is custom's origin");
    expect(r.s->presets() == Names{"Room One"}, "the preset stays listed");
}

void an_edit_of_a_preset_keeps_an_unsaved_custom_as_the_next_preset()
{
    Rig r;
    r.s->pick(kEqUser, "custom", 0);
    r.s->set_preamp(kEqUser, -20, 10);
    imported(r, "Room One", kRoomOne, 20);
    fp::EqResult x = r.s->set_preamp(kEqUser, -40, 30);
    expect(x.answer == EqAnswer::Done && x.name == "Preset 1", "the edit keeps custom as Preset 1");
    expect(r.s->presets() == (Names{"Preset 1", "Room One"}), "the list holds Preset 1");
    expect(r.s->key(kEqUser) == "custom" && r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -40, "the key is custom with the edit");
    expect(read_text(r.dir + "/eq/Preset 1.txt") ==
               "Preamp: -2.0 dB\nFilter 1: ON PK Fc 1000.000 Hz Gain 0.0 dB Q 1.40\n",
           "Preset 1.txt holds the kept curve, preamp -20");
}

void save_takes_the_first_free_preset_number_and_shows_it()
{
    Rig r;
    r.s->pick(kEqUser, "custom", 0);
    r.s->set_preamp(kEqUser, -20, 10);
    fp::EqResult a = r.s->save_preset(kEqUser, 20);
    expect(a.answer == EqAnswer::Done && a.name == "Preset 1", "the first save is Preset 1");
    expect(r.s->key(kEqUser) == "Preset 1", "the first save moves the key to it");
    r.s->set_preamp(kEqUser, -30, 30);
    fp::EqResult b = r.s->save_preset(kEqUser, 40);
    expect(b.answer == EqAnswer::Done && b.name == "Preset 2", "the second save is Preset 2");
    expect(r.s->key(kEqUser) == "Preset 2", "the second save moves the key to it");
    expect(r.s->presets() == (Names{"Preset 1", "Preset 2"}), "the list holds exactly the two saves");
    expect(exists(r.dir + "/eq/Preset 1.txt") && exists(r.dir + "/eq/Preset 2.txt") && files_in(r.dir + "/eq") == 2,
           "two files are written");
}

void reset_custom_leaves_one_fresh_band()
{
    Rig r;
    fp::EqFilter fresh{fa::BandType::Peak, 1000000, 0, 140};
    r.s->pick(kEqUser, "custom", 0);
    r.s->add_filter(kEqUser, fresh, 10);
    r.s->add_filter(kEqUser, fresh, 20);
    expect(r.s->shown(kEqUser) && r.s->shown(kEqUser)->filters.size() == 3, "custom holds three filters");
    fp::EqResult x = r.s->reset_custom(kEqUser, 30);
    const fp::EqCurve* c = r.s->shown(kEqUser);
    expect(x.answer == EqAnswer::Done && c && c->preamp10 == 0 && c->filters == std::vector<fp::EqFilter>{fresh},
           "the reset leaves one peak at 1 khz, gain 0, q 140");
    imported(r, "Room One", kRoomOne, 40);
    r.s->set_preamp(kEqUser, -40, 50);
    expect(r.s->origin(kEqUser) == "Room One", "an edit of the preset gives custom its origin");
    r.s->reset_custom(kEqUser, 60);
    expect(r.s->origin(kEqUser).empty(), "the reset clears the origin");
    r.s->pick(kEqUser, "Room One", 70);
    expect(r.s->reset_custom(kEqUser, 80).answer == EqAnswer::Refused, "a reset with a preset shown is refused");
}

void deleting_the_shown_preset_turns_the_key_off()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    fp::EqResult x = r.s->delete_preset("Room One", 10);
    expect(x.answer == EqAnswer::Done, "the delete answers done");
    expect(r.s->key(kEqUser) == "off" && r.s->presets().empty(), "the key turns off and the list empties");
    expect(!exists(r.dir + "/eq/Room One.txt"), "the file is removed");
}

void a_full_store_refuses_an_import_and_a_save()
{
    Rig r;
    imported(r, "One", text_at(1000), 0);
    imported(r, "Two", text_at(2000), 10);
    imported(r, "Three", text_at(3000), 20);
    fp::EqResult d = imported(r, "Four", text_at(4000), 30);
    expect(d.answer == EqAnswer::NoSpace, "a fourth import answers no space");
    r.s->pick(kEqUser, "custom", 40);
    fp::EqResult s = r.s->save_preset(kEqUser, 50);
    expect(s.answer == EqAnswer::NoSpace, "a save into a full store answers no space");
    expect(r.s->presets().size() == 3, "three presets are listed");
    expect(files_in(r.dir + "/eq") == 3 && !exists(r.dir + "/eq/Four.txt"), "no fourth file is written");
}

void presets_list_digit_aware()
{
    Rig r;
    imported(r, "Preset 10", text_at(1000), 0);
    imported(r, "Preset 2", text_at(2000), 10);
    expect(r.s->presets() == (Names{"Preset 2", "Preset 10"}), "Preset 2 lists before Preset 10");
    r.open();
    expect(r.s->presets() == (Names{"Preset 2", "Preset 10"}), "the same order after a restart");
}

void an_unchanged_value_answers_done_and_marks_nothing()
{
    Rig r;
    r.s->pick(kEqUser, "custom", 1000);
    fp::EqResult a = r.s->set_preamp(kEqUser, -20, 1100);
    int64_t due = r.s->due();
    fp::EqResult b = r.s->set_preamp(kEqUser, -20, 1200);
    expect(a.answer == EqAnswer::Done && b.answer == EqAnswer::Done, "both preamp sets answer done");
    expect(r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -20, "the view holds -20");
    expect(due == 1600 && r.s->due() == 1600, "the unchanged value marks nothing");
    expect(!r.s->tick(1599) && r.s->tick(1600) && !r.s->tick(2200), "one due write");
}

void an_import_name_drops_txt_and_parametriceq_and_takes_a_free_number()
{
    Rig r;
    fp::EqResult a = imported(r, "Room One ParametricEQ.txt", kRoomOne, 0);
    expect(a.answer == EqAnswer::Done && a.name == "Room One", "the name drops .txt and ParametricEQ");
    fp::EqResult b = imported(r, "Room One.TXT", text_at(2000), 10);
    expect(b.answer == EqAnswer::Done && b.name == "Room One 2", "another curve of a taken name takes the next number");
    expect(r.s->presets() == (Names{"Room One 2", "Room One"}), "both list in file name order");
}

void an_import_name_over_64_bytes_cuts_on_a_utf8_boundary()
{
    Rig r;
    std::string base(63, 'a');
    fp::EqResult a = imported(r, base + "\xc3\xa9", kRoomOne, 0);
    expect(a.answer == EqAnswer::Done && a.name == base, "a name of 65 bytes cuts before its last character");
    fp::EqResult b = imported(r, base + "\xc3\xa9", text_at(2000), 10);
    expect(b.answer == EqAnswer::Done && b.name == std::string(62, 'a') + " 2", "its next number cuts it to 64 bytes");
}

void an_import_name_off_or_custom_takes_a_number_and_a_slash_is_refused()
{
    Rig r;
    fp::EqResult a = imported(r, "off", text_at(1000), 0);
    expect(a.answer == EqAnswer::Done && a.name == "off 2", "off is refused as a name and takes the next number");
    fp::EqResult b = imported(r, "Custom", text_at(2000), 10);
    expect(b.answer == EqAnswer::Done && b.name == "Custom 2", "custom is refused as a name in any case");
    fp::EqResult c = imported(r, "a/b", text_at(3000), 20);
    expect(c.answer == EqAnswer::Refused, "a name with a slash is refused");
    expect(r.s->presets() == (Names{"Custom 2", "off 2"}) && files_in(r.dir + "/eq") == 2,
           "no file leaves the eq dir");
}

void a_name_taken_on_disk_takes_the_next_number()
{
    Rig r;
    mkdir((r.dir + "/eq").c_str(), 0755);
    expect(write_text(r.dir + "/eq/Preset 1.txt", kRoomOne) && write_text(r.dir + "/eq/Room.txt", kRoomOne),
           "two files written behind the store");
    r.s->pick(kEqUser, "custom", 0);
    r.s->set_preamp(kEqUser, -20, 10);
    fp::EqResult a = r.s->save_preset(kEqUser, 20);
    expect(a.answer == EqAnswer::Done && a.name == "Preset 2", "a save skips Preset 1 on disk");
    fp::EqResult b = imported(r, "Room", text_at(2000), 30);
    expect(b.answer == EqAnswer::Done && b.name == "Room 2", "an import skips a name on disk");
    expect(read_text(r.dir + "/eq/Room.txt") == kRoomOne, "the file on disk is kept");
}

void a_second_import_during_a_fit_answers_fitting()
{
    Rig r;
    r.fit = fitted_tilt;
    r.fits.hold();
    fp::EqResult x, y, z;
    expect(!r.s->import(1, kEqUser, "Tilt GraphicEQ.txt", graphic(), 0, x), "a graphic eq import owes its reply");
    expect(r.fits.reached(1), "the fit starts");
    expect(r.s->import(2, kEqUser, "Room One", kRoomOne, 10, y) && y.answer == EqAnswer::Fitting,
           "a parametric import during the fit answers fitting");
    expect(r.s->import(3, kEqUser, "Level", graphic(), 20, z) && z.answer == EqAnswer::Fitting,
           "a graphic eq import during the fit answers fitting");
    expect(r.s->presets().empty() && r.s->key(kEqUser) == "off", "the imports during the fit add nothing");
    r.fits.open();
    fp::EqReply rep;
    expect(replied(r, rep, 30) && rep.id == 1 && rep.result.answer == EqAnswer::Done && rep.result.name == "Tilt",
           "the fit's reply comes when it lands");
    expect(r.s->key(kEqUser) == "Tilt" && r.s->presets() == Names{"Tilt"}, "the fitted preset shows");
}

void a_parametric_import_shows_at_once_over_a_pick()
{
    Rig r;
    imported(r, "One", text_at(1000), 0);
    r.s->pick(kEqUser, "custom", 10);
    fp::EqResult x = imported(r, "Room One", kRoomOne, 20);
    expect(x.answer == EqAnswer::Done && r.s->key(kEqUser) == "Room One", "a parametric import shows at once over the pick");
}

void a_graphiceq_import_keeps_a_key_that_moved_during_the_fit()
{
    Rig r;
    r.fits.hold();
    fp::EqResult x;
    expect(!r.s->import(4, kEqUser, "Tilt GraphicEQ.txt", graphic(), 0, x), "the import owes its reply");
    expect(r.fits.reached(1), "the fit starts");
    r.s->pick(kEqUser, "custom", 10);
    r.fits.open();
    fp::EqReply rep;
    expect(replied(r, rep, 20) && rep.id == 4 && rep.result.answer == EqAnswer::Done && rep.result.name == "Tilt",
           "the fit lands as Tilt");
    expect(r.s->presets() == Names{"Tilt"}, "the fitted preset is listed");
    expect(r.s->key(kEqUser) == "custom", "the key that moved during the fit stays");
}

void a_fit_that_ends_on_its_boost_answers_import_failed()
{
    Rig r;
    r.fit = [](const std::string&, const std::atomic<bool>*) {
        fp::EqImport e;
        e.log = {"200 iterations, 400 trials, 0.50 db rms", "boost over 24 db"};
        e.end = fa::EqFitEnd::Boost;
        return e;
    };
    fp::EqResult x;
    expect(!r.s->import(5, kEqUser, "Loud GraphicEQ", graphic(), 0, x), "the import owes its reply");
    fp::EqReply rep;
    expect(replied(r, rep, 10) && rep.id == 5 && rep.result.answer == EqAnswer::Refused &&
               rep.result.name == "boost over 24 db",
           "a boost end answers import failed over boost over 24 db");
    expect(r.s->presets().empty() && r.s->key(kEqUser) == "off", "the boost end adds nothing");
}

void a_stop_during_a_fit_answers_the_owed_import_failed()
{
    Rig r;
    r.fits.hold();
    fp::EqResult x;
    expect(!r.s->import(6, kEqUser, "Tilt GraphicEQ", graphic(), 0, x), "the import owes its reply");
    expect(r.fits.reached(1), "the fit starts");
    r.s->stop();
    fp::EqReply rep;
    expect(r.s->take_reply(rep) && rep.id == 6 && rep.result.answer == EqAnswer::Failed,
           "the stop answers the owed import failed");
    expect(r.s->presets().empty(), "the stopped fit adds nothing");
}

void an_import_whose_worker_cannot_start_leaves_no_fit()
{
    Rig r;
    pid_t pid = fork();
    if (pid == 0) {
        rlimit saved{};
        getrlimit(RLIMIT_NPROC, &saved);
        rlimit one = saved;
        one.rlim_cur = 1;
        setrlimit(RLIMIT_NPROC, &one);
        bool threw = false;
        fp::EqResult x;
        try {
            r.s->import(1, kEqUser, "Tilt GraphicEQ", graphic(), 0, x);
        } catch (const std::system_error&) {
            threw = true;
        }
        setrlimit(RLIMIT_NPROC, &saved);
        fp::EqResult y;
        bool owed = !r.s->import(2, kEqUser, "Tilt GraphicEQ", graphic(), 10, y);
        _exit(!threw ? 3 : owed ? 0 : 2);
    }
    int status = 0;
    waitpid(pid, &status, 0);
    expect(WIFEXITED(status) && WEXITSTATUS(status) != 3, "premise: an import whose worker cannot start throws");
    expect(WIFEXITED(status) && WEXITSTATUS(status) == 0,
           "an import whose worker cannot start leaves no fit, the next import owes its fit, status " +
               std::to_string(status));
}

void an_import_at_q_0_707_applies_the_q_it_shows()
{
    Rig r;
    imported(r, "Narrow", "Preamp: -2 dB\nFilter 1: ON PK Fc 2000 Hz Gain 3 dB Q 0.707\n", 0);
    const fp::EqCurve* c = r.s->shown(kEqUser);
    const fa::EqProfile* a = r.s->applied(kEqUser);
    expect(c && c->filters.size() == 1 && c->filters[0].q100 == 71, "q 0.707 shows as 71");
    expect(a && c && a->count == 1 && a->bands[0].q == c->filters[0].q100 / 100.0, "the applied q is the shown q");
    expect(read_text(r.dir + "/eq/Narrow.txt") ==
               "Preamp: -2.0 dB\nFilter 1: ON PK Fc 2000.000 Hz Gain 3.0 dB Q 0.71\n",
           "the preset file holds the shown q");
    r.open();
    r.s->pick(kEqUser, "Narrow", 10);
    c = r.s->shown(kEqUser);
    a = r.s->applied(kEqUser);
    expect(c && c->filters.size() == 1 && c->filters[0].q100 == 71 && a && a->bands[0].q == 0.71,
           "a restart shows and applies the same q");
}

void an_edit_of_a_preset_with_a_full_store_and_an_unsaved_custom_is_refused()
{
    Rig r;
    r.s->pick(kEqUser, "custom", 0);
    r.s->set_preamp(kEqUser, -20, 10);
    imported(r, "One", text_at(1000), 20);
    imported(r, "Two", text_at(2000), 30);
    imported(r, "Three", text_at(3000), 40);
    fp::EqResult x = r.s->set_preamp(kEqUser, -40, 50);
    expect(x.answer == EqAnswer::NoSpace, "the edit answers no space");
    expect(r.s->key(kEqUser) == "Three" && r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -10, "the preset stays shown unchanged");
    expect(r.s->presets().size() == 3, "nothing is kept");
    r.s->pick(kEqUser, "custom", 60);
    expect(r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -20, "custom keeps its unsaved curve");
}

void a_key_whose_file_is_gone_reads_missing_and_plays_nothing()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->stop();
    ::unlink((r.dir + "/eq/Room One.txt").c_str());
    r.open();
    expect(r.s->key(kEqUser) == "Room One" && r.s->missing(kEqUser), "the key stays and reads missing");
    expect(!r.s->shown(kEqUser) && !r.s->applied(kEqUser) && r.s->presets().empty(), "no bands list and nothing plays");
}

void the_store_reads_back_after_a_restart()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->set_preamp(kEqUser, -40, 10);
    r.s->set_on(kEqUser, false, 20);
    expect(r.s->tick(520), "the state is written at its due");
    r.open();
    expect(!r.s->on(kEqUser), "on reads back");
    expect(r.s->key(kEqUser) == "custom" && r.s->origin(kEqUser) == "Room One", "the key and the origin read back");
    const fp::EqCurve* c = r.s->shown(kEqUser);
    expect(c && c->preamp10 == -40 && c->filters.size() == 1 &&
               c->filters[0] == fp::EqFilter{fa::BandType::Peak, 1000000, 20, 141},
           "custom reads back");
    expect(r.s->presets() == Names{"Room One"}, "the presets read back");
}

void a_kept_curve_that_cannot_write_undoes_the_fork()
{
    Rig r;
    r.s->pick(kEqUser, "custom", 0);
    r.s->set_preamp(kEqUser, -20, 10);
    imported(r, "Room One", kRoomOne, 20);
    chmod((r.dir + "/eq").c_str(), 0555);
    fp::EqResult x = r.s->set_preamp(kEqUser, -40, 30);
    chmod((r.dir + "/eq").c_str(), 0755);
    expect(x.answer == EqAnswer::Failed && x.name == "Preset 1", "the edit answers failed over the kept curve's name");
    expect(r.s->key(kEqUser) == "Room One" && r.s->origin(kEqUser).empty(), "the key and the origin come back");
    expect(r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -30, "the preset shows unchanged");
    expect(r.s->presets() == Names{"Room One"} && !exists(r.dir + "/eq/Preset 1.txt"), "nothing is kept");
    r.s->pick(kEqUser, "custom", 40);
    expect(r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -20, "custom keeps its unsaved curve");
}

void a_save_that_cannot_write_answers_failed_and_keeps_custom()
{
    Rig r;
    mkdir((r.dir + "/eq").c_str(), 0755);
    r.s->pick(kEqUser, "custom", 0);
    r.s->set_preamp(kEqUser, -20, 10);
    chmod((r.dir + "/eq").c_str(), 0555);
    fp::EqResult x = r.s->save_preset(kEqUser, 20);
    chmod((r.dir + "/eq").c_str(), 0755);
    expect(x.answer == EqAnswer::Failed && x.name == "Preset 1", "the save answers failed over its name");
    expect(r.s->key(kEqUser) == "custom" && r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -20,
           "custom stays shown with its curve");
    expect(r.s->presets().empty(), "nothing is listed");
}

void a_delete_that_cannot_remove_answers_failed_and_keeps_the_preset()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->pick(kEqCorrection, "Room One", 5);
    chmod((r.dir + "/eq").c_str(), 0555);
    fp::EqResult x = r.s->delete_preset("Room One", 10);
    chmod((r.dir + "/eq").c_str(), 0755);
    expect(x.answer == EqAnswer::Failed && x.name == "Room One", "the delete answers failed over its name");
    expect(r.s->key(kEqUser) == "Room One" && r.s->presets() == Names{"Room One"} && exists(r.dir + "/eq/Room One.txt"),
           "the preset stays");
    expect(r.s->key(kEqCorrection) == "Room One", "the correction stage keeps its key");
}

void an_import_that_cannot_write_adds_nothing()
{
    Rig r;
    mkdir((r.dir + "/eq").c_str(), 0755);
    chmod((r.dir + "/eq").c_str(), 0555);
    fp::EqResult x = imported(r, "Room One", kRoomOne, 0);
    chmod((r.dir + "/eq").c_str(), 0755);
    expect(x.answer == EqAnswer::Failed, "the import answers failed");
    expect(r.s->presets().empty() && r.s->key(kEqUser) == "off" && !r.s->applied(kEqUser), "the import adds nothing");
}

void the_state_writes_once_per_burst_after_the_write_delay()
{
    Rig r;
    std::string state = r.dir + "/eqs.bin";
    r.s->pick(kEqUser, "custom", 1000);
    r.s->set_preamp(kEqUser, -10, 1100);
    r.s->set_preamp(kEqUser, -20, 1200);
    r.s->set_preamp(kEqUser, -30, 1300);
    expect(!exists(state), "no write during the burst");
    expect(r.s->due() == 1800, "the due is the last change plus the write delay");
    expect(!r.s->tick(1799) && !exists(state), "no write before the due");
    expect(r.s->tick(1800) && exists(state), "one write at the due");
    expect(!r.s->tick(2400) && r.s->due() < 0, "nothing more to write");
}

void a_failed_due_write_logs_and_keeps_the_state_dirty_with_no_past_due()
{
    Rig r;
    chmod(r.dir.c_str(), 0555);
    r.s->pick(kEqUser, "custom", 1000);
    expect(!r.s->tick(1500), "the due write fails");
    expect(r.s->due() < 0, "a failed write leaves no due, none in the past");
    expect(!r.s->tick(3000), "no write is tried again on its own");
    chmod(r.dir.c_str(), 0755);
    r.s->set_preamp(kEqUser, -20, 4000);
    expect(r.s->due() == 4500, "the next change takes its own due");
    expect(r.s->tick(4500), "the next change's due writes the state");
    r.open();
    expect(r.s->key(kEqUser) == "custom" && r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -20,
           "the late write holds both changes");
}

void the_stop_writes_a_dirty_state_and_fails_an_owed_import()
{
    Rig r;
    r.fits.hold();
    r.s->pick(kEqUser, "custom", 1000);
    fp::EqResult x;
    expect(!r.s->import(8, kEqUser, "Tilt GraphicEQ", graphic(), 1100, x), "the import owes its reply");
    expect(r.fits.reached(1), "the fit starts");
    r.s->stop();
    fp::EqReply rep;
    expect(r.s->take_reply(rep) && rep.id == 8 && rep.result.answer == EqAnswer::Failed,
           "the owed import answers failed");
    expect(exists(r.dir + "/eqs.bin"), "the stop writes the dirty state");
    r.open();
    expect(r.s->key(kEqUser) == "custom", "the state read back holds the change");
}

void a_dop_format_zeroes_the_cap()
{
    Rig r;
    uint32_t cap = fa::eq_cap(1, 176400, 0);
    expect(r.s->set_output(cap, true, 1, 4), "a dop stream moves the levels");
    const fp::EqLevels& v = r.s->levels();
    expect(v.dop && v.level == 0 && v.rate == 0 && v.dsd == 0 && v.dop_trim == 4,
           "dop zeroes the cap and keeps the trim");
    expect(r.s->set_output(cap, true, 0, 4), "pcm on a dop dac moves the levels");
    expect(!v.dop && v.level == 1 && v.rate == 176400 && v.dop_trim == 0,
           "pcm on a dop dac keeps the cap with no trim");
}

void the_peak_arrives_after_its_scan_lands()
{
    Rig r;
    r.scans.hold();
    imported(r, "Room One", kRoomOne, 0);
    expect(r.scans.reached(1), "the applied curve goes to the scan");
    r.s->land(10);
    expect(!r.s->levels().has_peak, "no peak while the scan runs");
    r.scans.open();
    expect(peaked(r, 20), "the peak lands with its scan");
    expect(peak_is_the_scans(r) && r.s->levels().peak10 < 0, "the peak is the scan's");
    expect(woken(r, 1), "the scan wakes the core");
}

bool asleep(const std::string& name)
{
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    while (std::chrono::steady_clock::now() < until) {
        char st = 0;
        if (DIR* d = opendir("/proc/self/task")) {
            while (dirent* e = readdir(d)) {
                if (e->d_name[0] == '.')
                    continue;
                std::string line = read_text(std::string("/proc/self/task/") + e->d_name + "/stat");
                size_t open = line.find('('), close = line.rfind(')');
                if (open != std::string::npos && close != std::string::npos && close + 2 < line.size() &&
                    line.substr(open + 1, close - open - 1) == name)
                    st = line[close + 2];
            }
            closedir(d);
        }
        if (st == 'S')
            return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    return false;
}

void an_import_after_a_scan_wakes_the_idle_worker()
{
    Rig r;
    r.fit = fitted_tilt;
    imported(r, "Room One", kRoomOne, 0);
    expect(peaked(r, 10), "premise: the applied curve's scan lands");
    expect(woken(r, 1), "premise: the worker is past its scan");
    expect(asleep("fp-eq"), "premise: the worker waits in its wait");
    fp::EqResult x;
    expect(!r.s->import(1, kEqUser, "Tilt GraphicEQ", graphic(), 20, x), "a graphic eq import after the scan owes its reply");
    fp::EqReply rep;
    expect(replied(r, rep, 30) && rep.id == 1 && rep.result.answer == EqAnswer::Done,
           "the import's fit lands on the worker the scan left idle");
}

void a_scan_of_an_older_generation_is_dropped()
{
    Rig r;
    r.scans.hold();
    imported(r, "Room One", kRoomOne, 0);
    expect(r.scans.reached(1), "the first curve's scan starts");
    r.s->set_preamp(kEqUser, -60, 10);
    r.scans.let(1);
    expect(r.scans.reached(2), "the first scan ends and the second starts");
    r.s->land(20);
    expect(!r.s->levels().has_peak, "the first curve's scan is dropped");
    r.scans.open();
    expect(peaked(r, 30) && peak_is_the_scans(r), "the newest curve's scan lands");
}

void a_scan_in_progress_keeps_the_last_peak()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    expect(peaked(r, 10) && peak_is_the_scans(r), "premise: the first curve's peak lands");
    int last = r.s->levels().peak10;
    r.scans.hold();
    r.s->set_preamp(kEqUser, -60, 20);
    expect(r.scans.reached(2), "the new curve's scan runs");
    expect(peak_of(*r.s->applied(kEqUser)) != last, "premise: the new curve has another peak");
    r.s->land(30);
    expect(r.s->levels().has_peak && r.s->levels().peak10 == last, "the last peak stays while the scan runs");
    r.scans.open();
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    while (!peak_is_the_scans(r) && std::chrono::steady_clock::now() < until) {
        r.s->land(40);
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    expect(peak_is_the_scans(r), "the new curve's peak replaces it once its scan lands");
}

void a_scan_waits_behind_a_running_fit()
{
    Rig r;
    r.fit = fitted_tilt;
    r.fits.hold();
    fp::EqResult x;
    expect(!r.s->import(9, kEqUser, "Tilt GraphicEQ", graphic(), 0, x), "the import owes its reply");
    expect(r.fits.reached(1), "the fit runs");
    r.s->pick(kEqUser, "custom", 10);
    r.fits.open();
    expect(r.scans.reached(1), "the scan runs once the fit ends");
    fp::EqReply rep;
    expect(replied(r, rep, 20) && rep.id == 9 && rep.result.answer == EqAnswer::Done, "the fit's reply lands");
    expect(peaked(r, 30) && peak_is_the_scans(r), "the scan lands after the fit");
    expect(r.ordered("fit end", "scan start"), "the scan starts after the fit ends");
}

void the_cap_word_decodes_to_level_rate_and_dsd()
{
    Rig r;
    expect(r.s->set_output(fa::eq_cap(2, 96000, 0), false, 0, 0), "a cap moves the levels");
    const fp::EqLevels& v = r.s->levels();
    expect(v.level == 2 && v.rate == 96000 && v.dsd == 0 && !v.dop, "level 2 at 96000");
    expect(!r.s->set_output(fa::eq_cap(2, 96000, 0), false, 0, 0), "the same cap moves nothing");
    expect(r.s->set_output(fa::eq_cap(1, 0, 2), false, 0, 0), "a dsd cap moves the levels");
    expect(v.level == 1 && v.rate == 0 && v.dsd == 2, "level 1 on dsd class 2");
}

void a_saved_off_band_reads_back_the_same_and_is_not_kept_again()
{
    fp::EqFilter tilt{fa::BandType::Peak, 2000000, 30, 100};
    {
        Rig r;
        r.s->pick(kEqUser, "custom", 0);
        r.s->set_preamp(kEqUser, -20, 10);
        r.s->add_filter(kEqUser, tilt, 20);
        r.s->set_filter(kEqUser, 0, fp::EqPart::Type, 0, 30);
        expect(r.s->save_preset(kEqUser, 40).name == "Preset 1", "custom with an off band saves as Preset 1");
        fp::EqResult x = r.s->set_preamp(kEqUser, -30, 50);
        expect(x.answer == EqAnswer::Done && x.name.empty(), "an edit of the saved preset keeps nothing");
        expect(r.s->presets() == Names{"Preset 1"}, "the list is unchanged after the edit");
    }
    Rig r;
    r.s->pick(kEqUser, "custom", 0);
    r.s->set_preamp(kEqUser, -20, 10);
    r.s->add_filter(kEqUser, tilt, 20);
    r.s->set_filter(kEqUser, 0, fp::EqPart::Type, 0, 30);
    r.s->save_preset(kEqUser, 40);
    fp::EqCurve saved = r.s->shown(kEqUser) ? *r.s->shown(kEqUser) : fp::EqCurve();
    r.s->stop();
    r.open();
    expect(r.s->key(kEqUser) == "Preset 1" && r.s->shown(kEqUser) && *r.s->shown(kEqUser) == saved, "the saved preset reads back the same");
    fp::EqResult y = r.s->set_preamp(kEqUser, -30, 50);
    expect(y.answer == EqAnswer::Done && y.name.empty(), "an edit after a restart keeps nothing");
    expect(r.s->presets() == Names{"Preset 1"}, "the list is unchanged after a restart and an edit");
    {
        Rig q;
        q.s->pick(kEqUser, "custom", 0);
        q.s->set_preamp(kEqUser, -20, 10);
        q.s->add_filter(kEqUser, tilt, 20);
        q.s->set_filter(kEqUser, 0, fp::EqPart::Type, 0, 30);
        imported(q, "Room One", kRoomOne, 40);
        expect(q.s->set_preamp(kEqUser, -40, 50).name == "Preset 1",
               "an edit of a preset keeps the off band custom as Preset 1");
        q.s->pick(kEqUser, "Preset 1", 60);
        fp::EqCurve kept = q.s->shown(kEqUser) ? *q.s->shown(kEqUser) : fp::EqCurve();
        q.s->stop();
        q.open();
        expect(q.s->key(kEqUser) == "Preset 1" && q.s->shown(kEqUser) && *q.s->shown(kEqUser) == kept,
               "the kept preset reads back the same");
    }
}

void an_import_over_the_file_cap_is_refused_before_any_parse()
{
    Rig r;
    size_t n = std::string(kRoomOne).size();
    fp::EqResult x = imported(r, "Big", std::string(kRoomOne) + std::string(65536 - n + 1, '\n'), 0);
    expect(x.answer == EqAnswer::Refused && x.name == "Big" && x.log.empty(), "a text over 64 KiB is refused unread");
    expect(r.s->presets().empty() && r.s->key(kEqUser) == "off", "the refused text adds nothing");
    fp::EqResult y = imported(r, "Room One", std::string(kRoomOne) + std::string(65536 - n, '\n'), 10);
    expect(y.answer == EqAnswer::Done && y.name == "Room One", "a text of 64 KiB imports");
}

void a_pick_of_an_unknown_key_is_refused()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    fp::EqResult x = r.s->pick(kEqUser, "Room Two", 10);
    expect(x.answer == EqAnswer::Refused && r.s->key(kEqUser) == "Room One", "a pick of an unknown key is refused");
}

void a_reset_of_an_unchanged_custom_answers_done_and_marks_nothing()
{
    Rig r;
    r.s->pick(kEqUser, "custom", 1000);
    expect(r.s->tick(1500), "the pick is written");
    fp::EqResult x = r.s->reset_custom(kEqUser, 2000);
    expect(x.answer == EqAnswer::Done && r.s->due() < 0,
           "a reset of an unchanged custom answers done and marks nothing");
}

void a_delete_whose_file_is_gone_counts_as_removed()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    ::unlink((r.dir + "/eq/Room One.txt").c_str());
    fp::EqResult x = r.s->delete_preset("Room One", 10);
    expect(x.answer == EqAnswer::Done && r.s->presets().empty() && r.s->key(kEqUser) == "off",
           "a delete whose file is gone counts as removed");
}

void a_graphiceq_import_into_a_full_store_answers_no_space()
{
    Rig r;
    r.fit = fitted_tilt;
    imported(r, "One", text_at(1000), 0);
    imported(r, "Two", text_at(2000), 10);
    imported(r, "Three", text_at(3000), 20);
    fp::EqResult x;
    expect(r.s->import(1, kEqUser, "Tilt GraphicEQ", graphic(), 30, x) && x.answer == EqAnswer::NoSpace,
           "a graphic eq import into a full store answers no space at once");
    expect(r.fits.count() == 0, "no fit starts");
}

void a_fit_that_lands_into_a_store_filled_during_it_answers_no_space()
{
    Rig r;
    r.fit = fitted_tilt;
    imported(r, "One", text_at(1000), 0);
    imported(r, "Two", text_at(2000), 10);
    r.fits.hold();
    fp::EqResult x;
    expect(!r.s->import(2, kEqUser, "Tilt GraphicEQ", graphic(), 20, x), "the import owes its reply");
    expect(r.fits.reached(1), "the fit starts");
    r.s->pick(kEqUser, "custom", 30);
    r.s->set_preamp(kEqUser, -20, 40);
    expect(r.s->save_preset(kEqUser, 50).answer == EqAnswer::Done, "a save fills the store during the fit");
    r.fits.open();
    fp::EqReply rep;
    expect(replied(r, rep, 60) && rep.id == 2 && rep.result.answer == EqAnswer::NoSpace,
           "the fit lands into the full store as no space");
    expect(r.s->presets() == (Names{"One", "Preset 1", "Two"}), "the fit adds nothing");
}

void a_save_whose_dir_sync_fails_answers_failed_and_leaves_no_file()
{
    Rig r;
    mkdir((r.dir + "/eq").c_str(), 0755);
    r.s->pick(kEqUser, "custom", 0);
    r.s->set_preamp(kEqUser, -20, 10);
    chmod((r.dir + "/eq").c_str(), 0300);
    fp::EqResult x = r.s->save_preset(kEqUser, 20);
    chmod((r.dir + "/eq").c_str(), 0755);
    expect(x.answer == EqAnswer::Failed && x.name == "Preset 1", "a save whose dir sync fails answers failed");
    expect(!exists(r.dir + "/eq/Preset 1.txt"), "the failed save leaves no file");
    expect(r.s->presets().empty() && r.s->key(kEqUser) == "custom", "the failed save lists nothing");
}

void the_correction_stage_starts_off_over_the_same_presets()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    expect(r.s->on(kEqCorrection) && r.s->key(kEqCorrection) == "off" && !r.s->shown(kEqCorrection),
           "the correction stage starts on with its key off and nothing shown");
    expect(r.s->presets() == Names{"Room One"}, "the one list holds the import");
    r.s->pick(kEqCorrection, "Room One", 10);
    r.s->set_preamp(kEqCorrection, -40, 20);
    r.s->set_on(kEqUser, false, 30);
    expect(r.s->tick(530), "the state is written at its due");
    r.open();
    expect(!r.s->on(kEqUser) && r.s->key(kEqUser) == "Room One", "the user stage reads back");
    expect(r.s->on(kEqCorrection) && r.s->key(kEqCorrection) == "custom" && r.s->origin(kEqCorrection) == "Room One" &&
               r.s->shown(kEqCorrection) && r.s->shown(kEqCorrection)->preamp10 == -40,
           "the correction stage reads back with its custom and origin");
}

void an_import_through_the_correction_stage_moves_only_its_key()
{
    Rig r;
    fp::EqResult x;
    expect(r.s->import(0, kEqCorrection, "Room One", kRoomOne, 0, x) && x.answer == EqAnswer::Done,
           "the import answers done");
    expect(r.s->key(kEqCorrection) == "Room One" && r.s->key(kEqUser) == "off", "only the correction key moves");
    r.fit = fitted_tilt;
    r.fits.hold();
    fp::EqResult y;
    expect(!r.s->import(3, kEqCorrection, "Tilt GraphicEQ", graphic(), 10, y), "a graphic eq import owes its reply");
    expect(r.fits.reached(1), "the fit starts");
    r.fits.open();
    fp::EqReply rep;
    expect(replied(r, rep, 20) && rep.id == 3 && rep.result.answer == EqAnswer::Done, "the fit lands");
    expect(r.s->key(kEqCorrection) == "Tilt" && r.s->key(kEqUser) == "off", "the fit lands on the stage that asked");
}

void each_stage_keeps_its_own_custom_and_origin()
{
    Rig r;
    r.s->pick(kEqUser, "custom", 0);
    r.s->pick(kEqCorrection, "custom", 10);
    r.s->set_preamp(kEqUser, -20, 20);
    r.s->set_preamp(kEqCorrection, -40, 30);
    expect(r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -20, "the user custom holds -20");
    expect(r.s->shown(kEqCorrection) && r.s->shown(kEqCorrection)->preamp10 == -40, "the correction custom holds -40");
    Rig q;
    imported(q, "Room One", kRoomOne, 0);
    fp::EqResult x;
    expect(q.s->import(0, kEqCorrection, "Other", text_at(2000), 10, x) && x.answer == EqAnswer::Done,
           "premise: a second import on the correction stage");
    q.s->set_preamp(kEqUser, -50, 20);
    q.s->set_preamp(kEqCorrection, -60, 30);
    expect(q.s->origin(kEqUser) == "Room One" && q.s->origin(kEqCorrection) == "Other", "each stage keeps its own origin");
}

void deleting_a_preset_turns_off_every_stage_on_it()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->pick(kEqCorrection, "Room One", 10);
    expect(r.s->delete_preset("Room One", 20).answer == EqAnswer::Done, "the delete answers done");
    expect(r.s->key(kEqUser) == "off" && r.s->key(kEqCorrection) == "off", "both keys turn off");
    imported(r, "Room One", kRoomOne, 30);
    r.s->pick(kEqCorrection, "Room One", 40);
    r.s->set_preamp(kEqUser, -40, 50);
    r.s->set_preamp(kEqCorrection, -50, 60);
    expect(r.s->delete_preset("Room One", 70).answer == EqAnswer::Done, "the second delete answers done");
    expect(r.s->key(kEqUser) == "custom" && r.s->key(kEqCorrection) == "custom", "both customs stay");
    imported(r, "Room One", kRoomOne, 80);
    r.s->pick(kEqUser, "custom", 90);
    expect(r.s->origin(kEqUser).empty() && r.s->origin(kEqCorrection).empty(),
           "both origins clear, so a preset of the same name later is no origin");
}

void an_edit_of_a_preset_sets_its_origin_and_update_writes_it_back()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->set_preamp(kEqUser, -40, 10);
    expect(r.s->key(kEqUser) == "custom" && r.s->origin(kEqUser) == "Room One", "the edit forks custom from Room One");
    fp::EqResult x = r.s->update_preset(kEqUser, "Room One", 20);
    expect(x.answer == EqAnswer::Done && x.name == "Room One", "the update answers done with its name");
    expect(r.s->key(kEqUser) == "Room One" && r.s->origin(kEqUser).empty(), "the key moves to the preset");
    expect(r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -40, "the preset shows the edit");
    expect(read_text(r.dir + "/eq/Room One.txt") ==
               "Preamp: -4.0 dB\nFilter 1: ON PK Fc 1000.000 Hz Gain 2.0 dB Q 1.41\n",
           "the file holds -40");
    const fa::EqProfile* a = r.s->applied(kEqUser);
    expect(a && a->preamp == -4.0, "the updated preset plays");
}

void update_with_no_origin_or_another_name_is_refused()
{
    Rig r;
    r.s->pick(kEqUser, "custom", 0);
    expect(r.s->update_preset(kEqUser, "Room One", 10).answer == EqAnswer::Refused, "an update with no origin is refused");
    imported(r, "Room One", kRoomOne, 20);
    imported(r, "Other", text_at(2000), 30);
    r.s->pick(kEqUser, "Room One", 40);
    r.s->set_preamp(kEqUser, -40, 50);
    std::string other = read_text(r.dir + "/eq/Other.txt");
    expect(r.s->update_preset(kEqUser, "Other", 60).answer == EqAnswer::Refused, "an update of another name is refused");
    expect(r.s->key(kEqUser) == "custom" && r.s->origin(kEqUser) == "Room One" && r.s->shown(kEqUser)->preamp10 == -40,
           "the view is unchanged");
    expect(read_text(r.dir + "/eq/Other.txt") == other && files_in(r.dir + "/eq") == 2, "no file is written");
    r.s->pick(kEqUser, "Room One", 70);
    expect(r.s->update_preset(kEqUser, "Room One", 80).answer == EqAnswer::Refused,
           "an update with the key off custom is refused");
}

void update_reaches_the_other_stage_on_that_preset()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->pick(kEqCorrection, "Room One", 10);
    r.s->set_preamp(kEqUser, -40, 20);
    expect(r.s->update_preset(kEqUser, "Room One", 30).answer == EqAnswer::Done, "the update answers done");
    expect(r.s->key(kEqCorrection) == "Room One" && r.s->shown(kEqCorrection) &&
               r.s->shown(kEqCorrection)->preamp10 == -40,
           "the correction stage on the preset shows the update");
    expect(landed(r, [&] {
               const fa::EqProfile* c = r.s->applied(kEqCorrection);
               return c && c->preamp == -4.0;
           }, 40),
           "the correction stage plays the update");
    std::unique_ptr<fa::EqSet> set = r.s->make_set();
    const fa::EqRateRow* row = fa::eq_row(set.get(), 44100, true);
    expect(row && row->preamp_q == fa::db_to_q(-4.0), "the built set's correction rows move to the update");
}

void export_gives_the_text_of_a_preset_only()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    fp::EqResult x = r.s->export_text("Room One");
    expect(x.answer == EqAnswer::Done && x.name == "Room One ParametricEQ.txt", "the export names the file");
    fa::EqProfile p;
    expect(fa::parse_autoeq(x.text, p, nullptr) && p.preamp == -3.0 && p.count == 1 && p.bands[0].gain == 2.0 &&
               p.bands[0].q == 1.41,
           "the text parses back to the shown curve");
    for (const char* k : {"custom", "off", "none"})
        expect(r.s->export_text(k).answer == EqAnswer::Refused, std::string("an export of ") + k + " is refused");
}

void export_name_replaces_the_card_unsafe_characters()
{
    Rig r;
    imported(r, "A\\B:C*D?E\"F<G>H|I", kRoomOne, 0);
    fp::EqResult x = r.s->export_text("A\\B:C*D?E\"F<G>H|I");
    expect(x.answer == EqAnswer::Done && x.name == "A_B_C_D_E_F_G_H_I ParametricEQ.txt",
           "each card unsafe character reads _, " + x.name);
}

void an_update_whose_dir_sync_fails_after_the_rename_reads_back_and_answers_done()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->set_preamp(kEqUser, -40, 10);
    chmod((r.dir + "/eq").c_str(), 0300);
    fp::EqResult x = r.s->update_preset(kEqUser, "Room One", 20);
    chmod((r.dir + "/eq").c_str(), 0755);
    expect(x.answer == EqAnswer::Done, "the update whose dir sync fails answers done");
    expect(r.s->key(kEqUser) == "Room One" && r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -40,
           "memory moves to the written curve");
}

void an_update_that_cannot_write_answers_failed_and_keeps_the_preset()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    std::string old = read_text(r.dir + "/eq/Room One.txt");
    r.s->set_preamp(kEqUser, -40, 10);
    mkdir((r.dir + "/eq/Room One.txt.tmp").c_str(), 0755);
    fp::EqResult x = r.s->update_preset(kEqUser, "Room One", 20);
    rmdir((r.dir + "/eq/Room One.txt.tmp").c_str());
    expect(x.answer == EqAnswer::Failed && x.name == "Room One", "the update answers failed over its name");
    expect(read_text(r.dir + "/eq/Room One.txt") == old && !old.empty(), "the old file stays whole");
    expect(r.s->key(kEqUser) == "custom" && r.s->shown(kEqUser)->preamp10 == -40, "custom stays shown");
    r.s->pick(kEqUser, "Room One", 30);
    expect(r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -30, "the listed curve is unchanged");
}

void an_older_state_file_reads_with_the_correction_stage_off()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->stop();
    fp::w::Writer o;
    o.flag(false);
    o.str("custom");
    o.i32(-40);
    o.i32(1);
    o.i32(int32_t(fa::BandType::Peak));
    o.i32(1000000);
    o.i32(20);
    o.i32(141);
    o.str("Room One");
    std::vector<uint8_t> b = fp::seal_store(o);
    expect(fd::write_atomic(r.dir + "/eqs.bin", b.data(), b.size()), "premise: the one stage file is written");
    r.open();
    expect(!r.s->on(kEqUser) && r.s->key(kEqUser) == "custom" && r.s->origin(kEqUser) == "Room One" &&
               r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -40,
           "the user stage reads from the older file");
    const fp::EqCurve* c = r.s->shown(kEqCorrection);
    expect(r.s->on(kEqCorrection) && r.s->key(kEqCorrection) == "off" && !c && r.s->origin(kEqCorrection).empty(),
           "the correction stage takes its defaults");
    r.s->pick(kEqCorrection, "custom", 10);
    c = r.s->shown(kEqCorrection);
    expect(c && c->preamp10 == 0 && c->filters.size() == 1, "its custom is fresh");
}

void a_fit_over_a_moved_correction_key_keeps_it()
{
    Rig r;
    r.fit = fitted_tilt;
    r.fits.hold();
    fp::EqResult x;
    expect(!r.s->import(7, kEqCorrection, "Tilt GraphicEQ", graphic(), 0, x), "the import owes its reply");
    expect(r.fits.reached(1), "the fit starts");
    r.s->pick(kEqCorrection, "custom", 10);
    r.fits.open();
    fp::EqReply rep;
    expect(replied(r, rep, 20) && rep.id == 7 && rep.result.answer == EqAnswer::Done, "the fit lands as Tilt");
    expect(r.s->key(kEqCorrection) == "custom" && r.s->key(kEqUser) == "off",
           "the correction key that moved during the fit stays and the user key is untouched");
    expect(r.s->presets() == Names{"Tilt"}, "the fitted preset is listed");
}

void a_rename_moves_every_slot_keyed_on_it()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->pick(kEqCorrection, "Room One", 10);
    fp::EqResult x = r.s->rename_preset("Room One", "Hall", 20);
    expect(x.answer == EqAnswer::Done && x.name == "Hall", "the rename answers done with the new name");
    expect(r.s->key(kEqUser) == "Hall" && r.s->key(kEqCorrection) == "Hall", "both keys on the preset move");
    expect(r.s->presets() == Names{"Hall"} && exists(r.dir + "/eq/Hall.txt") && !exists(r.dir + "/eq/Room One.txt"),
           "the list and the file take the new name");
    expect(r.s->shown(kEqUser) && r.s->shown(kEqUser)->preamp10 == -30 && !r.s->missing(kEqUser),
           "the curve stays shown");
}

void a_rename_moves_every_origin_on_it()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->set_preamp(kEqUser, -40, 10);
    r.s->pick(kEqCorrection, "Room One", 20);
    r.s->set_preamp(kEqCorrection, -50, 30);
    expect(r.s->key(kEqUser) == "custom" && r.s->key(kEqCorrection) == "custom" &&
               r.s->origin(kEqUser) == "Room One" && r.s->origin(kEqCorrection) == "Room One",
           "premise: both stages fork from Room One");
    expect(r.s->rename_preset("Room One", "Hall", 40).answer == EqAnswer::Done, "the rename answers done");
    expect(r.s->origin(kEqUser) == "Hall" && r.s->origin(kEqCorrection) == "Hall", "both origins move");
    expect(r.s->key(kEqUser) == "custom" && r.s->key(kEqCorrection) == "custom" &&
               r.s->shown(kEqUser)->preamp10 == -40 && r.s->shown(kEqCorrection)->preamp10 == -50,
           "both customs stay as edited");
}

void a_rename_to_a_listed_name_in_another_case_answers_taken()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    imported(r, "Other", text_at(2000), 10);
    std::string other = read_text(r.dir + "/eq/Other.txt");
    expect(r.s->rename_preset("Room One", "OTHER", 20).answer == EqAnswer::Taken,
           "a listed name in another case answers taken");
    expect(r.s->rename_preset("Room One", "Other", 30).answer == EqAnswer::Taken, "a listed name answers taken");
    expect(r.s->presets() == (Names{"Other", "Room One"}) && exists(r.dir + "/eq/Room One.txt") &&
               read_text(r.dir + "/eq/Other.txt") == other && r.moves == 0,
           "nothing moves");
}

void a_rename_to_a_file_on_disk_answers_taken()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    expect(write_text(r.dir + "/eq/Hall.txt", "not a preset\n"), "premise: a file the list does not hold");
    expect(r.s->rename_preset("Room One", "Hall", 10).answer == EqAnswer::Taken && r.moves == 0,
           "a file on disk answers taken before any move");
    expect(read_text(r.dir + "/eq/Hall.txt") == "not a preset\n" && r.s->key(kEqUser) == "Room One" &&
               r.s->presets() == Names{"Room One"},
           "the file and the preset stay");
}

void a_file_made_after_the_check_answers_taken_and_stays()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.move = [](int d, const char* from, const char* to, bool noreplace) {
        write_text(to, "made meanwhile\n");
        return fd::rename_list(d, from, to, noreplace);
    };
    expect(r.s->rename_preset("Room One", "Hall", 10).answer == EqAnswer::Taken,
           "a file made after the check answers taken");
    expect(read_text(r.dir + "/eq/Hall.txt") == "made meanwhile\n", "the made file stays");
    expect(exists(r.dir + "/eq/Room One.txt") && r.s->key(kEqUser) == "Room One" &&
               r.s->presets() == Names{"Room One"},
           "the preset keeps its name and file");
}

void a_rename_that_changes_only_case_renames()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    fp::EqResult x = r.s->rename_preset("Room One", "ROOM ONE", 10);
    expect(x.answer == EqAnswer::Done && x.name == "ROOM ONE", "a case only rename answers done");
    expect(r.s->key(kEqUser) == "ROOM ONE" && r.s->presets() == Names{"ROOM ONE"} &&
               exists(r.dir + "/eq/ROOM ONE.txt") && !exists(r.dir + "/eq/Room One.txt"),
           "the key, the list and the file take the new case");
    imported(r, "Hall", text_at(2000), 20);
    expect(write_text(r.dir + "/eq/HALL.txt", "not a preset\n"), "premise: an unlisted file in the new case");
    expect(r.s->rename_preset("Hall", "HALL", 30).answer == EqAnswer::Taken && r.moves == 1,
           "a case only rename over a file the list does not hold answers taken");
    expect(read_text(r.dir + "/eq/HALL.txt") == "not a preset\n" && exists(r.dir + "/eq/Hall.txt") &&
               r.s->key(kEqUser) == "Hall",
           "both files and the preset stay");
}

void a_rename_to_a_name_not_allowed_is_refused()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    for (const std::string& n :
         {std::string(), std::string(65, 'a'), std::string("bad \xff"), std::string(" lead"), std::string("trail "),
          std::string(".dot"), std::string("a\x01" "b"), std::string("a\x7f"), std::string("a/b"),
          std::string("Room ParametricEQ"), std::string("Room GraphicEQ"), std::string("off"), std::string("FLAT"),
          std::string("Custom")})
        expect(r.s->rename_preset("Room One", n, 10).answer == EqAnswer::Refused, "the name '" + n + "' is refused");
    expect(r.s->presets() == Names{"Room One"} && r.moves == 0, "a refused name moves nothing");
    std::string at = "Room One";
    for (const std::string& n : {std::string("Room."), std::string("A\\B"), std::string("A:B"), std::string(64, 'b')}) {
        expect(r.s->rename_preset(at, n, 20).answer == EqAnswer::Done, "the name '" + n + "' passes");
        at = n;
    }
    expect(r.s->presets() == Names{at} && r.s->key(kEqUser) == at, "the last name passed is listed and shown");
}

void a_rename_whose_move_fails_answers_failed_and_keeps_the_name()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.s->pick(kEqCorrection, "Room One", 5);
    r.move = [](int, const char*, const char*, bool) {
        errno = EIO;
        return -1;
    };
    fp::EqResult x = r.s->rename_preset("Room One", "Hall", 10);
    expect(x.answer == EqAnswer::Failed && x.name == "Room One", "a failed move answers failed over the old name");
    expect(r.s->key(kEqUser) == "Room One" && r.s->key(kEqCorrection) == "Room One" &&
               r.s->presets() == Names{"Room One"},
           "nothing in memory moves");
    expect(exists(r.dir + "/eq/Room One.txt") && !exists(r.dir + "/eq/Hall.txt"), "the file keeps its name");
}

void a_renamed_preset_takes_its_sorted_place()
{
    Rig r;
    imported(r, "Alpha", text_at(1000), 0);
    imported(r, "Beta", text_at(2000), 10);
    imported(r, "Preset 2", text_at(3000), 20);
    expect(r.s->rename_preset("Alpha", "Preset 10", 30).answer == EqAnswer::Done, "the rename answers done");
    expect(r.s->presets() == (Names{"Beta", "Preset 2", "Preset 10"}), "the renamed preset takes its digit aware place");
}

void a_rename_writes_the_state_at_once()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    expect(r.s->tick(500), "premise: the state is written with the old key");
    expect(r.s->rename_preset("Room One", "Hall", 1000).answer == EqAnswer::Done, "the rename answers done");
    expect(r.s->due() < 0, "nothing is left to the write delay");
    r.open();
    expect(r.s->key(kEqUser) == "Hall" && !r.s->missing(kEqUser) && r.s->shown(kEqUser), "a restart reads the new key");
}

void a_failed_state_write_after_a_rename_answers_done_and_sticks()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    chmod(r.dir.c_str(), 0555);
    fp::EqResult x = r.s->rename_preset("Room One", "Hall", 10);
    expect(x.answer == EqAnswer::Done && r.s->key(kEqUser) == "Hall" && exists(r.dir + "/eq/Hall.txt"),
           "a rename whose state write fails answers done, the move taken");
    expect(r.s->due() < 0 && !r.s->tick(3000), "the store sticks with no write tried again on its own");
    chmod(r.dir.c_str(), 0755);
    r.s->set_preamp(kEqUser, -40, 4000);
    expect(r.s->due() == 4500 && r.s->tick(4500), "the next change writes the state");
    r.open();
    expect(r.s->key(kEqUser) == "custom" && r.s->origin(kEqUser) == "Hall", "the late write holds the renamed origin");
}

void a_fit_on_a_renamed_key_lands_without_showing()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    r.fit = fitted_tilt;
    r.fits.hold();
    fp::EqResult x;
    expect(!r.s->import(4, kEqUser, "Tilt GraphicEQ", graphic(), 10, x), "the import owes its reply");
    expect(r.fits.reached(1), "the fit starts");
    expect(r.s->rename_preset("Room One", "Hall", 20).answer == EqAnswer::Done, "the rename during the fit answers done");
    r.fits.open();
    fp::EqReply rep;
    expect(replied(r, rep, 30) && rep.id == 4 && rep.result.answer == EqAnswer::Done, "the fit lands");
    expect(r.s->key(kEqUser) == "Hall" && r.s->presets() == (Names{"Hall", "Tilt"}), "the fit lands without showing");
}

void one_stage_applies_at_once()
{
    Rig r;
    r.scans.hold();
    uint32_t g = r.s->generation();
    imported(r, "Room One", kRoomOne, 0);
    std::unique_ptr<fa::EqSet> set = r.s->make_set();
    expect(r.s->generation() != g && set && set->active && !set->has_correction,
           "one stage plays at once with no correction rows");
    expect(r.s->levels().has_preamp && r.s->levels().preamp10 == -30, "its preamp is the stage's own");
    expect(r.scans.reached(1) && logged(r, "pair scan") == 0, "its one stage peak scan is queued");
    r.scans.open();
}

void two_stages_wait_for_their_pair_scan_and_keep_the_last_set()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    expect(peaked(r, 5), "premise: the one stage peak lands");
    uint32_t g = r.s->generation();
    r.scans.hold();
    int n = r.scans.count();
    correction_import(r, "Corr", text_at(2000), 10);
    expect(r.scans.reached(n + 1), "the pair scan runs");
    expect(r.s->generation() == g && !r.s->applied(kEqCorrection), "the last set stays");
    expect(r.s->levels().preamp10 == -30, "the last preamp stays while the pair waits");
    r.scans.open();
    expect(moved(r, g, 20), "the pair applies once its scan lands");
    const fa::EqProfile* c = r.s->applied(kEqCorrection);
    const fa::EqProfile* u = r.s->applied(kEqUser);
    expect(c && u, "both stages play");
    expect(c && u && r.s->levels().preamp10 == pair_preamp10(*c, *u), "the preamp is the pair's");
}

void a_pair_whose_bands_fit_the_last_scan_applies_at_once()
{
    Rig r;
    two_stages(r);
    int pairs = logged(r, "pair scan");
    uint32_t g = r.s->generation();
    r.s->set_preamp(kEqUser, -60, 30);
    expect(r.s->generation() != g && r.s->applied(kEqUser) && r.s->applied(kEqUser)->preamp == -6.0,
           "a preamp step of a pair applies at once");
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    expect(logged(r, "pair scan") == pairs, "with no pair scan");
}

void the_alone_set_waits_with_its_pair()
{
    Rig r;
    r.s->set_on(kEqCorrection, false, 0);
    imported(r, "Room One", kRoomOne, 10);
    correction_import(r, "Corr", text_at(2000), 20);
    expect(!corrected_set(r), "premise: the correction stage is off");
    r.scans.hold();
    r.s->set_on(kEqCorrection, true, 30);
    expect(!corrected_set(r) && !r.s->applied(kEqCorrection), "the set keeps no correction rows while the pair waits");
    r.scans.open();
    expect(landed(r, [&] { return corrected_set(r); }, 40), "the correction rows come with the pair");
    std::unique_ptr<fa::EqSet> set = r.s->make_set();
    const fa::EqRateRow* alone = fa::eq_row(set.get(), 44100, true);
    const fa::EqRateRow* both = fa::eq_row(set.get(), 44100);
    expect(alone && both && alone->count == 1 && both->count == 2, "the alone rows and the pair's land together");
}

void a_landing_pair_applies_while_a_newer_one_waits()
{
    Rig r;
    r.s->set_on(kEqCorrection, false, 0);
    imported(r, "Room One", kRoomOne, 10);
    correction_import(r, "Corr", text_at(2000), 20);
    expect(peaked(r, 25), "premise: the one stage peak lands");
    r.scans.hold();
    int n = r.scans.count();
    r.s->set_on(kEqCorrection, true, 30);
    expect(r.scans.reached(n + 1), "the first pair scan runs");
    r.s->set_filter(kEqUser, 0, fp::EqPart::Gain, 40, 40);
    r.scans.let(1);
    expect(r.scans.reached(n + 2), "the first pair scan ends and the newer one runs");
    expect(landed(r, [&] { return r.s->applied(kEqCorrection) != nullptr; }, 50), "the first pair applies");
    expect(r.s->applied(kEqUser) && r.s->applied(kEqUser)->bands[0].gain == 2.0, "with its own user curve");
    r.scans.open();
    expect(landed(r, [&] { return r.s->applied(kEqUser) && r.s->applied(kEqUser)->bands[0].gain == 4.0; }, 60),
           "the newer pair applies once its scan lands");
}

void a_pair_scan_older_than_the_applied_set_is_dropped()
{
    Rig r;
    r.s->set_on(kEqCorrection, false, 0);
    imported(r, "Room One", kRoomOne, 10);
    correction_import(r, "Corr", text_at(2000), 20);
    expect(peaked(r, 25), "premise: the one stage peak lands");
    r.scans.hold();
    int n = r.scans.count();
    r.s->set_on(kEqCorrection, true, 30);
    expect(r.scans.reached(n + 1), "the pair scan runs");
    int w = r.wakes.load();
    uint32_t g = r.s->generation();
    r.s->set_on(kEqCorrection, false, 40);
    expect(r.s->generation() != g, "one stage applies at once over the waiting pair");
    r.scans.open();
    expect(woken(r, w + 2), "the pair scan and the one stage peak scan end");
    g = r.s->generation();
    r.s->land(50);
    expect(r.s->generation() == g && !r.s->applied(kEqCorrection) && !corrected_set(r), "the older pair is dropped");
    r.s->set_on(kEqCorrection, true, 60);
    expect(r.s->generation() != g && r.s->applied(kEqCorrection),
           "its peaks stay as the cache, so the pair applies at once");
}

void queued_scans_run_before_a_queued_fit()
{
    Rig r;
    r.fit = fitted_tilt;
    r.scans.hold();
    imported(r, "Room One", kRoomOne, 0);
    expect(r.scans.reached(1), "the first scan runs");
    fp::EqResult x;
    expect(!r.s->import(5, kEqUser, "Tilt GraphicEQ", graphic(), 10, x), "a graphic eq import queues its fit");
    r.s->set_preamp(kEqUser, -60, 20);
    r.scans.let(1);
    expect(r.scans.reached(2), "the queued scan runs next");
    expect(r.fits.count() == 0, "the queued fit waits behind it");
    r.scans.open();
    fp::EqReply rep;
    expect(replied(r, rep, 30) && rep.id == 5, "the fit lands after the scans");
}

void the_alone_peak_comes_only_with_two_stages()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    expect(peaked(r, 5) && !r.s->levels().has_alone, "one stage has no alone peak");
    correction_import(r, "Corr", text_at(2000), 10);
    expect(landed(r, [&] { return r.s->levels().has_alone; }, 20), "two stages land the alone peak");
    const fa::EqProfile* c = r.s->applied(kEqCorrection);
    fa::EqProfile alone;
    if (c)
        fa::combine_eq(c, nullptr, alone);
    fa::EqPeaks p;
    fa::eq_scan_peaks(alone, false, p);
    expect(c && r.s->levels().alone_peak10 == fa::eq_tenths_up(alone.preamp + p.tp), "the alone peak is the scan's");
    r.s->set_on(kEqCorrection, false, 30);
    expect(!r.s->levels().has_alone, "one stage again drops it");
}

void levels_carry_the_merged_preamp_and_corrected()
{
    Rig r;
    expect(!r.s->levels().has_preamp && !r.s->levels().corrected, "no preamp and no correction before any set");
    imported(r, "Room One", kRoomOne, 0);
    expect(r.s->levels().has_preamp && r.s->levels().preamp10 == -30 && !r.s->levels().corrected,
           "one stage carries its own preamp");
    r.scans.hold();
    correction_import(r, "Corr", text_at(2000), 10);
    expect(r.s->levels().corrected && r.s->levels().preamp10 == -30, "corrected at once, the preamp the last set's");
    r.scans.open();
    expect(landed(r, [&] { return r.s->applied(kEqCorrection) != nullptr; }, 20), "premise: the pair applies");
    expect(r.s->levels().preamp10 == pair_preamp10(*r.s->applied(kEqCorrection), *r.s->applied(kEqUser)),
           "the preamp is the pair's once it applies");
    r.s->set_on(kEqCorrection, false, 30);
    expect(!r.s->levels().corrected, "off clears corrected");
}

void an_idle_stage_counts_as_absent()
{
    Rig r;
    imported(r, "Room One", kRoomOne, 0);
    expect(peaked(r, 5), "premise: the one stage peak lands");
    r.scans.hold();
    int n = r.scans.count();
    uint32_t g = r.s->generation();
    r.s->pick(kEqCorrection, "custom", 10);
    expect(r.s->generation() != g && !corrected_set(r), "an idle correction plays as no stage, at once");
    expect(r.scans.reached(n + 1) && logged(r, "pair scan") == 0, "with a one stage scan");
    r.scans.open();
}

void the_first_pair_scans_at_load()
{
    Rig r;
    two_stages(r);
    r.s->stop();
    r.open();
    expect(r.s->applied(kEqCorrection) && r.s->applied(kEqUser), "a restored pair plays from its first set");
    expect(r.s->levels().has_peak && r.s->levels().has_preamp, "its peak and preamp are known at once");
}

void the_made_set_holds_the_correction_rows_of_the_applied_pair()
{
    Rig r;
    two_stages(r);
    std::unique_ptr<fa::EqSet> set = r.s->make_set();
    const fa::EqRateRow* alone = fa::eq_row(set.get(), 44100, true);
    const fa::EqRateRow* both = fa::eq_row(set.get(), 44100);
    expect(set && set->has_correction && alone && both, "the made set holds the pair's rows and the correction's");
    expect(alone && both && alone->count == 1 && both->count == 2 && alone->preamp_q == fa::db_to_q(-1.0),
           "the correction rows are the correction stage's alone");
    r.s->set_on(kEqUser, false, 30);
    expect(!corrected_set(r), "one stage makes a set with no correction rows");
}

void the_peak_scan_of_a_ten_band_curve_is_timed()
{
    fa::EqProfile user;
    user.preamp = -6;
    user.count = fa::kEqStageBands;
    for (int i = 0; i < fa::kEqStageBands; i++) {
        fa::BandType t = i == 0 ? fa::BandType::LowShelf : i == 9 ? fa::BandType::HighShelf : fa::BandType::Peak;
        user.bands[i] = {t, 32.0 * std::pow(2.0, i), i % 2 ? -3.0 : 4.0, 1.41};
    }
    fa::EqProfile both;
    fa::combine_eq(nullptr, &user, both);
    constexpr int kRuns = 5;
    fa::EqPeaks p;
    auto t0 = std::chrono::steady_clock::now();
    for (int i = 0; i < kRuns; i++)
        fa::eq_scan_peaks(both, false, p);
    double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count() / kRuns;
    printf("eqstate: peak scan of %d bands %.2f ms\n", fa::kEqStageBands, ms);
}

}

int main()
{
    an_import_whose_worker_cannot_start_leaves_no_fit();
    an_import_adds_a_preset_and_shows_it();
    an_import_of_a_known_name_and_curve_reuses_its_preset();
    a_refused_import_adds_nothing();
    off_keeps_the_key_and_plays_no_set();
    the_bands_list_while_eq_is_off();
    an_edit_of_a_preset_forks_custom_from_its_curve();
    an_edit_of_a_preset_keeps_an_unsaved_custom_as_the_next_preset();
    save_takes_the_first_free_preset_number_and_shows_it();
    reset_custom_leaves_one_fresh_band();
    deleting_the_shown_preset_turns_the_key_off();
    a_full_store_refuses_an_import_and_a_save();
    presets_list_digit_aware();
    an_unchanged_value_answers_done_and_marks_nothing();
    an_import_name_drops_txt_and_parametriceq_and_takes_a_free_number();
    an_import_name_over_64_bytes_cuts_on_a_utf8_boundary();
    an_import_name_off_or_custom_takes_a_number_and_a_slash_is_refused();
    a_name_taken_on_disk_takes_the_next_number();
    a_second_import_during_a_fit_answers_fitting();
    a_parametric_import_shows_at_once_over_a_pick();
    a_graphiceq_import_keeps_a_key_that_moved_during_the_fit();
    a_fit_that_ends_on_its_boost_answers_import_failed();
    a_stop_during_a_fit_answers_the_owed_import_failed();
    an_import_at_q_0_707_applies_the_q_it_shows();
    an_edit_of_a_preset_with_a_full_store_and_an_unsaved_custom_is_refused();
    a_key_whose_file_is_gone_reads_missing_and_plays_nothing();
    the_store_reads_back_after_a_restart();
    a_kept_curve_that_cannot_write_undoes_the_fork();
    a_save_that_cannot_write_answers_failed_and_keeps_custom();
    a_delete_that_cannot_remove_answers_failed_and_keeps_the_preset();
    an_import_that_cannot_write_adds_nothing();
    the_state_writes_once_per_burst_after_the_write_delay();
    a_failed_due_write_logs_and_keeps_the_state_dirty_with_no_past_due();
    the_stop_writes_a_dirty_state_and_fails_an_owed_import();
    a_dop_format_zeroes_the_cap();
    the_peak_arrives_after_its_scan_lands();
    an_import_after_a_scan_wakes_the_idle_worker();
    a_scan_of_an_older_generation_is_dropped();
    a_scan_in_progress_keeps_the_last_peak();
    a_scan_waits_behind_a_running_fit();
    the_cap_word_decodes_to_level_rate_and_dsd();
    a_saved_off_band_reads_back_the_same_and_is_not_kept_again();
    an_import_over_the_file_cap_is_refused_before_any_parse();
    a_pick_of_an_unknown_key_is_refused();
    a_reset_of_an_unchanged_custom_answers_done_and_marks_nothing();
    a_delete_whose_file_is_gone_counts_as_removed();
    a_graphiceq_import_into_a_full_store_answers_no_space();
    a_fit_that_lands_into_a_store_filled_during_it_answers_no_space();
    a_save_whose_dir_sync_fails_answers_failed_and_leaves_no_file();
    the_correction_stage_starts_off_over_the_same_presets();
    an_import_through_the_correction_stage_moves_only_its_key();
    each_stage_keeps_its_own_custom_and_origin();
    deleting_a_preset_turns_off_every_stage_on_it();
    an_edit_of_a_preset_sets_its_origin_and_update_writes_it_back();
    update_with_no_origin_or_another_name_is_refused();
    update_reaches_the_other_stage_on_that_preset();
    export_gives_the_text_of_a_preset_only();
    export_name_replaces_the_card_unsafe_characters();
    an_update_whose_dir_sync_fails_after_the_rename_reads_back_and_answers_done();
    an_update_that_cannot_write_answers_failed_and_keeps_the_preset();
    an_older_state_file_reads_with_the_correction_stage_off();
    a_fit_over_a_moved_correction_key_keeps_it();
    a_rename_moves_every_slot_keyed_on_it();
    a_rename_moves_every_origin_on_it();
    a_rename_to_a_listed_name_in_another_case_answers_taken();
    a_rename_to_a_file_on_disk_answers_taken();
    a_file_made_after_the_check_answers_taken_and_stays();
    a_rename_that_changes_only_case_renames();
    a_rename_to_a_name_not_allowed_is_refused();
    a_rename_whose_move_fails_answers_failed_and_keeps_the_name();
    a_renamed_preset_takes_its_sorted_place();
    a_rename_writes_the_state_at_once();
    a_failed_state_write_after_a_rename_answers_done_and_sticks();
    a_fit_on_a_renamed_key_lands_without_showing();
    one_stage_applies_at_once();
    two_stages_wait_for_their_pair_scan_and_keep_the_last_set();
    a_pair_whose_bands_fit_the_last_scan_applies_at_once();
    the_alone_set_waits_with_its_pair();
    a_landing_pair_applies_while_a_newer_one_waits();
    a_pair_scan_older_than_the_applied_set_is_dropped();
    queued_scans_run_before_a_queued_fit();
    the_alone_peak_comes_only_with_two_stages();
    levels_carry_the_merged_preamp_and_corrected();
    an_idle_stage_counts_as_absent();
    the_first_pair_scans_at_load();
    the_made_set_holds_the_correction_rows_of_the_applied_pair();
    the_peak_scan_of_a_ten_band_curve_is_timed();
    printf(failed ? "eqstate: FAILED\n" : "eqstate: ok\n");
    return failed;
}
