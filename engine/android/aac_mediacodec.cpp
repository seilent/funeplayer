#include <android/api-level.h>
#include <dlfcn.h>
#include <android/log.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>

#include <algorithm>
#include <cstddef>
#include <cstring>
#include <ctime>
#include <string>
#include <vector>

#include "../funeos/player/audio/src/aac.h"
#include "aac_asc.h"

namespace fa {

namespace {

constexpr char kTag[] = "funeplayer";
constexpr char kMime[] = "audio/mp4a-latm";
constexpr char kC2[] = "c2.android.aac.decoder";
constexpr char kOmx[] = "OMX.google.aac.decoder";
constexpr int kC2Api = 29;
constexpr int64_t kUnitWaitUs = 10000;
constexpr int64_t kFirstOutputUs = 76000;
constexpr uint32_t kHeldUnits = 3;
constexpr uint32_t kOpenUnits = 4;
constexpr int64_t kLastOpenUs = 1000000;
constexpr uint32_t kAdtsHeader = 7;
constexpr int32_t kPcm16 = 2;

#ifdef FP_ENGINE_LOG
#define FP_AAC_FAIL(...) __android_log_print(ANDROID_LOG_INFO, "fp-engine", __VA_ARGS__)
#else
#define FP_AAC_FAIL(...) ((void)0)
#endif

int64_t now_us()
{
    timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return int64_t(t.tv_sec) * 1000000 + t.tv_nsec / 1000;
}

class MediaCodecCore : public AacCore {
public:
    ~MediaCodecCore() override { close(); }

    AacStep open_asc(const uint8_t* asc, uint32_t n) override
    {
        if (!fp::asc_info(asc, n, asc_)) {
            FP_AAC_FAIL("aac: open_asc: no config in %u asc bytes", n);
            return AacStep::Config;
        }
        csd_.assign(asc, asc + n);
        return start();
    }

    AacStep open_adts() override
    {
        adts_ = true;
        return AacStep::Ok;
    }

    AacStep decode(const uint8_t* unit, uint32_t n, int16_t* pcm, uint32_t cap, uint32_t& frames) override
    {
        frames = 0;
        if (adts_) {
            if (!codec_) {
                uint8_t asc[2];
                if (!adts_asc(unit, n, asc) || !fp::asc_info(asc, sizeof asc, asc_)) {
                    FP_AAC_FAIL("aac: decode: no config in the adts header");
                    return AacStep::Config;
                }
                csd_.assign(asc, asc + sizeof asc);
                AacStep s = start();
                if (s != AacStep::Ok)
                    return s;
            }
            if (n <= kAdtsHeader) {
                FP_AAC_FAIL("aac: decode: adts unit of %u bytes has no payload", n);
                return AacStep::Fill;
            }
            unit += kAdtsHeader;
            n -= kAdtsHeader;
        }
        if (!codec_ || eos_) {
            FP_AAC_FAIL("aac: decode: %s", codec_ ? "unit after the end of stream" : "no decoder");
            return AacStep::Fill;
        }
        ssize_t in = AMediaCodec_dequeueInputBuffer(codec_, kFirstOutputUs);
        if (in < 0) {
            FP_AAC_FAIL("aac: decode: dequeue input gave %zd in %d ms", in, int(kFirstOutputUs / 1000));
            return AacStep::Fill;
        }
        size_t room = 0;
        uint8_t* buf = AMediaCodec_getInputBuffer(codec_, size_t(in), &room);
        if (!buf || room < n) {
#ifdef FP_ENGINE_LOG
            media_status_t q = AMediaCodec_queueInputBuffer(codec_, size_t(in), 0, 0, pts(), 0);
            FP_AAC_FAIL("aac: decode: input %zd %s, room %zu for %u bytes, empty queue %d", in,
                        buf ? "too small" : "missing", room, n, int(q));
#else
            AMediaCodec_queueInputBuffer(codec_, size_t(in), 0, 0, pts(), 0);
#endif
            return AacStep::Fill;
        }
        memcpy(buf, unit, n);
        media_status_t q = AMediaCodec_queueInputBuffer(codec_, size_t(in), 0, n, pts(), 0);
        if (q != AMEDIA_OK) {
            FP_AAC_FAIL("aac: decode: queue input %zd of %u bytes: %d", in, n, int(q));
            return AacStep::Fill;
        }
        fed_++;
        AacStep s = take(wait_us());
        if (s != AacStep::Ok)
            return s;
        frames = give(pcm, cap);
        return AacStep::Ok;
    }

