#include <algorithm>
#include <chrono>
#include <climits>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <memory>
#include <mutex>
#include <regex>
#include <set>
#include <sstream>
#include <string>
#include <thread>
#include <unistd.h>
#include <vector>

#include "decoder.h"
#include "engine.h"
#include "saf_source.h"
#include "sink.h"
#include "source.h"

namespace {

constexpr uint32_t kWarm = 4096;
constexpr uint32_t kSeekFrames = 20000;
constexpr uint32_t kChunk = 4096;
constexpr int kRunSeconds = 60;

struct Case {
    std::string name, mode;
    std::vector<std::string> files;
    std::string target, cls;
};

struct Dump {
    std::vector<uint8_t> pcm;
    std::string fmt;
};

class Capture : public fa::Sink {
public:
    struct Stream {
        fa::PcmFormat in;
        fa::OutFormat out;
        std::vector<uint8_t> bytes;
    };

    explicit Capture(int want) : want_(want) {}

    bool open(const fa::PcmFormat& in, fa::SinkInfo& info, const fa::SinkRequest& req) override
    {
        std::lock_guard<std::mutex> g(mu_);
        fa::OutFormat f = want_ >= 0 ? fa::OutFormat(want_) : in.bits <= 16 ? fa::OutFormat::S16 : fa::OutFormat::S32;
        info.format = f;
        info.channels = 2;
        info.period = req.period ? req.period : 1024;
        info.buffer = info.period * (req.count ? req.count : 4);
        streams_.push_back(Stream{in, f, {}});
        return true;
    }
    bool prepare() override { return true; }
    int write(const void* data, uint32_t frames) override
    {
        std::lock_guard<std::mutex> g(mu_);
        if (streams_.empty())
            return -1;
        Stream& s = streams_.back();
        const uint8_t* p = static_cast<const uint8_t*>(data);
        s.bytes.insert(s.bytes.end(), p, p + size_t(frames) * 2 * fa::out_bytes(s.out));
        return int(frames);
    }
    bool position(uint32_t& delay, timespec& ts) override
    {
        delay = 0;
        clock_gettime(CLOCK_MONOTONIC, &ts);
        return true;
    }
    bool flush() override { return true; }
    void drain() override {}
    void close() override {}
    uint32_t xruns() const override { return 0; }
    std::vector<Stream> streams()
    {
        std::lock_guard<std::mutex> g(mu_);
        return streams_;
    }

private:
    std::mutex mu_;
    int want_;
    std::vector<Stream> streams_;
};

std::string fmt_line(uint32_t rate, uint32_t bits, uint32_t bytes, uint32_t channels, uint64_t frames, uint64_t length,
                     const char* out, size_t streams, int starts)
{
    char b[256];
    snprintf(b, sizeof b, "rate=%u bits=%u bytes=%u channels=%u frames=%llu length=%llu out=%s streams=%zu starts=%d\n",
             rate, bits, bytes, channels, (unsigned long long)frames, (unsigned long long)length, out, streams, starts);
    return b;
}

bool decode(const std::string& path, bool any, bool warm, int64_t at, Dump& d, std::string& err)
{
    fa::ReadAhead ra;
    if (!ra.open_current(path)) {
        err = "open " + path;
        return false;
    }
    std::unique_ptr<fa::Decoder> dec;
    if (any) {
        dec = fa::make_ape(true);
        if (!dec->open(ra.current(), err))
            return false;
    } else {
        dec = fa::make_decoder(ra.current(), err, false);
        if (!dec)
            return false;
    }
    const fa::PcmFormat& f = dec->format();
    size_t fb = fa::frame_bytes(f);
    std::vector<uint8_t> buf(size_t(kChunk) * fb);
    if (at >= 0 && warm) {
        int64_t w = fa::kReadAgain;
        while (w == fa::kReadAgain)
            w = dec->read(buf.data(), kWarm);
        if (w != int64_t(kWarm)) {
            err = "warm up read gave " + std::to_string(w);
            return false;
        }
    }
    if (at >= 0 && !dec->seek(uint64_t(at))) {
        err = "seek to " + std::to_string(at) + " refused";
        return false;
    }
    uint64_t frames = 0;
    for (;;) {
        uint32_t want = kChunk;
        if (at >= 0) {
            if (frames == kSeekFrames)
                break;
            want = uint32_t(std::min<uint64_t>(kChunk, kSeekFrames - frames));
        }
        int64_t n = dec->read(buf.data(), want);
        if (n == fa::kReadAgain)
            continue;
        if (n < 0) {
            err = "read error after " + std::to_string(frames) + " frames: " + dec->error();
            return false;
        }
        if (n == 0) {
            if (at >= 0) {
                err = "end after " + std::to_string(frames) + " frames of the seek";
                return false;
            }
            break;
        }
        d.pcm.insert(d.pcm.end(), buf.begin(), buf.begin() + long(size_t(n) * fb));
        frames += uint64_t(n);
    }
    d.fmt = fmt_line(f.rate, f.bits, f.bytes, f.channels, frames, dec->length(), "-", 0, 0);
    return true;
}

const char* out_name(fa::OutFormat f)
{
    return f == fa::OutFormat::S16 ? "S16" : f == fa::OutFormat::S24 ? "S24" : "S32";
}

uint32_t out_bits(fa::OutFormat f)
{
    return f == fa::OutFormat::S16 ? 16 : f == fa::OutFormat::S24 ? 24 : 32;
}

bool failure(const fa::EngineEvent& ev)
{
    return ev.type == fa::EngineEvent::OpenFailed || ev.type == fa::EngineEvent::DecodeFailed ||
           ev.type == fa::EngineEvent::ReadFailed || ev.type == fa::EngineEvent::SinkLost ||
           ev.type == fa::EngineEvent::StallTimeout;
}

bool play(const std::vector<std::string>& paths, int want, Dump& d, std::string& err)
{
    Capture sink(want);
    fa::Engine eng(&sink, nullptr);
    if (!eng.start(0)) {
        err = "engine start";
        return false;
    }
    std::vector<fa::QueueEntry> q;
    for (const std::string& p : paths)
        q.emplace_back(p);
    eng.play(q, 0);
    std::vector<uint32_t> ends;
    int starts = 0;
    bool ended = false;
    std::string bad;
    auto t0 = std::chrono::steady_clock::now();
    while (!ended && std::chrono::steady_clock::now() - t0 < std::chrono::seconds(kRunSeconds)) {
        fa::EngineEvent ev;
        while (eng.poll(ev)) {
            if (ev.type == fa::EngineEvent::Started)
                starts++;
            if (ev.type == fa::EngineEvent::Ended)
                ends.push_back(ev.gen);
            if (failure(ev) && bad.empty()) {
                char line[256];
                if (!fa::output_line(ev, line, sizeof line))
                    snprintf(line, sizeof line, "event %d track %u", int(ev.type), ev.track);
                bad = line;
            }
        }
        for (uint32_t g : ends)
            ended = ended || eng.final_end(g);
        if (!ended)
            std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    eng.stop();
    if (!bad.empty()) {
        err = "engine: " + bad;
        return false;
    }
    if (!ended) {
        err = "no final end in " + std::to_string(kRunSeconds) + " s";
        return false;
    }
    std::vector<Capture::Stream> streams = sink.streams();
    if (streams.empty()) {
        err = "no stream opened";
        return false;
    }
    fa::OutFormat of = streams[0].out;
    for (const Capture::Stream& s : streams)
        d.pcm.insert(d.pcm.end(), s.bytes.begin(), s.bytes.end());
    uint64_t frames = d.pcm.size() / (2 * fa::out_bytes(of));
    d.fmt = fmt_line(streams[0].in.rate, out_bits(of), fa::out_bytes(of), 2, frames, 0, out_name(of), streams.size(),
                     starts);
    return true;
}

bool put(const std::string& path, const void* data, size_t n)
{
    FILE* f = fopen(path.c_str(), "wb");
    if (!f)
        return false;
    bool ok = fwrite(data, 1, n, f) == n;
    return fclose(f) == 0 && ok;
}

bool parse_at(const std::string& mode, const char* prefix, int64_t& at)
{
    size_t k = strlen(prefix);
    if (mode.compare(0, k, prefix) || mode.size() == k)
        return false;
    char* end = nullptr;
    long long v = strtoll(mode.c_str() + k, &end, 10);
    if (*end || v < 0)
        return false;
    at = v;
    return true;
}

bool run(const Case& c, const std::string& fix, bool saf, Dump& d, std::string& err)
{
    std::vector<std::string> paths;
    for (const std::string& f : c.files)
        paths.push_back((saf ? std::string(fp::kSafPrefix) : std::string()) + fix + "/" + f);
    int64_t at = -1;
    if (c.mode == "dec" || c.mode == "dec+any") {
        if (paths.size() != 1) {
            err = "mode " + c.mode + " takes one file";
            return false;
        }
        return decode(paths[0], c.mode == "dec+any", false, -1, d, err);
    }
    bool self = parse_at(c.mode, "seekself:", at);
    if (self || parse_at(c.mode, "seek:", at)) {
        if (paths.size() != 1) {
            err = "mode " + c.mode + " takes one file";
            return false;
        }
        return decode(paths[0], false, !self, at, d, err);
    }
    if (c.mode == "gap") {
        if (paths.size() != 2) {
            err = "mode gap takes a+b";
            return false;
        }
        return play(paths, -1, d, err);
    }
    int want = c.mode == "eng16" ? int(fa::OutFormat::S16)
               : c.mode == "eng24" ? int(fa::OutFormat::S24)
               : c.mode == "eng32" ? int(fa::OutFormat::S32)
                                   : -1;
    if (want < 0) {
        err = "unknown mode " + c.mode;
        return false;
    }
    if (paths.size() != 1) {
        err = "mode " + c.mode + " takes one file";
        return false;
    }
    return play(paths, want, d, err);
}

bool saf_mode(const std::string& mode)
{
    return mode == "dec" || mode == "dec+any" || mode == "gap" || !mode.compare(0, 5, "seek:") ||
           !mode.compare(0, 9, "seekself:");
}

std::vector<std::string> split(const std::string& s, char sep)
{
    std::vector<std::string> out;
    std::string cur;
    std::istringstream in(s);
    while (std::getline(in, cur, sep))
        out.push_back(cur);
    return out;
}

int usage()
{
    fprintf(stderr, "usage: refdump [--saf] [--only <regex>] <cases.txt> <fix dir> <out dir>\n");
    return 2;
}

}

int main(int argc, char** argv)
{
    bool saf = false;
    std::string only;
    std::vector<std::string> args;
    for (int i = 1; i < argc; i++) {
        std::string a = argv[i];
        if (a == "--saf") {
            saf = true;
        } else if (a == "--only") {
            if (++i == argc)
                return usage();
            only = argv[i];
        } else {
            args.push_back(a);
        }
    }
    if (args.size() != 3)
        return usage();
    std::regex pick;
    try {
        pick = std::regex(only.empty() ? std::string(".") : only);
    } catch (const std::regex_error&) {
        fprintf(stderr, "refdump: bad --only regex %s\n", only.c_str());
        return 2;
    }
    char real[PATH_MAX];
    if (!realpath(args[1].c_str(), real)) {
        fprintf(stderr, "refdump: no fix dir %s\n", args[1].c_str());
        return 1;
    }
    std::string fix = real, out = args[2];
    std::ifstream in(args[0]);
    if (!in) {
        fprintf(stderr, "refdump: cannot read %s\n", args[0].c_str());
        return 1;
    }
    std::vector<Case> cases;
    std::string line;
    while (std::getline(in, line)) {
        std::istringstream ls(line);
        std::vector<std::string> t;
        std::string w;
        while (ls >> w)
            t.push_back(w);
        if (t.empty() || t[0][0] == '#')
            continue;
        if (t.size() < 5)
            continue;
        if (t[1] == "-" || t[4] == "device" || t[4] == "aux")
            continue;
        cases.push_back(Case{t[0], t[1], split(t[2], '+'), t[3], t[4]});
    }
    std::set<std::string> picked;
    for (const Case& c : cases)
        if (std::regex_search(c.name, pick)) {
            picked.insert(c.name);
            if (!c.mode.compare(0, 9, "seekself:"))
                picked.insert(c.target);
        }
    if (saf)
        fp::register_saf([](const std::string& path) {
            return ::open(path.c_str() + strlen(fp::kSafPrefix), O_RDONLY | O_CLOEXEC);
        });
    int done = 0, failed = 0;
    for (const Case& c : cases) {
        if (!picked.count(c.name) || (saf && !saf_mode(c.mode)))
            continue;
        std::string base = out + "/" + c.name;
        for (const char* ext : {".pcm", ".fmt", ".fail"})
            unlink((base + ext).c_str());
        Dump d;
        std::string err;
        bool ok = run(c, fix, saf, d, err);
        err += "\n";
        bool wrote = ok ? put(base + ".pcm", d.pcm.data(), d.pcm.size()) &&
                              put(base + ".fmt", d.fmt.data(), d.fmt.size())
                        : put(base + ".fail", err.data(), err.size());
        if (!wrote) {
            fprintf(stderr, "refdump: cannot write %s\n", base.c_str());
            return 1;
        }
        done++;
        failed += !ok;
    }
    if (saf)
        fp::unregister_saf();
    printf("refdump: %d cases, %d recorded failures\n", done, failed);
    return 0;
}
