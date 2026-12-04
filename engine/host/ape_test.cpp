#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#include "decoder.h"

#include "All.h"
#include "IAPEIO.h"
#include "MACLib.h"

namespace {

constexpr double kPi = 3.14159265358979323846;

int failed = 0;

void fail(const std::string& what)
{
    printf("ape: FAIL %s\n", what.c_str());
    failed = 1;
}

class MemIo : public APE::IAPEIO {
public:
    std::vector<uint8_t> bytes;

    int Open(const APE::str_utfn*, bool) override { return APE_ERROR_SUCCESS; }
    int Close() override { return APE_ERROR_SUCCESS; }
    int Read(void* dst, APE::int64 n, APE::int64* got) override
    {
        APE::int64 k = std::max<APE::int64>(0, std::min<APE::int64>(n, APE::int64(bytes.size()) - pos_));
        if (k > 0)
            memcpy(dst, bytes.data() + pos_, size_t(k));
        pos_ += k;
        if (got)
            *got = k;
        return APE_ERROR_SUCCESS;
    }
    int Write(const void* src, APE::int64 n, APE::int64* put) override
    {
        if (n > 0) {
            if (size_t(pos_ + n) > bytes.size())
                bytes.resize(size_t(pos_ + n));
            memcpy(bytes.data() + pos_, src, size_t(n));
            pos_ += n;
        }
        if (put)
            *put = n > 0 ? n : 0;
        return APE_ERROR_SUCCESS;
    }
    int Seek(APE::int64 at, APE::SeekMethod how) override
    {
        APE::int64 to = how == APE::SeekFileBegin   ? at
                        : how == APE::SeekFileCurrent ? pos_ + at
                                                      : APE::int64(bytes.size()) - (at < 0 ? -at : at);
        if (to < 0)
            return APE_ERROR_UNDEFINED;
        pos_ = to;
        return APE_ERROR_SUCCESS;
    }
    int Create(const APE::str_utfn*) override
    {
        bytes.clear();
        pos_ = 0;
        return APE_ERROR_SUCCESS;
    }
    int Delete() override { return Create(nullptr); }
    int SetEOF() override
    {
        bytes.resize(size_t(pos_));
        return APE_ERROR_SUCCESS;
    }
    unsigned char* GetBuffer(int* n) override
    {
        if (n)
            *n = int(bytes.size());
        return bytes.data();
    }
    APE::int64 GetPosition() override { return pos_; }
    APE::int64 GetSize() override { return APE::int64(bytes.size()); }

private:
    APE::int64 pos_ = 0;
};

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

struct Case {
    const char* name;
    uint32_t rate;
    uint32_t channels;
    uint32_t bits;
    int level;
    uint64_t frames;
    bool any;
};

std::vector<int32_t> make_pcm(const Case& c)
{
    std::vector<int32_t> pcm(size_t(c.frames) * c.channels);
    double top = double(1 << (c.bits - 1)) - 1;
    uint32_t x = 0x2545f491u ^ (c.rate * 31 + c.channels * 7 + c.bits * 131 + uint32_t(c.level));
    for (size_t i = 0; i < size_t(c.frames); i++)
        for (uint32_t ch = 0; ch < c.channels; ch++) {
            x = x * 1664525u + 1013904223u;
            double t = double(i) / c.rate;
            double v = 0.55 * std::sin(2 * kPi * (220.0 * (ch + 1)) * t) + 0.25 * std::sin(2 * kPi * 3517.0 * t) +
                       0.05 * (double(int32_t(x)) / 2147483648.0);
            pcm[i * c.channels + ch] = int32_t(std::lrint(std::max(-1.0, std::min(1.0, v)) * top));
        }
    return pcm;
}

std::vector<uint8_t> encode(const Case& c, const std::vector<int32_t>& pcm)
{
    size_t bps = c.bits / 8;
    std::vector<uint8_t> raw(pcm.size() * bps);
    for (size_t i = 0; i < pcm.size(); i++)
        for (size_t b = 0; b < bps; b++)
            raw[i * bps + b] = uint8_t(uint32_t(pcm[i]) >> (8 * b));
    APE::WAVEFORMATEX wfe;
    FillWaveFormatEx(&wfe, WAVE_FORMAT_PCM, int(c.rate), int(c.bits), int(c.channels));
    MemIo out;
    int rc = APE_ERROR_UNDEFINED;
    std::unique_ptr<APE::IAPECompress> enc(CreateIAPECompress(&rc));
    if (!enc || rc != APE_ERROR_SUCCESS)
        return {};
    if (enc->StartEx(&out, &wfe, false, APE::int64(raw.size()), c.level) != APE_ERROR_SUCCESS)
        return {};
    if (enc->AddData(raw.data(), APE::int64(raw.size())) != APE_ERROR_SUCCESS)
        return {};
    if (enc->Finish(nullptr, 0, 0) != APE_ERROR_SUCCESS)
        return {};
    return out.bytes;
}

int32_t want(const Case& c, int32_t v)
{
    return c.bits == 16 ? v : int32_t(uint32_t(v) << 8);
}

int32_t sample(const Case& c, const uint8_t* p, size_t i)
{
    if (c.bits == 16) {
        int16_t s;
        memcpy(&s, p + 2 * i, sizeof s);
        return s;
    }
    int32_t s;
    memcpy(&s, p + 4 * i, sizeof s);
    return s;
}

uint64_t read_into(fa::Decoder& d, std::vector<uint8_t>& out, uint64_t n, bool& error)
{
    uint32_t fb = uint32_t(d.format().channels) * d.format().bytes;
    out.assign(size_t(n) * fb, 0);
    uint64_t got = 0;
    error = false;
    while (got < n) {
        int64_t r = d.read(out.data() + got * fb, uint32_t(std::min<uint64_t>(4099, n - got)));
        if (r < 0)
            error = true;
        if (r <= 0)
            break;
        got += uint64_t(r);
    }
    return got;
}

bool matches(const Case& c, const std::vector<uint8_t>& got, const std::vector<int32_t>& pcm, uint64_t at, uint64_t n)
{
    for (size_t i = 0; i < size_t(n) * c.channels; i++)
        if (sample(c, got.data(), i) != want(c, pcm[size_t(at) * c.channels + i]))
            return false;
    return true;
}

uint64_t frame_blocks(int level)
{
    return level >= 5000 ? 73728 * 16 : level >= 4000 ? 73728 * 4 : 73728;
}

void check(const Case& c)
{
    std::string name = c.name;
    std::vector<int32_t> pcm = make_pcm(c);
    std::vector<uint8_t> file = encode(c, pcm);
    if (file.empty()) {
        fail(name + ": encode failed");
        return;
    }
    MemSource src(file);
    std::unique_ptr<fa::Decoder> d = fa::make_ape(c.any);
    std::string err;
    if (!d->open(&src, err)) {
        fail(name + ": open: " + err);
        return;
    }
    const fa::PcmFormat& f = d->format();
    if (f.rate != c.rate || f.channels != c.channels || f.bits != c.bits || f.bytes != (c.bits == 16 ? 2 : 4))
        fail(name + ": format");
    if (d->length() != c.frames)
        fail(name + ": length " + std::to_string(d->length()));
    std::vector<uint8_t> got;
    bool error = false;
    uint64_t n = read_into(*d, got, c.frames + 1, error);
    if (error || n != c.frames || !matches(c, got, pcm, 0, n))
        fail(name + ": decode differs from the pcm it was encoded from (" + std::to_string(n) + " frames)");
    uint64_t per = frame_blocks(c.level);
    const uint64_t at[] = {0, 1, per - 1, per, per + 7, c.frames / 2, c.frames - 1};
    for (uint64_t p : at) {
        if (p >= c.frames)
            continue;
        uint64_t k = std::min<uint64_t>(3000, c.frames - p);
        if (!d->seek(p) || read_into(*d, got, k, error) != k || !matches(c, got, pcm, p, k))
            fail(name + ": seek to " + std::to_string(p));
    }
    if (d->seek(c.frames))
        fail(name + ": seek to the length accepted");
}

void refuse(const Case& c, const std::string& why)
{
    std::vector<int32_t> pcm = make_pcm(c);
    std::vector<uint8_t> file = encode(c, pcm);
    MemSource src(file);
    std::string err;
    if (file.empty() || fa::make_ape(c.any)->open(&src, err) || err.find(why) == std::string::npos)
        fail(std::string(c.name) + ": not refused for \"" + why + "\" (got \"" + err + "\")");
}

void corrupt()
{
    const Case c = {"16 bit stereo 44100 level 2000 corrupt", 44100, 2, 16, 2000, 73728 * 2 + 1234, false};
    std::vector<int32_t> pcm = make_pcm(c);
    std::vector<uint8_t> file = encode(c, pcm);
    if (file.size() < 4096) {
        fail("corrupt: encode failed");
        return;
    }
    file[file.size() - 1000] ^= 0x5a;
    MemSource src(file);
    std::unique_ptr<fa::Decoder> d = fa::make_ape();
    std::string err;
    if (!d->open(&src, err)) {
        fail("corrupt: open: " + err);
        return;
    }
    std::vector<uint8_t> got;
    bool error = false;
    uint64_t n = read_into(*d, got, c.frames, error);
    if (!error || n != 73728 * 2 || !matches(c, got, pcm, 0, n) || d->error().empty())
        fail("corrupt: " + std::to_string(n) + " frames before the error, error " + std::to_string(error) + " \"" +
             d->error() + "\"");
    if (!d->seek(0) || read_into(*d, got, 4096, error) != 4096 || !matches(c, got, pcm, 0, 4096))
        fail("corrupt: no decode after a seek back");
    if (d->seek(73728 * 2 + 100) && read_into(*d, got, 4096, error) != 0)
        fail("corrupt: a seek into the damaged frame gave frames");
}

uint32_t get32(const std::vector<uint8_t>& b, size_t at)
{
    return uint32_t(b[at]) | uint32_t(b[at + 1]) << 8 | uint32_t(b[at + 2]) << 16 | uint32_t(b[at + 3]) << 24;
}

void put32(std::vector<uint8_t>& b, size_t at, uint32_t v)
{
    for (size_t k = 0; k < 4; k++)
        b[at + k] = uint8_t(v >> (8 * k));
}

void malformed()
{
    const Case c = {"16 bit stereo 44100 level 2000 malformed", 44100, 2, 16, 2000, 73728 * 2 + 1234, false};
    std::vector<int32_t> pcm = make_pcm(c);
    std::vector<uint8_t> file = encode(c, pcm);
    if (file.size() < 4096) {
        fail("malformed: encode failed");
        return;
    }
    struct Edit {
        const char* name;
        size_t at;
        uint32_t value;
        const char* why;
        size_t pad;
    };
    uint32_t table = get32(file, 8) + get32(file, 12);
    const Edit edits[] = {
        {"a seek table one entry short of the frames", 16, 2 * 4, "ape seek table", 0},
        {"a falling seek table", table + 4, get32(file, table) - 1, "ape seek table", 0},
        {"a seek table over 1 << 20 entries inside the file", 16, ((1u << 20) + 1) * 4, "ape seek table", 5u << 20},
        {"a seek table longer than the file", 16, uint32_t(file.size()), "ape seek table", 0},
        {"a descriptor under 52 bytes", 8, 40, "ape descriptor", 0},
        {"a header under 24 bytes", 12, 20, "ape descriptor", 0},
    };
    for (const Edit& e : edits) {
        std::vector<uint8_t> b = file;
        b.resize(b.size() + e.pad, 0);
        put32(b, e.at, e.value);
        MemSource src(b);
        std::string err;
        if (fa::make_ape()->open(&src, err) || err != e.why)
            fail(std::string("malformed: ") + e.name + " gave \"" + err + "\"");
    }

    uint32_t one = get32(file, table + 4), two = get32(file, table + 8);
    std::vector<uint8_t> cut(file.begin(), file.begin() + long(one + (two - one) / 2));
    MemSource short_src(cut);
    std::unique_ptr<fa::Decoder> t = fa::make_ape();
    std::string terr;
    std::vector<uint8_t> head;
    bool broke = false;
    if (!t->open(&short_src, terr)) {
        fail("malformed: a truncated file does not open: " + terr);
    } else {
        uint64_t n = read_into(*t, head, c.frames, broke);
        if (!broke || n != 73728 || !matches(c, head, pcm, 0, n) || t->error() != "ape truncated")
            fail("malformed: a truncated file gave " + std::to_string(n) + " frames, error \"" + t->error() + "\"");
        if (!t->seek(0) || read_into(*t, head, 4096, broke) != 4096 || !matches(c, head, pcm, 0, 4096))
            fail("malformed: a truncated file does not decode after a seek back");
    }

    std::vector<uint8_t> tagged = {'I', 'D', '3', 3, 0, 0, 0, 0, 0, 21, 'T', 'I', 'T', '2', 0, 0, 0, 11, 0, 0, 0};
    const char title[] = "test title";
    tagged.insert(tagged.end(), title, title + 10);
    tagged.insert(tagged.end(), file.begin(), file.end());
    MemSource src(tagged);
    std::unique_ptr<fa::Decoder> d = fa::make_ape();
    std::string err;
    std::vector<uint8_t> got;
    bool error = false;
    if (!d->open(&src, err) || read_into(*d, got, c.frames + 1, error) != c.frames || error ||
        !matches(c, got, pcm, 0, c.frames))
        fail("malformed: an id3v2 tag in front changes the decode (\"" + err + "\")");
}

}