    AacStep drain(int16_t* pcm, uint32_t cap, uint32_t& frames) override
    {
        frames = 0;
        if (!codec_)
            return AacStep::Ok;
        if (!eos_) {
            ssize_t in = AMediaCodec_dequeueInputBuffer(codec_, kFirstOutputUs);
            media_status_t q = AMEDIA_OK;
            if (in < 0 || (q = AMediaCodec_queueInputBuffer(codec_, size_t(in), 0, 0, pts(),
                                                            AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM)) != AMEDIA_OK) {
                FP_AAC_FAIL("aac: drain: end of stream not queued, input %zd, queue %d", in, int(q));
                return AacStep::Frame;
            }
            eos_ = true;
        }
        while (!ended_ && held_.size() < cap) {
            size_t had = held_.size();
            AacStep s = take(kFirstOutputUs);
            if (s != AacStep::Ok)
                return s;
            if (held_.size() == had && !ended_)
                break;
        }
        frames = give(pcm, cap);
        return AacStep::Ok;
    }

    AacInfo info() const override
    {
        AacInfo i;
        i.rate = rate_;
        i.channels = channels_;
        i.aot = asc_.aot;
        i.frame_length = asc_.frame_length;
        return i;
    }

    void flush() override
    {
        held_.clear();
        eos_ = ended_ = out_ = false;
        fed_ = 0;
        if (!codec_)
            return;
        if (api_ == kC2Api && name_ == kC2 && !formatted_) {
            close();
            start();
            return;
        }
        AMediaCodec_flush(codec_);
        since_ = now_us();
    }

private:
    AMediaCodec* create()
    {
        const char* want = api_ >= kC2Api ? kC2 : kOmx;
        AMediaCodec* c = AMediaCodec_createCodecByName(want);
        if (c) {
            name_ = want;
            return c;
        }
        c = AMediaCodec_createDecoderByType(kMime);
        if (!c)
            return nullptr;
        name_.clear();
        auto get =
            reinterpret_cast<media_status_t (*)(AMediaCodec*, char**)>(dlsym(RTLD_DEFAULT, "AMediaCodec_getName"));
        auto release =
            reinterpret_cast<void (*)(AMediaCodec*, char*)>(dlsym(RTLD_DEFAULT, "AMediaCodec_releaseName"));
        char* got = nullptr;
        if (get && release && get(c, &got) == AMEDIA_OK && got) {
            name_ = got;
            release(c, got);
        }
        __android_log_print(ANDROID_LOG_INFO, kTag, "aac: no %s, decoder by type %s", want,
                            name_.empty() ? "unnamed" : name_.c_str());
        return c;
    }

    AacStep start()
    {
        api_ = android_get_device_api_level();
        codec_ = create();
        if (!codec_) {
            FP_AAC_FAIL("aac: start: no decoder created");
            return AacStep::Open;
        }
        AMediaFormat* f = AMediaFormat_new();
        AMediaFormat_setString(f, AMEDIAFORMAT_KEY_MIME, kMime);
        AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_SAMPLE_RATE, int32_t(asc_.rate));
        AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_CHANNEL_COUNT, int32_t(asc_.channels));
        AMediaFormat_setBuffer(f, "csd-0", csd_.data(), csd_.size());
        AMediaFormat_setInt32(f, "is-adts", 0);
        AMediaFormat_setInt32(f, "aac-max-output-channel_count", 2);
        AMediaFormat_setInt32(f, "aac-target-ref-level", -1);
        AMediaFormat_setInt32(f, "aac-drc-effect-type", -1);
        AMediaFormat_setInt32(f, "aac-drc-boost-level", 0);
        AMediaFormat_setInt32(f, "aac-drc-cut-level", 0);
        AMediaFormat_setInt32(f, "aac-drc-heavy-compression", 0);
        media_status_t c = AMediaCodec_configure(codec_, f, nullptr, nullptr, 0);
        AMediaFormat_delete(f);
        media_status_t s = AMEDIA_OK;
        if (c != AMEDIA_OK || (s = AMediaCodec_start(codec_)) != AMEDIA_OK) {
            if (c != AMEDIA_OK)
                FP_AAC_FAIL("aac: start: %s configure %d", name_.empty() ? "unnamed" : name_.c_str(), int(c));
            else
                FP_AAC_FAIL("aac: start: %s configure %d, start %d", name_.empty() ? "unnamed" : name_.c_str(),
                            int(c), int(s));
            close();
            return AacStep::Config;
        }
        rate_ = asc_.rate;
        channels_ = asc_.channels;
        formatted_ = false;
        since_ = now_us();
        return AacStep::Ok;
    }

