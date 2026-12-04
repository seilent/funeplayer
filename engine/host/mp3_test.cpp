#include <algorithm>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

#include "decoder.h"

namespace {

int failed = 0;

void fail(const std::string& what)
{
    printf("mp3: FAIL %s\n", what.c_str());
    failed = 1;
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
        if (k > 0)
            memcpy(dst, b_.data() + off, size_t(k));
        return k;
    }

private:
    std::vector<uint8_t> b_;
    int64_t pos_ = 0;
};

uint32_t be32(const uint8_t* p)
{
    return uint32_t(p[0]) << 24 | uint32_t(p[1]) << 16 | uint32_t(p[2]) << 8 | p[3];
}

int64_t lame_math(const std::vector<uint8_t>& b)
{
    if (b.size() < 64)
        return -1;
    const uint8_t* h = b.data();
    bool mpeg1 = (h[1] >> 3) & 1;
    bool mono = (h[3] >> 6) == 3;
    size_t side = mpeg1 ? (mono ? 17 : 32) : (mono ? 9 : 17);
    const uint8_t* q = h + 4 + side;
    if (memcmp(q, "Xing", 4) && memcmp(q, "Info", 4))
        return -1;
    uint32_t flags = be32(q + 4);
    const uint8_t* r = q + 8;
    if (!(flags & 1))
        return -1;
    uint32_t frames = be32(r);
    r += 4;
    if (flags & 2)
        r += 4;
    if (flags & 4)
        r += 100;
    if (flags & 8)
        r += 4;
    uint32_t delay = uint32_t(r[21]) << 4 | r[22] >> 4;
    uint32_t pad = uint32_t(r[22] & 0x0f) << 8 | r[23];
    return int64_t(frames) * (mpeg1 ? 1152 : 576) - delay - pad;
}

std::vector<uint8_t> load(const std::string& path)
{
    std::ifstream f(path, std::ios::binary);
    return std::vector<uint8_t>(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
}

bool decode_all(fa::Decoder& d, std::vector<int32_t>& out)
{
    uint32_t ch = d.format().channels;
    std::vector<int32_t> buf(size_t(1000) * ch);
    for (;;) {
        int64_t n = d.read(buf.data(), 1000);
        if (n < 0)
            return false;
        if (n == 0)
            return true;
        out.insert(out.end(), buf.begin(), buf.begin() + n * ch);
    }
}

bool slice(fa::Decoder& d, const std::vector<int32_t>& full, uint64_t at, uint64_t n)
{
    uint32_t ch = d.format().channels;
    std::vector<int32_t> buf(size_t(n) * ch);
    uint64_t got = 0;
    while (got < n) {
        int64_t r = d.read(buf.data() + got * ch, uint32_t(n - got));
        if (r <= 0)
            break;
        got += uint64_t(r);
    }
    return got == n && std::equal(buf.begin(), buf.end(), full.begin() + long(at * ch));
}

struct Case {
    const char* file;
    uint32_t rate;
    uint32_t channels;
    uint64_t frames;
    bool tagged;
};

void check(const std::string& dir, const Case& c)
{
    std::string name = c.file;
    std::vector<uint8_t> bytes = load(dir + "/" + name);
    if (bytes.empty()) {
        fail(name + ": no fixture");
        return;
    }
    int64_t math = lame_math(bytes);
    if (c.tagged && math != int64_t(c.frames))
        fail(name + ": lame header math " + std::to_string(math) + ", want " + std::to_string(c.frames));
    MemSource src(bytes);
    std::unique_ptr<fa::Decoder> d = fa::make_mp3();
    std::string err;
    if (!d->open(&src, err)) {
        fail(name + ": open: " + err);
        return;
    }
    const fa::PcmFormat& f = d->format();
    if (f.rate != c.rate || f.channels != c.channels || f.bits != 24 || f.bytes != 4)
        fail(name + ": format " + std::to_string(f.rate) + " " + std::to_string(f.channels) + " " +
             std::to_string(f.bits) + " " + std::to_string(f.bytes));
    uint64_t want_length = c.tagged ? c.frames : 0;
    if (d->length() != want_length)
        fail(name + ": length " + std::to_string(d->length()) + ", want " + std::to_string(want_length));
    std::vector<int32_t> full;
    if (!decode_all(*d, full)) {
        fail(name + ": read failed");
        return;
    }
    uint64_t total = full.size() / c.channels;
    if (total != c.frames) {
        fail(name + ": decoded " + std::to_string(total) + " frames, want " + std::to_string(c.frames));
        return;
    }
    const uint64_t at[] = {0, 1, 575, 576, 1151, 1152, 1153, 5000, total / 2, total - 1};
    for (uint64_t p : at) {
        uint64_t n = std::min<uint64_t>(2000, total - p);
        if (!d->seek(p) || !slice(*d, full, p, n))
            fail(name + ": seek to " + std::to_string(p));
    }
    if (!d->seek(total)) {
        fail(name + ": seek to the end");
    } else {
        int32_t one[2];
        int64_t r = d->read(one, 1);
        if (c.tagged && r != 0)
            fail(name + ": read after the end gave " + std::to_string(r));
        if (!c.tagged && (r != 1 || memcmp(one, full.data() + (total - 1) * c.channels, c.channels * 4)))
            fail(name + ": seek past the end of an untagged file does not land on its last frame");
    }
    if (c.tagged && d->seek(total + 1))
        fail(name + ": seek past the length accepted");

    std::vector<uint8_t> id3 = {'I', 'D', '3', 3, 0, 0, 0, 0, 0, 21, 'T', 'I', 'T', '2', 0, 0, 0, 11, 0, 0, 0};
    const char title[] = "test title";
    id3.insert(id3.end(), title, title + 10);
    id3.insert(id3.end(), bytes.begin(), bytes.end());
    MemSource tagged(id3);
    std::unique_ptr<fa::Decoder> e = fa::make_mp3();
    std::vector<int32_t> again;
    if (!e->open(&tagged, err) || !decode_all(*e, again) || again != full)
        fail(name + ": an id3v2 tag in front changes the decode");
}

}

int main(int argc, char** argv)
{
    if (argc != 2) {
        printf("usage: mp3_test <fixture dir>\n");
        return 2;
    }
    const Case cases[] = {
        {"m44.mp3", 44100, 1, 44177, true},
        {"s48v.mp3", 48000, 2, 48031, true},
        {"m22.mp3", 22050, 1, 22111, true},
        {"n22.mp3", 22050, 1, 23616, false},
    };
    for (const Case& c : cases)
        check(argv[1], c);

    std::vector<uint8_t> junk(4096, 0x55);
    MemSource src(junk);
    std::string err;
    if (fa::make_mp3()->open(&src, err) || err != "no mp3 frame")
        fail("junk opened or gave \"" + err + "\"");

    if (!failed)
        printf("mp3: ok\n");
    return failed;
}
