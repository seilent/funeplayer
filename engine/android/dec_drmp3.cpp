#define DR_MP3_IMPLEMENTATION
#define DR_MP3_NO_STDIO
#define DR_MP3_FLOAT_OUTPUT
#define DR_MP3_ONLY_MP3
#include "dr_mp3.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#include "../funeos/player/audio/src/decoder.h"

namespace fa {

namespace {

constexpr uint64_t kPreroll = 3;
constexpr double kFull = 8388608.0;
constexpr long kTop = 8388607;

struct Mp3Io {
    Source* src = nullptr;
    const drmp3* mp3 = nullptr;
    bool failed = false;
};

size_t mp3_read(void* u, void* out, size_t n)
{
    Mp3Io* io = static_cast<Mp3Io*>(u);
    if (io->mp3 && io->mp3->streamLength != DRMP3_UINT64_MAX) {
        int64_t left = int64_t(io->mp3->streamLength) - io->src->tell();
        n = left > 0 ? std::min(n, size_t(left)) : 0;
    }
    int64_t r = io->src->read(out, int64_t(n));
    if (r < 0)
        io->failed = true;
    return r > 0 ? size_t(r) : 0;
}

drmp3_bool32 mp3_seek(void* u, int offset, drmp3_seek_origin o)
{
    Source* s = static_cast<Mp3Io*>(u)->src;
    int64_t base = o == DRMP3_SEEK_SET ? 0 : o == DRMP3_SEEK_CUR ? s->tell() : s->size();
    return s->seek(base + offset);
}

drmp3_bool32 mp3_tell(void* u, drmp3_int64* at)
{
    *at = static_cast<Mp3Io*>(u)->src->tell();
    return DRMP3_TRUE;
}

int32_t conv(float x)
{
    double v = double(x) * kFull;
    v = v > -kFull ? std::min(v, double(kTop)) : -kFull;
    return int32_t(uint32_t(int32_t(std::lrint(v))) << 8);
}

class DrMp3Decoder : public Decoder {
public:
    ~DrMp3Decoder() override
    {
        if (open_)
            drmp3_uninit(&mp3_);
    }

    bool open(Source* src, std::string& err) override
    {
        io_.src = src;
        io_.mp3 = &mp3_;
        StreamSource* ss = dynamic_cast<StreamSource*>(src);
        bool sized = (!ss || !ss->timed()) && src->size() > 0;
        if (!drmp3_init(&mp3_, mp3_read, mp3_seek, sized ? mp3_tell : nullptr, nullptr, &io_, nullptr)) {
            err = "no mp3 frame";
            return false;
        }
        open_ = true;
        spf_ = drmp3_hdr_frame_samples(mp3_.decoder.header);
        fmt_.rate = mp3_.sampleRate;
        fmt_.channels = uint8_t(mp3_.channels);
        fmt_.bits = 24;
        fmt_.bytes = 4;
        uint64_t trim = uint64_t(mp3_.delayInPCMFrames) + mp3_.paddingInPCMFrames;
        if (mp3_.totalPCMFrameCount != DRMP3_UINT64_MAX && mp3_.totalPCMFrameCount > trim)
            length_ = mp3_.totalPCMFrameCount - trim;
        return true;
    }

    int64_t read(void* dst, uint32_t frames) override
    {
        float* f = static_cast<float*>(dst);
        int32_t* out = static_cast<int32_t*>(dst);
        uint64_t n = drmp3_read_pcm_frames_f32(&mp3_, frames, f);
        for (size_t i = 0; i < size_t(n) * fmt_.channels; i++) {
            float x;
            memcpy(&x, f + i, sizeof x);
            out[i] = conv(x);
        }
        return n == 0 && io_.failed ? -1 : int64_t(n);
    }

    bool seek(uint64_t frame) override
    {
        if (length_ && frame > length_)
            return false;
        uint64_t t = frame + mp3_.delayInPCMFrames;
        uint64_t k = t / spf_;
        if (!length_) {
            if (!restart())
                return false;
            uint64_t n = 0;
            while (n <= k && drmp3_decode_next_frame_ex(&mp3_, nullptr, nullptr, nullptr))
                n++;
            if (n <= k) {
                if (!n || io_.failed)
                    return false;
                t = n * spf_ - 1;
                k = n - 1;
            }
        }
        uint64_t start = k > kPreroll ? k - kPreroll : 0;
        if (!restart())
            return false;
        for (uint64_t i = 0; i < start; i++)
            if (!drmp3_decode_next_frame_ex(&mp3_, nullptr, nullptr, nullptr))
                return false;
        mp3_.pcmFramesConsumedInMP3Frame = 0;
        mp3_.pcmFramesRemainingInMP3Frame = 0;
        mp3_.currentPCMFrame = start * spf_;
        uint64_t from = std::max<uint64_t>(mp3_.currentPCMFrame, mp3_.delayInPCMFrames);
        uint64_t skip = t > from ? t - from : 0;
        return drmp3_read_pcm_frames_f32(&mp3_, skip, nullptr) == skip;
    }

private:
    bool restart()
    {
        io_.failed = false;
        return drmp3_seek_to_start_of_stream(&mp3_);
    }

    Mp3Io io_;
    drmp3 mp3_{};
    uint64_t spf_ = 1152;
    bool open_ = false;
};

}

std::unique_ptr<Decoder> make_mp3()
{
    return std::unique_ptr<Decoder>(new DrMp3Decoder());
}

}
