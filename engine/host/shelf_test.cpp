#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <ftw.h>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <sys/stat.h>
#include <thread>
#include <unistd.h>
#include <vector>

#include "../funeos/player/lib/lrcstore.h"
#include "../funeos/player/lib/m3u.h"
#include "../funeos/player/lib/util.h"
#include "shelf.h"

namespace w = fp::w;

namespace {

int failed = 0;
std::string g_fixtures;

void expect(bool ok, const std::string& what)
{
    if (!ok) {
        printf("shelf: FAIL %s\n", what.c_str());
        failed = 1;
    }
}

constexpr int64_t kNsPerMs = 1000000;
constexpr int64_t kLeaseMs = 5000;

bool copy_file(const std::string& from, const std::string& to)
{
    FILE* in = fopen(from.c_str(), "rb");
    if (!in)
        return false;
    FILE* out = fopen(to.c_str(), "wb");
    if (!out) {
        fclose(in);
        return false;
    }
    char buf[65536];
    size_t n;
    while ((n = fread(buf, 1, sizeof buf, in)) > 0)
        fwrite(buf, 1, n, out);
    fclose(in);
    return fclose(out) == 0;
}

int remove_one(const char* path, const struct stat*, int, struct FTW*)
{
    return ::remove(path);
}

uint32_t crc32_of(const uint8_t* p, size_t n, uint32_t c = 0)
{
    c = ~c;
    for (size_t i = 0; i < n; i++) {
        c ^= p[i];
        for (int k = 0; k < 8; k++)
            c = c & 1 ? 0xEDB88320u ^ (c >> 1) : c >> 1;
    }
    return ~c;
}

void be32_put(std::vector<uint8_t>& b, uint32_t v)
{
    for (int k = 3; k >= 0; k--)
        b.push_back(uint8_t(v >> (8 * k)));
}

void png_chunk(std::vector<uint8_t>& b, const char* type, const std::vector<uint8_t>& data)
{
    be32_put(b, uint32_t(data.size()));
    std::vector<uint8_t> body(type, type + 4);
    body.insert(body.end(), data.begin(), data.end());
    b.insert(b.end(), body.begin(), body.end());
    be32_put(b, crc32_of(body.data(), body.size()));
}

std::vector<uint8_t> png(int w, int h)
{
    std::vector<uint8_t> raw;
    for (int y = 0; y < h; y++) {
        raw.push_back(0);
        for (int x = 0; x < w; x++)
            raw.push_back(uint8_t((x + y) & 0xFF));
    }
    std::vector<uint8_t> z{0x78, 0x01};
    for (size_t at = 0; at < raw.size() || at == 0;) {
        size_t n = std::min<size_t>(raw.size() - at, 65535);
        z.push_back(at + n == raw.size() ? 1 : 0);
        z.push_back(uint8_t(n));
        z.push_back(uint8_t(n >> 8));
        z.push_back(uint8_t(~n));
        z.push_back(uint8_t(~n >> 8));
        z.insert(z.end(), raw.begin() + long(at), raw.begin() + long(at + n));
        at += n;
        if (n == 0)
            break;
    }
    uint32_t a = 1, b = 0;
    for (uint8_t c : raw) {
        a = (a + c) % 65521;
        b = (b + a) % 65521;
    }
    be32_put(z, b << 16 | a);
    std::vector<uint8_t> out{0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    std::vector<uint8_t> ihdr;
    be32_put(ihdr, uint32_t(w));
    be32_put(ihdr, uint32_t(h));
    ihdr.insert(ihdr.end(), {8, 0, 0, 0, 0});
    png_chunk(out, "IHDR", ihdr);
    png_chunk(out, "IDAT", z);
    png_chunk(out, "IEND", {});
    return out;
}

bool png_size(const std::vector<uint8_t>& b, int& w, int& h)
{
    if (b.size() < 24 || memcmp(b.data() + 12, "IHDR", 4) != 0)
        return false;
    auto be = [&](size_t i) { return int(uint32_t(b[i]) << 24 | uint32_t(b[i + 1]) << 16 | uint32_t(b[i + 2]) << 8 | b[i + 3]); };
    w = be(16);
    h = be(20);
    return true;
}

int png_short(const std::vector<uint8_t>& b)
{
    int w = 0, h = 0;
    return png_size(b, w, h) ? std::min(w, h) : -1;
}

int png_long(const std::vector<uint8_t>& b)
{
    int w = 0, h = 0;
    return png_size(b, w, h) ? std::max(w, h) : -1;
}

void id3_frame(std::vector<uint8_t>& b, const char* id, const std::vector<uint8_t>& data)
{
    b.insert(b.end(), id, id + 4);
    be32_put(b, uint32_t(data.size()));
    b.push_back(0);
    b.push_back(0);
    b.insert(b.end(), data.begin(), data.end());
}

std::vector<uint8_t> text_frame(const std::string& s)
{
    std::vector<uint8_t> d{0};
    d.insert(d.end(), s.begin(), s.end());
    return d;
}

bool id3_mp3(const std::string& from, const std::string& to, const std::vector<uint8_t>& frames)
{
    uint32_t n = uint32_t(frames.size());
    std::vector<uint8_t> tag{'I', 'D', '3', 3, 0, 0, uint8_t(n >> 21 & 0x7F), uint8_t(n >> 14 & 0x7F),
                             uint8_t(n >> 7 & 0x7F), uint8_t(n & 0x7F)};
    tag.insert(tag.end(), frames.begin(), frames.end());
    std::vector<uint8_t> body;
    if (!fd::read_file(from, body, 1u << 20))
        return false;
    tag.insert(tag.end(), body.begin(), body.end());
    return fd::write_atomic(to, tag.data(), tag.size());
}

bool tagged_mp3(const std::string& from, const std::string& to, const std::string& album,
                const std::vector<uint8_t>& pic, const std::string& mime = "image/png")
{
    std::vector<uint8_t> frames;
    id3_frame(frames, "TIT2", text_frame(album + " song"));
    id3_frame(frames, "TPE1", text_frame("Tester"));
    id3_frame(frames, "TALB", text_frame(album));
    if (!pic.empty()) {
        std::vector<uint8_t> d{0};
        d.insert(d.end(), mime.begin(), mime.end());
        d.insert(d.end(), {0, 3, 0});
        d.insert(d.end(), pic.begin(), pic.end());
        id3_frame(frames, "APIC", d);
    }
    return id3_mp3(from, to, frames);
}

bool artists_mp3(const std::string& to, const std::string& title, const std::string& artist, const std::string& mbid)
{
    std::vector<uint8_t> frames;
    id3_frame(frames, "TIT2", text_frame(title));
    id3_frame(frames, "TPE1", text_frame(artist));
    if (!mbid.empty()) {
        std::vector<uint8_t> d = text_frame("MusicBrainz Artist Id");
        d.push_back(0);
        d.insert(d.end(), mbid.begin(), mbid.end());
        id3_frame(frames, "TXXX", d);
    }
    return id3_mp3(g_fixtures + "/m44.mp3", to, frames);
}

bool write_bytes(const std::string& path, const std::vector<uint8_t>& b)
{
    return fd::write_atomic(path, b.data(), b.size());
}

std::vector<uint8_t> read_art(fp::ArtFd a)
{
    std::vector<uint8_t> out;
    if (a.fd < 0)
        return out;
    struct stat sb;
    int64_t n = a.length >= 0 ? a.length : fstat(a.fd, &sb) == 0 ? int64_t(sb.st_size) - a.offset : 0;
    out.resize(size_t(std::max<int64_t>(n, 0)));
    size_t got = 0;
    while (got < out.size()) {
        ssize_t r = pread(a.fd, out.data() + got, out.size() - got, off_t(a.offset + int64_t(got)));
        if (r <= 0)
            break;
        got += size_t(r);
    }
    out.resize(got);
    ::close(a.fd);
    return out;
}

struct Rig {
    std::string root, files, cache, tree;
    std::atomic<int64_t> now{1};
    fd::Persist persist;
    std::unique_ptr<fp::Shelf> shelf;
    std::atomic<int> scaled{0}, asked{0};
    std::atomic<bool> failing{false};
    std::mutex hold_mu;
    std::condition_variable hold_cv;
    bool held = false;
    std::function<void(uint32_t)> on_drop;
    std::function<void(fp::ShelfConfig&)> tune;

    explicit Rig(std::function<void(fp::ShelfConfig&)> tune0 = {}) : tune(std::move(tune0))
    {
        const char* tmp = getenv("TMPDIR");
        std::string t = std::string(tmp && *tmp ? tmp : "/tmp") + "/shelf.XXXXXX";
        std::vector<char> name(t.begin(), t.end());
        name.push_back(0);
        if (!mkdtemp(name.data()))
            return;
        root = name.data();
        files = root + "/files";
        cache = root + "/cache";
        tree = root + "/tree";
        for (const std::string& d : {files, cache, tree, tree + "/r0", tree + "/r0/Tones", tree + "/r1", tree + "/r1/More"})
            mkdir(d.c_str(), 0755);
        copy_file(g_fixtures + "/m44.mp3", tree + "/r0/Tones/01 a.mp3");
        copy_file(g_fixtures + "/s48v.mp3", tree + "/r0/Tones/02 b.mp3");
        copy_file(g_fixtures + "/m22.mp3", tree + "/r1/More/03 c.mp3");
        persist.start();
        open();
    }
    ~Rig()
    {
        shelf.reset();
        persist.stop();
        if (!root.empty())
            nftw(root.c_str(), remove_one, 16, FTW_DEPTH | FTW_PHYS);
    }
    void hold(bool on)
    {
        {
            std::lock_guard<std::mutex> l(hold_mu);
            held = on;
        }
        hold_cv.notify_all();
    }
    void open()
    {
        fp::ShelfConfig c;
        c.dir = files;
        c.cache = cache;
        c.tree = tree;
        c.lease_ms = kLeaseMs;
        c.clock = [this]() { return now.load(); };
        c.open = [](const std::string& path) {
            return path.find("/../") == std::string::npos ? ::open(path.c_str(), O_RDONLY | O_CLOEXEC) : -1;
        };
        c.scale = [this](int f, int64_t off, int64_t len, int side, std::vector<uint8_t>& out) {
            asked++;
            {
                std::unique_lock<std::mutex> l(hold_mu);
                hold_cv.wait(l, [this]() { return !held; });
            }
            if (failing)
                return fp::Scaled::Failed;
            size_t head = size_t(std::min<int64_t>(len, 4096));
            std::vector<uint8_t> b(head);
            int w = 0, h = 0;
            if (pread(f, b.data(), b.size(), off_t(off)) != ssize_t(b.size()) || !png_size(b, w, h))
                return fp::Scaled::Undecodable;
            if (std::min(w, h) <= side)
                return fp::Scaled::Fits;
            scaled++;
            int m = std::min(w, h);
            out = png(int(std::lround(double(w) * side / m)), int(std::lround(double(h) * side / m)));
            return fp::Scaled::Copy;
        };
        c.drop_root = [this](uint32_t root) {
            if (on_drop)
                on_drop(root);
        };
        if (tune)
            tune(c);
        shelf = std::make_unique<fp::Shelf>(std::move(c));
        expect(shelf->start(&persist), "the shelf starts");
    }
    fp::ArtFd art(const w::ArtRef& ref, int side)
    {
        fp::ArtFd a;
        expect(shelf->art(gen(), ref, side, a), "art on the current generation");
        return a;
    }
    uint32_t gen() { return shelf->generation(); }
    w::Page page(uint32_t g, w::Listing::Tag tag, int64_t id = 0)
    {
        w::Query q;
        q.tag = w::Query::Rows;
        q.listing.tag = tag;
        q.listing.id = id;
        q.count = 100;
        w::Answer a;
        if (!shelf->answer(g, q, a) || !a.page.on)
            return w::Page{};
        return a.page.v;
    }
    bool songs(int32_t total)
    {
        auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
        while (std::chrono::steady_clock::now() < until) {
            shelf->take();
            if (page(gen(), w::Listing::Songs).total == total)
                return true;
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
        }
        return false;
    }
    bool add(const std::string& name, int32_t total)
    {
        return shelf->add_root("content://tree/primary%3AMusic%2F" + name).tag == w::Reply::Done && songs(total);
    }
    int64_t item(size_t i) { return shelf->items()[i].value; }
    bool flag(w::Query::Tag tag, w::Kind kind, int64_t id)
    {
        w::Query q;
        q.tag = tag;
        q.kind = kind;
        q.id = id;
        w::Answer a;
        return shelf->answer(gen(), q, a) && a.flag;
    }
    int32_t offset(int64_t id)
    {
        w::Query q;
        q.tag = w::Query::Offset;
        q.id = id;
        w::Answer a;
        return shelf->answer(gen(), q, a) ? a.number : -1;
    }
    std::vector<int64_t> ids(const w::Page& p)
    {
        std::vector<int64_t> out;
        for (const w::Row& r : p.rows)
            out.push_back(r.id);
        return out;
    }
};

void pins_revise_and_prune_at_a_new_generation()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    w::Page albums = r.page(r.gen(), w::Listing::Albums);
    expect(!albums.rows.empty(), "an album");
    if (albums.rows.empty())
        return;
    int64_t album = albums.rows[0].id;
    int64_t rev = r.item(3);
    r.shelf->pin(w::Kind::Album, album, true);
    expect(r.item(3) == rev + 1 && r.flag(w::Query::Pinned, w::Kind::Album, album), "a pin revises");
    r.shelf->pin(w::Kind::Album, album, true);
    expect(r.item(3) == rev + 1, "a second pin of the same album changes nothing");
    expect(!r.flag(w::Query::Pinned, w::Kind::Artist, album), "pins are kept apart by kind");
    w::Page pins = r.page(r.gen(), w::Listing::Pins);
    expect(pins.total == 1 && pins.revision == rev + 1 && r.ids(pins) == std::vector<int64_t>{album}, "pins page");
    r.shelf->pin(w::Kind::Album, album, false);
    expect(r.item(3) == rev + 2 && !r.flag(w::Query::Pinned, w::Kind::Album, album), "an unpin revises");
    r.shelf->pin(w::Kind::Album, album, true);
    std::string cue =
        "TITLE \"More\"\nFILE \"03 c.mp3\" MP3\n  TRACK 01 AUDIO\n    TITLE \"c\"\n    INDEX 01 00:00:00\n";
    expect(write_bytes(r.tree + "/r1/More/03 c.cue", std::vector<uint8_t>(cue.begin(), cue.end())),
           "a cue sheet gives the second root's song its own album");
    expect(r.add("More", 3), "a second root keeps the library holding tracks");
    std::vector<int64_t> both = r.ids(r.page(r.gen(), w::Listing::Albums));
    expect(both.size() == 2 && std::count(both.begin(), both.end(), album) == 1,
           "premise: the second root's song is another album, " + std::to_string(both.size()) + " albums");
    uint32_t g = r.gen();
    uint32_t gone = 0;
    r.shelf->remove_root("content://tree/primary%3AMusic%2FTones", gone);
    expect(gone == 0 && r.songs(1) && r.gen() > g, "the root goes at a new generation");
    std::vector<int64_t> left = r.ids(r.page(r.gen(), w::Listing::Albums));
    expect(left.size() == 1 && std::count(left.begin(), left.end(), album) == 0,
           "premise: the gone root's album leaves the albums, " + std::to_string(left.size()) + " albums");
    expect(!r.flag(w::Query::Pinned, w::Kind::Album, album) && r.item(3) == rev + 4, "the gone album's pin is pruned");
}

void history_is_newest_first_and_revises()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.size() != 2)
        return;
    int64_t rev = r.item(3);
    fd::PlayEntry e;
    e.track = uint64_t(songs[0]);
    r.shelf->played(e);
    e.track = uint64_t(songs[1]);
    r.shelf->played(e);
    e.track = uint64_t(songs[0]);
    r.shelf->played(e);
    w::Page h = r.page(r.gen(), w::Listing::History);
    expect(r.ids(h) == std::vector<int64_t>{songs[0], songs[1]}, "a replay moves the track to the front");
    expect(r.item(3) == rev + 3 && h.revision == rev + 3, "every play revises Quickplay");
}

