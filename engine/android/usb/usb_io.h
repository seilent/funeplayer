#pragma once
#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <vector>

#include "uac_plan.h"

namespace fp {

enum class UsbErr : uint8_t { Ok, NoDevice, Pipe, Timeout, Io, Cancelled };

inline const char* usb_err_name(UsbErr e)
{
    static const char* const names[] = {"ok", "no device", "pipe", "timeout", "io", "cancelled"};
    return names[int(e)];
}

struct UsbSetup {
    uint8_t type = 0;
    uint8_t request = 0;
    uint16_t value = 0;
    uint16_t index = 0;
};

struct UsbXfer {
    bool control = false;
    uint8_t endpoint = 0;
    UsbSetup setup;
    std::vector<uint8_t> buf;
    std::vector<uint32_t> lengths;
    std::vector<uint32_t> actual;
    std::vector<UsbErr> errs;
    uint32_t done = 0;
    UsbErr err = UsbErr::Ok;
    std::function<void(UsbXfer&)> on_done;
    std::atomic<bool> flying{false};
    std::atomic<bool> taken{false};
    std::atomic<uint64_t> tag{0};
    uint32_t frames = 0;
    uint32_t data = 0;
    uint32_t in = 0;
    uint64_t seq = 0;
    void* native = nullptr;
};

class UsbIo {
public:
    virtual ~UsbIo() = default;
    virtual UsbErr claim(uint8_t iface) = 0;
    virtual UsbErr set_alt(uint8_t iface, uint8_t alt) = 0;
    virtual UsbErr submit(UsbXfer& x) = 0;
    virtual void cancel(UsbXfer& x) = 0;
    virtual void events(int64_t timeout_ns) = 0;
    virtual void interrupt() = 0;
    virtual int config() = 0;
    virtual UsbSpeed speed() const = 0;
    virtual int64_t now_ns() const = 0;
};

std::unique_ptr<UsbIo> make_libusb_io(int fd);

}
