#pragma once
#include <cstddef>
#include <cstdint>
#include <map>
#include <mutex>
#include <string>
#include <string_view>
#include <vector>

#include "../funeos/player/lib/treefs.h"
#include "wire.h"

namespace fp {

constexpr size_t kCardInfoCap = 4096;
constexpr size_t kCardIndexCap = 4u << 20, kCardIndexEntries = 65536, kCardMetaBytes = 256;
constexpr uint16_t kCardNoFocus = 0xFFFF;
constexpr char kCardStore[] = ".funeos/art";

enum class CardTier : uint8_t { Artist, Source };

struct CardInfo {
    uint32_t crc = 0, size = 0;
    std::string name, mbid, source, credit;
    bool wrong = false;
    uint16_t fx = kCardNoFocus, fy = kCardNoFocus;
    uint8_t origin = 0;
    uint32_t art_crc = 0, art_size = 0;
    bool aside = false;
};

bool card_info(const std::vector<uint8_t>& b, bool src, CardInfo& out);

struct CardIndexEntry {
    uint64_t key = 0;
    uint32_t size = 0, crc = 0;
    int64_t mtime = 0;
    bool wrong = false;
    std::string name, mbid, source, credit;
    uint16_t fx = kCardNoFocus, fy = kCardNoFocus;
    uint32_t art_crc = 0, art_size = 0;
    bool aside = false;
};

bool card_index(const std::vector<uint8_t>& b, bool src, std::vector<CardIndexEntry>& out);
uint64_t card_key(std::string_view name);
std::string card_hex(uint64_t key);
std::string card_bucket(uint64_t key);
std::string card_file(CardTier tier, uint64_t key);
const char* card_tier(CardTier tier);

struct CardEntry {
    uint32_t root = 0;
    CardTier tier = CardTier::Artist;
    uint64_t key = 0;
    int64_t size = 0, mtime = 0;
    uint32_t crc = 0;
    uint16_t fx = kCardNoFocus, fy = kCardNoFocus;
    std::string name, source, credit;
};

struct CardId {
    uint32_t root = 0;
    CardTier tier = CardTier::Artist;
    uint64_t key = 0;
    int64_t size = 0, mtime = 0;
    uint16_t fx = kCardNoFocus, fy = kCardNoFocus;
};

bool card_id(const std::string& id, CardId& out);

struct CardFound {
    bool on = false;
    CardEntry entry;
    std::string skipped;
};

struct CardStore {
    uint32_t root = 0;
    std::string word;
};

struct CardCredit {
    uint64_t key = 0;
    std::string name, source, credit;
};

class CardArt {
public:
    CardArt(std::string tree, const fd::TreeFs& fs) : tree_(std::move(tree)), fs_(fs) {}

    CardFound find(const std::vector<w::Root>& roots, uint64_t key, std::vector<CardStore>& stores);
    void set_failed(uint32_t root, uint64_t key, uint32_t crc);
    void forget(uint32_t root, uint64_t key);
    void drop(uint32_t root);
    fd::TreeRes open(const std::vector<w::Root>& roots, uint32_t root, const std::string& file, int& fd) const;
    std::vector<CardCredit> credits(const std::vector<w::Root>& roots, std::vector<CardStore>& stores);

private:
    enum class Store : uint8_t { Unknown, Found, None };
    struct Raw {
        bool artist = false, source = false;
        CardEntry a, s;
        uint32_t art_crc = 0, art_size = 0;
        bool aside = false;
        std::string word;
    };
    struct Root {
        uint64_t era = 0;
        Store store = Store::Unknown;
        bool artist = false, source = false, told = false;
        std::map<uint64_t, Raw> keys;
        std::map<uint64_t, uint32_t> failed;
    };

    std::string dir(uint32_t root) const;
    Store store(uint32_t root, std::vector<CardStore>& stores);
    bool raw(uint32_t root, uint64_t key, Raw& out, std::vector<CardStore>& stores);
    fd::TreeRes tier(uint32_t root, CardTier t, uint64_t key, Raw& out) const;
    CardFound pick(const Root& r, const Raw& raw) const;
    void index(uint32_t root, CardTier t, std::vector<CardIndexEntry>& out, std::vector<CardStore>& stores) const;

    std::string tree_;
    const fd::TreeFs& fs_;
    mutable std::mutex mu_;
    std::map<uint32_t, Root> roots_;
    uint64_t era_ = 0;
};

}
