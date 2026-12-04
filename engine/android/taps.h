#pragma once
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <unistd.h>

namespace fp {

class Tap {
public:
    virtual ~Tap() {}
    virtual void add(const void* data, size_t bytes) = 0;
};

class FdTap : public Tap {
public:
    explicit FdTap(int fd) : fd_(fd) {}
    ~FdTap() override
    {
        if (fd_ >= 0)
            ::close(fd_);
    }
    FdTap(const FdTap&) = delete;
    FdTap& operator=(const FdTap&) = delete;

    void add(const void* data, size_t bytes) override
    {
        const uint8_t* p = static_cast<const uint8_t*>(data);
        while (bytes && fd_ >= 0) {
            ssize_t w = ::write(fd_, p, bytes);
            if (w < 0 && errno == EINTR)
                continue;
            if (w <= 0) {
                ::close(fd_);
                fd_ = -1;
                return;
            }
            p += w;
            bytes -= size_t(w);
        }
    }

private:
    int fd_;
};

}
