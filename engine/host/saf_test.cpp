#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <iterator>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#include "decoder.h"
#include "mp4.h"
#include "saf_source.h"

namespace {

int failed = 0;
std::string dir;

void expect(bool ok, const std::string& what)
{
    if (!ok) {
        printf("saf: FAIL %s\n", what.c_str());
        failed = 1;
    }
}

std::vector<uint8_t> load(const std::string& path)
{
    std::ifstream f(path, std::ios::binary);
    return std::vector<uint8_t>(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
}

class MemSource : public fa::Source {
public:
    explicit MemSource(std::vector<uint8_t> b) : b_(std::move(b)) {}
    int64_t read(void* dst, int64_t n) override
    {
        int64_t r = pread(dst, n, pos_);
        if (r > 0)
            pos_ += r;
        return r;
    }
    bool seek(int64_t pos) override
    {
        if (pos < 0 || pos > size())
            return false;
        pos_ = pos;
        return true;
    }
    int64_t tell() const override { return pos_; }
    int64_t size() const override { return int64_t(b_.size()); }
    int64_t pread(void* dst, int64_t n, int64_t off) override
    {
        if (off < 0 || n < 0)
            return -1;
        if (off >= size())
            return 0;
        int64_t k = std::min(n, size() - off);
        memcpy(dst, b_.data() + off, size_t(k));
        return k;
    }

private:
    std::vector<uint8_t> b_;
    int64_t pos_ = 0;
};

bool decode(fa::Source* s, std::vector<int32_t>& out, uint64_t seek_to)
{
    std::string err;
    std::unique_ptr<fa::Decoder> d = fa::make_decoder(s, err, false);
    if (!d)
        return false;
    if (seek_to && !d->seek(seek_to))
        return false;
    uint32_t ch = d->format().channels;
    std::vector<int32_t> buf(size_t(1000) * ch);
    for (;;) {
        int64_t n = d->read(buf.data(), 1000);
        if (n < 0)
            return false;
        if (n == 0)
            return true;
        out.insert(out.end(), buf.begin(), buf.begin() + n * ch);
    }
}

int pipe_read = -1;
int resolved = 0, resolved_fd = -1;

int resolve(const std::string& path)
{
    std::string rest = path.substr(strlen(fp::kSafPrefix));
    if (rest == "pipe")
        return pipe_read;
    resolved++;
    resolved_fd = ::open((rest[0] == '/' ? rest : dir + "/" + rest).c_str(), O_RDONLY | O_CLOEXEC);
    return resolved_fd;
}

constexpr uint32_t kA44mBudgetKb = 80;

bool decode_span(fa::Source* s, std::vector<int32_t>& out, uint64_t seek_to, uint64_t frames)
{
    std::string err;
    std::unique_ptr<fa::Decoder> d = fa::make_decoder(s, err, false);
    if (!d)
        return false;
    if (seek_to && !d->seek(seek_to))
        return false;
    uint32_t ch = d->format().channels;
    std::vector<int32_t> buf(size_t(1000) * ch);
    while (out.size() < frames * ch) {
        int64_t n = d->read(buf.data(), 1000);
        if (n < 0)
            return false;
        if (n == 0)
            break;
        out.insert(out.end(), buf.begin(), buf.begin() + n * ch);
    }
    return true;
}

void side_reads_hold_a_moov_past_the_budget()
{
    std::vector<uint8_t> bytes = load(dir + "/a44m.m4a");
    expect(!bytes.empty(), "a44m.m4a is in the fixtures");
    fa::set_mp4_stream_kb(kA44mBudgetKb);
    for (uint64_t at : {uint64_t(0), uint64_t(44100) * 30, uint64_t(44100) * 2390}) {
        std::vector<int32_t> want, got;
        MemSource mem(bytes);
        expect(decode_span(&mem, want, at, 44100) && !want.empty(), "a44m.m4a: memory decode, seek " + std::to_string(at));
        fa::ReadAhead ra;
        expect(ra.open_current(std::string(fp::kSafPrefix) + "a44m.m4a") && ra.current_stream() != nullptr,
               "a44m.m4a: opens as a stream");
        expect(decode_span(ra.current(), got, at, 44100) && got == want,
               "a44m.m4a: a stream whose sample sizes pass the budget reads them in windows and decodes as the memory "
               "source, seek " +
                   std::to_string(at));
    }
    fa::set_mp4_stream_kb(2048);
}

void a_failed_stream_opens_again()
{
    std::string p = std::string(fp::kSafPrefix) + "m44.mp3";
    fa::ReadAhead ra;
    int before = resolved;
    expect(ra.open_current(p) && ra.current_stream() != nullptr, "a failing stream: the first open");
    uint8_t b[64];
    fa::StreamSource* s = ra.current_stream();
    expect(s && s->pread(b, sizeof b, 0) == int64_t(sizeof b), "a failing stream: the first read");
    int dfd = ::open(dir.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    expect(dfd >= 0 && resolved_fd >= 0 && dup2(dfd, resolved_fd) == resolved_fd,
           "a failing stream: a directory over the source's descriptor");
    if (dfd >= 0)
        ::close(dfd);
    expect(s && s->pread(b, sizeof b, 4096) <= 0 && s->failed(), "a failing stream: a read fails with EISDIR");
    expect(ra.open_current(p) && resolved == before + 2, "a failed stream is opened again, not reused, " +
                                                            std::to_string(resolved - before) + " opens");
}

void matches_memory(const std::string& name, uint64_t seek_to)
{
    std::vector<uint8_t> bytes = load(name[0] == '/' ? name : dir + "/" + name);
    std::vector<int32_t> want, got;
    MemSource mem(bytes);
    expect(decode(&mem, want, seek_to) && !want.empty(), name + ": memory decode");
    fa::ReadAhead ra;
    expect(ra.open_current(std::string(fp::kSafPrefix) + name), name + ": opens through the stream");
    expect(ra.current_stream() != nullptr, name + ": is a stream");
    expect(decode(ra.current(), got, seek_to) && got == want,
           name + ": decodes as the memory source, seek " + std::to_string(seek_to));
}

}

int main(int argc, char** argv)
{
    if (argc < 2) {
        printf("saf: usage: saf_test <fixtures>\n");
        return 2;
    }
    dir = argv[1];
    fp::register_saf(resolve);

    std::string path = std::string(fp::kSafPrefix) + "m44.mp3";
    expect(fa::stream_claimed(path), "the saf prefix is claimed");
    std::shared_ptr<fa::StreamSource> s = fa::open_stream(path);
    std::vector<uint8_t> bytes = load(dir + "/m44.mp3");
    expect(s && s->size() == int64_t(bytes.size()), "a regular file opens with its size");
    if (s) {
        std::vector<uint8_t> a(4096);
        expect(s->pread(a.data(), 4096, 1000) == 4096 && std::equal(a.begin(), a.end(), bytes.begin() + 1000),
               "pread reads the file");
        int64_t tail = s->pread(a.data(), 4096, int64_t(bytes.size()) - 100);
        expect(tail == 100, "pread stops at the end, read " + std::to_string(tail));
        expect(s->ready_at(int64_t(bytes.size()), 1) == fa::Ready::End, "the end is End");
        expect(s->seek(10) && s->tell() == 10 && !s->seek(int64_t(bytes.size()) + 1), "seek within the size");
        expect(!s->timed() && s->container_ok(fa::Container::Ape) && s->container_ok(fa::Container::Dsd) &&
                   !s->container_ok(fa::Container::Adts),
               "the containers of a path source");
    }

    expect(!fa::open_stream(std::string(fp::kSafPrefix) + "missing.flac"), "a missing document opens nothing");
    expect(!fa::open_stream(std::string(fp::kSafPrefix) + "."), "a directory is refused by S_ISREG");
    int p[2];
    if (pipe(p) == 0) {
        pipe_read = p[0];
        expect(!fa::open_stream(std::string(fp::kSafPrefix) + "pipe"), "a pipe is refused by S_ISREG");
        struct stat st;
        expect(fstat(p[0], &st) != 0, "the refused descriptor is closed");
        ::close(p[1]);
    }

    matches_memory("m44.mp3", 0);
    matches_memory("s48v.mp3", 0);
    matches_memory("s48v.mp3", 5000);
    side_reads_hold_a_moov_past_the_budget();
    a_failed_stream_opens_again();

    const char* tmp = getenv("TMPDIR");
    std::string tagged = std::string(tmp && *tmp ? tmp : "/tmp") + "/saf_test.XXXXXX";
    std::vector<char> tname(tagged.begin(), tagged.end());
    tname.push_back(0);
    int tfd = mkstemp(tname.data());
    if (tfd >= 0) {
        std::vector<uint8_t> plain_bytes = load(dir + "/n22.mp3");
        const uint8_t head[4] = {0xff, 0xf3, 0x40, 0xc4};
        expect(plain_bytes.size() > 4 && !memcmp(plain_bytes.data(), head, 4),
               "n22.mp3 starts with an MPEG 2 layer III 32 kbps 22050 Hz mono header, 104 byte frames");
        uint8_t tag[128] = {};
        memcpy(tag, "TAG", 3);
        memcpy(tag + 4, head, 4);
        memcpy(tag + 108, head, 4);
        std::vector<uint8_t> tail = plain_bytes;
        tail.insert(tail.end(), tag, tag + sizeof tag);
        expect(::write(tfd, tail.data(), tail.size()) == ssize_t(tail.size()), "the ID3v1 tailed copy is written");
        ::close(tfd);
        tagged = tname.data();
        matches_memory(tagged, 0);
        std::vector<int32_t> plain, got;
        MemSource mem(plain_bytes);
        fa::ReadAhead tra;
        expect(decode(&mem, plain, 0) && tra.open_current(std::string(fp::kSafPrefix) + tagged) &&
                   decode(tra.current(), got, 0) && got == plain,
               "an ID3v1 tail holding two frame headers decodes as the file without it, " +
                   std::to_string(got.size()) + " against " + std::to_string(plain.size()) + " samples");
        unlink(tagged.c_str());
    } else {
        expect(false, "a temp file for the ID3v1 case");
    }

    fa::ReadAhead ra;
    expect(!ra.open_current(std::string(fp::kSafPrefix) + "."), "ReadAhead refuses a directory document");
    fp::unregister_saf();
    expect(!fa::stream_claimed(path), "unregister drops the prefix");

    if (!failed)
        printf("saf: ok\n");
    return failed;
}