bool durable(Rig& r, size_t n, w::Plays& p)
{
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(5);
    while (std::chrono::steady_clock::now() < until) {
        r.shelf->log_tick(r.now.load() / kNsPerMs);
        r.shelf->plays(0, 0, p);
        if (!p.more && p.plays.size() == n)
            return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
    }
    return false;
}

void plays_come_after_the_cursor_of_their_log_once_durable()
{
    Rig r;
    for (uint64_t t = 11; t <= 13; t++) {
        fd::PlayEntry e;
        e.track = t;
        e.timed = true;
        e.has_zone = true;
        e.zone_s = 0;
        e.start_local_s = int64_t(1700000000 + t);
        e.dur_ms = 200000;
        e.track_no = uint16_t(t - 10);
        e.title = "song " + std::to_string(t);
        e.artist = "Aster / Brook";
        e.artists = {"Aster", "Brook"};
        e.album = "Amber Field";
        r.shelf->log_append(e);
    }
    w::Plays p;
    expect(durable(r, 3, p), "three plays served once durable");
    if (p.plays.size() != 3)
        return;
    expect(p.log != 0 && p.plays[0].seq == 1 && p.plays[2].seq == 3, "plays carry their log and sequence");
    const w::Play& a = p.plays[0];
    expect(a.start_s.on && a.start_s.v == 1700000011 && a.zone_s.on && a.zone_s.v == 0 && a.dur_ms == 200000 &&
               a.track_no == 1 && a.title == "song 11" && a.artist == "Aster / Brook" &&
               a.artists == std::vector<std::string>{"Aster", "Brook"} && a.album == "Amber Field" && a.album_artist.empty(),
           "a play keeps its entry fields");
    w::Plays after;
    r.shelf->plays(p.log, 2, after);
    expect(after.log == p.log && after.plays.size() == 1 && after.plays[0].seq == 3, "the cursor of the same log skips the plays up to it");
    r.shelf->plays(p.log + 1, 2, after);
    expect(after.plays.size() == 3, "a cursor of another log reads every play");
    r.shelf.reset();
    r.open();
    w::Plays again;
    r.shelf->plays(p.log, 0, again);
    expect(again.log == p.log && again.plays.size() == 3 && again.plays[1].title == "song 12", "the plays and their log survive a restart");
}

bool put_text(const std::string& path, const std::string& text)
{
    for (size_t at = path.find('/', 1); at != std::string::npos; at = path.find('/', at + 1))
        mkdir(path.substr(0, at).c_str(), 0755);
    return write_bytes(path, std::vector<uint8_t>(text.begin(), text.end()));
}

std::string lyric(Rig& r, int64_t id)
{
    w::Query q;
    q.tag = w::Query::LyricText;
    q.id = id;
    w::Answer a;
    return r.shelf->answer(r.gen(), q, a) && a.text.on ? a.text.v : std::string("none");
}

std::string path_of(Rig& r, int64_t id)
{
    w::Query q;
    q.tag = w::Query::Info;
    q.id = id;
    w::Answer a;
    return r.shelf->answer(r.gen(), q, a) && a.info.on ? a.info.v.path : std::string();
}

bool ends(const std::string& s, const std::string& tail)
{
    return s.size() >= tail.size() && s.compare(s.size() - tail.size(), tail.size(), tail) == 0;
}

bool lyric_mp3(const std::string& from, const std::string& to, const std::string& lyric)
{
    std::vector<uint8_t> frames;
    id3_frame(frames, "TIT2", text_frame("tag song"));
    id3_frame(frames, "TPE1", text_frame("Tester"));
    std::vector<uint8_t> d{0, 'e', 'n', 'g', 0};
    d.insert(d.end(), lyric.begin(), lyric.end());
    id3_frame(frames, "USLT", d);
    uint32_t n = uint32_t(frames.size());
    std::vector<uint8_t> tag{'I', 'D', '3', 3, 0, 0, uint8_t(n >> 21 & 0x7F), uint8_t(n >> 14 & 0x7F),
                             uint8_t(n >> 7 & 0x7F), uint8_t(n & 0x7F)};
    tag.insert(tag.end(), frames.begin(), frames.end());
    std::vector<uint8_t> body;
    if (!fd::read_file(from, body, 1u << 20))
        return false;
    tag.insert(tag.end(), body.begin(), body.end());
    return fd::write_atomic(to, tag.data(), tag.size());
}

int64_t titled(const w::Page& p, const std::string& title)
{
    for (const w::Row& row : p.rows)
        if (row.title == title)
            return row.id;
    return 0;
}

void lyrics_take_the_beside_lrc_the_tag_and_the_store_in_funeos_order()
{
    Rig r;
    mkdir((r.tree + "/r0/Lyr").c_str(), 0755);
    mkdir((r.tree + "/r0/Cue").c_str(), 0755);
    expect(lyric_mp3(g_fixtures + "/m44.mp3", r.tree + "/r0/Lyr/c.mp3", "[00:00.30]tag line\n"), "a copy with a lyric tag");
    expect(copy_file(g_fixtures + "/m44.mp3", r.tree + "/r0/Cue/disc.mp3"), "the cue audio");
    expect(put_text(r.tree + "/r0/Cue/disc.cue", "FILE \"disc.mp3\" MP3\n  TRACK 01 AUDIO\n    TITLE \"cue one\"\n    INDEX 01 "
                                                 "00:00:00\n  TRACK 02 AUDIO\n    TITLE \"cue two\"\n    INDEX 01 00:00:30\n"),
           "the cue sheet");
    expect(put_text(r.tree + "/r0/Cue/disc.lrc", "[00:00.20]one\n[00:00.50]two <00:00.70>words\n"), "the disc lrc");
    expect(r.add("Tones", 5), "five songs scanned");
    w::Page all = r.page(r.gen(), w::Listing::Songs);
    int64_t a = 0, b = 0;
    for (const w::Row& row : all.rows) {
        if (ends(path_of(r, row.id), "/Tones/01 a.mp3"))
            a = row.id;
        if (ends(path_of(r, row.id), "/Tones/02 b.mp3"))
            b = row.id;
    }
    int64_t c = titled(all, "tag song"), one = titled(all, "cue one"), two = titled(all, "cue two");
    expect(a && b && c && one && two, "the songs by path and title");
    if (!a || !b || !c || !one || !two)
        return;
    expect(lyric(r, a) == "none" && lyric(r, b) == "none", "no lyrics before any source");
    const std::string plain = "first words\nsecond words\n", stored = "[00:01.00]stored line\n", beside = "[00:02.00]beside line\n";
    expect(r.shelf->lyric_put(a, plain) == int(fd::LrcCode::Ok), "a plain store copy put");
    expect(lyric(r, a) == plain, "a plain store copy alone is served");
    expect(put_text(r.tree + "/r0/Tones/01 a.lrc", beside), "a synced beside lrc written");
    expect(lyric(r, a) == beside, "a synced beside lrc goes before the store");
    expect(put_text(r.tree + "/r0/Tones/02 b.lrc", plain), "a plain beside lrc written");
    expect(lyric(r, b) == plain, "a plain beside lrc alone is served");
    expect(r.shelf->lyric_put(b, stored) == int(fd::LrcCode::Ok), "a synced store copy put");
    expect(lyric(r, b) == stored, "a synced store copy goes before a plain beside lrc");
    expect(r.shelf->lyric_put(b, plain) == int(fd::LrcCode::Synced) && lyric(r, b) == stored, "a plain copy never replaces a synced one");
    expect(lyric(r, c).find("tag line") != std::string::npos, "a synced lyric tag is served");
    expect(r.shelf->lyric_put(c, stored) == int(fd::LrcCode::Ok), "a store copy beside the tag put");
    expect(put_text(r.tree + "/r0/Lyr/c.lrc", plain), "a plain beside lrc beside the tag written");
    expect(lyric(r, c).find("tag line") != std::string::npos, "a synced tag goes before a plain beside lrc and the store");
    expect(lyric(r, one) == "[00:00.200]one\n", "the first cue track takes the lines of its span");
    expect(lyric(r, two) == "[00:00.000]one\n[00:00.100]two <00:00.300>words\n",
           "the second cue track takes its span rebased, the line before it carried to 0, its word timing kept");
    expect(r.shelf->lyric_put(0x7fffffffffffffffLL, stored) == int(fd::LrcCode::BadValue), "a track not in the library takes no copy");
}

void favorites_are_newest_first_and_revise()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.size() != 2)
        return;
    int64_t rev = r.item(4);
    expect(r.shelf->toggle_favorite(songs[0]).flag, "a toggle on adds");
    expect(r.shelf->toggle_favorite(songs[1]).flag, "a second favorite");
    w::Page f = r.page(r.gen(), w::Listing::Favorites);
    expect(r.ids(f) == std::vector<int64_t>{songs[1], songs[0]} && f.revision == rev + 2, "favorites newest first");
    expect(r.flag(w::Query::Favorite, w::Kind::Song, songs[0]), "has reads the favorite");
    w::Reply none = r.shelf->toggle_favorite(songs[0] ^ 0x5a5a);
    expect(!none.flag && r.item(4) == rev + 2, "a track not in the library changes nothing");
    expect(!r.shelf->toggle_favorite(songs[0]).flag && r.item(4) == rev + 3, "a toggle off removes");
    expect(r.ids(r.page(r.gen(), w::Listing::Favorites)) == std::vector<int64_t>{songs[1]}, "one favorite left");
}

void favorites_add_the_batch_first_and_edit_by_row()
{
    Rig r;
    expect(r.add("Tones", 2) && r.add("More", 3), "three songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.size() != 3)
        return;
    r.shelf->toggle_favorite(songs[2]);
    int64_t rev = r.item(4);
    w::Reply added = r.shelf->favorites_add(
        {uint64_t(songs[0]), uint64_t(songs[2]), uint64_t(songs[0]), uint64_t(songs[1])});
    w::Page f = r.page(r.gen(), w::Listing::Favorites);
    expect(added.tag == w::Reply::Id && added.value == 2 && f.revision == rev + 1, "two added, one revision");
    expect(r.ids(f) == std::vector<int64_t>{songs[0], songs[1], songs[2]}, "the batch in its order before the old favorite");
    expect(r.shelf->favorites_add({uint64_t(songs[1])}).value == 0 && r.item(4) == rev + 1, "a present track adds nothing");
    expect(r.shelf->favorites_move(0, 2, f.revision + 1).tag == w::Reply::Stale, "a move at another revision is stale");
    expect(r.shelf->favorites_move(0, 2, f.revision).tag == w::Reply::Done, "a move at the read revision");
    w::Page m = r.page(r.gen(), w::Listing::Favorites);
    expect(r.ids(m) == std::vector<int64_t>{songs[1], songs[2], songs[0]} && m.revision == f.revision + 1, "moved");
    expect(r.shelf->favorites_remove(0, f.revision).tag == w::Reply::Stale, "a remove at the old revision is stale");
    expect(r.shelf->favorites_remove(1, m.revision).tag == w::Reply::Done, "a remove at the read revision");
    expect(r.ids(r.page(r.gen(), w::Listing::Favorites)) == std::vector<int64_t>{songs[1], songs[0]}, "row 1 removed");
}

void create_names_the_lowest_free_playlist_number()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.empty())
        return;
    std::vector<uint64_t> one{uint64_t(songs[0])};
    int64_t rev = r.item(5);
    w::Reply none = r.shelf->create_list({});
    expect(none.tag == w::Reply::Flag && !none.flag && r.item(5) == rev, "a create with no track makes nothing");
    int64_t a = r.shelf->create_list(one).value;
    int64_t b = r.shelf->create_list(one).value;
    expect(a != b && r.item(5) == rev + 2, "two lists, two revisions");
    expect(r.page(r.gen(), w::Listing::PlaylistTracks, a).total == 1, "a new list holds its track");
    bool deleted = false;
    r.shelf->delete_list(a, &deleted);
    int64_t c = r.shelf->create_list(one).value;
    expect(c != a && c != b, "a list id is never reused");
    w::Page lists = r.page(r.gen(), w::Listing::Playlists);
    std::vector<std::string> names;
    for (const w::Row& row : lists.rows)
        names.push_back(row.title);
    expect(names.size() == 2 && std::count(names.begin(), names.end(), "playlist 1") == 1 &&
               std::count(names.begin(), names.end(), "playlist 2") == 1,
           "the new list takes playlist 1 again");
}

void list_edits_take_the_revision_with_its_generation()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.size() != 2)
        return;
    int64_t id = r.shelf->create_list({uint64_t(songs[0])}).value;
    r.shelf->list_add(id, {uint64_t(songs[1])});
    w::Page p = r.page(r.gen(), w::Listing::PlaylistTracks, id);
    expect(p.total == 2 && (p.revision >> fp::kListShift) == int64_t(r.gen()), "the revision holds the generation");
    expect(r.shelf->list_remove(id, 0, p.revision + 1).tag == w::Reply::Stale, "a remove at another revision is stale");
    expect(r.shelf->list_move(id, 0, 1, p.revision).tag == w::Reply::Done, "a move at the read revision");
    w::Page q = r.page(r.gen(), w::Listing::PlaylistTracks, id);
    expect(r.ids(q) == std::vector<int64_t>{songs[1], songs[0]} && q.revision != p.revision, "moved, revised");
    expect(r.shelf->list_remove(id, 0, p.revision).tag == w::Reply::Stale, "the old revision is stale after the move");
    uint32_t g = r.gen();
    expect(r.add("More", 3) && r.gen() > g, "a new root makes a new generation");
    expect(r.shelf->list_remove(id, 0, q.revision).tag == w::Reply::Stale,
           "a revision read before the new generation is stale after it");
    w::Page n = r.page(r.gen(), w::Listing::PlaylistTracks, id);
    expect((n.revision >> fp::kListShift) == int64_t(r.gen()) && r.shelf->list_remove(id, 0, n.revision).tag ==
                                                                        w::Reply::Done,
           "a remove at the new revision");
    expect(r.ids(r.page(r.gen(), w::Listing::PlaylistTracks, id)) == std::vector<int64_t>{songs[0]}, "one left");
}

