#include "saf_source.h"

#include <algorithm>
#include <cerrno>
#include <sys/stat.h>
#include <unistd.h>

namespace fp {

namespace {

class SafSource : public fa::StreamSource {
public:
    SafSource(int fd, int64_t size) : fd_(fd), size_(size), end_(size) {}
    ~SafSource() override { ::close(fd_); }
    SafSource(const SafSource&) = delete;
    SafSource& operator=(const SafSource&) = delete;

    int64_t size() const override { return size_; }

    fa::Ready ready_at(int64_t off, int64_t) override
    {
        if (failed_)
            return fa::Ready::Failed;
        return off >= end_ ? fa::Ready::End : fa::Ready::Yes;
    }

    int64_t copy_at(void* dst, int64_t n, int64_t off) override
    {
        if (failed_ || off >= end_ || n <= 0)
            return 0;
        for (;;) {
            ssize_t r = ::pread(fd_, dst, size_t(std::min(n, end_ - off)), off);
            if (r < 0 && errno == EINTR)
                continue;
            if (r < 0)
                failed_ = true;
            else if (r == 0)
                end_ = off;
            return r > 0 ? int64_t(r) : 0;
        }
    }

    void want_at(int64_t, int64_t, fa::Waker*) override {}
    bool in_window(int64_t) const override { return true; }
    bool timed() const override { return false; }
    uint64_t ahead() const override { return pos_ < end_ ? uint64_t(end_ - pos_) : 0; }
    bool full() const override { return true; }
    uint32_t rate() const override { return 0; }
    bool container_ok(fa::Container c) const override { return c != fa::Container::Adts; }
    bool failed() const override { return failed_; }
    bool side_reads() const override { return true; }

private:
    int fd_;
    int64_t size_;
    int64_t end_;
    bool failed_ = false;
};

}

std::shared_ptr<fa::StreamSource> open_saf(int fd)
{
    if (fd < 0)
        return nullptr;
    struct stat st;
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode)) {
        ::close(fd);
        return nullptr;
    }
    return std::make_shared<SafSource>(fd, int64_t(st.st_size));
}

void register_saf(SafOpen open)
{
    fa::register_stream(kSafPrefix, [open = std::move(open)](const std::string& path, fa::StreamSource*) {
        return open_saf(open(path));
    });
}

void unregister_saf()
{
    fa::unregister_stream(kSafPrefix);
}

}
