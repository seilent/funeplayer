#include <algorithm>
#include <cerrno>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <filesystem>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <unistd.h>
#include <vector>

#include "../funeos/player/lib/index.h"
#include "../funeos/player/lib/playlists.h"
#include "../funeos/player/lib/scan.h"
#include "../funeos/player/lib/util.h"
#include "ghost_fs.h"
#include "saf_treefs.h"

namespace {

using fd::ScanOptions;
using fd::ScanStats;
using fd::ScanStatus;
using fd::Snapshot;
using fd::TreeErr;
using fd::TreeRes;
using fp::SafDoc;
using fp::SafErr;

int failed = 0;

void check(bool ok, const std::string& what)
{
    if (!ok) {
        printf("treefs: FAIL %s\n", what.c_str());
        failed = 1;
    }
}

const char* const kVroot = "/saf";
const char* const kCue = "PERFORMER \"Cue Artist\"\nTITLE \"Cue Album\"\nFILE \"img.flac\" WAVE\n  TRACK 01 AUDIO\n"
                         "    TITLE \"One\"\n    INDEX 01 00:00:00\n  TRACK 02 AUDIO\n    TITLE \"Two\"\n"
                         "    INDEX 01 00:30:00\n";

std::string le32(uint32_t v)
{
    std::string s(4, '\0');
    for (int i = 0; i < 4; i++)
        s[i] = (char)(v >> (8 * i));
    return s;
}

std::string block(int type, bool last, const std::string& body)
{
    std::string h(4, '\0');
    h[0] = (char)((last ? 0x80 : 0) | type);
    h[1] = (char)(body.size() >> 16);
    h[2] = (char)(body.size() >> 8);
    h[3] = (char)body.size();
    return h + body;
}

std::string flac(const std::string& title, const std::string& album, uint32_t seconds)
{
    std::string info(34, '\0');
    info[0] = 0x10;
    info[2] = 0x10;
    uint64_t v = (uint64_t)44100 << 44 | (uint64_t)1 << 41 | (uint64_t)15 << 36 | (uint64_t)44100 * seconds;
    for (int i = 0; i < 8; i++)
        info[10 + i] = (char)(v >> (56 - 8 * i));
    std::vector<std::string> f = {"TITLE=" + title, "ALBUM=" + album, "ARTIST=Saf Artist"};
    std::string vc = le32(6) + "fptest" + le32((uint32_t)f.size());
    for (const std::string& c : f)
        vc += le32((uint32_t)c.size()) + c;
    return "fLaC" + block(0, false, info) + block(4, true, vc);
}

struct Node {
    std::string parent, name;
    bool dir = false, sized = true;
    std::string bytes;
    int64_t modified_ms = 0;
};

class Lister : public fp::SafLister {
public:
    std::string blobs;
    std::map<std::string, Node> docs;
    std::map<uint32_t, std::string> trees;
    std::set<uint32_t> revoked, unmounted, stale, stale_bad, down, revoked_late, noclient, slow_root;
    std::set<std::string> gone, io, slow, slow_open, slow_doc, doc_gone, empty_fail;
    std::set<uint32_t> readonly, nogrant;
    std::set<std::string> remove_fail, remove_lost;
    bool hold_remove = false;
    mutable std::set<std::string> deleted;
    mutable std::vector<std::string> removed;
    mutable std::mutex mu;
    mutable std::condition_variable cv;
    mutable int waiting = 0;
    mutable bool released = false;
    mutable int64_t clock = 0;
    mutable int last_fd = -1;
    mutable std::map<uint32_t, int> calls;
    mutable std::vector<std::string> listed, opened, asked;
    mutable std::set<std::string> handed;

    std::string add(const std::string& parent, const std::string& name, bool dir, const std::string& bytes = {},
                    int64_t modified_ms = 1700000000123)
    {
        std::string id = "doc-" + std::to_string(next_++ * 7919 % 100003);
        Node n;
        n.parent = parent;
        n.name = name;
        n.dir = dir;
        n.bytes = bytes;
        n.modified_ms = modified_ms;
        docs[id] = n;
        return id;
    }

    std::string root(uint32_t n)
    {
        std::string id = add("", "Music" + std::to_string(n), true);
        trees[n] = id;
        return id;
    }

    std::string at(const std::string& path) const
    {
        std::string id;
        size_t a = 0;
        while (a <= path.size()) {
            size_t b = std::min(path.find('/', a), path.size());
            std::string name = path.substr(a, b - a);
            if (id.empty()) {
                id = trees.at((uint32_t)std::stoul(name.substr(1)));
            } else {
                std::string next;
                for (const auto& d : docs)
                    if (d.second.parent == id && d.second.name == name)
                        next = d.first;
                id = next;
            }
            a = b + 1;
        }
        return id;
    }

    void roots(std::vector<uint32_t>& out) const override
    {
        for (const auto& t : trees)
            out.push_back(t.first);
    }

    SafErr state(uint32_t root, bool fresh, std::string& tree) const override
    {
        auto t = trees.find(root);
        if (t == trees.end())
            return SafErr::Gone;
        if (revoked.count(root) || (!fresh && stale_bad.count(root)))
            return SafErr::Revoked;
        if (unmounted.count(root) || (fresh && stale.count(root)))
            return SafErr::Unmounted;
        tree = t->second;
        return SafErr::Ok;
    }