bool lists_shown(Rig& r, size_t n)
{
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    while (std::chrono::steady_clock::now() < until) {
        r.shelf->take();
        if (r.page(r.gen(), w::Listing::Playlists).rows.size() == n)
            return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
    }
    return false;
}

void playlists_take_the_merge_order()
{
    Rig r;
    mkdir((r.tree + "/r0/Lists").c_str(), 0755);
    bool written = true;
    for (const char* name : {"apple", "Fern", "SAME", "~tilde", "\xc3\x89" "clair", "\xe3\x81\x8b", "\xe3\x82\xa2"})
        written = written && put_text(r.tree + "/r0/Lists/" + name + ".m3u8", "../Tones/01 a.mp3\n");
    expect(written, "seven tree lists written");
    r.shelf.reset();
    w::Writer o;
    o.i64(1);
    o.i64(3);
    o.i32(2);
    for (int64_t id : {2, 1}) {
        o.i64(id);
        o.str("same");
        o.i64(1);
        o.i32(0);
    }
    std::vector<uint8_t> b = fp::seal_store(o);
    expect(write_bytes(r.files + "/lists.bin", b), "two user lists of one name written");
    r.open();
    expect(r.add("Tones", 2) && lists_shown(r, 9), "seven tree lists and two user lists");
    std::vector<std::string> names;
    std::vector<int64_t> ids;
    for (const w::Row& row : r.page(r.gen(), w::Listing::Playlists).rows) {
        names.push_back(fd::m3u_fold(row.title));
        ids.push_back(row.id);
    }
    std::vector<std::string> want{"~tilde", "apple", "\xc3\x89" "clair", "fern", "same", "same", "same", "\xe3\x82\xa2",
                                  "\xe3\x81\x8b"};
    expect(names == want, "folded names by section key");
    expect(ids.size() == 9 && ids[4] != 1 && ids[4] != 2 && ids[5] == 1 && ids[6] == 2,
           "a tree list before the user lists of its name, those by id");
}

int64_t list_named(Rig& r, const std::string& name, bool& writable)
{
    for (const w::Row& row : r.page(r.gen(), w::Listing::Playlists).rows)
        if (row.title == name) {
            writable = row.writable;
            return row.id;
        }
    return 0;
}

bool settled(Rig& r)
{
    uint64_t seq = r.persist.call([]() {});
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(5);
    while (std::chrono::steady_clock::now() < until) {
        if (r.persist.done_below() > seq)
            return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
    }
    return false;
}

size_t edit_files(Rig& r)
{
    size_t n = 0;
    expect(settled(r), "the writes land");
    if (DIR* d = opendir((r.files + "/trees").c_str())) {
        while (dirent* e = readdir(d))
            n += e->d_name[0] != '.';
        closedir(d);
    }
    return n;
}

std::string text_of(const std::string& path)
{
    std::vector<uint8_t> b;
    fd::read_file(path, b, 1u << 20);
    return std::string(b.begin(), b.end());
}

void tree_lists_are_read_and_their_edits_go_to_the_files_dir()
{
    Rig r;
    std::string mix = "../Tones/01 a.mp3\n../Tones/02 b.mp3\n";
    mkdir((r.tree + "/r0/Lists").c_str(), 0755);
    expect(put_text(r.tree + "/r0/Lists/mix.m3u8", mix) && put_text(r.tree + "/r0/Lists/old.m3u", "../Tones/02 b.mp3\n") &&
               put_text(r.tree + "/r0/Lists/tmp.m3u8.tmp", "../Tones/02 b.mp3\n") &&
               put_text(r.tree + "/r0/Playlists/favorites.m3u8", "../Tones/01 a.mp3\n"),
           "four tree lists written");
    expect(r.add("Tones", 2) && lists_shown(r, 3), "two songs and three tree lists, the favorites file not among them");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.size() == 2 && !ends(path_of(r, songs[0]), "01 a.mp3"))
        std::swap(songs[0], songs[1]);
    bool mix_w = false, old_w = true;
    int64_t m = list_named(r, "mix", mix_w), o = list_named(r, "old", old_w);
    expect(m && o && mix_w && !old_w, "the m3u8 list is writable, the m3u list is not");
    bool fav_w = false;
    expect(list_named(r, "favorites", fav_w) == 0, "the tree's Playlists/favorites.m3u8 is no list");
    if (songs.size() != 2 || !m || !o)
        return;
    int64_t base = int64_t(r.gen()) << fp::kListShift;
    w::Page p = r.page(r.gen(), w::Listing::PlaylistTracks, m);
    expect(r.ids(p) == songs && p.revision == base && r.item(5) == 0, "the tree list rows at its generation, revision 0");
    expect(r.shelf->list_move(m, 0, 1, p.revision + 1).tag == w::Reply::Stale, "a move at another revision is stale");
    expect(r.shelf->list_move(m, 0, 1, p.revision).tag == w::Reply::Done, "a move at the read revision");
    w::Page q = r.page(r.gen(), w::Listing::PlaylistTracks, m);
    expect(r.ids(q) == std::vector<int64_t>{songs[1], songs[0]} && q.revision == (base | 1) && r.item(5) == 1,
           "moved, the list at revision 1 and the playlists at 1");
    expect(r.shelf->list_remove(m, 0, p.revision).tag == w::Reply::Stale, "the old revision is stale after the move");
    expect(text_of(r.tree + "/r0/Lists/mix.m3u8") == mix && edit_files(r) == 1,
           "the tree file is unchanged and the edit is one file in the files dir");
    r.shelf->list_add(m, {uint64_t(songs[0])});
    w::Page added = r.page(r.gen(), w::Listing::PlaylistTracks, m);
    expect(r.ids(added) == std::vector<int64_t>{songs[1], songs[0], songs[0]} && added.revision == (base | 2) &&
               r.item(5) == 2,
           "a song appended at revision 2");
    bool tmp_w = false;
    int64_t t = list_named(r, "tmp", tmp_w);
    expect(t && tmp_w && r.shelf->list_add(t, {uint64_t(songs[0])}).tag == w::Reply::Done &&
               r.ids(r.page(r.gen(), w::Listing::PlaylistTracks, t)) == std::vector<int64_t>{songs[1], songs[0]},
           "a lone m3u8.tmp list read through its tmp file and edited");
    w::Page op = r.page(r.gen(), w::Listing::PlaylistTracks, o);
    w::Reply ro = r.shelf->list_remove(o, 0, op.revision);
    expect(ro.tag == w::Reply::Failed && ro.fault == w::Fault::Refused &&
               r.page(r.gen(), w::Listing::PlaylistTracks, o).total == 1 && edit_files(r) == 2 && r.item(5) == 3,
           "an edit of the read only list is refused and changes nothing");
    expect(settled(r), "the edits land before the restart");
    r.shelf.reset();
    r.open();
    expect(r.songs(2) && lists_shown(r, 3), "a new shelf over the same files");
    expect(r.ids(r.page(r.gen(), w::Listing::PlaylistTracks, m)) == std::vector<int64_t>{songs[1], songs[0], songs[0]},
           "the edited list comes back from the files dir");
    bool deleted = false;
    r.shelf->delete_list(m, &deleted);
    expect(r.page(r.gen(), w::Listing::Playlists).rows.size() == 2 && list_named(r, "old", old_w) == o &&
               list_named(r, "mix", mix_w) == 0,
           "a deleted tree list is gone from the playlists");
    expect(text_of(r.tree + "/r0/Lists/mix.m3u8") == mix && settled(r), "its tree file stays");
    r.shelf.reset();
    r.open();
    expect(r.songs(2) && lists_shown(r, 2), "the delete holds after a restart");
    uint32_t gone = 0;
    r.shelf->remove_root("content://tree/primary%3AMusic%2FTones", gone);
    expect(edit_files(r) == 0, "removing the root drops its list edits");
}

void an_edit_of_a_tree_list_past_the_cap_fails()
{
    Rig r;
    expect(put_text(r.tree + "/r0/Lists/big.m3u8", "../Tones/01 a.mp3\n../Tones/02 b.mp3\n"), "a tree list of two songs written");
    expect(r.add("Tones", 2) && lists_shown(r, 1), "two songs and the list");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    bool big_w = false;
    int64_t b = list_named(r, "big", big_w);
    expect(b && big_w && songs.size() == 2, "the list is writable");
    if (!b || songs.empty())
        return;
    w::Page p = r.page(r.gen(), w::Listing::PlaylistTracks, b);
    expect(p.rows.size() == 2, "the list shows its two songs");
    expect(put_text(r.tree + "/r0/Lists/big.m3u8", std::string((1u << 20) + 1, '#')), "the list grows past 1 MB");
    auto unread = [](const w::Reply& x) {
        return x.tag == w::Reply::Failed && x.fault == w::Fault::State && x.message == "playlist unreadable";
    };
    expect(unread(r.shelf->list_add(b, {uint64_t(songs[0])})) && r.item(5) == 0 && edit_files(r) == 0,
           "its first edit is a state fault, revises nothing and writes nothing");
    expect(unread(r.shelf->list_remove(b, 0, p.revision)) && r.item(5) == 0 && edit_files(r) == 0,
           "a remove of it is a state fault, revises nothing and writes nothing");
    expect(unread(r.shelf->list_move(b, 0, 1, p.revision)) && r.item(5) == 0 && edit_files(r) == 0,
           "a move of it is a state fault, revises nothing and writes nothing");
}

void a_read_only_tree_list_refuses_its_edits()
{
    Rig r;
    mkdir((r.tree + "/r0/Lists").c_str(), 0755);
    expect(put_text(r.tree + "/r0/Lists/old.m3u", "../Tones/01 a.mp3\n../Tones/02 b.mp3\n"), "a read only tree list written");
    expect(r.add("Tones", 2) && lists_shown(r, 1), "two songs and the list");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    bool old_w = true;
    int64_t o = list_named(r, "old", old_w);
    expect(o && !old_w && songs.size() == 2, "the m3u list is not writable");
    if (!o || songs.size() != 2)
        return;
    w::Page p = r.page(r.gen(), w::Listing::PlaylistTracks, o);
    int64_t rev = r.item(5);
    auto refused = [](const w::Reply& x) { return x.tag == w::Reply::Failed && x.fault == w::Fault::Refused; };
    expect(refused(r.shelf->list_add(o, {uint64_t(songs[0])})), "an add is refused");
    expect(refused(r.shelf->list_add(o, {})), "an add of no track is refused");
    expect(refused(r.shelf->list_remove(o, 0, p.revision)), "a remove is refused");
    expect(refused(r.shelf->list_remove(o, 0, p.revision + 1)), "a remove at another revision is refused, not stale");
    expect(refused(r.shelf->list_move(o, 0, 1, p.revision)), "a move is refused");
    bool gone = true;
    expect(refused(r.shelf->delete_list(o, &gone)) && !gone, "a delete is refused and deletes nothing");
    expect(r.ids(r.page(r.gen(), w::Listing::PlaylistTracks, o)) == r.ids(p) && r.item(5) == rev && settled(r) &&
               edit_files(r) == 0 && lists_shown(r, 1),
           "the list, its rows, the playlists revision and the files dir are unchanged");
}

void offsets_keep_the_newest_4096()
{
    Rig r;
    for (int64_t id = 1; id <= int64_t(fp::kOffsetsCap); id++)
        r.shelf->set_offset(id, 10);
    r.shelf->set_offset(1, 20);
    r.shelf->set_offset(int64_t(fp::kOffsetsCap) + 1, 30);
    expect(r.offset(1) == 20, "a set moves its pair to the newest, so it outlives the cap");
    expect(r.offset(2) == 0, "pair 2, then the oldest, is dropped past the cap");
    expect(r.offset(3) == 10 && r.offset(int64_t(fp::kOffsetsCap) + 1) == 30, "the rest kept");
    r.shelf->set_offset(1, 0);
    expect(r.offset(1) == 0, "an offset of 0 is not stored");
}

void a_changed_store_copy_resets_the_offset_and_the_same_copy_keeps_it()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    w::Page all = r.page(r.gen(), w::Listing::Songs);
    expect(!all.rows.empty(), "a song row");
    if (all.rows.empty())
        return;
    int64_t a = all.rows[0].id;
    const std::string first = "[00:01.00]first line\n", second = "[00:01.00]second line\n", plain = "plain words\n";
    expect(r.shelf->lyric_put(a, first) == int(fd::LrcCode::Ok), "a synced store copy put");
    r.shelf->set_offset(a, 300);
    expect(r.shelf->lyric_put(a, first) == int(fd::LrcCode::Ok) && r.offset(a) == 300, "the same copy keeps the offset");
    expect(r.shelf->lyric_put(a, second) == int(fd::LrcCode::Ok) && r.offset(a) == 0, "a changed copy resets the offset");
    r.shelf->set_offset(a, 300);
    expect(r.shelf->lyric_put(a, plain) == int(fd::LrcCode::Synced) && r.offset(a) == 300,
           "a plain put over a synced copy keeps the offset");
}

void a_deleted_store_copy_is_gone()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    w::Page all = r.page(r.gen(), w::Listing::Songs);
    expect(!all.rows.empty(), "a song row");
    if (all.rows.empty())
        return;
    int64_t a = all.rows[0].id;
    const std::string stored = "[00:01.00]stored line\n", plain = "plain words\n";
    expect(r.shelf->lyric_put(a, stored) == int(fd::LrcCode::Ok) && lyric(r, a) == stored, "a synced store copy put");
    expect(r.shelf->lyric_del(a) == int(fd::LrcCode::Ok), "a store copy deleted");
    expect(lyric(r, a) == "none", "a deleted copy is not served");
    expect(r.shelf->lyric_put(a, plain) == int(fd::LrcCode::Ok) && lyric(r, a) == plain, "a plain copy put after the delete");
    expect(r.shelf->lyric_del(a) == int(fd::LrcCode::Ok) && r.shelf->lyric_del(a) == int(fd::LrcCode::Ok), "a delete with no copy is ok");
    expect(r.shelf->lyric_del(0x7fffffffffffffffLL) == int(fd::LrcCode::BadValue), "a track not in the library deletes nothing");
}

