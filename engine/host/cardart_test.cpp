#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <map>
#include <memory>
#include <set>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#include "../funeos/player/lib/util.h"
#include "cardart.h"
#include "shelf.h"

namespace w = fp::w;
using fp::CardTier;

namespace {

int failed = 0;

void expect(bool ok, const std::string& what)
{
    if (!ok) {
        printf("cardart: FAIL %s\n", what.c_str());
        failed = 1;
    }
}

constexpr char kName[] = "Utada Hikaru";
constexpr char kOther[] = "Hikki";

class Roots : public fp::RootTable {
public:
    std::vector<w::Root> rs;
    std::vector<w::Root> list(bool = false) const override { return rs; }
    fp::RootAdd add(const std::string&, std::string&) override { return fp::RootAdd::Rejected; }
    bool remove(const std::string&) override { return false; }
};

class Counted : public fd::TreeFs {
public:
    explicit Counted(const fd::TreeFs& inner) : inner_(inner) {}
    fd::TreeRes root(const std::string& path) const override { return inner_.root(path); }
    fd::TreeRes list(const std::string& dir, std::vector<fd::TreeEnt>& out) const override
    {
        lists[dir]++;
        if (fail.erase(dir)) {
            out.clear();
            return {fd::TreeErr::Fail, EIO};
        }
        return inner_.list(dir, out);
    }
    fd::TreeRes open(const std::string& path, int& fd) const override
    {
        opens.push_back(path);
        return inner_.open(path, fd);
    }
    fd::TreeRes read(const std::string& path, std::vector<uint8_t>& out, size_t cap) const override
    {
        reads[path]++;
        return inner_.read(path, out, cap);
    }

