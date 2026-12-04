#include "crashrec.h"

#include <atomic>
#include <cerrno>
#include <csignal>
#include <cstring>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#include "../funeos/player/core/crashpath.h"

namespace fp::crashrec {

namespace {

constexpr int kSigs[] = {SIGSEGV, SIGBUS, SIGABRT, SIGFPE, SIGILL, SIGTRAP, SIGSYS};
constexpr size_t kNsigs = sizeof kSigs / sizeof kSigs[0];
constexpr char kRecName[] = "/crash.rec";
constexpr char kTag[] = "path ";
constexpr size_t kTagLen = sizeof kTag - 1;
constexpr size_t kRecCap = fd::crash::kPathCap + 6;
constexpr size_t kRecPathCap = 4096;

struct sigaction g_prev[kNsigs];
#if defined(__ANDROID__) && !defined(__LP64__)
struct sigaction64 g_prev64[kNsigs];
int (*g_act64)(int, const struct sigaction64*, struct sigaction64*) = nullptr;
#endif
std::atomic<int> g_claim{0};
char g_rec_path[kRecPathCap];
std::atomic<bool> g_rec_armed{false};
std::atomic<char*> g_scan_path{nullptr};
std::atomic<pid_t> g_scan_tid{0};
std::atomic_flag g_installed = ATOMIC_FLAG_INIT;

pid_t tid()
{
    return pid_t(syscall(SYS_gettid));
}

size_t idx(int sig)
{
    size_t i = 0;
    while (i + 1 < kNsigs && kSigs[i] != sig)
        i++;
    return i;
}

bool gated()
{
    return tid() == g_scan_tid.load(std::memory_order_acquire);
}

bool write_record()
{
    if (!g_rec_armed.load(std::memory_order_acquire))
        return false;
    const char* p = g_scan_path.load(std::memory_order_relaxed);
    if (!p || !p[0])
        return false;
    char b[kRecCap];
    memcpy(b, kTag, kTagLen);
    size_t n = kTagLen;
    for (size_t i = 0; i + 1 < fd::crash::kPathCap && p[i]; i++)
        b[n++] = (unsigned char)p[i] < 0x20 || p[i] == 0x7f ? '_' : p[i];
    b[n++] = '\n';
    int fd = ::open(g_rec_path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK, 0600);
    if (fd < 0)
        return false;
    struct stat st {};
    bool ok = fstat(fd, &st) == 0 && S_ISREG(st.st_mode) && write(fd, b, n) == ssize_t(n);
    ::close(fd);
    return ok;
}

void restore(int sig)
{
    size_t i = idx(sig);
#if defined(__ANDROID__) && !defined(__LP64__)
    if (g_act64) {
        g_act64(sig, &g_prev64[i], nullptr);
        return;
    }
#endif
    sigaction(sig, &g_prev[i], nullptr);
}

void on_fault(int sig, siginfo_t* si, void*)
{
    if (gated()) {
        int no = 0;
        if (g_claim.compare_exchange_strong(no, 1))
            write_record();
    }
    restore(sig);
    syscall(SYS_rt_tgsigqueueinfo, syscall(SYS_getpid), syscall(SYS_gettid), sig, si);
}

}

void install()
{
    if (g_installed.test_and_set())
        return;
#if defined(__ANDROID__) && !defined(__LP64__)
    if (__builtin_available(android 28, *)) {
        struct sigaction64 wide {};
        wide.sa_sigaction = on_fault;
        wide.sa_flags = SA_SIGINFO | SA_ONSTACK;
        sigemptyset64(&wide.sa_mask);
        g_act64 = sigaction64;
        for (size_t i = 0; i < kNsigs; i++)
            sigaction64(kSigs[i], &wide, &g_prev64[i]);
        return;
    }
#endif
    struct sigaction sa {};
    sa.sa_sigaction = on_fault;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);
    for (size_t i = 0; i < kNsigs; i++)
        sigaction(kSigs[i], &sa, &g_prev[i]);
}

void scan_open()
{
    g_scan_path.store(&fd::crash::tl_path[0], std::memory_order_relaxed);
    g_scan_tid.store(tid(), std::memory_order_release);
}

void scan_clear()
{
    g_scan_tid.store(0, std::memory_order_release);
}

void arm(const std::string& dir)
{
    std::string p = dir + kRecName;
    if (p.size() >= sizeof g_rec_path)
        return;
    memcpy(g_rec_path, p.c_str(), p.size() + 1);
    g_rec_armed.store(true, std::memory_order_release);
}

bool take(const std::string& dir, std::string& out)
{
    std::string p = dir + kRecName;
    int fd = ::open(p.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0)
        return false;
    char b[kRecCap];
    ssize_t n;
    do
        n = read(fd, b, sizeof b);
    while (n < 0 && errno == EINTR);
    ::close(fd);
    unlink(p.c_str());
    if (n < ssize_t(kTagLen) + 2 || memcmp(b, kTag, kTagLen) != 0 || b[n - 1] != '\n')
        return false;
    out.assign(b + kTagLen, size_t(n) - kTagLen - 1);
    return true;
}

void record_now()
{
    if (gated())
        write_record();
}

}
