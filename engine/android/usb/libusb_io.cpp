#include <algorithm>
#include <cstring>
#include <ctime>
#include <sys/time.h>
#include <memory>
#include <mutex>
#include <vector>

#include "../../funeos/player/core/log.h"
#include "libusb.h"
#include "usb_io.h"

namespace fp {

namespace {

constexpr int64_t kSecNs = 1000000000;
constexpr uint32_t kSetupBytes = LIBUSB_CONTROL_SETUP_SIZE;

UsbErr err_of(int r)
{
    switch (r) {
    case LIBUSB_SUCCESS:
        return UsbErr::Ok;
    case LIBUSB_ERROR_NO_DEVICE:
        return UsbErr::NoDevice;
    case LIBUSB_ERROR_PIPE:
        return UsbErr::Pipe;
    case LIBUSB_ERROR_TIMEOUT:
        return UsbErr::Timeout;
    default:
        return UsbErr::Io;
    }
}

UsbErr status_of(int s)
{
    switch (s) {
    case LIBUSB_TRANSFER_COMPLETED:
        return UsbErr::Ok;
    case LIBUSB_TRANSFER_NO_DEVICE:
        return UsbErr::NoDevice;
    case LIBUSB_TRANSFER_STALL:
        return UsbErr::Pipe;
    case LIBUSB_TRANSFER_TIMED_OUT:
        return UsbErr::Timeout;
    case LIBUSB_TRANSFER_CANCELLED:
        return UsbErr::Cancelled;
    default:
        return UsbErr::Io;
    }
}

struct Native {
    libusb_transfer* t = nullptr;
    int packets = 0;
    std::vector<uint8_t> setup;
};

class LibusbIo : public UsbIo {
public:
    ~LibusbIo() override
    {
        for (Native* n : natives_) {
            if (n->t)
                libusb_free_transfer(n->t);
            delete n;
        }
        if (h_)
            libusb_close(h_);
        if (ctx_)
            libusb_exit(ctx_);
    }

    bool open(int fd)
    {
        libusb_init_option opt[1];
        opt[0].option = LIBUSB_OPTION_NO_DEVICE_DISCOVERY;
        opt[0].value.ival = 0;
        int r = libusb_init_context(&ctx_, opt, 1);
        if (r < 0) {
            fd::log_info("funeplayer: libusb init %s\n", libusb_error_name(r));
            ctx_ = nullptr;
            return false;
        }
        r = libusb_wrap_sys_device(ctx_, intptr_t(fd), &h_);
        if (r < 0) {
            fd::log_info("funeplayer: libusb wrap %s\n", libusb_error_name(r));
            h_ = nullptr;
            return false;
        }
        return true;
    }

    UsbErr claim(uint8_t iface) override { return err_of(libusb_claim_interface(h_, iface)); }

    UsbErr set_alt(uint8_t iface, uint8_t alt) override { return err_of(libusb_set_interface_alt_setting(h_, iface, alt)); }

    UsbErr submit(UsbXfer& x) override
    {
        Native* n = native(x);
        if (!n)
            return UsbErr::Io;
        libusb_transfer* t = n->t;
        if (x.control) {
            n->setup.assign(kSetupBytes + x.buf.size(), 0);
            libusb_fill_control_setup(n->setup.data(), x.setup.type, x.setup.request, x.setup.value, x.setup.index,
                                      uint16_t(x.buf.size()));
            if (!(x.setup.type & LIBUSB_ENDPOINT_IN) && !x.buf.empty())
                memcpy(n->setup.data() + kSetupBytes, x.buf.data(), x.buf.size());
            libusb_fill_control_transfer(t, h_, n->setup.data(), done, &x, 0);
        } else {
            int packets = int(x.lengths.size());
            uint32_t total = 0;
            for (uint32_t l : x.lengths)
                total += l;
            if (x.endpoint & LIBUSB_ENDPOINT_IN)
                total = uint32_t(x.buf.size());
            libusb_fill_iso_transfer(t, h_, x.endpoint, x.buf.data(), int(total), packets, done, &x, 0);
            for (int i = 0; i < packets; i++)
                t->iso_packet_desc[i].length = x.lengths[size_t(i)];
        }
        x.flying = true;
        int r = libusb_submit_transfer(t);
        if (r < 0) {
            x.flying = false;
            return err_of(r);
        }
        return UsbErr::Ok;
    }