    SafErr gate(uint32_t root) const
    {
        calls[root]++;
        if (slow_root.count(root))
            clock += fp::kSafLateMs + 1;
        if (down.count(root))
            return SafErr::Io;
        if (revoked_late.count(root))
            return SafErr::Revoked;
        if (noclient.count(root))
            return SafErr::Unmounted;
        return SafErr::Ok;
    }

    SafErr doc(uint32_t root, const std::string& id, SafDoc& out) const override
    {
        asked.push_back(id);
        SafErr g = gate(root);
        if (g != SafErr::Ok)
            return g;
        if (slow_doc.count(id))
            clock += fp::kSafLateMs + 1;
        if (doc_gone.count(id))
            return SafErr::Gone;
        if (revoked.count(root))
            return SafErr::Revoked;
        if (unmounted.count(root))
            return SafErr::Io;
        auto d = docs.find(id);
        if (d == docs.end() || lost(id))
            return SafErr::Gone;
        out = to_doc(d->first, d->second);
        return SafErr::Ok;
    }

    SafErr children(uint32_t root, const std::string& id, std::vector<SafDoc>& out) const override
    {
        listed.push_back(id);
        SafErr g = gate(root);
        if (g != SafErr::Ok)
            return g;
        if (revoked.count(root))
            return SafErr::Revoked;
        if (stale.count(root))
            return SafErr::Ok;
        if (unmounted.count(root))
            return SafErr::Io;
        if (!docs.count(id) || lost(id))
            return SafErr::Gone;
        if (io.count(id))
            return SafErr::Io;
        if (slow.count(id))
            clock += fp::kSafLateMs + 1;
        if (empty_fail.count(id))
            return SafErr::Ok;
        for (const auto& d : docs)
            if (d.second.parent == id && !lost(d.first)) {
                out.push_back(to_doc(d.first, d.second));
                handed.insert(d.first);
            }
        return SafErr::Ok;
    }

    SafErr open(uint32_t root, const std::string& id, int& fd) const override
    {
        opened.push_back(id);
        SafErr g = gate(root);
        if (g != SafErr::Ok)
            return g;
        if (revoked.count(root))
            return SafErr::Revoked;
        if (unmounted.count(root))
            return SafErr::Io;
        auto d = docs.find(id);
        if (d == docs.end() || lost(id))
            return SafErr::Gone;
        if (io.count(id))
            return SafErr::Io;
        std::string path = blobs + "/" + id;
        FILE* f = fopen(path.c_str(), "wb");
        if (!f)
            return SafErr::Io;
        fwrite(d->second.bytes.data(), 1, d->second.bytes.size(), f);
        fclose(f);
        fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
        last_fd = fd;
        if (slow_open.count(id))
            clock += fp::kSafLateMs + 1;
        return fd >= 0 ? SafErr::Ok : SafErr::Io;
    }

    fp::RootAccess access(uint32_t root) const override
    {
        if (nogrant.count(root))
            return fp::RootAccess::NoGrant;
        return readonly.count(root) ? fp::RootAccess::ReadOnly : fp::RootAccess::Write;
    }

    SafErr remove(uint32_t root, const std::string& id) const override
    {
        removed.push_back(id);
        SafErr g = gate(root);
        if (g != SafErr::Ok)
            return g;
        if (hold_remove) {
            std::unique_lock<std::mutex> l(mu);
            waiting++;
            cv.notify_all();
            return cv.wait_for(l, std::chrono::seconds(5), [this] { return released; }) ? SafErr::Timeout : SafErr::Io;
        }
        if (lost(id))
            return SafErr::Gone;
        if (remove_lost.count(id)) {
            deleted.insert(id);
            return SafErr::Io;
        }
        if (remove_fail.count(id))
            return SafErr::Io;
        deleted.insert(id);
        return SafErr::Ok;
    }

    void release() const override
    {
        std::lock_guard<std::mutex> l(mu);
        released = true;
        cv.notify_all();
    }

    bool lost(const std::string& id) const { return gone.count(id) || deleted.count(id); }

private:
    static SafDoc to_doc(const std::string& id, const Node& n)
    {
        SafDoc d;
        d.id = id;
        d.name = n.name;
        d.mime = n.dir ? fp::kSafDirMime : "audio/flac";
        d.size = n.dir || !n.sized ? -1 : (int64_t)n.bytes.size();
        d.modified_ms = n.modified_ms;
        return d;
    }

    int next_ = 1;
};

std::string base_dir;

struct Rig {
    Lister l;
    std::unique_ptr<fp::SafTreeFs> fs;
    ScanOptions o;
    ScanStats st;

    explicit Rig(const std::string& tag)
    {
        std::string d = base_dir + "/" + tag;
        std::filesystem::remove_all(d);
        for (const char* s : {"data", "run", "blobs"})
            std::filesystem::create_directories(d + "/" + s);
        l.blobs = d + "/blobs";
        fs = std::make_unique<fp::SafTreeFs>(kVroot, l, [this] { return l.clock; });
        o.root = kVroot;
        o.data_dir = d + "/data";
        o.fs = fs.get();
    }