    mutable std::map<std::string, int> lists, reads;
    mutable std::vector<std::string> opens;
    mutable std::set<std::string> fail;

private:
    const fd::TreeFs& inner_;
};

struct Info {
    std::string magic = "FDART3";
    uint32_t crc = 0, size = 0;
    std::string name, mbid, source, credit;
    uint16_t fx = fp::kCardNoFocus, fy = fp::kCardNoFocus;
    uint32_t art_crc = 0, art_size = 0;
    bool aside = false;
};

std::vector<uint8_t> info_bytes(const Info& e)
{
    std::vector<uint8_t> b(e.magic.begin(), e.magic.end());
    auto put16 = [&](size_t n) {
        b.push_back(uint8_t(n & 0xFF));
        b.push_back(uint8_t(n >> 8 & 0xFF));
    };
    auto put32 = [&](uint32_t v) {
        for (int i = 0; i < 4; i++)
            b.push_back(uint8_t(v >> (8 * i)));
    };
    auto str = [&](const std::string& s) {
        put16(s.size());
        b.insert(b.end(), s.begin(), s.end());
    };
    put32(e.crc);
    put32(e.size);
    str(e.name);
    str(e.mbid);
    if (e.magic == "FDART2")
        return b;
    b.push_back(0);
    str(e.source);
    str(e.credit);
    if (e.magic == "FDSRC1") {
        put16(e.fx);
        put16(e.fy);
        b.push_back(1);
        put32(e.art_crc);
        put32(e.art_size);
        b.push_back(e.aside ? 1 : 0);
    }
    return b;
}

std::vector<uint8_t> jpg(size_t n, uint8_t seed)
{
    std::vector<uint8_t> b(n, seed);
    if (n >= 2) {
        b[0] = 0xFF;
        b[1] = 0xD8;
    }
    return b;
}

Info source_info(uint32_t size)
{
    Info i;
    i.magic = "FDSRC1";
    i.crc = 0x5EC5;
    i.size = size;
    i.name = kName;
    i.source = "commons";
    i.credit = "Jane Doe";
    i.fx = 420;
    i.fy = 310;
    return i;
}

Info artist_info(uint32_t size)
{
    Info i;
    i.crc = 0xA471;
    i.size = size;
    i.name = kName;
    i.source = "deezer";
    i.credit = "";
    return i;
}

using Files = std::map<std::string, std::string>;

Files files_of(const std::string& dir)
{
    Files out;
    std::error_code ec;
    for (auto it = std::filesystem::recursive_directory_iterator(dir, ec);
         !ec && it != std::filesystem::recursive_directory_iterator(); it.increment(ec)) {
        std::string& v = out[it->path().string()];
        if (it->is_directory())
            continue;
        std::ifstream f(it->path(), std::ios::binary);
        v.assign(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
    }
    return out;
}

struct Rig {
    std::string base, tree;
    Roots roots;
    std::unique_ptr<fp::RootFs> posix;
    std::unique_ptr<Counted> fs;
    std::unique_ptr<fp::CardArt> art;
    std::vector<fp::CardStore> stores;

    Rig()
    {
        const char* tmp = getenv("TMPDIR");
        std::string t = std::string(tmp && *tmp ? tmp : "/tmp") + "/cardart.XXXXXX";
        std::vector<char> name(t.begin(), t.end());
        name.push_back(0);
        if (!mkdtemp(name.data()))
            return;
        base = name.data();
        tree = base + "/tree";
        for (const std::string& d : {tree, tree + "/r1", tree + "/r2"})
            mkdir(d.c_str(), 0755);
        roots.rs = {w::Root{1, "content://tree/one", true}, w::Root{2, "content://tree/two", true}};
        posix = std::make_unique<fp::RootFs>(tree, roots);
        fs = std::make_unique<Counted>(*posix);
        art = std::make_unique<fp::CardArt>(tree, *fs);
    }
    ~Rig()
    {
        art.reset();
        if (!base.empty())
            std::filesystem::remove_all(base);
    }
    std::string store(uint32_t r) const { return tree + "/r" + std::to_string(r) + "/" + fp::kCardStore; }
    std::string bucket(uint32_t r, CardTier t, const std::string& name) const
    {
        return store(r) + "/" + fp::card_tier(t) + "/" + fp::card_bucket(fp::card_key(name));
    }
    std::string path(uint32_t r, CardTier t, const std::string& name, const char* ext) const
    {
        return bucket(r, t, name) + "/" + fp::card_hex(fp::card_key(name)) + ext;
    }
    void write(const std::string& p, const std::vector<uint8_t>& b)
    {
        fd::mkdirs(fd::dir_of(p));
        expect(fd::write_atomic(p, b.data(), b.size()), "write " + p);
    }
    void put(uint32_t r, CardTier t, const std::string& name, const std::vector<uint8_t>& b)
    {
        write(path(r, t, name, ".jpg"), b);
    }
    void inf(uint32_t r, CardTier t, const std::string& name, const std::vector<uint8_t>& b)
    {
        write(path(r, t, name, ".inf"), b);
    }
    fp::CardFound find(const std::string& name)
    {
        stores.clear();
        return art->find(roots.rs, fp::card_key(name), stores);
    }
};

void a_source_alone_shows_with_its_focus()
{
    Rig r;
    r.put(1, CardTier::Source, kName, jpg(700, 1));
    r.inf(1, CardTier::Source, kName, info_bytes(source_info(700)));
    fp::CardFound f = r.find(kName);
    expect(f.on && f.entry.tier == CardTier::Source && f.entry.root == 1 && f.entry.key == fp::card_key(kName),
           "a source alone is shown");
    expect(f.entry.fx == 420 && f.entry.fy == 310, "the source keeps its focus, " + std::to_string(f.entry.fx) + " " +
                                                       std::to_string(f.entry.fy));
    expect(f.entry.crc == 0x5EC5 && f.entry.size == 700 && f.entry.name == kName && f.entry.source == "commons" &&
               f.entry.credit == "Jane Doe" && f.skipped.empty(),
           "the source entry carries its sidecar's crc, size, name, source and credit");
}

void an_artist_alone_shows_with_no_focus()
{
    Rig r;
    r.put(1, CardTier::Artist, kName, jpg(500, 2));
    r.inf(1, CardTier::Artist, kName, info_bytes(artist_info(500)));
    fp::CardFound f = r.find(kName);
    expect(f.on && f.entry.tier == CardTier::Artist && f.entry.crc == 0xA471 && f.entry.name == kName &&
               f.entry.source == "deezer",
           "an artist jpg alone is shown with its sidecar");
    expect(f.entry.fx == fp::kCardNoFocus && f.entry.fy == fp::kCardNoFocus, "an artist entry has no focus");
}

void both_tiers(Rig& r, const Info& src)
{
    r.put(1, CardTier::Artist, kName, jpg(500, 2));
    r.inf(1, CardTier::Artist, kName, info_bytes(artist_info(500)));
    r.put(1, CardTier::Source, kName, jpg(700, 1));
    r.inf(1, CardTier::Source, kName, info_bytes(src));
}

void a_matching_source_shows_over_its_artist()
{
    Rig r;
    Info s = source_info(700);
    s.art_crc = 0xA471;
    s.art_size = 500;
    both_tiers(r, s);
    fp::CardFound f = r.find(kName);
    expect(f.on && f.entry.tier == CardTier::Source && f.skipped.empty(),
           "a source whose art crc and size are the artist entry's is shown");
}

void a_demoted_source_shows_the_artist()
{
    Rig r;
    Info s = source_info(700);
    s.art_crc = 0xB0B0;
    s.art_size = 500;
    both_tiers(r, s);
    fp::CardFound f = r.find(kName);
    expect(f.on && f.entry.tier == CardTier::Artist && f.skipped == "demoted",
           "a source whose art crc is not the artist entry's is demoted, skipped " + f.skipped);
}

void an_aside_source_shows_the_artist()
{
    Rig r;
    Info s = source_info(700);
    s.art_crc = 0xA471;
    s.art_size = 500;
    s.aside = true;
    both_tiers(r, s);
    fp::CardFound f = r.find(kName);
    expect(f.on && f.entry.tier == CardTier::Artist && f.skipped == "aside",
           "a source set aside shows the artist, skipped " + f.skipped);
}

void a_source_with_no_sidecar_is_skipped()
{
    Rig r;
    r.put(1, CardTier::Source, kName, jpg(700, 1));
    fp::CardFound f = r.find(kName);
    expect(!f.on && f.skipped == "no sidecar", "a source jpg alone is no entry, skipped " + f.skipped);
    r.put(1, CardTier::Artist, kName, jpg(500, 2));
    r.art->drop(1);
    f = r.find(kName);
    expect(f.on && f.entry.tier == CardTier::Artist && f.skipped == "no sidecar",
           "beside an artist jpg the artist is shown, skipped " + f.skipped);
}

void bad_source_sidecars_are_skipped()
{
    std::vector<uint8_t> whole = info_bytes(source_info(700));
    Info art = source_info(700);
    art.magic = "FDART3";
    std::vector<uint8_t> plus = whole;
    plus.push_back(0);
    std::vector<uint8_t> cut(whole.begin(), whole.end() - 3);
    std::vector<std::pair<const char*, std::vector<uint8_t>>> forms = {
        {"ten bytes", std::vector<uint8_t>(10, 'F')},
        {"FDART3 magic", info_bytes(art)},
        {"FDSRC1 truncated", cut},
        {"FDSRC1 plus one byte", plus},
    };
    for (const auto& form : forms) {
        Rig r;
        r.put(1, CardTier::Source, kName, jpg(700, 1));
        r.inf(1, CardTier::Source, kName, form.second);
        fp::CardFound f = r.find(kName);
        expect(!f.on && f.skipped == "bad sidecar",
               std::string("a source sidecar of ") + form.first + " is bad, skipped " + f.skipped);
    }
}

void an_artist_sidecar_missing_or_garbage_keeps_the_entry()
{
    Rig r;
    r.put(1, CardTier::Artist, kName, jpg(500, 2));
    fp::CardFound f = r.find(kName);
    expect(f.on && f.entry.tier == CardTier::Artist && f.entry.crc == 0 && f.entry.name.empty(),
           "an artist jpg with no sidecar is an entry with crc 0");
    r.inf(1, CardTier::Artist, kName, std::vector<uint8_t>(40, 'x'));
    r.art->drop(1);
    f = r.find(kName);
    expect(f.on && f.entry.crc == 0 && f.entry.name.empty(), "an artist jpg with a garbage sidecar has crc 0");
}

void fdart2_parses_in_artist_only()
{
    Rig r;
    Info a = artist_info(500);
    a.magic = "FDART2";
    r.put(1, CardTier::Artist, kName, jpg(500, 2));
    r.inf(1, CardTier::Artist, kName, info_bytes(a));
    fp::CardFound f = r.find(kName);
    expect(f.on && f.entry.crc == 0xA471 && f.entry.name == kName && f.entry.source.empty(),
           "an FDART2 artist sidecar parses its name and crc");
    Rig s;
    s.put(1, CardTier::Source, kName, jpg(700, 1));
    s.inf(1, CardTier::Source, kName, info_bytes(a));
    f = s.find(kName);
    expect(!f.on && f.skipped == "bad sidecar", "an FDART2 sidecar in source/ is bad, skipped " + f.skipped);
}

void a_size_mismatch_keeps_the_entry_with_crc_0()
{
    Rig r;
    r.put(1, CardTier::Artist, kName, jpg(500, 2));
    r.inf(1, CardTier::Artist, kName, info_bytes(artist_info(499)));
    fp::CardFound f = r.find(kName);
    expect(f.on && f.entry.crc == 0 && f.entry.name == kName, "a sidecar size other than the jpg's gives crc 0");
}

void the_key_folds_case_and_trims()
{
    expect(fp::card_key("  Utada Hikaru ") == fp::card_key("utada hikaru"), "one key for case and spaces");
    uint64_t k = fp::card_key("utada hikaru");
    std::string hex = fp::card_hex(k);
    expect(hex.size() == 16 && hex.find_first_not_of("0123456789abcdef") == std::string::npos,
           "the key file name is 16 lowercase hex digits");
    expect(fp::card_bucket(k) == hex.substr(14), "the bucket is the key's low byte");
    expect(fp::card_file(CardTier::Source, k) == "source/" + hex.substr(14) + "/" + hex + ".jpg",
           "the store file of a key");
    Rig r;
    r.put(1, CardTier::Artist, "utada hikaru", jpg(500, 2));
    expect(r.find("  Utada Hikaru ").on, "the trimmed upper case name finds the entry");
}

void a_big_sidecar_is_skipped()
{
    Rig r;
    std::vector<uint8_t> big = info_bytes(source_info(700));
    big.resize(fp::kCardInfoCap + 1, 0);
    r.put(1, CardTier::Source, kName, jpg(700, 1));
    r.inf(1, CardTier::Source, kName, big);
    fp::CardFound f = r.find(kName);
    expect(!f.on && f.skipped == "big sidecar", "a 4097 byte sidecar is big, skipped " + f.skipped);
}

bool stores_are(const std::vector<fp::CardStore>& s, const std::vector<std::pair<uint32_t, std::string>>& want)
{
    if (s.size() != want.size())
        return false;
    for (size_t i = 0; i < s.size(); i++)
        if (s[i].root != want[i].first || s[i].word != want[i].second)
            return false;
    return true;
}

bool first_is(const std::vector<fp::CardStore>& s, uint32_t root, const std::string& word)
{
    return !s.empty() && s[0].root == root && s[0].word == word;
}

bool told(const std::vector<fp::CardStore>& s, uint32_t root, const std::string& word)
{
    for (const fp::CardStore& c : s)
        if (c.root == root && c.word == word)
            return true;
    return false;
}

void the_first_root_holding_the_key_answers()
{
    Rig r;
    r.put(2, CardTier::Artist, kName, jpg(500, 2));
    fp::CardFound f = r.find(kName);
    expect(f.on && f.entry.root == 2, "a store under r2 only answers from r2");
    expect(stores_are(r.stores, {{1, "none"}, {2, "found"}}), "the store states: r1 none, r2 found");
    r.find(kName);
    expect(r.stores.empty(), "a store state is told once");
    r.roots.rs[1].available = false;
    expect(!r.find(kName).on, "an unavailable root answers nothing");
}

void the_reader_writes_nothing()
{
    Rig r;
    r.put(1, CardTier::Artist, kName, jpg(500, 2));
    r.inf(1, CardTier::Artist, kOther, info_bytes(artist_info(10)));
    r.write(r.path(1, CardTier::Artist, kName, ".tmp"), jpg(30, 3));
    r.put(1, CardTier::Source, kOther, jpg(700, 1));
    Files before = files_of(r.store(1));
    expect(before.size() > 4, "premise: the store holds files");
    r.find(kName);
    r.find(kOther);
    int f = -1;
    r.art->open(r.roots.rs, 1, fp::card_file(CardTier::Artist, fp::card_key(kName)), f);
    if (f >= 0)
        ::close(f);
    r.art->set_failed(1, fp::card_key(kName), 0);
    r.art->drop(1);
    r.find(kName);
    r.find(kOther);
    expect(files_of(r.store(1)) == before, "the store's names and bytes are the same after every read");
}

void only_a_store_jpg_opens()
{
    Rig r;
    r.put(1, CardTier::Artist, kName, jpg(500, 2));
    r.inf(1, CardTier::Artist, kName, info_bytes(artist_info(500)));
    mkdir((r.tree + "/r1/Music").c_str(), 0755);
    r.write(r.tree + "/r1/Music/a.mp3", jpg(40, 4));
    uint64_t k = fp::card_key(kName);
    std::string hex = fp::card_hex(k);
    std::string jpg_file = fp::card_file(CardTier::Artist, k);
    int f = -1;
    fd::TreeRes res = r.art->open(r.roots.rs, 1, jpg_file, f);
    expect(res.cls == fd::TreeErr::Ok && f >= 0, "the store jpg opens");
    if (f >= 0)
        ::close(f);
    size_t opened = r.fs->opens.size();
    std::string kk = fp::card_bucket(k);
    for (const std::string& bad :
         {"artist/" + kk + "/" + hex + ".inf", "artist/" + kk + "/../../../../Music/a.mp3",
          std::string("../../Music/a.mp3"), "artist/" + fp::card_bucket(k ^ 1) + "/" + hex + ".jpg",
          "push/" + kk + "/" + hex + ".jpg", "artist/" + kk + "/" + hex + ".jpg/"}) {
        f = -1;
        res = r.art->open(r.roots.rs, 1, bad, f);
        expect(res.cls != fd::TreeErr::Ok && f < 0, "refused: " + bad);
        if (f >= 0)
            ::close(f);
    }
    r.roots.rs[0].available = false;
    f = -1;
    res = r.art->open(r.roots.rs, 1, jpg_file, f);
    expect(res.cls != fd::TreeErr::Ok && f < 0, "an unavailable root opens nothing");
    if (f >= 0)
        ::close(f);
    expect(r.fs->opens.size() == opened, "a refused name never reaches the tree");
}

void a_failed_source_shows_the_artist_until_the_drop()
{
    Rig r;
    Info s = source_info(700);
    s.art_crc = 0xA471;
    s.art_size = 500;
    both_tiers(r, s);
    fp::CardFound f = r.find(kName);
    expect(f.on && f.entry.tier == CardTier::Source, "premise: the source shows");
    r.art->set_failed(1, f.entry.key, f.entry.crc);
    f = r.find(kName);
    expect(f.on && f.entry.tier == CardTier::Artist && f.skipped == "failed",
           "a marked source shows the artist, skipped " + f.skipped);
    r.art->drop(1);
    f = r.find(kName);
    expect(f.on && f.entry.tier == CardTier::Source, "after the root's drop the source shows again");
}

void an_entry_is_read_once_until_the_drop()
{
    Rig r;
    r.put(1, CardTier::Artist, kName, jpg(500, 2));
    r.inf(1, CardTier::Artist, kName, info_bytes(artist_info(500)));
    std::string bucket = r.bucket(1, CardTier::Artist, kName);
    std::string inf = r.path(1, CardTier::Artist, kName, ".inf");
    r.find(kName);
    r.find(kName);
    expect(r.fs->lists[bucket] == 1 && r.fs->reads[inf] == 1 && r.fs->lists[r.store(1)] == 1,
           "two queries of one key list its bucket and read its sidecar once, " + std::to_string(r.fs->lists[bucket]) +
               " lists " + std::to_string(r.fs->reads[inf]) + " reads");
    r.art->drop(1);
    expect(r.find(kName).on && r.fs->lists[bucket] == 2 && r.fs->reads[inf] == 2 && r.fs->lists[r.store(1)] == 2,
           "after the drop the store and the entry are read again");
    r.art->drop(1);
    r.fs->fail.insert(bucket);
    fp::CardFound f = r.find(kName);
    std::string word = std::string(fp::card_tier(CardTier::Artist)) + "/" + fp::card_bucket(fp::card_key(kName)) + ": ";
    expect(!f.on && told(r.stores, 1, word + strerror(EIO)), "a failed listing answers nothing and is told");
    f = r.find(kName);
    expect(f.on && r.fs->lists[bucket] == 4, "after a failed listing the next query reads again and finds the entry");
    r.art->drop(1);
    r.fs->fail.insert(r.store(1));
    f = r.find(kName);
    expect(!f.on && first_is(r.stores, 1, strerror(EIO)),
           "a failed store listing answers nothing and tells its error");
    f = r.find(kName);
    expect(f.on && first_is(r.stores, 1, "found"),
           "after a failed store listing the next query lists it again and finds the store");
}

struct Indexed {
    std::string name, source, credit;
    uint32_t crc = 0, size = 0, art_crc = 0, art_size = 0;
    bool aside = false;
};

std::vector<uint8_t> index_bytes(std::vector<Indexed> es, bool src, bool rising = true)
{
    if (rising)
        std::sort(es.begin(), es.end(),
                  [](const Indexed& a, const Indexed& b) { return fp::card_key(a.name) < fp::card_key(b.name); });
    const char* magic = src ? "FDSIX1" : "FDAIX1";
    std::vector<uint8_t> b(magic, magic + 6);
    auto le = [&](uint64_t v, int n) {
        for (int i = 0; i < n; i++)
            b.push_back(uint8_t(v >> (8 * i)));
    };
    auto str = [&](const std::string& s) {
        le(s.size(), 2);
        b.insert(b.end(), s.begin(), s.end());
    };
    le(es.size(), 4);
    for (const Indexed& e : es) {
        le(fp::card_key(e.name), 8);
        le(e.size, 4);
        le(1700000000, 8);
        le(e.crc, 4);
        b.push_back(0);
        str(e.name);
        str("");
        str(e.source);
        str(e.credit);
        if (src) {
            le(fp::kCardNoFocus, 2);
            le(fp::kCardNoFocus, 2);
            le(e.art_crc, 4);
            le(e.art_size, 4);
            b.push_back(e.aside ? 1 : 0);
        }
    }
    le(fd::crc32(b.data(), b.size()), 4);
    return b;
}

std::string rows_of(const std::vector<fp::CardCredit>& rows)
{
    std::vector<std::string> v;
    for (const fp::CardCredit& c : rows)
        v.push_back(c.name + " " + c.source + " " + c.credit);
    std::sort(v.begin(), v.end());
    std::string out;
    for (const std::string& l : v)
        out += (out.empty() ? "" : "|") + l;
    return out;
}

void credits_come_from_each_stores_indexes_by_the_tier_rule()
{
    Rig r;
    std::vector<Indexed> artists = {
        {"A", "deezer", "Artist A", 1, 10}, {"B", "deezer", "Artist B", 2, 20}, {"C", "deezer", "", 3, 30}};
    std::vector<Indexed> sources = {{"A", "commons", "Source A", 4, 40, 1, 10},
                                    {"B", "commons", "Source B", 5, 50, 9, 20},
                                    {"D", "commons", "Source D", 6, 60, 0, 0, true},
                                    {"E", "commons", "Source E", 7, 70}};
    std::string ai = r.store(1) + "/artist/index.bin", si = r.store(1) + "/source/index.bin";
    r.write(ai, index_bytes(artists, false));
    r.write(si, index_bytes(sources, true));
    r.write(r.store(2) + "/artist/index.bin",
            index_bytes({{"A", "commons", "Other A", 1, 10}, {"F", "commons", "Artist F", 8, 80}}, false));
    std::vector<fp::CardStore> stores;
    expect(rows_of(r.art->credits(r.roots.rs, stores)) ==
               "A commons Source A|B deezer Artist B|E commons Source E|F commons Artist F",
           "the shown tier per key, the first root first, rows with a credit");
    std::vector<uint8_t> bad = index_bytes(sources, true);
    bad.back() ^= 1;
    r.write(si, bad);
    stores.clear();
    expect(rows_of(r.art->credits(r.roots.rs, stores)) == "A deezer Artist A|B deezer Artist B|F commons Artist F" &&
               told(stores, 1, "source index: bad"),
           "a bad trailer gives no rows");
    std::vector<uint8_t> many{'F', 'D', 'S', 'I', 'X', '1', 0x01, 0x00, 0x01, 0x00};
    uint32_t sum = fd::crc32(many.data(), many.size());
    for (int i = 0; i < 4; i++)
        many.push_back(uint8_t(sum >> (8 * i)));
    r.write(si, many);
    stores.clear();
    expect(rows_of(r.art->credits(r.roots.rs, stores)).find("Source") == std::string::npos &&
               told(stores, 1, "source index: bad"),
           "a count over 65536 gives no rows");
    std::sort(sources.begin(), sources.end(),
              [](const Indexed& a, const Indexed& b) { return fp::card_key(a.name) > fp::card_key(b.name); });
    r.write(si, index_bytes(sources, true, false));
    stores.clear();
    expect(rows_of(r.art->credits(r.roots.rs, stores)).find("Source") == std::string::npos &&
               told(stores, 1, "source index: bad"),
           "keys not rising give no rows");
    unlink(ai.c_str());
    stores.clear();
    expect(rows_of(r.art->credits(r.roots.rs, stores)) == "A commons Other A|F commons Artist F" &&
               told(stores, 1, "artist index: none"),
           "a missing index gives no rows for its store and the next store answers");
}

}

int main()
{
    a_source_alone_shows_with_its_focus();
    an_artist_alone_shows_with_no_focus();
    a_matching_source_shows_over_its_artist();
    a_demoted_source_shows_the_artist();
    an_aside_source_shows_the_artist();
    a_source_with_no_sidecar_is_skipped();
    bad_source_sidecars_are_skipped();
    an_artist_sidecar_missing_or_garbage_keeps_the_entry();
    fdart2_parses_in_artist_only();
    a_size_mismatch_keeps_the_entry_with_crc_0();
    the_key_folds_case_and_trims();
    a_big_sidecar_is_skipped();
    the_first_root_holding_the_key_answers();
    the_reader_writes_nothing();
    only_a_store_jpg_opens();
    a_failed_source_shows_the_artist_until_the_drop();
    an_entry_is_read_once_until_the_drop();
    credits_come_from_each_stores_indexes_by_the_tier_rule();
    printf(failed ? "cardart: FAILED\n" : "cardart: ok\n");
    return failed;
}
