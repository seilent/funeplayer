#include "cardart.h"

#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <set>

#include "../funeos/player/lib/section.h"
#include "../funeos/player/lib/util.h"

namespace fp {

namespace {

constexpr char kInfoMagic[6] = {'F', 'D', 'A', 'R', 'T', '3'};
constexpr char kInfoMagic2[6] = {'F', 'D', 'A', 'R', 'T', '2'};
constexpr char kSrcMagic[6] = {'F', 'D', 'S', 'R', 'C', '1'};
constexpr char kIndexMagic[6] = {'F', 'D', 'A', 'I', 'X', '1'};
constexpr char kSrcIndexMagic[6] = {'F', 'D', 'S', 'I', 'X', '1'};
constexpr char kIndexFile[] = "index.bin";
constexpr size_t kHexLen = 16;

bool tier_of(const std::string& word, CardTier& t)
{
    if (word == card_tier(CardTier::Artist))
        t = CardTier::Artist;
    else if (word == card_tier(CardTier::Source))
        t = CardTier::Source;
    else
        return false;
    return true;
}

bool hex_key(const std::string& hex, uint64_t& key)
{
    if (hex.size() != kHexLen || hex.find_first_not_of("0123456789abcdef") != std::string::npos)
        return false;
    key = strtoull(hex.c_str(), nullptr, 16);
    return true;
}

bool number(const std::string& s, uint64_t max, uint64_t& v)
{
    if (s.empty() || s.size() > 19 || s.find_first_not_of("0123456789") != std::string::npos)
        return false;
    v = strtoull(s.c_str(), nullptr, 10);
    return v <= max;
}

bool card_parse(const std::string& file, CardTier& t, uint64_t& key)
{
    size_t a = file.find('/');
    if (a == std::string::npos)
        return false;
    if (!tier_of(file.substr(0, a), t) || file.size() != a + 4 + kHexLen + 4 ||
        !hex_key(file.substr(a + 4, kHexLen), key))
        return false;
    return file == card_file(t, key);
}

}

bool card_id(const std::string& id, CardId& out)
{
    out = CardId{};
    std::vector<std::string> t;
    for (size_t a = 0; a <= id.size();) {
        size_t b = std::min(id.find(' ', a), id.size());
        t.push_back(id.substr(a, b - a));
        a = b + 1;
    }
    uint64_t root = 0, size = 0, mtime = 0, fx = 0, fy = 0;
    if (t.size() != 8 || t[0] != "card" || t[1].size() < 2 || t[1][0] != 'r' ||
        !number(t[1].substr(1), UINT32_MAX, root) || !tier_of(t[2], out.tier) || !hex_key(t[3], out.key) ||
        !number(t[4], INT64_MAX, size) || !number(t[5], INT64_MAX, mtime) || !number(t[6], 0xFFFF, fx) ||
        !number(t[7], 0xFFFF, fy))
        return false;
    out.root = uint32_t(root);
    out.size = int64_t(size);
    out.mtime = int64_t(mtime);
    out.fx = uint16_t(fx);
    out.fy = uint16_t(fy);
    return true;
}

bool card_info(const std::vector<uint8_t>& b, bool src, CardInfo& e)
{
    e = CardInfo{};
    if (b.size() < sizeof kInfoMagic + 12)
        return false;
    bool v3 = memcmp(b.data(), src ? kSrcMagic : kInfoMagic, sizeof kInfoMagic) == 0;
    if (!v3 && (src || memcmp(b.data(), kInfoMagic2, sizeof kInfoMagic2) != 0))
        return false;
    size_t at = sizeof kInfoMagic;
    auto get32 = [&] {
        uint32_t v = uint32_t(b[at]) | uint32_t(b[at + 1]) << 8 | uint32_t(b[at + 2]) << 16 | uint32_t(b[at + 3]) << 24;
        at += 4;
        return v;
    };
    e.crc = get32();
    e.size = get32();
    auto take = [&](std::string& out) {
        if (at + 2 > b.size())
            return false;
        size_t n = size_t(b[at]) | size_t(b[at + 1]) << 8;
        at += 2;
        if (at + n > b.size())
            return false;
        out.assign(reinterpret_cast<const char*>(b.data()) + at, n);
        at += n;
        return true;
    };
    if (!take(e.name) || !take(e.mbid))
        return false;
    if (!v3)
        return at == b.size();
    if (at >= b.size())
        return false;
    e.wrong = b[at++] != 0;
    if (!take(e.source) || !take(e.credit))
        return false;
    if (!src)
        return at == b.size();
    if (at + 14 != b.size())
        return false;
    e.fx = uint16_t(b[at] | b[at + 1] << 8);
    e.fy = uint16_t(b[at + 2] | b[at + 3] << 8);
    at += 4;
    e.origin = b[at++];
    e.art_crc = get32();
    e.art_size = get32();
    e.aside = b[at] != 0;
    return true;
}

bool card_index(const std::vector<uint8_t>& b, bool src, std::vector<CardIndexEntry>& out)
{
    out.clear();
    const char* magic = src ? kSrcIndexMagic : kIndexMagic;
    if (b.size() < sizeof kIndexMagic + 8 || b.size() > kCardIndexCap || memcmp(b.data(), magic, sizeof kIndexMagic))
        return false;
    size_t end = b.size() - 4, at = sizeof kIndexMagic;
    uint32_t want;
    memcpy(&want, b.data() + end, 4);
    if (fd::crc32(b.data(), end) != want)
        return false;
    auto get = [&](void* v, size_t n) {
        if (at + n > end)
            return false;
        memcpy(v, b.data() + at, n);
        at += n;
        return true;
    };
    auto str = [&](std::string& s) {
        uint16_t n;
        if (!get(&n, 2) || n > kCardMetaBytes || at + n > end)
            return false;
        s.assign(reinterpret_cast<const char*>(b.data()) + at, n);
        at += n;
        return true;
    };
    uint32_t count;
    if (!get(&count, 4) || count > kCardIndexEntries)
        return false;
    out.reserve(count);
    for (uint32_t i = 0; i < count; i++) {
        CardIndexEntry e;
        uint8_t wrong, aside = 0;
        bool ok = get(&e.key, 8) && get(&e.size, 4) && get(&e.mtime, 8) && get(&e.crc, 4) && get(&wrong, 1) &&
                  str(e.name) && str(e.mbid) && str(e.source) && str(e.credit) && (!i || e.key > out.back().key);
        if (ok && src)
            ok = get(&e.fx, 2) && get(&e.fy, 2) && get(&e.art_crc, 4) && get(&e.art_size, 4) && get(&aside, 1);
        if (!ok) {
            out.clear();
            return false;
        }
        e.wrong = wrong != 0;
        e.aside = aside != 0;
        out.push_back(std::move(e));
    }
    if (at != end) {
        out.clear();
        return false;
    }
    return true;
}

uint64_t card_key(std::string_view name)
{
    return fd::artist_key(name);
}

std::string card_hex(uint64_t key)
{
    char b[24];
    snprintf(b, sizeof b, "%016llx", (unsigned long long)key);
    return b;
}

std::string card_bucket(uint64_t key)
{
    char b[8];
    snprintf(b, sizeof b, "%02x", unsigned(key & 0xFF));
    return b;
}

const char* card_tier(CardTier tier)
{
    return tier == CardTier::Source ? "source" : "artist";
}

std::string card_file(CardTier tier, uint64_t key)
{
    return std::string(card_tier(tier)) + "/" + card_bucket(key) + "/" + card_hex(key) + ".jpg";
}

std::string CardArt::dir(uint32_t root) const
{
    return tree_ + "/r" + std::to_string(root) + "/" + kCardStore;
}

CardArt::Store CardArt::store(uint32_t root, std::vector<CardStore>& stores)
{
    uint64_t era = 0;
    {
        std::lock_guard<std::mutex> l(mu_);
        Root& r = roots_[root];
        if (r.store != Store::Unknown)
            return r.store;
        era = r.era;
    }
    std::vector<fd::TreeEnt> ents;
    fd::TreeRes res = fs_.list(dir(root), ents);
    if (res.cls != fd::TreeErr::Ok && res.cls != fd::TreeErr::Gone) {
        stores.push_back({root, strerror(res.err ? res.err : EIO)});
        return Store::Unknown;
    }
    bool found = res.cls == fd::TreeErr::Ok;
    bool artist = false, source = false;
    for (const fd::TreeEnt& e : ents) {
        if (e.kind != fd::kEntDir)
            continue;
        artist = artist || e.name == card_tier(CardTier::Artist);
        source = source || e.name == card_tier(CardTier::Source);
    }
    std::lock_guard<std::mutex> l(mu_);
    Root& r = roots_[root];
    if (r.era != era)
        return Store::Unknown;
    r.store = found ? Store::Found : Store::None;
    r.artist = artist;
    r.source = source;
    if (!r.told) {
        r.told = true;
        stores.push_back({root, found ? "found" : "none"});
    }
    return r.store;
}

fd::TreeRes CardArt::tier(uint32_t root, CardTier t, uint64_t key, Raw& out) const
{
    std::string sub = dir(root) + "/" + card_tier(t) + "/" + card_bucket(key);
    std::vector<fd::TreeEnt> ents;
    fd::TreeRes res = fs_.list(sub, ents);
    if (res.cls == fd::TreeErr::Gone)
        return {fd::TreeErr::Ok, 0};
    if (res.cls != fd::TreeErr::Ok)
        return res;
    std::string hex = card_hex(key);
    const fd::TreeEnt* jpg = nullptr;
    bool inf = false;
    for (const fd::TreeEnt& e : ents) {
        if (e.kind != fd::kEntFile)
            continue;
        if (e.name == hex + ".jpg")
            jpg = &e;
        else if (e.name == hex + ".inf")
            inf = true;
    }
    if (!jpg)
        return {fd::TreeErr::Ok, 0};
    bool src = t == CardTier::Source;
    CardEntry e;
    e.root = root;
    e.tier = t;
    e.key = key;
    e.size = jpg->size;
    e.mtime = jpg->mtime;
    CardInfo info;
    bool got = false;
    const char* word = "no sidecar";
    if (inf) {
        std::vector<uint8_t> b;
        res = fs_.read(sub + "/" + hex + ".inf", b, kCardInfoCap);
        if (res.cls != fd::TreeErr::Ok && res.cls != fd::TreeErr::Gone)
            return res;
        if (res.cls == fd::TreeErr::Ok) {
            word = b.size() > kCardInfoCap ? "big sidecar" : "bad sidecar";
            got = b.size() <= kCardInfoCap && card_info(b, src, info);
        }
    }
    if (got) {
        e.name = info.name;
        e.source = info.source;
        e.credit = info.credit;
        e.crc = info.size == uint32_t(e.size) ? info.crc : 0;
    }
    if (!src) {
        out.artist = true;
        out.a = std::move(e);
        return {fd::TreeErr::Ok, 0};
    }
    if (!got) {
        out.word = word;
        return {fd::TreeErr::Ok, 0};
    }
    e.fx = info.fx;
    e.fy = info.fy;
    out.source = true;
    out.s = std::move(e);
    out.art_crc = info.art_crc;
    out.art_size = info.art_size;
    out.aside = info.aside;
    return {fd::TreeErr::Ok, 0};
}

bool CardArt::raw(uint32_t root, uint64_t key, Raw& out, std::vector<CardStore>& stores)
{
    uint64_t era = 0;
    bool artist = false, source = false;
    {
        std::lock_guard<std::mutex> l(mu_);
        Root& r = roots_[root];
        auto it = r.keys.find(key);
        if (it != r.keys.end()) {
            out = it->second;
            return true;
        }
        era = r.era;
        artist = r.artist;
        source = r.source;
    }
    Raw got;
    for (CardTier t : {CardTier::Artist, CardTier::Source}) {
        if (!(t == CardTier::Source ? source : artist))
            continue;
        fd::TreeRes res = tier(root, t, key, got);
        if (res.cls != fd::TreeErr::Ok) {
            stores.push_back({root, std::string(card_tier(t)) + "/" + card_bucket(key) + ": " +
                                        strerror(res.err ? res.err : EIO)});
            return false;
        }
    }
    std::lock_guard<std::mutex> l(mu_);
    Root& r = roots_[root];
    if (r.era == era)
        r.keys[key] = got;
    out = std::move(got);
    return true;
}

CardFound CardArt::pick(const Root& r, const Raw& raw) const
{
    CardFound f;
    f.skipped = raw.word;
    if (raw.source) {
        uint32_t crc = raw.artist ? raw.a.crc : 0, size = raw.artist ? uint32_t(raw.a.size) : 0;
        bool demoted = raw.art_crc != crc || raw.art_size != size;
        auto it = r.failed.find(raw.s.key);
        bool failed = it != r.failed.end() && it->second == raw.s.crc;
        if (!raw.aside && !demoted && !failed) {
            f.on = true;
            f.entry = raw.s;
            return f;
        }
        f.skipped = raw.aside ? "aside" : demoted ? "demoted" : "failed";
    }
    if (raw.artist) {
        f.on = true;
        f.entry = raw.a;
    }
    return f;
}

CardFound CardArt::find(const std::vector<w::Root>& roots, uint64_t key, std::vector<CardStore>& stores)
{
    CardFound none;
    for (const w::Root& wr : roots) {
        if (!wr.available || wr.id < 0 || wr.id > int64_t(UINT32_MAX))
            continue;
        uint32_t root = uint32_t(wr.id);
        if (store(root, stores) != Store::Found)
            continue;
        Raw got;
        if (!raw(root, key, got, stores))
            continue;
        CardFound f;
        {
            std::lock_guard<std::mutex> l(mu_);
            f = pick(roots_[root], got);
        }
        if (f.on)
            return f;
        if (none.skipped.empty())
            none.skipped = f.skipped;
    }
    return none;
}

void CardArt::set_failed(uint32_t root, uint64_t key, uint32_t crc)
{
    std::lock_guard<std::mutex> l(mu_);
    roots_[root].failed[key] = crc;
}

void CardArt::forget(uint32_t root, uint64_t key)
{
    std::lock_guard<std::mutex> l(mu_);
    auto it = roots_.find(root);
    if (it != roots_.end())
        it->second.keys.erase(key);
}

void CardArt::drop(uint32_t root)
{
    std::lock_guard<std::mutex> l(mu_);
    Root& r = roots_[root];
    r = Root{};
    r.era = ++era_;
}

void CardArt::index(uint32_t root, CardTier t, std::vector<CardIndexEntry>& out, std::vector<CardStore>& stores) const
{
    std::vector<uint8_t> b;
    fd::TreeRes res = fs_.read(dir(root) + "/" + card_tier(t) + "/" + kIndexFile, b, kCardIndexCap);
    std::string word = std::string(card_tier(t)) + " index: ";
    if (res.cls == fd::TreeErr::Gone)
        stores.push_back({root, word + "none"});
    else if (res.cls != fd::TreeErr::Ok)
        stores.push_back({root, word + strerror(res.err ? res.err : EIO)});
    else if (!card_index(b, t == CardTier::Source, out))
        stores.push_back({root, word + "bad"});
}

std::vector<CardCredit> CardArt::credits(const std::vector<w::Root>& roots, std::vector<CardStore>& stores)
{
    std::vector<CardCredit> out;
    std::set<uint64_t> seen;
    auto of = [](const std::vector<CardIndexEntry>& v, uint64_t key) -> const CardIndexEntry* {
        auto it =
            std::lower_bound(v.begin(), v.end(), key, [](const CardIndexEntry& e, uint64_t k) { return e.key < k; });
        return it != v.end() && it->key == key ? &*it : nullptr;
    };
    for (const w::Root& wr : roots) {
        if (!wr.available || wr.id < 0 || wr.id > int64_t(UINT32_MAX))
            continue;
        uint32_t root = uint32_t(wr.id);
        if (store(root, stores) != Store::Found)
            continue;
        bool artist_dir = false, source_dir = false;
        {
            std::lock_guard<std::mutex> l(mu_);
            const Root& r = roots_[root];
            artist_dir = r.artist;
            source_dir = r.source;
        }
        std::vector<CardIndexEntry> artists, sources;
        if (artist_dir)
            index(root, CardTier::Artist, artists, stores);
        if (source_dir)
            index(root, CardTier::Source, sources, stores);
        std::vector<const CardIndexEntry*> shown;
        for (const CardIndexEntry& src : sources) {
            const CardIndexEntry* a = of(artists, src.key);
            bool demoted = src.art_crc != (a ? a->crc : 0) || src.art_size != (a ? a->size : 0);
            shown.push_back(!src.aside && !demoted ? &src : a);
        }
        for (const CardIndexEntry& a : artists)
            if (!of(sources, a.key))
                shown.push_back(&a);
        for (const CardIndexEntry* e : shown)
            if (e && seen.insert(e->key).second && !e->credit.empty())
                out.push_back({e->key, e->name, e->source, e->credit});
    }
    return out;
}

fd::TreeRes CardArt::open(const std::vector<w::Root>& roots, uint32_t root, const std::string& file, int& fd) const
{
    fd = -1;
    bool held = std::any_of(roots.begin(), roots.end(),
                            [root](const w::Root& r) { return r.available && r.id == int64_t(root); });
    CardTier t = CardTier::Artist;
    uint64_t key = 0;
    if (!held || !card_parse(file, t, key))
        return {fd::TreeErr::Gone, ENOENT};
    return fs_.open(dir(root) + "/" + file, fd);
}

}