    void tree()
    {
        std::string r0 = l.root(0), r1 = l.root(1);
        std::string a = l.add(r0, "a", true), b = l.add(r0, "b", true), lists = l.add(r0, "lists", true);
        l.add(a, "a1.flac", false, flac("A One", "Album A", 60));
        l.add(a, "a2.flac", false, flac("A Two", "Album A", 60));
        l.add(b, "img.flac", false, flac("Image", "Image Album", 60));
        l.add(b, "img.cue", false, kCue);
        l.add(lists, "l.m3u8", false, "../a/a1.flac\n");
        l.add(lists, "t.m3u8.tmp", false, "../a/a2.flac\n");
        std::string c = l.add(r1, "c", true);
        l.add(c, "c1.flac", false, flac("C One", "Album C", 60));
        l.add(c, "c2.flac", false, flac("C Two", "Album C", 60));
    }

    std::shared_ptr<const Snapshot> scan(const std::shared_ptr<const Snapshot>& old)
    {
        auto s = fd::scan_library(o, old, nullptr, nullptr, st);
        check(st.status != ScanStatus::CardOut, "a scan ended Card out: " + st.error);
        return s;
    }
};

bool has_path(const Snapshot& s, const std::string& p)
{
    fd::PathRec r;
    for (uint32_t i = 0; i < s.tracks(); i++)
        if (s.path(i, r) && r.path == p)
            return true;
    return false;
}

bool has_title(const Snapshot& s, const char* title)
{
    for (uint32_t i = 0; i < s.tracks(); i++)
        if (strcmp(s.str(s.track(i).title), title) == 0)
            return true;
    return false;
}

std::set<uint64_t> ids_under(const Snapshot& s, const std::string& pre)
{
    std::set<uint64_t> out;
    fd::PathRec r;
    for (uint32_t i = 0; i < s.tracks(); i++)
        if (s.path(i, r) && r.path.compare(0, pre.size(), pre) == 0)
            out.insert(s.track(i).id);
    return out;
}

std::shared_ptr<const Snapshot> first(Rig& g)
{
    g.tree();
    auto s = g.scan(nullptr);
    check(s && g.st.status == ScanStatus::Done && s->tracks() == 6 && g.st.not_read.empty(),
          "the first scan lists 6 tracks over r0 and r1: " + g.st.error);
    return s;
}

void test_classes()
{
    Rig g("classes");
    g.tree();
    std::vector<fd::TreeEnt> ents;
    fd::TreeRes r = g.fs->list(kVroot, ents);
    check(r.cls == TreeErr::Ok && ents.size() == 2 && ents[0].name == "r0" && ents[1].name == "r1" &&
              ents[0].kind == fd::kEntDir,
          "the virtual root lists one dir per root");
    g.l.revoked = {0, 1};
    check(g.fs->root(kVroot).cls == TreeErr::Ok, "the virtual root answers with every grant revoked");
    check(g.fs->root("/saf/r1/c/c1.flac").cls == TreeErr::Keep, "a revoked root is Keep in root");
    check(g.fs->list("/saf/r1/c", ents).cls == TreeErr::Keep && ents.empty(), "a revoked root is Keep in list");
    int h = -1;
    check(g.fs->open("/saf/r1/c/c1.flac", h).cls == TreeErr::Keep && h < 0, "a revoked root is Keep in open");
    g.l.revoked.clear();
    g.l.unmounted = {1};
    std::vector<uint8_t> raw;
    check(g.fs->read("/saf/r1/c/c1.flac", raw, 1u << 20).cls == TreeErr::Keep && raw.empty(),
          "an unmounted volume is Keep in read");
    check(g.fs->root("/saf/r1").cls == TreeErr::Keep, "an unmounted volume is Keep in root");
    g.l.unmounted.clear();
    check(g.fs->root("/saf/r9/x").cls == TreeErr::Keep && g.fs->list("/saf/r9", ents).cls == TreeErr::Keep,
          "a root that is not configured is Keep");
    check(g.fs->root("/saf/r1").cls == TreeErr::Ok, "a held, mounted root whose tree answers is Ok");
    g.l.gone.insert(g.l.trees[1]);
    check(g.fs->root("/saf/r1").cls == TreeErr::Ok, "a removed tree document on an answering volume is Ok in root");
    check(g.fs->list("/saf/r1", ents).cls == TreeErr::Gone, "a removed tree document is Gone in list");
    g.l.gone.clear();

    std::string odd = g.l.add(g.l.trees[0], "odd", true);
    std::string x1 = g.l.add(odd, "x.flac", false, "abc", 1700000000999);
    std::string x2 = g.l.add(odd, "x.flac", false, "abcdef");
    g.l.add(odd, "a/b.flac", false, "z");
    g.l.add(odd, "", false, "z");
    Node& unsized = g.l.docs[g.l.add(odd, "u.flac", false, "zz")];
    unsized.sized = false;
    r = g.fs->list("/saf/r0/odd", ents);
    std::string low = std::min(x1, x2);
    check(r.cls == TreeErr::Ok && ents.size() == 2 && ents[0].name == "u.flac" && ents[0].kind == fd::kEntOther &&
              ents[1].name == "x.flac" && ents[1].kind == fd::kEntFile,
          "a listing drops a name with a slash, an empty name and a second x.flac; a file of no size is other");
    int64_t want_size = (int64_t)g.l.docs[low].bytes.size();
    int64_t want_mtime = g.l.docs[low].modified_ms / 1000;
    check(!ents.empty() && ents.back().size == want_size && ents.back().mtime == want_mtime,
          "a file takes its size and its mtime in seconds from the cursor");
    size_t was = g.l.opened.size();
    check(g.fs->open("/saf/r0/odd/x.flac", h).cls == TreeErr::Ok && h >= 0 && g.l.opened.size() == was + 1 &&
              g.l.opened.back() == low,
          "a duplicated name opens the document of the lowest id");
    if (h >= 0)
        ::close(h);

    g.l.slow_open.insert(low);
    TreeRes late = g.fs->open("/saf/r0/odd/x.flac", h);
    check(late.cls == TreeErr::Fail && late.err == ETIMEDOUT && h < 0 && g.l.last_fd >= 0 &&
              fcntl(g.l.last_fd, F_GETFD) == -1 && errno == EBADF,
          "an open past the bound is Fail and its late fd is closed");
    g.l.slow_open.clear();
    g.l.io.insert(low);
    check(g.fs->open("/saf/r0/odd/x.flac", h).cls == TreeErr::Fail && h < 0, "a provider IO failure is Fail");
    g.l.io.clear();
    g.l.gone.insert(low);
    check(g.fs->open("/saf/r0/odd/x.flac", h).cls == TreeErr::Gone && h < 0, "a removed file is Gone in open");
    g.l.gone.clear();

    raw.clear();
    check(g.fs->read("/saf/r0/odd/x.flac", raw, 2).cls == TreeErr::Ok && raw.size() == 3,
          "a file over the cap reads as cap plus one bytes");
    check(g.fs->read("/saf/r0/odd/x.flac", raw, 1u << 20).cls == TreeErr::Ok &&
              std::string(raw.begin(), raw.end()) == g.l.docs[low].bytes,
          "a read gives the file whole");

    fp::SafTreeFs cold(kVroot, g.l, [&g] { return g.l.clock; });
    size_t lists = g.l.listed.size();
    check(cold.open("/saf/r0/a/a1.flac", h).cls == TreeErr::Ok && h >= 0 && g.l.listed.size() == lists + 2,
          "a cold open resolves its path by listing the tree and each parent");
    if (h >= 0)
        ::close(h);
    was = g.l.opened.size();
    check(cold.open("/saf/r0/a/none.flac", h).cls == TreeErr::Gone && g.l.listed.size() == lists + 2 &&
              g.l.opened.size() == was,
          "a name absent from a listed dir is Gone with no provider call");
    check(cold.list("/saf/r0/a/", ents).cls == TreeErr::Ok && ents.size() == 2 && cold.root("/saf/").cls == TreeErr::Ok,
          "a trailing slash names the same dir");
}

void test_branches()
{
    Rig g("branches");
    g.tree();
    std::vector<fd::TreeEnt> ents;
    auto err = [&](const std::string& path, TreeErr cls, int want) {
        TreeRes r = g.fs->list(path, ents);
        return r.cls == cls && r.err == want && ents.empty();
    };
    g.l.down = {1};
    TreeRes r = g.fs->root("/saf/r1");
    check(r.cls == TreeErr::Keep && r.err == EIO, "a provider down is Keep EIO in root");
    check(err("/saf/r1/c", TreeErr::Fail, EIO), "a provider down is Fail EIO in list");
    g.l.down.clear();
    g.l.revoked_late = {1};
    check(err("/saf/r1/c", TreeErr::Fail, EIO), "a call refused for its grant with the grant held is Fail EIO");
    g.l.revoked_late.clear();
    g.l.noclient = {1};
    check(err("/saf/r1/c", TreeErr::Keep, ENOMEDIUM), "a call with no provider is Keep ENOMEDIUM");
    g.l.noclient.clear();
    g.l.slow_root = {1};
    r = g.fs->root("/saf/r1");
    int calls = g.l.calls[1];
    check(r.cls == TreeErr::Keep && r.err == ETIMEDOUT, "a tree document past the bound is Keep ETIMEDOUT in root");
    check(err("/saf/r1/c", TreeErr::Fail, ETIMEDOUT) && g.l.calls[1] > calls,
          "a later listing of a root whose tree timed out asks the provider and classes its own result");
    g.l.slow_root.clear();
    int h = -1;
    check(g.fs->open("/saf/r1/c/c1.flac", h).cls == TreeErr::Ok && h >= 0 && g.fs->root("/saf/r1").cls == TreeErr::Ok,
          "once the provider answers in time the root opens and answers");
    if (h >= 0)
        ::close(h);
    fp::SafTreeFs cold(kVroot, g.l, [&g] { return g.l.clock; });
    g.l.stale_bad = {1};
    check(cold.list("/saf/r1/c", ents).cls == TreeErr::Ok && ents.size() == 2,
          "a snapshot state not Ok is asked again fresh, and the fresh Ok lists");
}

void test_revoked()
{
    Rig g("revoked");
    auto a = first(g);
    if (!a)
        return;
    g.l.add(g.l.at("r0/a"), "new.flac", false, flac("A New", "Album A", 60));
    g.l.revoked = {1};
    auto b = g.scan(a);
    uint32_t held = fd::not_read_count(g.st.not_read, g.st.not_read_held);
    check(b && g.st.status == ScanStatus::Done && b->tracks() == 5 && g.st.parsed == 1 && g.st.removed == 2 &&
              held == 2 && fd::not_read_has(g.st.not_read, "r1/c/c1.flac") && !has_path(*b, "r1/c/c1.flac") &&
              has_path(*b, "r0/a/new.flac"),
          "a revoked grant on r1 while r0 answers: r1 not read and its tracks dropped, r0's new file added, the scan "
          "Done (" +
              std::to_string(held) + " not read)");
    g.l.revoked = {0, 1};
    auto c = b ? g.scan(b) : nullptr;
    check(c && g.st.status == ScanStatus::Done && c->tracks() == 0 && g.st.removed == 5 &&
              fd::not_read_has(g.st.not_read, "r0/a/a1.flac") && fd::not_read_has(g.st.not_read, "r1/c/c1.flac"),
          "every grant revoked: the scan is Done with every root not read");
}

void test_unmounted()
{
    Rig g("unmounted");
    auto a = first(g);
    if (!a)
        return;
    g.l.unmounted = {1};
    auto b = g.scan(a);
    check(b && g.st.status == ScanStatus::Done && b->tracks() == 4 && g.st.removed == 2 &&
              fd::not_read_count(g.st.not_read, g.st.not_read_held) == 2 &&
              fd::not_read_has(g.st.not_read, "r1/c/c1.flac") && !has_path(*b, "r1/c/c1.flac"),
          "an unmounted volume: r1 not read and its tracks dropped, the scan Done");
    g.l.unmounted.clear();
    auto back = b ? g.scan(b) : nullptr;
    check(back && back->tracks() == 6, "premise: r1 reads again and holds its records");
    g.l.stale = {1};
    b = back ? g.scan(back) : nullptr;
    check(b && g.st.status == ScanStatus::Done && b->tracks() == 4 && g.st.removed == 2 &&
              fd::not_read_has(g.st.not_read, "r1/c/c2.flac"),
          "a volume unmounted under a listing that answers empty reads not read, never an empty listing");
}

void test_removed_folder()
{
    Rig g("removed");
    auto a = first(g);
    if (!a)
        return;
    g.l.gone.insert(g.l.trees[1]);
    auto b = g.scan(a);
    check(b && g.st.status == ScanStatus::Done && b->tracks() == 4 && g.st.removed == 2 && g.st.not_read.empty() &&
              !has_path(*b, "r1/c/c1.flac"),
          "a removed root folder is Gone and drops its records (" + std::to_string(g.st.removed) + " removed)");
}

void test_strikes()
{
    Rig g("strikes");
    auto a = first(g);
    if (!a)
        return;
    std::string dir_a = g.l.at("r0/a");
    for (bool slow : {false, true}) {
        const char* how = slow ? "a listing past the bound" : "a provider IO failure";
        (slow ? g.l.slow : g.l.io).insert(dir_a);
        for (int pass = 0; pass < 2; pass++) {
            auto b = g.scan(a);
            check(b && g.st.status == ScanStatus::Done && b->tracks() == 4 &&
                      fd::not_read_has(g.st.not_read, "r0/a/a1.flac") && !has_path(*b, "r0/a/a1.flac"),
                  std::string(how) + (pass ? " reads the dir not read again on the second scan"
                                           : " reads the dir not read and drops its tracks, the scan Done"));
        }
        g.l.slow.clear();
        g.l.io.clear();
        auto b = g.scan(a);
        check(b && g.st.status == ScanStatus::Done && g.st.not_read.empty() && has_path(*b, "r0/a/a1.flac"),
              std::string(how) + " cleared: a clean scan");
    }
}

void test_listings_only()
{
    Rig g("listings");
    auto a = first(g);
    if (!a)
        return;
    check(has_title(*a, "One") && has_title(*a, "Two"), "a cue sheet beside its file is read through the TreeFs");
    bool listed = std::all_of(g.l.opened.begin(), g.l.opened.end(),
                              [&](const std::string& id) { return g.l.handed.count(id) > 0; });
    bool trees = std::all_of(g.l.asked.begin(), g.l.asked.end(), [&](const std::string& id) {
        return std::any_of(g.l.trees.begin(), g.l.trees.end(), [&](const auto& t) { return t.second == id; });
    });
    check(listed && trees, "the scan opens only documents a listing gave and asks only for the tree documents");
    std::vector<std::string> want = {"r0/lists/l.m3u8", "r0/lists/t.m3u8"}, got = g.st.playlists;
    std::sort(got.begin(), got.end());
    check(got == want, "the playlists come from the listing, a lone tmp under its own name");
    size_t opens = g.l.opened.size(), lists = g.l.listed.size();
    fd::PlaylistSet set = fd::build_playlists(*a, g.o.data_dir, kVroot, g.st.playlists, g.fs.get());
    check(set.lists.size() == 2 && set.lists[0].name == "l" && set.lists[0].tracks.size() == 1 &&
              set.lists[1].name == "t" && set.lists[1].tracks.size() == 1,
          "playlists read through the TreeFs, the lone tmp read on Gone");
    check(g.l.opened.size() == opens + 2 && g.l.listed.size() == lists,
          "the playlist reads open the two listed files and list nothing");
}

void test_root_removal()
{
    Rig g("rootgone");
    auto a = first(g);
    if (!a)
        return;
    std::set<uint64_t> gone_ids = ids_under(*a, "r1/");
    g.l.trees.erase(1);
    auto b = g.scan(a);
    bool none = true;
    for (uint32_t i = 0; b && i < b->tracks(); i++)
        none = none && !gone_ids.count(b->track(i).id);
    check(b && g.st.status == ScanStatus::Done && gone_ids.size() == 2 && g.st.removed == 2 && none &&
              b->tracks() == 4 && ids_under(*b, "r1/").empty(),
          "a root removed drops its records and their ids");
    size_t opens = g.l.opened.size();
    int h = -1;
    check(g.fs->open("/saf/r1/c/c1.flac", h).cls == TreeErr::Keep && h < 0 && g.l.opened.size() == opens,
          "a path under a removed root reaches no provider");
}

void test_slow_root()
{
    Rig g("slowroot");
    g.tree();
    std::string tree = g.l.trees[1], c = g.l.at("r1/c");
    std::string d = g.l.add(tree, "d", true);
    g.l.add(d, "d1.flac", false, flac("D One", "Album D", 60));
    auto a = g.scan(nullptr);
    check(a && g.st.status == ScanStatus::Done && a->tracks() == 7, "the first scan lists 7 tracks");
    if (!a)
        return;
    g.l.slow = {c};
    g.l.slow_doc = {tree};
    auto b = g.scan(a);
    check(b && g.st.status == ScanStatus::Done && b->tracks() == 5 && fd::not_read_has(g.st.not_read, "r1/c/c1.flac") &&
              !has_path(*b, "r1/c/c1.flac") && has_path(*b, "r1/d/d1.flac") &&
              !fd::not_read_has(g.st.not_read, "r1/d/d1.flac"),
          "one late dir of r1 under a slow tree document reads not read, the root's other dir lists and keeps its "
          "track");
    g.l.slow.clear();
    g.l.slow_doc.clear();
    std::vector<fd::TreeEnt> ents;
    int h = -1;
    check(g.fs->list("/saf/r1/c", ents).cls == TreeErr::Ok && g.fs->open("/saf/r1/c/c1.flac", h).cls == TreeErr::Ok &&
              h >= 0,
          "once the provider answers the late dir lists and opens a track");
    if (h >= 0)
        ::close(h);
}

void test_down()
{
    Rig g("down");
    auto a = first(g);
    if (!a)
        return;
    g.l.down = {1};
    auto b = g.scan(a);
    check(b && g.st.status == ScanStatus::Done && b->tracks() == 4 &&
              fd::not_read_count(g.st.not_read, g.st.not_read_held) == 2 &&
              fd::not_read_has(g.st.not_read, "r1/c/c1.flac"),
          "every call on r1 fails: r1 not read, Done");
}

void test_empty_listing()
{
    Rig g("empty");
    auto a = first(g);
    if (!a)
        return;
    std::string dir_a = g.l.at("r0/a");
    g.l.empty_fail = {dir_a};
    auto b = g.scan(a);
    check(b && g.st.status == ScanStatus::Done && b->tracks() == 4 && fd::not_read_has(g.st.not_read, "r0/a/a1.flac") &&
              !has_path(*b, "r0/a/a1.flac"),
          "an empty listing of a dir whose mtime did not move reads not read");
    g.l.empty_fail.clear();
    auto back = b ? g.scan(b) : nullptr;
    check(back && back->tracks() == 6, "premise: r0/a reads again and holds its records");
    for (const char* n : {"r0/a/a1.flac", "r0/a/a2.flac"})
        g.l.docs.erase(g.l.at(n));
    g.l.docs[dir_a].modified_ms += 1000;
    b = back ? g.scan(back) : nullptr;
    check(b && g.st.status == ScanStatus::Done && g.st.removed == 2 && g.st.not_read.empty() &&
              !has_path(*b, "r0/a/a1.flac"),
          "an empty listing of a dir whose mtime moved drops its records");
}

void test_empty_root()
{
    Rig g("emptyroot");
    auto a = first(g);
    if (!a)
        return;
    std::string tree = g.l.trees[1];
    g.l.empty_fail = {tree};
    auto b = g.scan(a);
    check(b && g.st.status == ScanStatus::Done && b->tracks() == 4 && fd::not_read_has(g.st.not_read, "r1/c/c1.flac") &&
              !has_path(*b, "r1/c/c1.flac"),
          "an empty listing of a tree root whose mtime did not move reads not read");
    g.l.slow_doc = {tree};
    b = g.scan(a);
    check(b && g.st.status == ScanStatus::Done && b->tracks() == 4 && fd::not_read_has(g.st.not_read, "r1/c/c1.flac"),
          "an empty listing of a tree root whose document answers late reads not read");
    g.l.slow_doc.clear();
    g.l.empty_fail.clear();
    auto back = b ? g.scan(b) : nullptr;
    check(back && back->tracks() == 6, "premise: r1 reads again and holds its records");
    g.l.empty_fail = {tree};
    g.l.doc_gone = {tree};
    b = back ? g.scan(back) : nullptr;
    check(b && g.st.status == ScanStatus::Done && g.st.removed == 2 && g.st.not_read.empty() &&
              !has_path(*b, "r1/c/c1.flac"),
          "an empty listing of a tree root whose document is gone drops its records");
}

void test_no_mtime()
{
    Rig g("nomtime");
    g.tree();
    for (auto& d : g.l.docs)
        d.second.modified_ms = 0;
    auto a = g.scan(nullptr);
    check(a && g.st.status == ScanStatus::Done && a->tracks() == 6, "a provider with no LAST_MODIFIED scans");
    if (!a)
        return;
    g.l.empty_fail = {g.l.at("r0/a")};
    auto b = g.scan(a);
    check(b && g.st.status == ScanStatus::Done && g.st.removed == 2,
          "with no LAST_MODIFIED an Ok empty listing stands and drops the dir's records");
}

void a_provider_refusal_with_the_grant_held_is_not_ghosted()
{
    Rig g("refusal");
    auto a = first(g);
    if (!a)
        return;
    fp::GhostFs ghost(kVroot, *g.fs);
    ghost.set_snapshot(a);
    g.o.fs = &ghost;
    g.l.revoked_late = {0};
    auto b = g.scan(a);
    check(b && g.st.status == ScanStatus::Done && b->tracks() == 2 && fd::not_read_has(g.st.not_read, "r0/a/a1.flac") &&
              !has_path(*b, "r0/a/a1.flac") && has_path(*b, "r1/c/c1.flac"),
          "a provider's own refusal with the grant held is not ghosted: r0 reads not read and its tracks drop");
}

void a_bucket_made_after_a_listing_resolves_after_the_root_drop()
{
    Rig g("droproot");
    g.tree();
    std::string funeos = g.l.add(g.l.trees[0], ".funeos", true);
    std::string artist = g.l.add(g.l.add(funeos, "art", true), "artist", true);
    std::vector<fd::TreeEnt> ents;
    check(g.fs->list("/saf/r0/.funeos/art/artist", ents).cls == TreeErr::Ok && ents.empty(),
          "premise: a dot folder lists by name and its tier lists empty");
    g.l.add(artist, "ab", true);
    check(g.fs->list("/saf/r0/.funeos/art/artist/ab", ents).cls == TreeErr::Gone,
          "a bucket made after its parent's listing answers Gone from the cached listing");
    g.fs->drop_root(0);
    check(g.fs->list("/saf/r0/.funeos/art/artist/ab", ents).cls == TreeErr::Ok,
          "after the root's drop the new bucket resolves");
}

void test_no_roots()
{
    Rig g("noroots");
    auto s = g.scan(nullptr);
    check(s && g.st.status == ScanStatus::Done && s->tracks() == 0, "a library with no roots scans Done and empty");
}

const char* const kA1 = "/saf/r0/a/a1.flac";

int64_t size_at(Rig& g, const std::string& rel)
{
    return (int64_t)g.l.docs[g.l.at(rel)].bytes.size();
}

void remove_asks_the_provider_with_the_document_id()
{
    Rig g("rmask");
    if (!first(g))
        return;
    std::string id = g.l.at("r0/a/a1.flac");
    int rc = g.fs->unlink(kA1, size_at(g, "r0/a/a1.flac"));
    check(rc == 0 && g.l.removed == std::vector<std::string>{id} && g.l.deleted.count(id),
          "an unlink removes the track's document by its id: rc " + std::to_string(rc));
}

void a_removed_document_leaves_the_map()
{
    Rig g("rmmap");
    if (!first(g))
        return;
    int64_t size = size_at(g, "r0/a/a1.flac");
    check(g.fs->unlink(kA1, size) == 0, "premise: the first unlink is done");
    size_t asked = g.l.asked.size(), removed = g.l.removed.size();
    int rc = g.fs->unlink(kA1, size);
    check(rc == ESTALE && g.l.asked.size() == asked && g.l.removed.size() == removed,
          "a removed document leaves the map: its name again is a miss with no call, rc " + std::to_string(rc));
}

void a_failed_remove_whose_document_is_gone_counts_done()
{
    Rig g("rmlost");
    if (!first(g))
        return;
    g.l.remove_lost.insert(g.l.at("r0/a/a1.flac"));
    int rc = g.fs->unlink(kA1, size_at(g, "r0/a/a1.flac"));
    check(rc == 0, "a failed remove whose document is gone after it counts done: rc " + std::to_string(rc));
    g.l.remove_fail.insert(g.l.at("r0/a/a2.flac"));
    rc = g.fs->unlink("/saf/r0/a/a2.flac", size_at(g, "r0/a/a2.flac"));
    check(rc == EIO, "a failed remove whose document stays is kept: rc " + std::to_string(rc));
}

void a_document_gone_before_the_remove_counts_done()
{
    Rig g("rmgone");
    if (!first(g))
        return;
    int64_t size = size_at(g, "r0/a/a1.flac");
    g.l.gone.insert(g.l.at("r0/a/a1.flac"));
    int rc = g.fs->unlink(kA1, size);
    check(rc == 0 && g.l.removed.empty(), "a document gone before the remove counts done with no remove: rc " +
                                              std::to_string(rc));
    g.l.gone.clear();
    g.l.revoked = {0};
    rc = g.fs->unlink("/saf/r0/a/a2.flac", size_at(g, "r0/a/a2.flac"));
    check(rc != 0 && g.l.removed.empty(), "a revoked root keeps its file: rc " + std::to_string(rc));
}

void a_map_miss_is_kept()
{
    Rig g("rmmiss");
    if (!first(g))
        return;
    size_t asked = g.l.asked.size();
    int rc = g.fs->unlink("/saf/r0/a/zz.flac", 3);
    check(rc == ESTALE && g.l.removed.empty() && g.l.asked.size() == asked,
          "a name the map lacks is kept with no call: rc " + std::to_string(rc));
}

void a_track_document_that_became_a_folder_is_kept()
{
    Rig g("rmdir");
    if (!first(g))
        return;
    int64_t size = size_at(g, "r0/a/a1.flac");
    g.l.docs[g.l.at("r0/a/a1.flac")].dir = true;
    int rc = g.fs->unlink(kA1, size);
    check(rc == EISDIR && g.l.removed.empty(), "a document that became a folder is kept: rc " + std::to_string(rc));
}

void a_renamed_document_under_a_cached_id_is_kept()
{
    Rig g("rmname");
    if (!first(g))
        return;
    std::string id = g.l.at("r0/a/a1.flac");
    int64_t size = size_at(g, "r0/a/a1.flac");
    g.l.docs[id].name = "renamed.flac";
    int rc = g.fs->unlink(kA1, size);
    check(rc == ESTALE && g.l.removed.empty(), "a renamed document under a cached id is kept: rc " + std::to_string(rc));
}

void a_document_of_another_size_is_kept()
{
    Rig g("rmsize");
    if (!first(g))
        return;
    std::string id = g.l.at("r0/a/a1.flac");
    int64_t size = size_at(g, "r0/a/a1.flac");
    g.l.docs[id].bytes += "x";
    int rc = g.fs->unlink(kA1, size);
    check(rc == ESTALE && g.l.removed.empty(), "a document of another size is kept: rc " + std::to_string(rc));
}

void a_document_with_no_size_is_kept()
{
    Rig g("rmnosize");
    if (!first(g))
        return;
    g.l.docs[g.l.at("r0/a/a1.flac")].sized = false;
    int rc = g.fs->unlink(kA1, -1);
    check(rc == ESTALE && g.l.removed.empty(), "a document the provider gives no size is kept: rc " + std::to_string(rc));
}

void an_empty_rel_is_refused_with_no_call()
{
    Rig g("rmrel");
    if (!first(g))
        return;
    size_t asked = g.l.asked.size(), listed = g.l.listed.size();
    for (int i = 0; i < 2; i++)
        for (const char* p : {"/saf/r0", "/saf/r0/", "/saf"})
            check(g.fs->unlink(p, 0) == EPERM, std::string("an empty rel is refused: ") + p);
    check(g.l.asked.size() == asked && g.l.listed.size() == listed && g.l.removed.empty(),
          "an empty rel asks the provider nothing");
}

void access_reads_write_read_only_and_no_grant()
{
    Rig g("access");
    g.tree();
    check(g.fs->access("/saf/r0") == fp::RootAccess::Write, "a root with its grant reads write");
    g.l.readonly = {0};
    g.l.nogrant = {1};
    check(g.fs->access("/saf/r0") == fp::RootAccess::ReadOnly, "a read only root reads read only");
    check(g.fs->access("/saf/r1") == fp::RootAccess::NoGrant, "a root with no write grant reads no grant");
    check(g.fs->access("/saf") == fp::RootAccess::NoGrant && g.fs->access("/saf/r0/a") == fp::RootAccess::NoGrant,
          "a path that is no root reads no grant");
}

void release_answers_a_waiting_remove()
{
    Rig g("rmrelease");
    if (!first(g))
        return;
    int64_t size = size_at(g, "r0/a/a1.flac");
    g.l.hold_remove = true;
    int rc = -1;
    std::thread t([&] { rc = g.fs->unlink(kA1, size); });
    bool asked = false;
    {
        std::unique_lock<std::mutex> l(g.l.mu);
        asked = g.l.cv.wait_for(l, std::chrono::seconds(5), [&] { return g.l.waiting > 0; });
    }
    check(asked, "premise: the remove waits at the provider");
    g.fs->release();
    t.join();
    check(rc == ETIMEDOUT, "release answers a waiting remove and its file is kept: rc " + std::to_string(rc));
}

}