void art_comes_within_max_side_folder_covers_included()
{
    Rig r;
    std::string at = r.tree + "/r0";
    for (const std::string& d : {at + "/Pic", at + "/Cov", at + "/Box", at + "/Box/CD1", at + "/Odd", at + "/Huge"})
        mkdir(d.c_str(), 0755);
    std::vector<uint8_t> pic = png(64, 40);
    std::vector<uint8_t> cover = png(600, 600), boxed = png(500, 300), huge = png(600, 600);
    huge.resize(20u << 20);
    std::vector<uint8_t> odd{0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x04, 0x00, 0x00, 0xFF, 0xD9};
    expect(tagged_mp3(g_fixtures + "/m44.mp3", at + "/Pic/04 d.mp3", "Pictures", pic) &&
               tagged_mp3(g_fixtures + "/m44.mp3", at + "/Cov/05 e.mp3", "Covers", {}) &&
               tagged_mp3(g_fixtures + "/m44.mp3", at + "/Box/CD1/06 f.mp3", "Boxed", {}) &&
               tagged_mp3(g_fixtures + "/m44.mp3", at + "/Odd/07 g.mp3", "Odd", odd, "image/jpeg") &&
               tagged_mp3(g_fixtures + "/m44.mp3", at + "/Huge/08 h.mp3", "Huge", {}) &&
               write_bytes(at + "/Cov/cover.jpg", cover) && write_bytes(at + "/Box/cover.jpg", boxed) &&
               write_bytes(at + "/Huge/cover.jpg", huge),
           "the art tree written");
    expect(r.add("Tones", 7), "seven songs scanned");
    w::Opt<w::ArtRef> embedded, sizeless, own, parent, big_cover;
    for (const w::Row& row : r.page(r.gen(), w::Listing::Albums).rows) {
        if (!row.art.on)
            continue;
        if (row.art.v.embedded)
            (row.title == "Odd" ? sizeless : embedded) = row.art.v;
        else if (row.art.v.name == "../cover.jpg")
            parent = row.art.v;
        else if (row.art.v.name == "cover.jpg")
            (row.title == "Huge" ? big_cover : own) = row.art.v;
    }
    expect(embedded.on && sizeless.on && own.on && parent.on && big_cover.on,
           "two embedded pictures, two folder covers and a parent folder cover");
    if (!embedded.on || !sizeless.on || !own.on || !parent.on || !big_cover.on)
        return;
    fp::ArtFd big = r.art(embedded.v, 4096);
    expect(big.offset == embedded.v.offset && big.length == embedded.v.length, "a picture inside the side is its own bytes");
    expect(read_art(big) == pic && r.asked == 0, "served as is with no scale");
    expect(read_art(r.art(embedded.v, 48)) == pic && r.asked == 0,
           "64 x 40 at 48 is its own bytes: the side bounds the shorter side");
    std::vector<uint8_t> small = read_art(r.art(embedded.v, 16));
    expect(png_short(small) == 16 && png_long(small) == 26 && r.scaled == 1,
           "a picture past the side is one copy, its shorter side at the side");
    expect(read_art(r.art(embedded.v, 16)) == small && r.scaled == 1, "the copy is kept for its ref and side");
    expect(png_short(read_art(r.art(embedded.v, 32))) == 32 && r.scaled == 2, "another side is another copy");
    int before = r.asked;
    expect(r.art(sizeless.v, 16).fd < 0 && r.asked == before + 1, "a picture that does not decode has no art");
    expect(r.art(sizeless.v, 16).fd < 0 && r.asked == before + 1, "and is not asked again at that side");
    r.shelf.reset();
    r.open();
    expect(r.songs(7), "the library loads again");
    expect(read_art(r.art(embedded.v, 16)) == small && r.scaled == 2, "the copy outlives a restart");
    std::string kept = r.cache + "/art";
    nftw(kept.c_str(), remove_one, 16, FTW_DEPTH | FTW_PHYS);
    expect(read_art(r.art(embedded.v, 16)) == small && r.scaled == 3, "a deleted cache scales again");
    expect(read_art(r.art(embedded.v, 16)) == small && r.scaled == 3, "and keeps the copy in the cache made again");
    nftw(kept.c_str(), remove_one, 16, FTW_DEPTH | FTW_PHYS);
    expect(write_bytes(kept, {1}), "the cache dir taken by a file");
    fp::ArtFd loose = r.art(embedded.v, 20);
    struct stat sb;
    expect(loose.fd >= 0 && fstat(loose.fd, &sb) == 0 && sb.st_nlink == 0 && loose.offset == 0,
           "a copy the cache cannot keep is a file with no name");
    expect(png_short(read_art(loose)) == 20 && r.scaled == 4, "at the side");
    unlink(kept.c_str());
    before = r.asked;
    fp::ArtFd whole = r.art(own.v, 4096);
    expect(whole.offset == 0 && whole.length == int64_t(cover.size()) && read_art(whole) == cover && r.asked == before,
           "a folder cover inside the side is its own fd with its file length");
    expect(png_short(read_art(r.art(own.v, 4))) == 4 && r.scaled == 5 && r.asked == before + 1,
           "a folder cover past the side is one copy");
    expect(png_short(read_art(r.art(own.v, 4))) == 4 && r.scaled == 5 && r.asked == before + 1,
           "kept for its side with no second scale");
    expect(png_short(read_art(r.art(parent.v, 4))) == 4 && r.scaled == 6,
           "a parent folder cover is a copy through the folder above the track's");
    expect(png_short(read_art(r.art(big_cover.v, 16))) == 16 && r.scaled == 7, "a cover past the picture cap is scaled");
    expect(r.art(big_cover.v, 4096).fd < 0, "and never served whole");
    r.hold(true);
    before = r.asked;
    std::vector<uint8_t> a, b;
    std::thread first([&]() { a = read_art(r.art(own.v, 8)); });
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(5);
    while (r.asked == before && std::chrono::steady_clock::now() < until)
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    std::thread second([&]() { b = read_art(r.art(own.v, 8)); });
    until = std::chrono::steady_clock::now() + std::chrono::seconds(5);
    while (r.shelf->art_waits() == 0 && std::chrono::steady_clock::now() < until)
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    expect(r.shelf->art_waits() == 1 && r.asked == before + 1, "a second ask of one key and side waits for the first");
    r.hold(false);
    first.join();
    second.join();
    expect(png_short(a) == 8 && b == a && r.scaled == 8 && r.asked == before + 1, "one scale for both asks");
    r.failing = true;
    before = r.asked;
    expect(r.art(own.v, 6).fd < 0 && r.asked == before + 1, "a failed scale gives no art");
    r.failing = false;
    expect(png_short(read_art(r.art(own.v, 6))) == 6 && r.asked == before + 2, "and is asked again at the next ask");
}

std::vector<uint8_t> segment(int marker, size_t body)
{
    std::vector<uint8_t> b{0xFF, uint8_t(marker), uint8_t((body + 2) >> 8), uint8_t(body + 2)};
    b.insert(b.end(), body, 0);
    return b;
}

std::vector<uint8_t> sof(int marker, int w, int h)
{
    return {0xFF, uint8_t(marker), 0x00, 0x11, 8, uint8_t(h >> 8), uint8_t(h), uint8_t(w >> 8), uint8_t(w), 3,
            1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1};
}

std::vector<uint8_t> join(std::initializer_list<std::vector<uint8_t>> parts)
{
    std::vector<uint8_t> out;
    for (const std::vector<uint8_t>& p : parts)
        out.insert(out.end(), p.begin(), p.end());
    return out;
}

bool sized(const std::vector<uint8_t>& pic, int64_t len, int& w, int& h)
{
    const char* tmp = getenv("TMPDIR");
    std::string t = std::string(tmp && *tmp ? tmp : "/tmp") + "/pic.XXXXXX";
    std::vector<char> name(t.begin(), t.end());
    name.push_back(0);
    int f = mkstemp(name.data());
    if (f < 0)
        return false;
    unlink(name.data());
    std::vector<uint8_t> b(7, 0x55);
    b.insert(b.end(), pic.begin(), pic.end());
    b.insert(b.end(), 9, 0x55);
    bool ok = write(f, b.data(), b.size()) == ssize_t(b.size());
    w = h = 0;
    ok = ok && fp::picture_size(f, 7, len < 0 ? int64_t(pic.size()) : len, w, h);
    ::close(f);
    return ok;
}

void picture_sizes_come_from_the_header()
{
    const std::vector<uint8_t> soi{0xFF, 0xD8}, eoi{0xFF, 0xD9};
    int w = 0, h = 0;
    expect(sized(png(64, 40), -1, w, h) && w == 64 && h == 40, "png: the IHDR size");
    std::vector<uint8_t> base = join({soi, segment(0xE0, 14), sof(0xC0, 300, 200), segment(0xDA, 10), eoi});
    expect(sized(base, -1, w, h) && w == 300 && h == 200, "jpeg: SOF0 inside the picture");
    std::vector<uint8_t> big = join({soi, segment(0xE1, 65000), segment(0xE2, 3000), sof(0xC0, 640, 480), eoi});
    expect(sized(big, -1, w, h) && w == 640 && h == 480, "jpeg: an APP1 before the SOF, the SOF past the first window");
    std::vector<uint8_t> fill = join({soi, {0xFF, 0xFF, 0xFF}, sof(0xC1, 120, 90), eoi});
    expect(sized(fill, -1, w, h) && w == 120 && h == 90, "jpeg: FF fill bytes before a marker");
    std::vector<uint8_t> prog = join({soi, segment(0xE0, 14), sof(0xC2, 160, 160), eoi});
    size_t at = 2 + 18;
    expect(sized(prog, -1, w, h) && w == 160 && h == 160, "jpeg: SOF2 inside");
    expect(!sized(prog, int64_t(at + 6), w, h), "jpeg: SOF2 past the picture's length");
    expect(!sized(join({soi, segment(0xDA, 10), sof(0xC0, 300, 200), eoi}), -1, w, h), "jpeg: SOS before any SOF");
    expect(!sized(join({soi, {0xFF, 0xE1, 0xFF, 0xF0}, sof(0xC0, 300, 200), eoi}), -1, w, h),
           "jpeg: a segment length past the picture");
    expect(!sized({0x00, 0x01, 0x02, 0x03}, -1, w, h), "neither: no size");
}

bool ready(Rig& r)
{
    return r.shelf->ready() && r.shelf->items()[0].ready;
}

bool taken(Rig& r)
{
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    while (std::chrono::steady_clock::now() < until) {
        if (r.shelf->take())
            return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
    }
    return false;
}

void restart_with(Rig& r, bool roots, bool index)
{
    expect(settled(r), "the index lands before the restart");
    r.shelf.reset();
    if (!roots)
        unlink((r.files + "/roots.bin").c_str());
    if (!index)
        unlink((r.files + "/lib/library.bin").c_str());
    r.open();
}

void the_library_is_ready_at_start_with_no_roots_and_no_index()
{
    Rig r;
    expect(ready(r), "no roots and no index: nothing pending, ready at start");
}

void an_index_with_no_roots_turns_ready_at_the_boot_take()
{
    Rig r;
    expect(r.add("Tones", 2), "a root scanned");
    restart_with(r, false, true);
    expect(!ready(r), "an index pending: not ready at start");
    expect(taken(r) && ready(r) && r.gen() == 2, "ready at the first take, the index or the scan after it");
    expect(r.songs(0), "the start scan of no roots drops the stale index");
}

void roots_and_an_index_turn_ready_at_the_boot_take()
{
    Rig r;
    expect(r.add("Tones", 2), "a root scanned");
    restart_with(r, true, true);
    expect(!ready(r), "not ready before the boot take");
    expect(taken(r) && ready(r) && r.gen() == 2, "ready at the boot take, generation 2");
}

void roots_with_no_index_turn_ready_at_the_scan_take()
{
    Rig r;
    expect(r.add("Tones", 2), "a root scanned");
    restart_with(r, true, false);
    expect(!ready(r), "not ready while the start scan runs");
    expect(taken(r) && ready(r) && r.page(r.gen(), w::Listing::Songs).total == 2, "ready at the scan's take");
}

void a_corrupt_index_and_a_failed_scan_turn_ready_at_the_answer()
{
    Rig r;
    expect(r.add("Tones", 2), "a root scanned");
    expect(settled(r), "the index lands");
    r.shelf.reset();
    std::string lib = r.files + "/lib";
    expect(write_bytes(lib + "/library.bin", std::vector<uint8_t>(64, 0x5a)), "the index corrupted");
    chmod(lib.c_str(), 0555);
    r.open();
    expect(!ready(r), "not ready while the start scan runs");
    bool took = false, got = false;
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    while (!got && std::chrono::steady_clock::now() < until) {
        took = r.shelf->take() || took;
        r.shelf->poll_scan();
        got = ready(r);
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
    }
    expect(got && !took && r.gen() == 1, "ready at the failed scan's answer with no take");
    r.shelf.reset();
    chmod(lib.c_str(), 0755);
}

void a_service_pin_is_refused_and_a_stored_one_goes_at_the_boot_take()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.size() != 2)
        return;
    int64_t rev = r.item(3);
    w::Reply refused = r.shelf->pin(w::Kind::Service, songs[0], true);
    expect(refused.tag == w::Reply::Failed && refused.fault == w::Fault::Argument, "a service pin is a bad argument");
    expect(r.shelf->pin(w::Kind::Service, songs[0], false).tag == w::Reply::Done, "a service unpin is taken");
    expect(r.item(3) == rev && !r.flag(w::Query::Pinned, w::Kind::Service, songs[0]) &&
               r.page(r.gen(), w::Listing::Pins).total == 0,
           "a refused service pin revises nothing");
    expect(settled(r), "the index lands before the restart");
    expect(access((r.files + "/pins.bin").c_str(), F_OK) != 0, "a refused service pin writes no pins.bin");
    r.shelf.reset();
    w::Writer o;
    o.i64(rev);
    o.i32(2);
    o.i32(int32_t(w::Kind::Service));
    o.i64(songs[0]);
    o.i32(int32_t(w::Kind::Song));
    o.i64(songs[1]);
    std::vector<uint8_t> b = o.bytes();
    uint32_t crc = fd::crc32(b.data(), b.size());
    for (int i = 0; i < 4; i++)
        b.push_back(uint8_t(crc >> (8 * i)));
    expect(write_bytes(r.files + "/pins.bin", b), "a stored service pin");
    copy_file(g_fixtures + "/m22.mp3", r.tree + "/r0/Tones/04 d.mp3");
    r.open();
    expect(r.flag(w::Query::Pinned, w::Kind::Song, songs[1]), "the pin after a stored service pin is read");
    expect(r.songs(3) && !r.flag(w::Query::Pinned, w::Kind::Service, songs[0]) &&
               r.flag(w::Query::Pinned, w::Kind::Song, songs[1]),
           "the stored service pin goes at the start scan's take and the song pin stays");
}