int main()
{
    const Case cases[] = {
        {"16 bit stereo 44100 level 1000", 44100, 2, 16, 1000, 80000, false},
        {"16 bit stereo 44100 level 2000", 44100, 2, 16, 2000, 73728 * 2 + 1234, false},
        {"16 bit stereo 44100 level 3000", 44100, 2, 16, 3000, 80000, false},
        {"16 bit mono 44100 level 4000", 44100, 1, 16, 4000, 300001, false},
        {"16 bit mono 44100 level 2000", 44100, 1, 16, 2000, 80000, false},
        {"24 bit stereo 96000 level 2000", 96000, 2, 24, 2000, 80000, false},
        {"24 bit stereo 96000 level 4000", 96000, 2, 24, 4000, 80000, true},
        {"16 bit mono 44100 level 5000", 44100, 1, 16, 5000, 5000, true},
    };
    for (const Case& c : cases)
        check(c);
    refuse({"16 bit mono 44100 level 5000 budget", 44100, 1, 16, 5000, 5000, false}, "outside the decode budget");
    refuse({"24 bit stereo 96000 level 4000 budget", 96000, 2, 24, 4000, 5000, false}, "outside the decode budget");
    corrupt();
    malformed();

    std::vector<uint8_t> junk(4096, 0x55);
    MemSource src(junk);
    std::string err;
    if (fa::make_ape()->open(&src, err))
        fail("junk opened");

    if (!failed)
        printf("ape: ok\n");
    return failed;
}