    void cancel(UsbXfer& x) override
    {
        Native* n = static_cast<Native*>(x.native);
        if (n && n->t)
            libusb_cancel_transfer(n->t);
    }

    void events(int64_t timeout_ns) override
    {
        timeval tv{time_t(timeout_ns / kSecNs), suseconds_t((timeout_ns % kSecNs) / 1000)};
        libusb_handle_events_timeout_completed(ctx_, &tv, nullptr);
    }

    void interrupt() override { libusb_interrupt_event_handler(ctx_); }

    int config() override
    {
        int c = -1;
        return libusb_get_configuration(h_, &c) == LIBUSB_SUCCESS ? c : -1;
    }

    UsbSpeed speed() const override
    {
        int s = libusb_get_device_speed(libusb_get_device(h_));
        if (s == LIBUSB_SPEED_LOW || s == LIBUSB_SPEED_FULL)
            return UsbSpeed::Full;
        if (s == LIBUSB_SPEED_HIGH)
            return UsbSpeed::High;
        if (s == LIBUSB_SPEED_SUPER)
            return UsbSpeed::Super;
        if (s == LIBUSB_SPEED_SUPER_PLUS || s == LIBUSB_SPEED_SUPER_PLUS_X2)
            return UsbSpeed::SuperPlus;
        return UsbSpeed::Unknown;
    }

    int64_t now_ns() const override
    {
        timespec ts;
        clock_gettime(CLOCK_MONOTONIC, &ts);
        return int64_t(ts.tv_sec) * kSecNs + ts.tv_nsec;
    }

private:
    Native* native(UsbXfer& x)
    {
        int packets = x.control ? 0 : int(x.lengths.size());
        Native* n = static_cast<Native*>(x.native);
        if (n && n->packets >= packets)
            return n;
        if (!n) {
            n = new Native();
            std::lock_guard<std::mutex> l(mu_);
            natives_.push_back(n);
        }
        if (n->t)
            libusb_free_transfer(n->t);
        n->t = libusb_alloc_transfer(packets);
        n->packets = packets;
        x.native = n;
        return n->t ? n : nullptr;
    }

    static void LIBUSB_CALL done(libusb_transfer* t)
    {
        UsbXfer& x = *static_cast<UsbXfer*>(t->user_data);
        x.err = status_of(t->status);
        if (x.control) {
            uint32_t got = uint32_t(t->actual_length > 0 ? t->actual_length : 0);
            x.done = got;
            if ((x.setup.type & LIBUSB_ENDPOINT_IN) && got)
                memcpy(x.buf.data(), libusb_control_transfer_get_data(t), std::min<size_t>(got, x.buf.size()));
        } else {
            size_t n = std::min<size_t>(size_t(t->num_iso_packets), x.lengths.size());
            x.actual.assign(x.lengths.size(), 0);
            x.errs.assign(x.lengths.size(), UsbErr::Ok);
            for (size_t i = 0; i < n; i++) {
                x.actual[i] = t->iso_packet_desc[i].actual_length;
                x.errs[i] = status_of(t->iso_packet_desc[i].status);
            }
        }
        x.flying = false;
        x.on_done(x);
    }

    libusb_context* ctx_ = nullptr;
    libusb_device_handle* h_ = nullptr;
    std::mutex mu_;
    std::vector<Native*> natives_;
};

}

std::unique_ptr<UsbIo> make_libusb_io(int fd)
{
    std::unique_ptr<LibusbIo> io(new LibusbIo());
    if (!io->open(fd))
        return nullptr;
    return std::unique_ptr<UsbIo>(io.release());
}

}