void old_views_answer_live_listings_and_expire_at_the_lease()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.size() != 2)
        return;
    r.shelf->toggle_favorite(songs[0]);
    uint32_t old = r.gen();
    expect(r.add("More", 3) && r.gen() > old, "a new generation");
    w::Page fixed = r.page(old, w::Listing::Songs);
    expect(fixed.generation == old && fixed.total == 2, "the old view answers inside its lease");
    r.now += (kLeaseMs - 1) * kNsPerMs;
    expect(r.page(old, w::Listing::Songs).total == 2, "still inside the lease");
    r.now += 2 * kNsPerMs;
    w::Query q;
    q.tag = w::Query::Rows;
    q.listing.tag = w::Listing::Songs;
    q.count = 10;
    w::Answer a;
    expect(!r.shelf->answer(old, q, a), "a fixed listing past the lease is expired");
    w::Page live = r.page(old, w::Listing::Favorites);
    expect(live.generation == int64_t(r.gen()) && r.ids(live) == std::vector<int64_t>{songs[0]},
           "a live listing through the old view answers from the current state");
    expect(r.page(r.gen(), w::Listing::Songs).total == 3, "the current generation never expires");
}

}

void the_drop_hook_runs_for_a_changed_root_and_every_root_at_a_mount_outside_the_lock()
{
    Rig r;
    expect(r.add("Tones", 2) && r.add("More", 3), "two roots scanned");
    std::vector<uint32_t> calls;
    bool free = true;
    r.on_drop = [&](uint32_t root) {
        calls.push_back(root);
        auto done = std::make_shared<std::atomic<bool>>(false);
        fp::Shelf* s = r.shelf.get();
        std::thread([s, done]() {
            s->generation();
            done->store(true);
        }).detach();
        auto until = std::chrono::steady_clock::now() + std::chrono::seconds(5);
        while (!done->load() && std::chrono::steady_clock::now() < until)
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        free = free && done->load();
    };
    std::string r1 = r.tree + "/r1";
    expect(rename(r1.c_str(), (r1 + ".out").c_str()) == 0, "premise: r1 leaves");
    r.shelf->ejected();
    expect(calls == std::vector<uint32_t>{1}, "a root turning unavailable is dropped, " + std::to_string(calls.size()) +
                                                  " drops");
    calls.clear();
    expect(rename((r1 + ".out").c_str(), r1.c_str()) == 0, "premise: r1 comes back");
    r.shelf->mounted();
    expect(calls == std::vector<uint32_t>({0, 1}), "a mount drops every available root once, " +
                                                       std::to_string(calls.size()) + " drops");
    calls.clear();
    r.shelf->ejected();
    expect(calls.empty(), "a refresh with no availability change drops nothing");
    expect(free, "the hook runs with the shelf's lock free");
    r.on_drop = nullptr;
}

void card_photo(const std::string& root_dir, const std::string& artist)
{
    std::string p = root_dir + "/" + fp::kCardStore + "/" + fp::card_file(fp::CardTier::Artist, fp::card_key(artist));
    expect(fd::mkdirs(fd::dir_of(p)) && write_bytes(p, {0xFF, 0xD8, 0xFF, 0xD9}), "a card photo for " + artist);
}

int64_t song_id(Rig& r, const std::string& title)
{
    w::Page p = r.page(r.gen(), w::Listing::Songs);
    for (const w::Row& row : p.rows)
        if (row.title == title)
            return row.id;
    expect(false, "a song titled " + title);
    return -1;
}

std::vector<std::string> names_of(const w::PhotoArtists& p)
{
    std::vector<std::string> out;
    for (const w::PhotoArtist& a : p.artists)
        out.push_back(a.name);
    return out;
}

void an_unreadable_dir_reads_not_read()
{
    Rig r;
    std::string locked = r.tree + "/r0/Locked";
    mkdir(locked.c_str(), 0755);
    copy_file(g_fixtures + "/m22.mp3", locked + "/09 l.mp3");
    chmod(locked.c_str(), 0);
    DIR* probe = opendir(locked.c_str());
    int err = probe ? 0 : errno;
    if (probe)
        closedir(probe);
    expect(geteuid() != 0 && err == EACCES,
           std::string("unreadable: premise: the dir cannot be listed, ") + (err ? strerror(err) : "it lists"));
    expect(r.add("Tones", 2), "unreadable: the two readable songs are listed");
    fd::ScanStats st = r.shelf->last_scan();
    expect(st.status == fd::ScanStatus::Done, "unreadable: the scan is done, " + st.error);
    expect(fd::not_read_has(st.not_read, "r0/Locked/09 l.mp3"), "unreadable: the dir reads not read");
    chmod(locked.c_str(), 0755);
}

void a_tracks_artists_come_in_order_with_their_mbids_and_card_photos()
{
    Rig r;
    std::string at = r.tree + "/r0/Pairs";
    mkdir(at.c_str(), 0755);
    const std::string m1 = "0a1b2c3d-0000-4000-8000-000000000001", m2 = "0a1b2c3d-0000-4000-8000-000000000002";
    expect(artists_mp3(at + "/03 pair.mp3", "Pair", "A; B", m1 + ";" + m2) &&
               artists_mp3(at + "/04 short.mp3", "Short", "A; B", m1),
           "two tracks by A and B written");
    card_photo(r.tree + "/r0", "B");
    expect(r.add("Tones", 4), "four songs scanned");
    w::PhotoArtists p;
    expect(r.shelf->photo_artists(r.gen(), true, song_id(r, "Pair"), "", p), "the pair's artists answer");
    expect(names_of(p) == std::vector<std::string>{"A", "B"}, "the track's artists in stored order");
    expect(p.artists.size() == 2 && p.artists[0].mbid == m1 && p.artists[1].mbid == m2,
           "each artist takes its mbid");
    expect(p.artists.size() == 2 && p.artists[0].key == int64_t(fp::card_key("A")) && !p.artists[0].card.on,
           "A has no card photo");
    expect(p.artists.size() == 2 && p.artists[1].card.on && p.artists[1].card.v.root == 0 &&
               p.artists[1].card.v.tier == int32_t(fp::CardTier::Artist) && p.artists[1].card.v.size == 4,
           "B's card photo from r0");
    expect(p.stores.size() == 1 && p.stores[0].root == 0 && p.stores[0].word == "found", "the store is told found");
    w::PhotoArtists q;
    expect(r.shelf->photo_artists(r.gen(), true, song_id(r, "Short"), "", q) && q.artists.size() == 2 &&
               q.artists[0].mbid.empty() && q.artists[1].mbid.empty(),
           "one mbid for two artists gives none");
    w::PhotoArtists t;
    expect(r.shelf->photo_artists(0, false, 0, "A, B / C", t) &&
               names_of(t) == std::vector<std::string>{"A", "B", "C"} && t.artists[0].mbid.empty(),
           "a text's artists by split_artists, no mbids");
    expect(r.shelf->photo_artists(0, false, 0, "A feat. B", t) &&
               names_of(t) == std::vector<std::string>{"A feat. B"},
           "a text the split keeps whole");
    const std::string wide = "\xF0\x9F\x8E\xB5 Band";
    expect(r.shelf->photo_artists(0, false, 0, wide, t) && names_of(t) == std::vector<std::string>{wide} &&
               uint64_t(t.artists[0].key) == fp::card_key(wide),
           "a text with a character past U+FFFF keeps its UTF-8 name and key");
    expect(!r.shelf->photo_artists(r.gen() + 7, true, song_id(r, "Pair"), "", t), "an unknown generation answers none");
}

class Blocking : public fd::TreeFs {
public:
    explicit Blocking(const fd::TreeFs& inner) : inner_(inner) {}
    fd::TreeRes root(const std::string& path) const override { return inner_.root(path); }
    fd::TreeRes list(const std::string& dir, std::vector<fd::TreeEnt>& out) const override
    {
        if (dir.find("/.funeos/") != std::string::npos) {
            std::unique_lock<std::mutex> l(mu_);
            inside_ = true;
            cv_.notify_all();
            cv_.wait(l, [this]() { return !held_; });
        }
        return inner_.list(dir, out);
    }
    fd::TreeRes open(const std::string& path, int& fd) const override { return inner_.open(path, fd); }
    fd::TreeRes read(const std::string& path, std::vector<uint8_t>& out, size_t cap) const override
    {
        return inner_.read(path, out, cap);
    }
    bool entered()
    {
        std::unique_lock<std::mutex> l(mu_);
        return cv_.wait_for(l, std::chrono::seconds(5), [this]() { return inside_; });
    }
    void release()
    {
        {
            std::lock_guard<std::mutex> l(mu_);
            held_ = false;
        }
        cv_.notify_all();
    }

private:
    const fd::TreeFs& inner_;
    mutable std::mutex mu_;
    mutable std::condition_variable cv_;
    mutable bool inside_ = false, held_ = true;
};

void a_card_read_holds_no_shelf_lock()
{
    std::unique_ptr<fp::FileRoots> roots;
    std::unique_ptr<fp::RootFs> posix;
    std::unique_ptr<Blocking> fs;
    Rig r([&](fp::ShelfConfig& c) {
        roots = std::make_unique<fp::FileRoots>(c.dir + "/roots.bin", c.tree);
        posix = std::make_unique<fp::RootFs>(c.tree, *roots);
        fs = std::make_unique<Blocking>(*posix);
        c.roots = roots.get();
        c.fs = fs.get();
    });
    expect(r.add("Tones", 2), "two songs scanned");
    int64_t track = r.ids(r.page(r.gen(), w::Listing::Songs)).at(0);
    uint32_t g = r.gen();
    std::thread a([&]() {
        w::PhotoArtists p;
        r.shelf->photo_artists(g, true, track, "", p);
    });
    expect(fs->entered(), "premise: the card read reaches the tree");
    auto answered = std::make_shared<std::atomic<bool>>(false);
    std::thread b([&r, g, answered]() {
        r.page(g, w::Listing::Songs);
        answered->store(true);
    });
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(5);
    while (!answered->load() && std::chrono::steady_clock::now() < until)
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    expect(answered->load(), "another query answers while a card read blocks in the tree");
    fs->release();
    a.join();
    b.join();
}

void a_card_store_made_while_out_is_found_after_the_mount()
{
    Rig r;
    expect(artists_mp3(r.tree + "/r0/Tones/03 t.mp3", "Tested", "Tester", ""), "a track by Tester written");
    expect(r.add("Tones", 3), "three songs scanned");
    int64_t track = song_id(r, "Tested");
    uint32_t g = r.gen();
    w::PhotoArtists p;
    expect(r.shelf->photo_artists(g, true, track, "", p) && p.stores.size() == 1 && p.stores[0].word == "none" &&
               p.artists.size() == 1 && !p.artists[0].card.on,
           "premise: r0 holds no store");
    std::string r0 = r.tree + "/r0";
    expect(rename(r0.c_str(), (r0 + ".out").c_str()) == 0, "premise: r0 leaves");
    r.shelf->ejected();
    expect(r.shelf->photo_artists(g, true, track, "", p) && p.stores.empty() && !p.artists.at(0).card.on,
           "while out no store is read");
    card_photo(r0 + ".out", "Tester");
    expect(rename((r0 + ".out").c_str(), r0.c_str()) == 0, "premise: r0 comes back");
    r.shelf->mounted();
    expect(r.gen() == g, "premise: the mount keeps the generation");
    expect(r.shelf->photo_artists(g, true, track, "", p) && p.stores.size() == 1 && p.stores[0].word == "found" &&
               p.artists.at(0).card.on,
           "the store made while out is found after the mount on the same generation");
}

void put_card(const std::string& root_dir, fp::CardTier t, const std::string& artist, const std::vector<uint8_t>& b,
              const char* ext = ".jpg")
{
    std::string f = fp::card_file(t, fp::card_key(artist));
    std::string p = root_dir + "/" + fp::kCardStore + "/" + f.substr(0, f.size() - 4) + ext;
    expect(fd::mkdirs(fd::dir_of(p)) && write_bytes(p, b), "a card file " + p);
}

std::vector<uint8_t> frame_jpg(int w, int h, size_t n)
{
    std::vector<uint8_t> b{0xFF, 0xD8, 0xFF, 0xC0, 0x00, 0x11, 0x08, uint8_t(h >> 8), uint8_t(h & 0xFF), uint8_t(w >> 8),
                           uint8_t(w & 0xFF), 0x03};
    b.resize(std::max(n, b.size() + 9), 0);
    return b;
}

std::vector<uint8_t> source_info(uint32_t size, uint32_t art_crc, uint32_t art_size)
{
    std::vector<uint8_t> b{'F', 'D', 'S', 'R', 'C', '1'};
    auto put32 = [&](uint32_t v) {
        for (int i = 0; i < 4; i++)
            b.push_back(uint8_t(v >> (8 * i)));
    };
    put32(0x5EC5);
    put32(size);
    b.insert(b.end(), {0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF, 0xFF, 0xFF, 0xFF, 1});
    put32(art_crc);
    put32(art_size);
    b.push_back(0);
    return b;
}

std::string photo_id(const w::PhotoArtist& a)
{
    const w::PhotoCard& c = a.card.v;
    return "card r" + std::to_string(c.root) + " " + (c.tier ? "source" : "artist") + " " + fp::card_hex(uint64_t(a.key)) +
           " " + std::to_string(c.size) + " " + std::to_string(c.mtime) + " " + std::to_string(c.fx) + " " +
           std::to_string(c.fy);
}

struct CardFake {
    std::atomic<int> calls{0};
    std::atomic<bool> whole{false};
    std::atomic<fp::PhotoRes> res{fp::PhotoRes::Ok};
    std::mutex mu;
    std::condition_variable cv;
    bool held = false;

    void hold(bool on)
    {
        {
            std::lock_guard<std::mutex> l(mu);
            held = on;
        }
        cv.notify_all();
    }
    void tune(fp::ShelfConfig& c)
    {
        c.photo_card = [this](int, int64_t, uint32_t, uint16_t, uint16_t, int, int, bool all, std::vector<uint8_t>& out) {
            calls++;
            whole = all;
            {
                std::unique_lock<std::mutex> l(mu);
                cv.wait(l, [this]() { return !held; });
            }
            fp::PhotoRes r = res;
            if (r == fp::PhotoRes::Ok)
                out = {0xFF, 0xD8, 7, 7, 0xFF, 0xD9};
            return r;
        };
    }
};

class Opens : public fd::TreeFs {
public:
    explicit Opens(const fd::TreeFs& inner) : inner_(inner) {}
    fd::TreeRes root(const std::string& path) const override { return inner_.root(path); }
    fd::TreeRes list(const std::string& dir, std::vector<fd::TreeEnt>& out) const override { return inner_.list(dir, out); }
    fd::TreeRes open(const std::string& path, int& fd) const override
    {
        if (path.find("/.funeos/") != std::string::npos)
            opens++;
        return inner_.open(path, fd);
    }
    fd::TreeRes read(const std::string& path, std::vector<uint8_t>& out, size_t cap) const override
    {
        return inner_.read(path, out, cap);
    }
    mutable std::atomic<int> opens{0};

private:
    const fd::TreeFs& inner_;
};

