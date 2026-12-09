#pragma once
#include <cerrno>
#include <cstdint>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <utility>
#include <vector>

#include "../funeos/player/lib/index.h"
#include "../funeos/player/lib/persist.h"
#include "../funeos/player/lib/treefs.h"

namespace fp {

constexpr int kDataless = EAGAIN;

class GhostFs : public fd::TreeFs {
public:
    GhostFs(std::string vroot, const fd::TreeFs& inner, std::function<uint32_t()> done = {})
        : vroot_(std::move(vroot)), inner_(inner), done_(std::move(done))
    {
    }

    void load(fd::Persist* persist, std::string path);
    void set_snapshot(std::shared_ptr<const fd::Snapshot> s);
    bool arm(uint32_t& done);
    void ticket(uint32_t n);
    bool armed(uint32_t& ticket) const;
    void disarm();

    fd::TreeRes root(const std::string& path) const override;
    fd::TreeRes list(const std::string& dir, std::vector<fd::TreeEnt>& out) const override;
    fd::TreeRes open(const std::string& path, int& fd) const override;
    fd::TreeRes read(const std::string& path, std::vector<uint8_t>& out, size_t cap) const override;

private:
    using Key = std::pair<std::string, std::string>;
    struct Stamp {
        int64_t mtime = 0, size = 0;
        bool operator<(const Stamp& o) const { return mtime != o.mtime ? mtime < o.mtime : size < o.size; }
        bool operator==(const Stamp& o) const { return mtime == o.mtime && size == o.size; }
    };
    struct Cue {
        Stamp stamp;
        std::vector<uint8_t> bytes;
    };
    struct Dir {
        std::set<std::string> dirs;
        std::map<std::string, Stamp> files;
        std::set<Stamp> cues;
    };
    struct Tree {
        bool built = false;
        std::map<std::string, Dir> dirs;
    };

    bool under(const std::string& path, uint32_t& root, std::string& rel) const;
    bool top(const std::string& path) const;
    uint32_t answered() const { return done_ ? done_() : 0; }
    void mark(const fd::TreeRes& r) const;
    const Tree& tree(uint32_t root) const;
    bool ghost(uint32_t root, const std::string& rel, std::vector<fd::TreeEnt>& out) const;
    bool cue_of(uint32_t root, const std::string& rel, std::vector<uint8_t>& out) const;
    bool cue_stamps(std::map<std::string, std::set<Stamp>>& out) const;
    void save() const;

    std::string vroot_;
    const fd::TreeFs& inner_;
    std::function<uint32_t()> done_;
    fd::Persist* persist_ = nullptr;
    std::string path_;
    mutable std::mutex mu_;
    std::shared_ptr<const fd::Snapshot> snap_;
    mutable std::map<uint32_t, Tree> trees_;
    mutable std::map<uint32_t, fd::TreeRes> ghosted_;
    mutable std::map<Key, Stamp> seen_;
    mutable std::map<Key, Cue> cues_;
    mutable bool dirty_ = false;
    bool armed_ = false;
    uint32_t ticket_ = UINT32_MAX;
    mutable bool strict_ = false, latched_ = false;
};

}
