#include "uac_pump.h"

#include <cstring>
#include <iterator>

#include "../../funeos/player/audio/src/dsdrate.h"
#include "../../funeos/player/core/log.h"

namespace fp {

namespace {

constexpr uint32_t kDetectRun = 4;
constexpr uint32_t kBadRun = 16;
constexpr uint32_t kSteadyPct = 2;
constexpr uint32_t kImplicitKeep = 1024;
constexpr uint8_t kMarkEven = 0x05, kMarkOdd = 0xfa;

bool close_to(uint64_t v, uint64_t nominal, uint64_t num, uint64_t den)
{
    uint64_t d = v > nominal ? v - nominal : nominal - v;
    return v && d * den <= nominal * num;
}

uint64_t q20(uint32_t v, int shift)
{
    return uint64_t(v) << (4 + shift);
}

}

uint32_t usb_block(uint32_t in_rate, const fa::SinkRequest& req)
{
    return std::min(fa::sink_geometry(in_rate, req, 0, 0, 0, 0).period, fa::kMaxBlock);
}

UsbPump::UsbPump(uint32_t service_hz, uint32_t rate, uint32_t frame_bytes, uint32_t max_packet, UsbSpeed speed,
                 UacFeedback kind)
    : hz_(std::max(1u, service_hz)),
      rate_(rate),
      cap_(frame_bytes ? max_packet / frame_bytes : 0),
      bus_hz_(uac_high_timing(speed) ? 8000 : 1000),
      kind_(kind),
      nominal20_(((uint64_t(rate) << 20) + bus_hz_ / 2) / bus_hz_),
      unit_(uint64_t(hz_) << 20)
{
}

uint32_t UsbPump::next()
{
    sent_++;
    if (kind_ == UacFeedback::Explicit && !use_ && !missing_ && !stalled_ && sent_ == hz_) {
        missing_ = true;
        fd::log_info("funeplayer: usb feedback no usable value after 1 s, nominal rate %u\n", rate_);
    }
    if (kind_ == UacFeedback::Implicit && last_in_) {
        if (!in_.empty()) {
            last_in_ = in_.front();
            in_.pop_front();
        }
        return std::min(last_in_, cap_);
    }
    uint64_t add = use_ ? current20_ * bus_hz_ : uint64_t(rate_) << 20;
    acc_ = std::min(acc_ + add, (uint64_t(cap_) + 1) * unit_ - 1);
    uint32_t n = uint32_t(acc_ / unit_);
    acc_ -= uint64_t(n) * unit_;
    return n;
}

void UsbPump::take(uint64_t v20)
{
    current20_ = v20;
    use_ = true;
}

void UsbPump::feedback(const uint8_t* p, uint32_t n)
{
    if (kind_ != UacFeedback::Explicit || stalled_ || n < 3)
        return;
    uint32_t top = n >= 4 ? uint32_t(p[3] & 0x0f) << 24 : 0;
    uint32_t v = uint32_t(p[0]) | uint32_t(p[1]) << 8 | uint32_t(p[2]) << 16 | top;
    if (locked_) {
        uint64_t x = q20(v, shift_);
        if (close_to(x, nominal20_, kSteadyPct, 100)) {
            bad_ = 0;
            take(x);
            return;
        }
        ignored_++;
        if (++bad_ >= kBadRun) {
            locked_ = false;
            bad_ = 0;
            std::fill(std::begin(run_), std::end(run_), 0);
        }
        return;
    }
    for (int s = kFeedbackShiftMin; s <= kFeedbackShiftMax; s++) {
        uint64_t x = q20(v, s);
        uint32_t& r = run_[s - kFeedbackShiftMin];
        r = close_to(x, nominal20_, 1, 8) ? r + 1 : 0;
        if (r >= kDetectRun) {
            locked_ = true;
            shift_ = s;
            std::fill(std::begin(run_), std::end(run_), 0);
            if (shift_ != logged_) {
                logged_ = shift_;
                fd::log_info("funeplayer: usb feedback shift %d\n", shift_);
            }
            if (close_to(x, nominal20_, kSteadyPct, 100))
                take(x);
            return;
        }
    }
}

void UsbPump::feedback_stalled()
{
    if (stalled_)
        return;
    stalled_ = true;
    locked_ = use_ = false;
    fd::log_info("funeplayer: usb feedback endpoint stalled, nominal rate %u\n", rate_);
}

void UsbPump::implicit(uint32_t frames)
{
    if (kind_ != UacFeedback::Implicit || !frames)
        return;
    if (!last_in_)
        last_in_ = frames;
    if (in_.size() >= kImplicitKeep)
        in_.pop_front();
    in_.push_back(frames);
}

void UsbRing::open(fa::OutFormat f, uint32_t channels, uint32_t rate, uint32_t capacity, Enc enc, bool dop, int index)
{
    std::lock_guard<std::mutex> l(mu_);
    format_ = f;
    enc_ = enc;
    channels_ = channels;
    frame_ = channels * fa::out_bytes(f);
    cap_ = capacity;
    head_ = count_ = 0;
    dop_ = dop && f != fa::OutFormat::S16;
    mark_ = kMarkEven;
    buf_.assign(size_t(cap_) * frame_, 0);
    idle_.assign(channels_, 0);
    gain_.setup(rate, index, duck_);
}

uint32_t UsbRing::room()
{
    std::lock_guard<std::mutex> l(mu_);
    return cap_ - count_;
}

uint32_t UsbRing::level()
{
    std::lock_guard<std::mutex> l(mu_);
    return count_;
}

uint32_t UsbRing::capacity()
{
    std::lock_guard<std::mutex> l(mu_);
    return cap_;
}

void UsbRing::put(uint8_t* at, uint32_t frames, const void* data)
{
    if (!frames)
        return;
    memcpy(at, data, size_t(frames) * frame_);
    if (!dop_)
        gain_.run(at, format_, frames, channels_);
}

uint32_t UsbRing::write(const void* data, uint32_t frames)
{
    std::lock_guard<std::mutex> l(mu_);
    uint32_t n = std::min(frames, cap_ - count_);
    uint32_t tail = (head_ + count_) % std::max(1u, cap_);
    uint32_t first = std::min(n, cap_ - tail);
    const uint8_t* src = static_cast<const uint8_t*>(data);
    put(buf_.data() + size_t(tail) * frame_, first, src);
    put(buf_.data(), n - first, src + size_t(first) * frame_);
    count_ += n;
    return n;
}

void UsbRing::stamp(uint8_t* at, uint32_t frames)
{
    uint32_t shift = format_ == fa::OutFormat::S24 ? 16 : 24;
    uint32_t keep = (1u << shift) - 1;
    for (uint32_t i = 0; i < frames; i++) {
        for (uint32_t c = 0; c < channels_; c++) {
            uint8_t* p = at + size_t(i) * frame_ + size_t(c) * 4;
            uint32_t v;
            memcpy(&v, p, sizeof v);
            v = (v & keep) | uint32_t(mark_) << shift;
            memcpy(p, &v, sizeof v);
        }
        mark_ = mark_ == kMarkEven ? kMarkOdd : kMarkEven;
    }
}

void UsbRing::aim(int index)
{
    std::lock_guard<std::mutex> l(mu_);
    gain_.aim(index);
}

void UsbRing::duck(bool on)
{
    std::lock_guard<std::mutex> l(mu_);
    duck_ = on;
    gain_.duck(on);
}

void UsbRing::offsets(int left, int right)
{
    std::lock_guard<std::mutex> l(mu_);
    gain_.offsets(left, right);
}

void UsbRing::fill(uint8_t* out, uint32_t frames)
{
    if (!dop_) {
        memset(out, 0, size_t(frames) * wire_bytes());
        return;
    }
    bool s24 = format_ == fa::OutFormat::S24;
    uint32_t idle = (uint32_t(fa::kDsdIdle) << 8 | fa::kDsdIdle) << (s24 ? 0 : 8);
    for (uint32_t i = 0; i < frames; i++) {
        int32_t v = int32_t(uint32_t(mark_) << (s24 ? 16 : 24) | idle);
        std::fill(idle_.begin(), idle_.end(), v);
        to_enc(idle_.data(), format_, channels_, enc_, out + size_t(i) * wire_bytes());
        mark_ = mark_ == kMarkEven ? kMarkOdd : kMarkEven;
    }
}

uint32_t UsbRing::cut(uint32_t frames, uint8_t* out)
{
    std::lock_guard<std::mutex> l(mu_);
    uint32_t n = std::min(frames, count_);
    uint32_t first = std::min(n, cap_ - head_);
    if (dop_) {
        stamp(buf_.data() + size_t(head_) * frame_, first);
        stamp(buf_.data(), n - first);
    }
    if (first)
        to_enc(buf_.data() + size_t(head_) * frame_, format_, first * channels_, enc_, out);
    if (n > first)
        to_enc(buf_.data(), format_, (n - first) * channels_, enc_, out + size_t(first) * wire_bytes());
    head_ = cap_ ? (head_ + n) % cap_ : 0;
    count_ -= n;
    fill(out + size_t(n) * wire_bytes(), frames - n);
    return n;
}

uint32_t UsbRing::fade(uint32_t frames, uint32_t total, uint32_t at, uint8_t* out)
{
    std::lock_guard<std::mutex> l(mu_);
    uint32_t n = std::min(frames, count_);
    if (dop_) {
        head_ = cap_ ? (head_ + n) % cap_ : 0;
        count_ -= n;
        fill(out, frames);
        return n;
    }
    work_.resize(size_t(n) * frame_);
    for (uint32_t i = 0; i < n; i++)
        memcpy(work_.data() + size_t(i) * frame_, buf_.data() + size_t((head_ + i) % cap_) * frame_, frame_);
    head_ = cap_ ? (head_ + n) % cap_ : 0;
    count_ -= n;
    uint32_t span = std::max(1u, total);
    for (uint32_t i = 0; i < n; i++) {
        int64_t k = int64_t(span - 1 - std::min(at + i, span - 1));
        uint8_t* f = work_.data() + size_t(i) * frame_;
        for (uint32_t c = 0; c < channels_; c++) {
            if (format_ == fa::OutFormat::S16) {
                int16_t* v = reinterpret_cast<int16_t*>(f) + c;
                *v = int16_t(int64_t(*v) * k / span);
            } else {
                int32_t* v = reinterpret_cast<int32_t*>(f) + c;
                *v = int32_t(int64_t(*v) * k / span);
            }
        }
    }
    if (n)
        to_enc(work_.data(), format_, n * channels_, enc_, out);
    fill(out + size_t(n) * wire_bytes(), frames - n);
    return n;
}

void UsbRing::flush()
{
    std::lock_guard<std::mutex> l(mu_);
    head_ = count_ = 0;
    gain_.restart();
}

void UsbRing::skip(uint64_t frames)
{
    std::lock_guard<std::mutex> l(mu_);
    if (dop_ && (frames & 1))
        mark_ = mark_ == kMarkEven ? kMarkOdd : kMarkEven;
}

}