int main(int argc, char** argv)
{
    if (argc != 2) {
        printf("usage: treefs_test <scratch dir>\n");
        return 2;
    }
    std::string tmpl = std::string(argv[1]) + "/treefs-test-XXXXXX";
    std::vector<char> buf(tmpl.begin(), tmpl.end());
    buf.push_back('\0');
    if (!mkdtemp(buf.data())) {
        printf("treefs: FAIL no scratch dir in %s\n", argv[1]);
        return 1;
    }
    base_dir = buf.data();
    test_classes();
    test_branches();
    test_revoked();
    test_unmounted();
    test_removed_folder();
    test_strikes();
    test_listings_only();
    test_root_removal();
    test_slow_root();
    test_down();
    test_empty_listing();
    test_empty_root();
    test_no_mtime();
    a_provider_refusal_with_the_grant_held_is_not_ghosted();
    a_bucket_made_after_a_listing_resolves_after_the_root_drop();
    test_no_roots();
    remove_asks_the_provider_with_the_document_id();
    a_removed_document_leaves_the_map();
    a_failed_remove_whose_document_is_gone_counts_done();
    a_document_gone_before_the_remove_counts_done();
    a_map_miss_is_kept();
    a_track_document_that_became_a_folder_is_kept();
    a_renamed_document_under_a_cached_id_is_kept();
    a_document_of_another_size_is_kept();
    a_document_with_no_size_is_kept();
    an_empty_rel_is_refused_with_no_call();
    access_reads_write_read_only_and_no_grant();
    release_answers_a_waiting_remove();
    std::filesystem::remove_all(base_dir);
    if (!failed)
        printf("treefs: ok\n");
    return failed;
}
