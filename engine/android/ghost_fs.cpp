#include "ghost_fs.h"

#include <algorithm>
#include <cerrno>
#include <numeric>
#include <strings.h>
#include <sys/stat.h>

#include "../funeos/player/lib/cue.h"
#include "crashrec.h"
#include "shelf.h"

namespace fp {

namespace {

constexpr int32_t kCuesVersion = 1;

bool is_cue(const std::string& name)
{
    return name.size() > 4 && strcasecmp(name.c_str() + name.size() - 4, ".cue") == 0;
}

std::pair<std::string, std::string> split(const std::string& rel)
{
    size_t cut = rel.rfind('/');
    if (cut == std::string::npos)
        return {std::string(), rel};
    return {rel.substr(0, cut), rel.substr(cut + 1)};
}

bool all_paths(const fd::Snapshot& s, std::vector<std::string>& paths, std::vector<uint8_t>& ok)
{
    std::vector<uint32_t> all(s.tracks());
    std::iota(all.begin(), all.end(), 0u);
    return s.paths(all, paths, ok);
}

}

void GhostFs::load(fd::Persist* persist, std::string path)
{
    std::lock_guard<std::mutex> l(mu_);
    persist_ = persist;
    path_ = std::move(path);
    cues_.clear();
    std::vector<uint8_t> b;
    if (!read_store(path_, b))
        return;
    w::Reader in(b.data(), b.size());
    if (in.i32() != kCuesVersion)
        return;
    int32_t n = in.i32();
    std::map<Key, Cue> got;
    for (int32_t i = 0; i < n && in.ok(); i++) {
        Key k;
        k.first = in.str();
        k.second = in.str();
        Cue c;
        c.stamp.mtime = in.i64();
        c.stamp.size = in.i64();
        std::string bytes = in.str();
        c.bytes.assign(bytes.begin(), bytes.end());
        got[k] = std::move(c);
    }
    if (in.done())
        cues_ = std::move(got);
}

void GhostFs::set_snapshot(std::shared_ptr<const fd::Snapshot> s)
{
    std::lock_guard<std::mutex> l(mu_);
    snap_ = std::move(s);
    trees_.clear();
    if (!cues_.empty()) {
        std::map<std::string, std::set<Stamp>> stamps;
        if (cue_stamps(stamps))
            for (auto it = cues_.begin(); it != cues_.end();) {
                auto d = stamps.find(it->first.first);
                if (d != stamps.end() && d->second.count(it->second.stamp)) {
                    ++it;
                } else {
                    it = cues_.erase(it);
                    dirty_ = true;
                }
            }
    }
    if (dirty_)
        save();
}

bool GhostFs::cue_stamps(std::map<std::string, std::set<Stamp>>& out) const
{
    out.clear();
    if (!snap_)
        return true;
    const fd::Snapshot& s = *snap_;
    std::set<std::string> dirs;
    for (const auto& c : cues_)
        dirs.insert(c.first.first);
    std::vector<std::string> paths;
    std::vector<uint8_t> ok;
    if (!all_paths(s, paths, ok))
        return false;
    for (uint32_t t = 0; t < s.tracks(); t++) {
        if (!ok[t] || (t && s.track(t).path == s.track(t - 1).path) || !dirs.count(split(paths[t]).first))
            continue;
        fd::PathRec pr;
        if (s.path(t, pr) && (pr.cue_mtime || pr.cue_size))
            out[split(pr.path).first].insert({pr.cue_mtime, pr.cue_size});
    }
    return true;
}

void GhostFs::save() const
{
    dirty_ = false;
    if (path_.empty())
        return;
    w::Writer o;
    o.i32(kCuesVersion);
    o.i32(int32_t(cues_.size()));
    for (const auto& c : cues_) {
        o.str(c.first.first);
        o.str(c.first.second);
        o.i64(c.second.stamp.mtime);
        o.i64(c.second.stamp.size);
        o.str(std::string(c.second.bytes.begin(), c.second.bytes.end()));
    }
    write_store(persist_, path_, seal_store(o));
}

bool GhostFs::arm(uint32_t& done)
{
    done = answered();
    std::lock_guard<std::mutex> l(mu_);
    bool opened = !armed_ || done >= ticket_;
    if (opened)
        latched_ = false;
    armed_ = true;
    ticket_ = UINT32_MAX;
    return opened;
}

void GhostFs::ticket(uint32_t n)
{
    std::lock_guard<std::mutex> l(mu_);
    ticket_ = n;
}

bool GhostFs::armed(uint32_t& ticket) const
{
    std::lock_guard<std::mutex> l(mu_);
    ticket = ticket_;
    return armed_;
}

void GhostFs::disarm()
{
    std::lock_guard<std::mutex> l(mu_);
    armed_ = false;
    latched_ = false;
}

void GhostFs::mark(const fd::TreeRes& r) const
{
    if (r.cls == fd::TreeErr::Ok || r.cls == fd::TreeErr::Gone)
        return;
#ifdef SF_DATALESS
    if (r.err == kDataless)
        return;
#endif
    std::lock_guard<std::mutex> l(mu_);
    if (strict_)
        latched_ = true;
}

bool GhostFs::top(const std::string& whole) const
{
    std::string path = whole;
    while (path.size() > 1 && path.back() == '/')
        path.pop_back();
    return path == vroot_;
}

bool GhostFs::under(const std::string& whole, uint32_t& root, std::string& rel) const
{
    std::string path = whole;
    while (path.size() > 1 && path.back() == '/')
        path.pop_back();
    size_t n = vroot_.size();
    if (path.size() < n + 3 || path.compare(0, n, vroot_) != 0 || path[n] != '/' || path[n + 1] != 'r')
        return false;
    size_t end = path.find('/', n + 2);
    std::string num = path.substr(n + 2, end == std::string::npos ? std::string::npos : end - n - 2);
    if (num.empty() || num.size() > 9 || (num.size() > 1 && num[0] == '0') ||
        !std::all_of(num.begin(), num.end(), [](char c) { return c >= '0' && c <= '9'; }))
        return false;
    root = uint32_t(std::stoul(num));
    rel = path.substr(n + 1);
    return true;
}

const GhostFs::Tree& GhostFs::tree(uint32_t root) const
{
    Tree& tr = trees_[root];
    if (tr.built)
        return tr;
    tr.built = true;
    if (!snap_)
        return tr;
    const fd::Snapshot& s = *snap_;
    std::string top = "r" + std::to_string(root), pre = top + "/";
    std::vector<std::string> paths;
    std::vector<uint8_t> ok;
    if (!all_paths(s, paths, ok))
        return tr;
    for (uint32_t t = 0; t < s.tracks(); t++) {
        if (!ok[t] || (t && s.track(t).path == s.track(t - 1).path) || paths[t].compare(0, pre.size(), pre) != 0)
            continue;
        fd::PathRec pr;
        if (!s.path(t, pr))
            continue;
        std::pair<std::string, std::string> at = split(pr.path);
        Dir& d = tr.dirs[at.first];
        d.files[at.second] = {pr.mtime, pr.size};
        if (pr.cue_mtime || pr.cue_size)
            d.cues.insert({pr.cue_mtime, pr.cue_size});
        for (std::string dir = at.first; dir.size() > top.size();) {
            std::pair<std::string, std::string> up = split(dir);
            tr.dirs[up.first].dirs.insert(up.second);
            dir = up.first;
        }
    }
    for (uint32_t a = 0; a < s.albums(); a++) {
        const fd::LibAlbum& al = s.album(a);
        if (al.art_name == fd::kNone || al.art_track >= s.tracks() || !ok[al.art_track] ||
            paths[al.art_track].compare(0, pre.size(), pre) != 0)
            continue;
        std::string dir = split(paths[al.art_track]).first, name = s.str(al.art_name);
        if (name.compare(0, 3, "../") == 0) {
            dir = split(dir).first;
            name = name.substr(3);
        }
        auto d = tr.dirs.find(dir);
        if (d != tr.dirs.end() && !name.empty() && name.find('/') == std::string::npos)
            d->second.files[name] = {al.art_mtime, al.art_size};
    }
    return tr;
}

bool GhostFs::ghost(uint32_t root, const std::string& rel, std::vector<fd::TreeEnt>& out) const
{
    out.clear();
    const Tree& tr = tree(root);
    auto it = tr.dirs.find(rel);
    if (it == tr.dirs.end())
        return false;
    const Dir& d = it->second;
    for (const std::string& n : d.dirs)
        out.push_back({n, fd::kEntDir, 0, 0, {fd::TreeErr::Ok, 0}});
    for (const auto& f : d.files)
        out.push_back({f.first, fd::kEntFile, f.second.mtime, f.second.size, {fd::TreeErr::Ok, 0}});
    for (auto c = cues_.lower_bound({rel, std::string()}); c != cues_.end() && c->first.first == rel; ++c)
        if (d.cues.count(c->second.stamp) && !d.files.count(c->first.second))
            out.push_back({c->first.second, fd::kEntFile, c->second.stamp.mtime, c->second.stamp.size,
                           {fd::TreeErr::Ok, 0}});
    std::sort(out.begin(), out.end(), [](const fd::TreeEnt& a, const fd::TreeEnt& b) { return a.name < b.name; });
    return true;
}

bool GhostFs::cue_of(uint32_t root, const std::string& rel, std::vector<uint8_t>& out) const
{
    std::pair<std::string, std::string> at = split(rel);
    auto c = cues_.find(at);
    if (c == cues_.end())
        return false;
    const Tree& tr = tree(root);
    auto d = tr.dirs.find(at.first);
    if (d == tr.dirs.end() || !d->second.cues.count(c->second.stamp))
        return false;
    out = c->second.bytes;
    return true;
}

fd::TreeRes GhostFs::root(const std::string& path) const
{
    uint32_t root = 0;
    std::string rel;
    if (under(path, root, rel)) {
        {
            std::lock_guard<std::mutex> l(mu_);
            auto g = ghosted_.find(root);
            if (g != ghosted_.end())
                return g->second;
        }
        fd::TreeRes r = inner_.root(path);
        mark(r);
        return r;
    }
    fd::TreeRes r = inner_.root(path);
    if (!top(path))
        return r;
    uint32_t done = answered();
    std::lock_guard<std::mutex> l(mu_);
    return latched_ && done < ticket_ ? fd::TreeRes{fd::TreeErr::Keep, ENOMEDIUM} : r;
}

fd::TreeRes GhostFs::list(const std::string& dir, std::vector<fd::TreeEnt>& out) const
{
    uint32_t root = 0;
    std::string rel;
    if (!under(dir, root, rel)) {
        if (top(dir)) {
            uint32_t done = answered();
            std::lock_guard<std::mutex> l(mu_);
            ghosted_.clear();
            seen_.clear();
            strict_ = armed_ && done < ticket_;
        }
        return inner_.list(dir, out);
    }
    {
        std::lock_guard<std::mutex> l(mu_);
        if (ghosted_.count(root) && ghost(root, rel, out))
            return {fd::TreeErr::Ok, 0};
    }
    fd::TreeRes r = inner_.list(dir, out);
    std::lock_guard<std::mutex> l(mu_);
    if (r.cls == fd::TreeErr::Ok) {
        for (const fd::TreeEnt& t : out)
            if (t.kind == fd::kEntFile && t.res.cls == fd::TreeErr::Ok && is_cue(t.name))
                seen_[{rel, t.name}] = {t.mtime, t.size};
        return r;
    }
    if (strict_) {
        if (r.cls != fd::TreeErr::Gone)
            latched_ = true;
        return r;
    }
    std::vector<fd::TreeEnt> ents;
    if (r.cls != fd::TreeErr::Keep || (r.err != EACCES && r.err != ENOMEDIUM) || !ghost(root, rel, ents))
        return r;
    ghosted_[root] = r;
    out = std::move(ents);
    return {fd::TreeErr::Ok, 0};
}

fd::TreeRes GhostFs::open(const std::string& path, int& fd) const
{
    crashrec::scan_open();
    uint32_t root = 0;
    std::string rel;
    bool in = under(path, root, rel);
    if (in) {
        std::lock_guard<std::mutex> l(mu_);
        auto g = ghosted_.find(root);
        if (g != ghosted_.end()) {
            fd = -1;
            return g->second;
        }
    }
    fd::TreeRes r = inner_.open(path, fd);
    if (in)
        mark(r);
    return r;
}

fd::TreeRes GhostFs::read(const std::string& path, std::vector<uint8_t>& out, size_t cap) const
{
    uint32_t root = 0;
    std::string rel;
    bool in = under(path, root, rel);
    if (in) {
        std::lock_guard<std::mutex> l(mu_);
        auto g = ghosted_.find(root);
        if (g != ghosted_.end()) {
            if (cue_of(root, rel, out) && out.size() <= cap)
                return {fd::TreeErr::Ok, 0};
            out.clear();
            return g->second;
        }
    }
    fd::TreeRes r = inner_.read(path, out, cap);
    if (!in)
        return r;
    mark(r);
    if (r.cls != fd::TreeErr::Ok || out.size() > fd::kCueCap)
        return r;
    Key k = split(rel);
    if (!is_cue(k.second))
        return r;
    std::lock_guard<std::mutex> l(mu_);
    auto s = seen_.find(k);
    if (s == seen_.end())
        return r;
    Cue& c = cues_[k];
    if (!(c.stamp == s->second) || c.bytes != out) {
        c.stamp = s->second;
        c.bytes = out;
        dirty_ = true;
    }
    return r;
}

}