constexpr int kPw = 8, kPh = 8;

w::PhotoArtist card_of(Rig& r, const std::string& artist)
{
    w::PhotoArtists p;
    expect(r.shelf->photo_artists(0, false, 0, artist, p) && p.artists.size() == 1, "the artists of " + artist);
    return p.artists.empty() ? w::PhotoArtist{} : p.artists[0];
}

fp::PhotoRes ask(Rig& r, const w::PhotoArtist& a, std::vector<uint8_t>* bytes = nullptr, bool* marked = nullptr,
                 uint32_t crc = 0)
{
    fp::ArtFd f;
    bool m = false;
    fp::PhotoRes res = r.shelf->photo(photo_id(a), crc ? crc : uint32_t(a.card.v.crc), kPw, kPh, f, m);
    std::vector<uint8_t> got = read_art(f);
    if (bytes)
        *bytes = got;
    if (marked)
        *marked = m;
    return res;
}

void both_tiers(Rig& r, const std::string& artist)
{
    put_card(r.tree + "/r0", fp::CardTier::Artist, artist, frame_jpg(400, 400, 64));
    put_card(r.tree + "/r0", fp::CardTier::Source, artist, frame_jpg(800, 800, 96));
    put_card(r.tree + "/r0", fp::CardTier::Source, artist, source_info(96, 0, 64), ".inf");
}

void an_ok_photo_is_kept_and_served_again_with_no_second_render()
{
    CardFake fake;
    Rig r([&](fp::ShelfConfig& c) { fake.tune(c); });
    expect(r.add("Tones", 2), "two songs scanned");
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Tester", frame_jpg(400, 400, 64));
    w::PhotoArtist a = card_of(r, "Tester");
    std::vector<uint8_t> b;
    expect(a.card.on && ask(r, a, &b) == fp::PhotoRes::Ok && b == std::vector<uint8_t>{0xFF, 0xD8, 7, 7, 0xFF, 0xD9},
           "an ok render is served");
    expect(ask(r, a, &b) == fp::PhotoRes::Ok && b.size() == 6 && fake.calls == 1,
           "a second ask is served from the kept file");
    fp::ArtFd k;
    expect(r.shelf->photo_kept(photo_id(a), uint32_t(a.card.v.crc), kPw, kPh, k) && read_art(k).size() == 6,
           "the kept file answers photo_kept");
}

void undecodable_and_refused_sources_are_marked_and_the_artist_tier_shows()
{
    for (fp::PhotoRes res : {fp::PhotoRes::Undecodable, fp::PhotoRes::Refused}) {
        CardFake fake;
        fake.res = res;
        Rig r([&](fp::ShelfConfig& c) { fake.tune(c); });
        expect(r.add("Tones", 2), "two songs scanned");
        both_tiers(r, "Tester");
        w::PhotoArtist a = card_of(r, "Tester");
        expect(a.card.on && a.card.v.tier == int32_t(fp::CardTier::Source), "premise: the source shows");
        bool marked = false;
        expect(ask(r, a, nullptr, &marked) == res && marked, "the source's render marks it");
        w::PhotoArtist b = card_of(r, "Tester");
        expect(b.card.on && b.card.v.tier == int32_t(fp::CardTier::Artist) && b.skipped == "failed",
               "after the mark the artist tier shows");
    }
}

void io_torn_cut_and_error_keep_and_mark_nothing()
{
    for (fp::PhotoRes res : {fp::PhotoRes::Io, fp::PhotoRes::Torn, fp::PhotoRes::Cut, fp::PhotoRes::Error}) {
        CardFake fake;
        fake.res = res;
        Rig r([&](fp::ShelfConfig& c) { fake.tune(c); });
        expect(r.add("Tones", 2), "two songs scanned");
        both_tiers(r, "Tester");
        w::PhotoArtist a = card_of(r, "Tester");
        bool marked = true;
        expect(ask(r, a, nullptr, &marked) == res && !marked, "an outcome that marks nothing");
        expect(ask(r, a) == res && fake.calls == 2, "a second ask renders again");
        w::PhotoArtist b = card_of(r, "Tester");
        expect(b.card.on && b.card.v.tier == int32_t(fp::CardTier::Source), "the source still shows");
    }
}

void a_file_changed_since_the_listing_is_stale()
{
    CardFake fake;
    Rig r([&](fp::ShelfConfig& c) { fake.tune(c); });
    expect(r.add("Tones", 2), "two songs scanned");
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Tester", frame_jpg(400, 400, 64));
    w::PhotoArtist a = card_of(r, "Tester");
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Tester", frame_jpg(400, 400, 80));
    expect(ask(r, a) == fp::PhotoRes::Stale && fake.calls == 0,
           "a size other than the listing's is stale with no render");
    w::PhotoArtist b = card_of(r, "Tester");
    expect(b.card.on && b.card.v.size == 80, "the stale entry is listed again");
    std::string p = r.tree + "/r0/" + fp::kCardStore + "/" + fp::card_file(fp::CardTier::Artist, fp::card_key("Tester"));
    struct timespec ts[2] = {{0, UTIME_OMIT}, {time_t(b.card.v.mtime + 100), 0}};
    expect(utimensat(AT_FDCWD, p.c_str(), ts, 0) == 0, "premise: the jpg's mtime moves");
    expect(ask(r, b) == fp::PhotoRes::Stale && fake.calls == 0, "an mtime other than the listing's is stale");
    expect(card_of(r, "Tester").card.v.mtime == b.card.v.mtime + 100, "the entry is listed again with its mtime");
}

void a_listing_over_4_mib_is_refused_before_the_open()
{
    CardFake fake;
    std::unique_ptr<fp::FileRoots> roots;
    std::unique_ptr<fp::RootFs> posix;
    std::unique_ptr<Opens> fs;
    Rig r([&](fp::ShelfConfig& c) {
        roots = std::make_unique<fp::FileRoots>(c.dir + "/roots.bin", c.tree);
        posix = std::make_unique<fp::RootFs>(c.tree, *roots);
        fs = std::make_unique<Opens>(*posix);
        c.roots = roots.get();
        c.fs = fs.get();
        fake.tune(c);
    });
    expect(r.add("Tones", 2), "two songs scanned");
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Tester", frame_jpg(400, 400, size_t(fp::kSrcMaxBytes) + 1));
    w::PhotoArtist a = card_of(r, "Tester");
    expect(ask(r, a) == fp::PhotoRes::Refused && fake.calls == 0 && fs->opens == 0,
           "a listing of 4 MiB plus 1 is refused with no open and no render, " + std::to_string(fs->opens.load()) +
               " opens");
}

void two_asks_of_one_key_render_once()
{
    CardFake fake;
    Rig r([&](fp::ShelfConfig& c) { fake.tune(c); });
    expect(r.add("Tones", 2), "two songs scanned");
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Tester", frame_jpg(400, 400, 64));
    w::PhotoArtist a = card_of(r, "Tester");
    fake.hold(true);
    fp::PhotoRes first = fp::PhotoRes::None, second = fp::PhotoRes::None;
    std::thread t1([&]() { first = ask(r, a); });
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(5);
    while (fake.calls == 0 && std::chrono::steady_clock::now() < until)
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    std::thread t2([&]() { second = ask(r, a); });
    while (r.shelf->art_waits() == 0 && std::chrono::steady_clock::now() < until)
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    expect(r.shelf->art_waits() == 1, "the second ask waits for the first");
    fake.hold(false);
    t1.join();
    t2.join();
    expect(first == fp::PhotoRes::Ok && second == fp::PhotoRes::Ok && fake.calls == 1,
           "one render serves both asks, " + std::to_string(fake.calls.load()) + " renders");
}

void an_exact_frame_is_rendered_whole_and_its_outcomes_mark_by_tier()
{
    CardFake fake;
    fake.res = fp::PhotoRes::Undecodable;
    Rig r([&](fp::ShelfConfig& c) { fake.tune(c); });
    expect(r.add("Tones", 2), "two songs scanned");
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Tester", frame_jpg(kPw, kPh, 64));
    put_card(r.tree + "/r0", fp::CardTier::Source, "Tester", frame_jpg(kPw, kPh, 96));
    put_card(r.tree + "/r0", fp::CardTier::Source, "Tester", source_info(96, 0, 64), ".inf");
    w::PhotoArtist a = card_of(r, "Tester");
    bool marked = false;
    expect(a.card.v.tier == int32_t(fp::CardTier::Source) && ask(r, a, nullptr, &marked) == fp::PhotoRes::Undecodable &&
               marked && fake.whole,
           "an exact source renders whole and one that does not decode is marked");
    w::PhotoArtist b = card_of(r, "Tester");
    expect(b.card.v.tier == int32_t(fp::CardTier::Artist) && b.skipped == "failed", "the artist tier shows next");
    int calls = fake.calls;
    expect(ask(r, b, nullptr, &marked) == fp::PhotoRes::Undecodable && !marked && fake.whole && fake.calls == calls + 1,
           "an exact artist jpg that does not decode marks nothing");
    expect(ask(r, b) == fp::PhotoRes::Undecodable && fake.calls == calls + 1, "and joins the undecodable set");
    fake.res = fp::PhotoRes::Ok;
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Other", frame_jpg(kPw, kPh, 64));
    expect(ask(r, card_of(r, "Other")) == fp::PhotoRes::Ok && fake.whole, "an exact frame that decodes is served");
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Third", frame_jpg(400, 400, 64));
    expect(ask(r, card_of(r, "Third")) == fp::PhotoRes::Ok && !fake.whole, "another frame renders by crop");
}

void an_undecodable_artist_jpg_is_not_rendered_again_until_its_roots_drop()
{
    CardFake fake;
    fake.res = fp::PhotoRes::Undecodable;
    Rig r([&](fp::ShelfConfig& c) { fake.tune(c); });
    expect(r.add("Tones", 2), "two songs scanned");
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Tester", frame_jpg(400, 400, 64));
    w::PhotoArtist a = card_of(r, "Tester");
    expect(ask(r, a) == fp::PhotoRes::Undecodable && fake.calls == 1, "an artist jpg that does not decode");
    expect(ask(r, a) == fp::PhotoRes::Undecodable && fake.calls == 1, "is not rendered again");
    r.shelf->mounted();
    expect(ask(r, a) == fp::PhotoRes::Undecodable && fake.calls == 2, "after its root's drop it is rendered again");
}

class Lies : public fd::TreeFs {
public:
    explicit Lies(const fd::TreeFs& inner) : inner_(inner) {}
    fd::TreeRes root(const std::string& path) const override { return inner_.root(path); }
    fd::TreeRes list(const std::string& dir, std::vector<fd::TreeEnt>& out) const override
    {
        fd::TreeRes res = inner_.list(dir, out);
        if (dir.find("/.funeos/") != std::string::npos)
            for (fd::TreeEnt& e : out)
                if (e.kind == fd::kEntFile)
                    e.size++;
        return res;
    }
    fd::TreeRes open(const std::string& path, int& fd) const override { return inner_.open(path, fd); }
    fd::TreeRes read(const std::string& path, std::vector<uint8_t>& out, size_t cap) const override
    {
        return inner_.read(path, out, cap);
    }

private:
    const fd::TreeFs& inner_;
};

void a_listing_the_file_never_matches_is_stale_once_until_its_roots_drop()
{
    CardFake fake;
    std::unique_ptr<fp::FileRoots> roots;
    std::unique_ptr<fp::RootFs> posix;
    std::unique_ptr<Lies> fs;
    Rig r([&](fp::ShelfConfig& c) {
        roots = std::make_unique<fp::FileRoots>(c.dir + "/roots.bin", c.tree);
        posix = std::make_unique<fp::RootFs>(c.tree, *roots);
        fs = std::make_unique<Lies>(*posix);
        c.roots = roots.get();
        c.fs = fs.get();
        fake.tune(c);
    });
    expect(r.add("Tones", 2), "two songs scanned");
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Tester", frame_jpg(400, 400, 64));
    w::PhotoArtist a = card_of(r, "Tester");
    expect(a.card.on && a.card.v.size == 65 && ask(r, a) == fp::PhotoRes::Stale,
           "a listing the file disagrees with is stale");
    w::PhotoArtist b = card_of(r, "Tester");
    expect(photo_id(b) == photo_id(a) && ask(r, b) == fp::PhotoRes::Io && ask(r, b) == fp::PhotoRes::Io &&
               fake.calls == 0,
           "listed again the same, it answers io with no second stale and no render");
    r.shelf->mounted();
    expect(ask(r, card_of(r, "Tester")) == fp::PhotoRes::Stale, "after its root's drop it is stale once more");
}

void another_crc_renders_again()
{
    CardFake fake;
    Rig r([&](fp::ShelfConfig& c) { fake.tune(c); });
    expect(r.add("Tones", 2), "two songs scanned");
    put_card(r.tree + "/r0", fp::CardTier::Artist, "Tester", frame_jpg(400, 400, 64));
    w::PhotoArtist a = card_of(r, "Tester");
    expect(ask(r, a, nullptr, nullptr, 7) == fp::PhotoRes::Ok && fake.calls == 1, "one kept render");
    expect(ask(r, a, nullptr, nullptr, 8) == fp::PhotoRes::Ok && fake.calls == 2, "another crc is another kept key");
}

void a_fetched_photo_renders_through_its_function_and_keeps_by_outcome()
{
    int calls = 0;
    fp::PhotoRes res = fp::PhotoRes::Ok;
    std::vector<std::string> asked;
    Rig r([&](fp::ShelfConfig& c) {
        c.photo_fetched = [&](const std::string& id, int w, int h, std::vector<uint8_t>& out) {
            calls++;
            asked.push_back(id + " " + std::to_string(w) + "x" + std::to_string(h));
            if (res == fp::PhotoRes::Ok)
                out = {0xFF, 0xD8, 5, 0xFF, 0xD9};
            return res;
        };
    });
    auto ask_id = [&](const std::string& id, bool* marked = nullptr) {
        fp::ArtFd f;
        bool m = false;
        fp::PhotoRes got = r.shelf->photo(id, 9, kPw, kPh, f, m);
        std::vector<uint8_t> b = read_art(f);
        if (marked)
            *marked = m;
        bool served = b == std::vector<uint8_t>{0xFF, 0xD8, 5, 0xFF, 0xD9};
        return got == fp::PhotoRes::Ok && !served ? fp::PhotoRes::None : got;
    };
    const std::string kept = "fetch name:utada hikaru 1700000000";
    bool marked = true;
    expect(ask_id(kept, &marked) == fp::PhotoRes::Ok && !marked && calls == 1, "an ok fetched render is served");
    expect(asked.size() == 1 && asked[0] == kept + " 8x8", "the function gets the id and the size");
    expect(ask_id(kept) == fp::PhotoRes::Ok && calls == 1, "a second ask is served from the kept file");
    res = fp::PhotoRes::Io;
    expect(ask_id("fetch name:b 1") == fp::PhotoRes::Io && ask_id("fetch name:b 1") == fp::PhotoRes::Io && calls == 3,
           "io keeps nothing");
    res = fp::PhotoRes::Stale;
    expect(ask_id("fetch name:b 1", &marked) == fp::PhotoRes::Stale && !marked && calls == 4, "stale marks nothing");
    res = fp::PhotoRes::Undecodable;
    expect(ask_id("fetch name:c 1") == fp::PhotoRes::Undecodable && calls == 5,
           "a fetched source that does not decode");
    expect(ask_id("fetch name:c 1") == fp::PhotoRes::Undecodable && calls == 5, "is not rendered again");
    r.shelf->mounted();
    expect(ask_id("fetch name:c 1") == fp::PhotoRes::Undecodable && calls == 5, "and stays past a root's drop");
}