    void close()
    {
        if (!codec_)
            return;
        AMediaCodec_stop(codec_);
        AMediaCodec_delete(codec_);
        codec_ = nullptr;
    }

    int64_t pts() const { return int64_t(fed_) * asc_.frame_length * 1000000 / asc_.rate; }

    int64_t wait_us() const
    {
        if (out_ || fed_ < kHeldUnits)
            return kUnitWaitUs;
        return std::max(kUnitWaitUs, since_ + (fed_ < kOpenUnits ? kFirstOutputUs : kLastOpenUs) - now_us());
    }

    bool format()
    {
        AMediaFormat* f = AMediaCodec_getOutputFormat(codec_);
        if (!f) {
            FP_AAC_FAIL("aac: take: output format refused, no format");
            return false;
        }
        int32_t rate = 0, chan = 0, enc = kPcm16;
        bool ok = AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_SAMPLE_RATE, &rate) &&
                  AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &chan);
        AMediaFormat_getInt32(f, "pcm-encoding", &enc);
        AMediaFormat_delete(f);
        if (!ok || rate <= 0 || chan <= 0 || enc != kPcm16 || (!held_.empty() && uint32_t(chan) != channels_)) {
            FP_AAC_FAIL(
                "aac: take: output format refused, rate %d channels %d encoding %d, %zu frames held at %u channels",
                rate, chan, enc, held_.size() / channels_, channels_);
            return false;
        }
        rate_ = uint32_t(rate);
        channels_ = uint32_t(chan);
        formatted_ = true;
        return true;
    }

    AacStep take(int64_t wait)
    {
        for (;;) {
            AMediaCodecBufferInfo bi{};
            ssize_t i = AMediaCodec_dequeueOutputBuffer(codec_, &bi, wait);
            if (i == AMEDIACODEC_INFO_TRY_AGAIN_LATER)
                return AacStep::Ok;
            if (i == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
                if (!format())
                    return AacStep::Frame;
                continue;
            }
            if (i == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED)
                continue;
            if (i < 0) {
                FP_AAC_FAIL("aac: take: dequeue output failed, %zd", i);
                return AacStep::Frame;
            }
            size_t size = 0;
            uint8_t* b = AMediaCodec_getOutputBuffer(codec_, size_t(i), &size);
            if (bi.size > 0) {
                if (!b || bi.offset < 0 || size_t(bi.offset) + size_t(bi.size) > size) {
                    FP_AAC_FAIL("aac: take: output buffer out of range, %d at %d of %zu", int(bi.size), int(bi.offset),
                                size);
                    AMediaCodec_releaseOutputBuffer(codec_, size_t(i), false);
                    return AacStep::Frame;
                }
                size_t at = held_.size(), n = size_t(bi.size) / sizeof(int16_t);
                held_.resize(at + n);
                memcpy(held_.data() + at, b + bi.offset, n * sizeof(int16_t));
                out_ = true;
            }
            AMediaCodec_releaseOutputBuffer(codec_, size_t(i), false);
            if (bi.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) {
                ended_ = true;
                return AacStep::Ok;
            }
            wait = 0;
        }
    }

    uint32_t give(int16_t* pcm, uint32_t cap)
    {
        if (!channels_)
            return 0;
        size_t n = std::min<size_t>(held_.size(), size_t(cap) / channels_ * channels_);
        n -= n % channels_;
        std::copy(held_.begin(), held_.begin() + std::ptrdiff_t(n), pcm);
        held_.erase(held_.begin(), held_.begin() + std::ptrdiff_t(n));
        return uint32_t(n / channels_);
    }

    AMediaCodec* codec_ = nullptr;
    std::string name_;
    fp::AscInfo asc_;
    std::vector<uint8_t> csd_;
    std::vector<int16_t> held_;
    int api_ = 0;
    int64_t since_ = 0;
    uint32_t fed_ = 0;
    uint32_t rate_ = 0;
    uint32_t channels_ = 0;
    bool adts_ = false;
    bool formatted_ = false;
    bool out_ = false;
    bool eos_ = false;
    bool ended_ = false;
};

}

std::unique_ptr<AacCore> make_aac_core()
{
    return std::unique_ptr<AacCore>(new MediaCodecCore());
}

}
