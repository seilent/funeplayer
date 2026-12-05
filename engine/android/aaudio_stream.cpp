#include <aaudio/AAudio.h>
#include <android/api-level.h>
#include <dlfcn.h>

#include <algorithm>
#include <ctime>

#include "aaudio_sink.h"

namespace fp {

namespace {

constexpr int kI32Api = 31;
constexpr int64_t kSliceNs = 10000000;

using SetInt = void (*)(AAudioStreamBuilder*, int32_t);

aaudio_format_t format_of(Enc e)
{
    return e == Enc::I16 ? AAUDIO_FORMAT_PCM_I16
           : e == Enc::I32 ? AAUDIO_FORMAT_PCM_I32
           : e == Enc::Float ? AAUDIO_FORMAT_PCM_FLOAT
                             : AAUDIO_FORMAT_PCM_I24_PACKED;
}

void on_error(AAudioStream*, void* user, aaudio_result_t)
{
    if (user)
        static_cast<std::atomic<bool>*>(user)->store(true);
}

class AAudioOut : public OutStream {
public:
    AAudioOut()
    {
        usage_ = reinterpret_cast<SetInt>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setUsage"));
        content_ = reinterpret_cast<SetInt>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setContentType"));
        i32_ = android_get_device_api_level() >= kI32Api;
    }
    ~AAudioOut() override { close(); }

    bool open(const StreamConfig& c, std::shared_ptr<std::atomic<bool>> gone) override
    {
        close();
        gone_ = std::move(gone);
        AAudioStreamBuilder* b = nullptr;
        if (AAudio_createStreamBuilder(&b) != AAUDIO_OK || !b)
            return false;
        AAudioStreamBuilder_setDirection(b, AAUDIO_DIRECTION_OUTPUT);
        if (c.device > 0)
            AAudioStreamBuilder_setDeviceId(b, c.device);
        AAudioStreamBuilder_setSampleRate(b, int32_t(c.rate));
        AAudioStreamBuilder_setChannelCount(b, int32_t(c.channels));
        AAudioStreamBuilder_setFormat(b, format_of(c.enc));
        AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_SHARED);
        AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_POWER_SAVING);
        if (usage_)
            usage_(b, AAUDIO_USAGE_MEDIA);
        if (content_)
            content_(b, AAUDIO_CONTENT_TYPE_MUSIC);
        AAudioStreamBuilder_setErrorCallback(b, on_error, gone_.get());
        aaudio_result_t r = AAudioStreamBuilder_openStream(b, &s_);
        AAudioStreamBuilder_delete(b);
        if (r != AAUDIO_OK || !s_) {
            s_ = nullptr;
            return false;
        }
        if (AAudioStream_getFormat(s_) != format_of(c.enc) || AAudioStream_getChannelCount(s_) != int32_t(c.channels)) {
            close();
            return false;
        }
        return true;
    }

    void close() override
    {
        if (!s_)
            return;
        AAudioStream_close(s_);
        s_ = nullptr;
        gone_.reset();
    }

    uint32_t rate() const override { return s_ ? uint32_t(AAudioStream_getSampleRate(s_)) : 0; }
    int32_t device() const override { return s_ ? AAudioStream_getDeviceId(s_) : -1; }
    uint32_t burst() const override { return s_ ? uint32_t(AAudioStream_getFramesPerBurst(s_)) : 0; }
    uint32_t capacity() const override { return s_ ? uint32_t(AAudioStream_getBufferCapacityInFrames(s_)) : 0; }

    uint32_t set_buffer(uint32_t frames) override
    {
        if (!s_)
            return 0;
        aaudio_result_t r = AAudioStream_setBufferSizeInFrames(s_, int32_t(frames));
        return r > 0 ? uint32_t(r) : uint32_t(AAudioStream_getBufferSizeInFrames(s_));
    }

    int32_t write(const void* data, uint32_t frames, int64_t timeout_ns) override
    {
        if (!s_)
            return -1;
        int32_t r = AAudioStream_write(s_, data, int32_t(frames), timeout_ns);
        disconnected(r);
        return r;
    }

    bool start() override
    {
        if (!s_)
            return false;
        aaudio_result_t r = AAudioStream_requestStart(s_);
        disconnected(r);
        return r == AAUDIO_OK;
    }

    bool pause(int64_t timeout_ns, const std::atomic<bool>* quit) override
    {
        return s_ && AAudioStream_requestPause(s_) == AAUDIO_OK && reach(AAUDIO_STREAM_STATE_PAUSED, timeout_ns, quit);
    }

    bool flush(int64_t timeout_ns, const std::atomic<bool>* quit) override
    {
        return s_ && AAudioStream_requestFlush(s_) == AAUDIO_OK && reach(AAUDIO_STREAM_STATE_FLUSHED, timeout_ns, quit);
    }

    bool stop(int64_t timeout_ns, const std::atomic<bool>* quit) override
    {
        return s_ && AAudioStream_requestStop(s_) == AAUDIO_OK && reach(AAUDIO_STREAM_STATE_STOPPED, timeout_ns, quit);
    }

    int64_t written() const override { return s_ ? AAudioStream_getFramesWritten(s_) : 0; }
    int64_t read() const override { return s_ ? AAudioStream_getFramesRead(s_) : 0; }

    bool timestamp(int64_t& frame, int64_t& ns) const override
    {
        return s_ && AAudioStream_getTimestamp(s_, CLOCK_MONOTONIC, &frame, &ns) == AAUDIO_OK;
    }

    uint32_t xruns() const override
    {
        int32_t n = s_ ? AAudioStream_getXRunCount(s_) : 0;
        return n > 0 ? uint32_t(n) : 0;
    }

    bool has_i32() const override { return i32_; }
    std::shared_ptr<StreamClock> clock() const override { return clock_; }

private:
    bool reach(aaudio_stream_state_t want, int64_t timeout_ns, const std::atomic<bool>* quit)
    {
        int64_t until = clock_->now_ns() + timeout_ns;
        aaudio_stream_state_t st = AAudioStream_getState(s_);
        while (st != want) {
            if (st == AAUDIO_STREAM_STATE_DISCONNECTED || st == AAUDIO_STREAM_STATE_CLOSED || (quit && quit->load()))
                return false;
            int64_t left = until - clock_->now_ns();
            if (left <= 0)
                return false;
            aaudio_stream_state_t next = st;
            aaudio_result_t r = AAudioStream_waitForStateChange(s_, st, &next, std::min(left, kSliceNs));
            if (r != AAUDIO_OK && r != AAUDIO_ERROR_TIMEOUT)
                return false;
            st = r == AAUDIO_OK ? next : AAudioStream_getState(s_);
        }
        return true;
    }

    void disconnected(aaudio_result_t r)
    {
        if (r == AAUDIO_ERROR_DISCONNECTED && gone_)
            gone_->store(true);
    }

    AAudioStream* s_ = nullptr;
    std::shared_ptr<std::atomic<bool>> gone_;
    std::shared_ptr<StreamClock> clock_ = mono_clock();
    SetInt usage_ = nullptr;
    SetInt content_ = nullptr;
    bool i32_ = false;
};

}

std::unique_ptr<OutStream> make_aaudio_stream()
{
    return std::unique_ptr<OutStream>(new AAudioOut());
}

}