bool album_song(const std::string& to, const std::string& title, const std::string& album)
{
    std::vector<uint8_t> frames;
    id3_frame(frames, "TIT2", text_frame(title));
    id3_frame(frames, "TPE1", text_frame("Offer Artist"));
    if (!album.empty())
        id3_frame(frames, "TALB", text_frame(album));
    return id3_mp3(g_fixtures + "/m44.mp3", to, frames);
}

bool album_songs(Rig& r, const std::vector<std::pair<std::string, std::string>>& files, const std::string& album)
{
    bool ok = true;
    for (const auto& f : files) {
        std::string path = r.tree + "/" + f.first;
        for (size_t at = path.find('/', r.tree.size() + 1); at != std::string::npos; at = path.find('/', at + 1))
            mkdir(path.substr(0, at).c_str(), 0755);
        ok = album_song(path, f.second, album) && ok;
    }
    return ok;
}

int64_t row_id(Rig& r, w::Listing::Tag tag, const std::string& title)
{
    for (const w::Row& row : r.page(r.gen(), tag).rows)
        if (row.title == title)
            return row.id;
    return 0;
}

w::Opt<w::DeleteOffer> offer_of(Rig& r, int64_t album)
{
    w::Query q;
    q.tag = w::Query::DeleteOffer;
    q.id = album;
    w::Answer a;
    expect(r.shelf->answer(r.gen(), q, a) && a.tag == w::Answer::Offer, "a delete offer answers");
    return a.offer;
}

int32_t album_count(Rig& r, int64_t album)
{
    return r.page(r.gen(), w::Listing::AlbumTracks, album).total;
}

void an_album_in_one_folder_is_offered_with_its_count_and_artist()
{
    Rig r;
    expect(album_songs(r, {{"r0/One/a.mp3", "one a"}, {"r0/One/b.mp3", "one b"}}, "One"),
           "premise: the songs are written");
    expect(r.add("Tones", 4), "premise: four songs scanned");
    int64_t album = row_id(r, w::Listing::Albums, "One");
    int64_t artist = row_id(r, w::Listing::Artists, "Offer Artist");
    w::Opt<w::DeleteOffer> o = offer_of(r, album);
    expect(album != 0 && artist != 0 && o.on && o.v.songs == 2 && o.v.artist.on && o.v.artist.v == artist,
           "an album in one folder is offered with its 2 songs and its artist row");
    expect(!offer_of(r, album + 1).on, "an album not in the view is not offered");
}

void an_unknown_album_is_not_offered()
{
    Rig r;
    expect(album_songs(r, {{"r0/Loose/a.mp3", "loose a"}, {"r0/Loose/b.mp3", "loose b"}}, ""),
           "premise: the songs are written");
    expect(r.add("Tones", 4), "premise: four songs scanned");
    int64_t album = row_id(r, w::Listing::Albums, fd::kUnknownAlbum);
    expect(album != 0 && !offer_of(r, album).on, "an unknown album is not offered");
}

void an_album_in_two_folders_is_not_offered()
{
    Rig r;
    expect(album_songs(r, {{"r0/Split1/a.mp3", "split a"}, {"r0/Split2/b.mp3", "split b"}}, "Split"),
           "premise: the songs are written");
    expect(r.add("Tones", 4), "premise: four songs scanned");
    int64_t album = row_id(r, w::Listing::Albums, "Split");
    expect(album != 0 && album_count(r, album) == 2, "premise: one album over two folders");
    expect(!offer_of(r, album).on, "an album in two folders is not offered");
}

void disc_folders_count_as_one()
{
    Rig r;
    expect(album_songs(r, {{"r0/Two/CD1/a.mp3", "two a"}, {"r0/Two/CD2/b.mp3", "two b"}}, "Two"),
           "premise: the songs are written");
    expect(r.add("Tones", 4), "premise: four songs scanned");
    int64_t album = row_id(r, w::Listing::Albums, "Two");
    w::Opt<w::DeleteOffer> o = offer_of(r, album);
    expect(album != 0 && o.on && o.v.songs == 2, "an album in two disc folders of one folder is offered");
}

void an_album_across_two_roots_is_not_offered()
{
    Rig r;
    expect(album_songs(r, {{"r0/Cross/a.mp3", "cross a"}, {"r1/Cross/b.mp3", "cross b"}}, "Cross"),
           "premise: the songs are written");
    expect(r.add("Tones", 3) && r.add("More", 5), "premise: five songs over two roots");
    int64_t album = row_id(r, w::Listing::Albums, "Cross");
    expect(album != 0 && album_count(r, album) == 2, "premise: one album over two roots");
    expect(!offer_of(r, album).on, "an album across two roots is not offered");
}

void an_album_at_a_roots_top_is_offered()
{
    Rig r;
    expect(album_songs(r, {{"r1/a.mp3", "top a"}, {"r1/b.mp3", "top b"}}, "Top"), "premise: the songs are written");
    expect(r.add("Tones", 2) && r.add("More", 5), "premise: five songs over two roots");
    int64_t album = row_id(r, w::Listing::Albums, "Top");
    w::Opt<w::DeleteOffer> o = offer_of(r, album);
    expect(album != 0 && o.on && o.v.songs == 2, "an album at a root's top is offered");
}

bool renamed(const w::Reply& x, w::Renamed a) { return x.tag == w::Reply::Renamed && x.ren == a; }

std::string title_of(Rig& r, int64_t id)
{
    for (const w::Row& row : r.page(r.gen(), w::Listing::Playlists).rows)
        if (row.id == id)
            return row.title;
    return "";
}

std::vector<std::string> titles(Rig& r)
{
    std::vector<std::string> out;
    for (const w::Row& row : r.page(r.gen(), w::Listing::Playlists).rows)
        out.push_back(row.title);
    return out;
}

int names_kept(Rig& r)
{
    expect(settled(r), "the name writes land");
    std::vector<uint8_t> b;
    if (!fp::read_store(r.files + "/list-names.bin", b))
        return 0;
    w::Reader in(b.data(), b.size());
    return in.i32();
}

int64_t tree_list(Rig& r, const std::string& rel, const std::string& name)
{
    expect(put_text(r.tree + "/r0/" + rel, "../Tones/01 a.mp3\n"), "premise: " + rel + " written");
    expect(r.add("Tones", 2) && lists_shown(r, 1), "premise: two songs and the list " + rel);
    return row_id(r, w::Listing::Playlists, name);
}

bool shows(Rig& r, const std::function<bool()>& p)
{
    auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    while (std::chrono::steady_clock::now() < until) {
        r.shelf->take();
        if (p())
            return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
    }
    return false;
}

void a_user_list_rename_keeps_its_tracks()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.size() != 2)
        return;
    int64_t id = r.shelf->create_list({uint64_t(songs[0]), uint64_t(songs[1])}).value;
    int64_t rev = r.item(5);
    w::Page was = r.page(r.gen(), w::Listing::PlaylistTracks, id);
    expect(renamed(r.shelf->rename_list(id, "Road Mix"), w::Renamed::Done), "the rename answers done");
    expect(title_of(r, id) == "Road Mix" && r.item(5) == rev + 1, "the list shows its new name at a new revision");
    w::Page now = r.page(r.gen(), w::Listing::PlaylistTracks, id);
    expect(r.ids(now) == r.ids(was) && now.revision != was.revision, "its tracks stay and its rows revise");
    expect(settled(r), "the lists land before the restart");
    r.shelf.reset();
    r.open();
    expect(r.songs(2) && title_of(r, id) == "Road Mix" &&
               r.ids(r.page(r.gen(), w::Listing::PlaylistTracks, id)) == r.ids(was),
           "the name and the tracks come back after a restart");
}

void a_name_another_list_holds_in_any_ascii_case_is_taken()
{
    Rig r;
    int64_t fern = tree_list(r, "Lists/Fern.m3u8", "Fern");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.empty() || !fern)
        return;
    int64_t a = r.shelf->create_list({uint64_t(songs[0])}).value;
    int64_t b = r.shelf->create_list({uint64_t(songs[0])}).value;
    int64_t rev = r.item(5);
    expect(title_of(r, b) == "playlist 2", "premise: the second user list is playlist 2");
    expect(renamed(r.shelf->rename_list(a, "PLAYLIST 2"), w::Renamed::NameTaken), "another user list's name in caps");
    expect(renamed(r.shelf->rename_list(a, "fern"), w::Renamed::NameTaken), "a tree list's name in lower case");
    expect(renamed(r.shelf->rename_list(fern, "Playlist 1"), w::Renamed::NameTaken), "a user list's name for the tree list");
    expect(r.item(5) == rev && title_of(r, a) == "playlist 1" && title_of(r, fern) == "Fern", "refusals move nothing");
    expect(renamed(r.shelf->rename_list(fern, "\xc3\x89" "clair"), w::Renamed::Done), "the tree list takes a new name");
    expect(renamed(r.shelf->rename_list(a, "\xc3\x89" "CLAIR"), w::Renamed::NameTaken),
           "the tree list's new name in ASCII caps is taken");
    expect(renamed(r.shelf->rename_list(a, "\xc3\xa9" "clair"), w::Renamed::Done), "a case past ASCII is another name");
}

void a_name_funeos_refuses_is_not_allowed()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.empty())
        return;
    int64_t id = r.shelf->create_list({uint64_t(songs[0])}).value;
    int64_t rev = r.item(5);
    for (const std::string& n :
         {std::string(), std::string(65, 'a'), std::string("bad \xff"), std::string(" lead"), std::string("trail "),
          std::string(".dot"), std::string("dot."), std::string("a\x01" "b"), std::string("a\x7f"), std::string("a/b"),
          std::string("a\\b"), std::string("a:b"), std::string("a*b"), std::string("a?b"), std::string("a\"b"),
          std::string("a<b"), std::string("a>b"), std::string("a|b"), std::string("con"), std::string("PRN"),
          std::string("aux"), std::string("Nul"), std::string("com1"), std::string("LPT9"), std::string("con.list")})
        expect(renamed(r.shelf->rename_list(id, n), w::Renamed::NameNotAllowed), "the name '" + n + "' is not allowed");
    expect(r.item(5) == rev && title_of(r, id) == "playlist 1", "a name not allowed moves nothing");
    for (const std::string& n : {std::string("com0"), std::string("com10"), std::string("console"),
                                 std::string("a.b"), std::string(64, 'b')})
        expect(renamed(r.shelf->rename_list(id, n), w::Renamed::Done) && title_of(r, id) == n,
               "the name '" + n + "' passes");
}

void an_m3u8_list_in_playlists_cannot_take_favorites()
{
    Rig r;
    int64_t mix = tree_list(r, "Playlists/mix.m3u8", "mix");
    if (!mix)
        return;
    expect(renamed(r.shelf->rename_list(mix, "favorites"), w::Renamed::NameTaken), "favorites is taken in Playlists");
    expect(renamed(r.shelf->rename_list(mix, "FAVORITES"), w::Renamed::NameTaken), "in any ASCII case");
    expect(title_of(r, mix) == "mix" && names_kept(r) == 0, "the list keeps its name");
}

void a_list_outside_playlists_can_take_favorites()
{
    Rig r;
    int64_t mix = tree_list(r, "Lists/mix.m3u8", "mix");
    if (!mix)
        return;
    expect(renamed(r.shelf->rename_list(mix, "favorites"), w::Renamed::Done) && title_of(r, mix) == "favorites",
           "a list outside Playlists takes favorites");
}

void a_user_list_cannot_take_favorites()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.empty())
        return;
    int64_t id = r.shelf->create_list({uint64_t(songs[0])}).value;
    expect(renamed(r.shelf->rename_list(id, "Favorites"), w::Renamed::NameTaken) && title_of(r, id) == "playlist 1",
           "a user list stands for a list in Playlists and cannot take favorites");
}

void a_tree_list_rename_keeps_its_file_and_its_tracks_follow_it()
{
    Rig r;
    int64_t mix = tree_list(r, "Lists/mix.m3u8", "mix");
    if (!mix)
        return;
    int64_t rev = r.item(5);
    expect(renamed(r.shelf->rename_list(mix, "Road"), w::Renamed::Done), "the rename answers done");
    expect(title_of(r, mix) == "Road" && r.item(5) == rev + 1, "the list shows its new name at a new revision");
    expect(text_of(r.tree + "/r0/Lists/mix.m3u8") == "../Tones/01 a.mp3\n" && edit_files(r) == 0,
           "the file keeps its name and bytes and no edit is made");
    expect(put_text(r.tree + "/r0/Lists/mix.m3u8", "../Tones/01 a.mp3\n../Tones/02 b.mp3\n") &&
               copy_file(g_fixtures + "/m22.mp3", r.tree + "/r0/Tones/04 d.mp3"),
           "premise: the file takes a second song and the root a third");
    r.shelf->rescan();
    expect(r.songs(3) && shows(r, [&] { return r.page(r.gen(), w::Listing::PlaylistTracks, mix).total == 2; }) &&
               title_of(r, mix) == "Road",
           "the list follows its file under the new name");
}

void a_tree_list_name_survives_a_restart()
{
    Rig r;
    int64_t mix = tree_list(r, "Lists/mix.m3u8", "mix");
    if (!mix)
        return;
    expect(renamed(r.shelf->rename_list(mix, "Road"), w::Renamed::Done), "the rename answers done");
    expect(settled(r), "the name lands before the restart");
    r.shelf.reset();
    r.open();
    expect(r.songs(2) && lists_shown(r, 1) && title_of(r, mix) == "Road", "the name comes back after a restart");
}

void a_rename_back_to_the_files_name_drops_the_entry()
{
    Rig r;
    int64_t mix = tree_list(r, "Lists/mix.m3u8", "mix");
    if (!mix)
        return;
    expect(renamed(r.shelf->rename_list(mix, "Road"), w::Renamed::Done) && names_kept(r) == 1, "the name is kept");
    expect(renamed(r.shelf->rename_list(mix, "mix"), w::Renamed::Done) && title_of(r, mix) == "mix" &&
               names_kept(r) == 0,
           "a rename back to the file's name drops the entry");
}

void a_deleted_tree_list_drops_its_name()
{
    Rig r;
    int64_t mix = tree_list(r, "Lists/mix.m3u8", "mix");
    if (!mix)
        return;
    expect(renamed(r.shelf->rename_list(mix, "Road"), w::Renamed::Done) && names_kept(r) == 1, "the name is kept");
    bool gone = false;
    r.shelf->delete_list(mix, &gone);
    expect(gone && names_kept(r) == 0 && lists_shown(r, 0), "the delete drops the name with the list");
}

void a_removed_root_drops_its_names()
{
    Rig r;
    int64_t mix = tree_list(r, "Lists/mix.m3u8", "mix");
    if (!mix)
        return;
    expect(renamed(r.shelf->rename_list(mix, "Road"), w::Renamed::Done) && names_kept(r) == 1, "the name is kept");
    uint32_t gone = 0;
    r.shelf->remove_root("content://tree/primary%3AMusic%2FTones", gone);
    expect(gone == 0 && names_kept(r) == 0, "removing the root drops its names");
}

void a_scan_without_the_file_drops_its_name()
{
    Rig r;
    int64_t mix = tree_list(r, "Lists/mix.m3u8", "mix");
    if (!mix)
        return;
    expect(renamed(r.shelf->rename_list(mix, "Road"), w::Renamed::Done) && names_kept(r) == 1, "the name is kept");
    expect(unlink((r.tree + "/r0/Lists/mix.m3u8").c_str()) == 0 &&
               copy_file(g_fixtures + "/m22.mp3", r.tree + "/r0/Tones/04 d.mp3"),
           "premise: the file goes and the root takes a third song");
    r.shelf->rescan();
    expect(r.songs(3) && lists_shown(r, 0) && names_kept(r) == 0, "a scan without the file drops its name");
    expect(put_text(r.tree + "/r0/Lists/mix.m3u8", "../Tones/01 a.mp3\n") &&
               copy_file(g_fixtures + "/m22.mp3", r.tree + "/r0/Tones/05 e.mp3"),
           "premise: the file comes back and the root takes a fourth song");
    r.shelf->rescan();
    expect(r.songs(4) && shows(r, [&] { return title_of(r, mix) == "mix"; }), "the file back shows its own name");
}

void an_away_root_keeps_its_names()
{
    Rig r;
    int64_t mix = tree_list(r, "Lists/mix.m3u8", "mix");
    expect(r.add("More", 3), "premise: a second root");
    if (!mix)
        return;
    expect(renamed(r.shelf->rename_list(mix, "Road"), w::Renamed::Done) && names_kept(r) == 1, "the name is kept");
    std::string r0 = r.tree + "/r0";
    expect(rename(r0.c_str(), (r0 + ".out").c_str()) == 0 &&
               copy_file(g_fixtures + "/m22.mp3", r.tree + "/r1/More/04 d.mp3"),
           "premise: r0 leaves and r1 takes a song");
    uint32_t g = r.gen();
    r.shelf->rescan();
    expect(shows(r, [&] { return r.gen() > g; }) && names_kept(r) == 1, "a scan while the root is away keeps its names");
    expect(rename((r0 + ".out").c_str(), r0.c_str()) == 0 &&
               copy_file(g_fixtures + "/m22.mp3", r.tree + "/r0/Tones/05 e.mp3"),
           "premise: r0 comes back with a song more");
    g = r.gen();
    r.shelf->mounted();
    expect(shows(r, [&] { return r.gen() > g && title_of(r, mix) == "Road"; }), "the root back shows the name");
}

class Unreadable : public fd::TreeFs {
public:
    explicit Unreadable(const fd::TreeFs& inner) : inner_(inner) {}
    fd::TreeRes root(const std::string& path) const override { return inner_.root(path); }
    fd::TreeRes list(const std::string& dir, std::vector<fd::TreeEnt>& out) const override
    {
        return inner_.list(dir, out);
    }
    fd::TreeRes open(const std::string& path, int& fd) const override { return inner_.open(path, fd); }
    fd::TreeRes read(const std::string& path, std::vector<uint8_t>& out, size_t cap) const override
    {
        if (lists && path.size() > 5 && path.compare(path.size() - 5, 5, ".m3u8") == 0) {
            out.clear();
            return fd::TreeRes{fd::TreeErr::Fail, EIO};
        }
        return inner_.read(path, out, cap);
    }

    std::atomic<bool> lists{false};

private:
    const fd::TreeFs& inner_;
};

void a_scan_that_cannot_read_the_file_keeps_its_name()
{
    std::unique_ptr<fp::FileRoots> roots;
    std::unique_ptr<fp::RootFs> posix;
    std::unique_ptr<Unreadable> fs;
    Rig r([&](fp::ShelfConfig& c) {
        roots = std::make_unique<fp::FileRoots>(c.dir + "/roots.bin", c.tree);
        posix = std::make_unique<fp::RootFs>(c.tree, *roots);
        fs = std::make_unique<Unreadable>(*posix);
        c.roots = roots.get();
        c.fs = fs.get();
    });
    int64_t mix = tree_list(r, "Lists/mix.m3u8", "mix");
    if (!mix)
        return;
    expect(renamed(r.shelf->rename_list(mix, "Road"), w::Renamed::Done) && names_kept(r) == 1, "the name is kept");
    fs->lists = true;
    expect(copy_file(g_fixtures + "/m22.mp3", r.tree + "/r0/Tones/04 d.mp3"), "premise: the root takes a third song");
    r.shelf->rescan();
    expect(r.songs(3) && lists_shown(r, 0), "premise: a scan that cannot read the file shows no list");
    expect(names_kept(r) == 1, "a scan that cannot read the file keeps its name");
    fs->lists = false;
    expect(copy_file(g_fixtures + "/m22.mp3", r.tree + "/r0/Tones/05 e.mp3"), "premise: the root takes a fourth song");
    r.shelf->rescan();
    expect(r.songs(4) && shows(r, [&] { return title_of(r, mix) == "Road"; }), "the file read again shows the name");
}

void a_new_list_skips_a_renamed_tree_lists_name()
{
    Rig r;
    int64_t mix = tree_list(r, "Lists/mix.m3u8", "mix");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (!mix || songs.empty())
        return;
    expect(renamed(r.shelf->rename_list(mix, "Playlist 1"), w::Renamed::Done), "the tree list takes playlist 1");
    int64_t id = r.shelf->create_list({uint64_t(songs[0])}).value;
    expect(title_of(r, id) == "playlist 2", "a new list skips the renamed tree list's name");
}

void a_rename_of_a_gone_list_answers_gone()
{
    Rig r;
    expect(r.add("Tones", 2), "two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.empty())
        return;
    int64_t id = r.shelf->create_list({uint64_t(songs[0])}).value;
    bool gone = false;
    r.shelf->delete_list(id, &gone);
    int64_t rev = r.item(5);
    expect(renamed(r.shelf->rename_list(id, "Road"), w::Renamed::Gone), "a deleted user list answers gone");
    expect(renamed(r.shelf->rename_list(424242, "Road"), w::Renamed::Gone), "an id no list holds answers gone");
    expect(r.item(5) == rev, "nothing revises");
}

void a_rename_of_a_list_not_writable_is_refused()
{
    Rig r;
    int64_t old = tree_list(r, "Lists/old.m3u", "old");
    if (!old)
        return;
    int64_t rev = r.item(5);
    w::Reply x = r.shelf->rename_list(old, "Road");
    expect(x.tag == w::Reply::Failed && x.fault == w::Fault::Refused, "an m3u list's rename is refused");
    expect(r.item(5) == rev && title_of(r, old) == "old" && names_kept(r) == 0, "nothing moves");
}

void playlists_sort_by_their_section_key()
{
    const std::vector<std::string> want{"\xc3\x89" "mile", "Track 2", "Track 10"};
    {
        Rig r;
        mkdir((r.tree + "/r0/Lists").c_str(), 0755);
        bool written = true;
        for (const char* name : {"Track 10", "Track 2", "\xc3\x89" "mile"})
            written = written && put_text(r.tree + "/r0/Lists/" + name + ".m3u8", "../Tones/01 a.mp3\n");
        expect(written, "section key: premise: three tree lists");
        expect(r.add("Tones", 2) && lists_shown(r, 3), "section key: premise: two songs and the tree lists");
        expect(titles(r) == want, "section key: tree lists sort an accented name by its letter and numbers by value");
    }
    Rig r;
    expect(r.add("Tones", 2), "section key: premise: two songs");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.empty())
        return;
    bool made = true;
    for (const char* name : {"Track 10", "Track 2", "\xc3\x89" "mile"}) {
        int64_t id = r.shelf->create_list({uint64_t(songs[0])}).value;
        made = made && renamed(r.shelf->rename_list(id, name), w::Renamed::Done);
    }
    expect(made && lists_shown(r, 3), "section key: premise: three user lists");
    expect(titles(r) == want, "section key: user lists sort the same way");
}

void the_listing_sorts_by_the_new_name()
{
    Rig r;
    expect(put_text(r.tree + "/r0/Lists/apple.m3u8", "../Tones/01 a.mp3\n") &&
               put_text(r.tree + "/r0/Lists/mango.m3u8", "../Tones/01 a.mp3\n"),
           "premise: two tree lists");
    expect(r.add("Tones", 2) && lists_shown(r, 2), "premise: two songs and the lists");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    int64_t apple = row_id(r, w::Listing::Playlists, "apple");
    if (songs.empty() || !apple)
        return;
    int64_t id = r.shelf->create_list({uint64_t(songs[0])}).value;
    expect(titles(r) == (std::vector<std::string>{"apple", "mango", "playlist 1"}), "premise: the order before");
    expect(renamed(r.shelf->rename_list(apple, "zebra"), w::Renamed::Done), "the tree list renames");
    expect(titles(r) == (std::vector<std::string>{"mango", "playlist 1", "zebra"}), "the tree list sorts by its new name");
    expect(renamed(r.shelf->rename_list(id, "aardvark"), w::Renamed::Done), "the user list renames");
    expect(titles(r) == (std::vector<std::string>{"aardvark", "mango", "zebra"}), "the user list sorts by its new name");
}

void a_deleting_query_is_not_the_shelfs_to_answer()
{
    Rig r;
    expect(r.add("Tones", 2), "premise: two songs scanned");
    std::vector<int64_t> songs = r.ids(r.page(r.gen(), w::Listing::Songs));
    if (songs.empty())
        return;
    w::Query q;
    q.tag = w::Query::Deleting;
    q.kind = w::Kind::Song;
    q.id = songs[0];
    w::Answer a;
    expect(!r.shelf->answer(r.gen(), q, a), "a deleting query reaches the shelf unanswered");
}

int main(int argc, char** argv)
{
    if (argc < 2) {
        printf("shelf: usage: shelf_test <fixtures>\n");
        return 2;
    }
    g_fixtures = argv[1];
    pins_revise_and_prune_at_a_new_generation();
    history_is_newest_first_and_revises();
    plays_come_after_the_cursor_of_their_log_once_durable();
    lyrics_take_the_beside_lrc_the_tag_and_the_store_in_funeos_order();
    favorites_are_newest_first_and_revise();
    favorites_add_the_batch_first_and_edit_by_row();
    playlists_take_the_merge_order();
    create_names_the_lowest_free_playlist_number();
    list_edits_take_the_revision_with_its_generation();
    tree_lists_are_read_and_their_edits_go_to_the_files_dir();
    an_edit_of_a_tree_list_past_the_cap_fails();
    a_read_only_tree_list_refuses_its_edits();
    offsets_keep_the_newest_4096();
    a_changed_store_copy_resets_the_offset_and_the_same_copy_keeps_it();
    a_deleted_store_copy_is_gone();
    art_comes_within_max_side_folder_covers_included();
    picture_sizes_come_from_the_header();
    old_views_answer_live_listings_and_expire_at_the_lease();
    the_library_is_ready_at_start_with_no_roots_and_no_index();
    an_index_with_no_roots_turns_ready_at_the_boot_take();
    roots_and_an_index_turn_ready_at_the_boot_take();
    roots_with_no_index_turn_ready_at_the_scan_take();
    a_corrupt_index_and_a_failed_scan_turn_ready_at_the_answer();
    a_service_pin_is_refused_and_a_stored_one_goes_at_the_boot_take();
    the_drop_hook_runs_for_a_changed_root_and_every_root_at_a_mount_outside_the_lock();
    a_tracks_artists_come_in_order_with_their_mbids_and_card_photos();
    an_unreadable_dir_reads_not_read();
    a_card_read_holds_no_shelf_lock();
    a_card_store_made_while_out_is_found_after_the_mount();
    an_ok_photo_is_kept_and_served_again_with_no_second_render();
    undecodable_and_refused_sources_are_marked_and_the_artist_tier_shows();
    io_torn_cut_and_error_keep_and_mark_nothing();
    a_file_changed_since_the_listing_is_stale();
    a_listing_over_4_mib_is_refused_before_the_open();
    two_asks_of_one_key_render_once();
    an_exact_frame_is_rendered_whole_and_its_outcomes_mark_by_tier();
    a_listing_the_file_never_matches_is_stale_once_until_its_roots_drop();
    an_undecodable_artist_jpg_is_not_rendered_again_until_its_roots_drop();
    another_crc_renders_again();
    a_fetched_photo_renders_through_its_function_and_keeps_by_outcome();
    an_album_in_one_folder_is_offered_with_its_count_and_artist();
    an_unknown_album_is_not_offered();
    an_album_in_two_folders_is_not_offered();
    disc_folders_count_as_one();
    an_album_across_two_roots_is_not_offered();
    an_album_at_a_roots_top_is_offered();
    a_user_list_rename_keeps_its_tracks();
    a_name_another_list_holds_in_any_ascii_case_is_taken();
    a_name_funeos_refuses_is_not_allowed();
    an_m3u8_list_in_playlists_cannot_take_favorites();
    a_list_outside_playlists_can_take_favorites();
    a_user_list_cannot_take_favorites();
    a_tree_list_rename_keeps_its_file_and_its_tracks_follow_it();
    a_tree_list_name_survives_a_restart();
    a_rename_back_to_the_files_name_drops_the_entry();
    a_deleted_tree_list_drops_its_name();
    a_removed_root_drops_its_names();
    a_scan_without_the_file_drops_its_name();
    an_away_root_keeps_its_names();
    a_scan_that_cannot_read_the_file_keeps_its_name();
    a_new_list_skips_a_renamed_tree_lists_name();
    a_rename_of_a_gone_list_answers_gone();
    a_rename_of_a_list_not_writable_is_refused();
    the_listing_sorts_by_the_new_name();
    playlists_sort_by_their_section_key();
    a_deleting_query_is_not_the_shelfs_to_answer();
    printf(failed ? "shelf: FAILED\n" : "shelf: ok\n");
    return failed;
}
