#include <csignal>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <ftw.h>
#include <string>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <thread>
#include <unistd.h>
#include <vector>

#include "../funeos/player/core/crashpath.h"
#include "crashrec.h"

namespace {

int failed = 0;

void expect(bool ok, const std::string& what)
{
    if (!ok) {
        printf("crashrec: FAIL %s\n", what.c_str());
        failed = 1;
    }
}

int remove_one(const char* path, const struct stat*, int, struct FTW*) { return ::remove(path); }

struct Dir {
    std::string path;

    Dir()
    {
        const char* tmp = getenv("TMPDIR");
        std::string t = std::string(tmp && *tmp ? tmp : "/tmp") + "/crashrec.XXXXXX";
        std::vector<char> name(t.begin(), t.end());
        name.push_back(0);
        if (!mkdtemp(name.data())) {
            printf("crashrec: FAIL no temp dir from %s\n", t.c_str());
            std::exit(1);
        }
        path = name.data();
    }
    ~Dir() { nftw(path.c_str(), remove_one, 16, FTW_DEPTH | FTW_PHYS); }
    std::string rec() const { return path + "/crash.rec"; }
};

bool present(const std::string& path)
{
    struct stat st {};
    return stat(path.c_str(), &st) == 0;
}

std::string text_of(const std::string& path)
{
    std::string s;
    FILE* f = fopen(path.c_str(), "rb");
    if (!f)
        return s;
    char b[512];
    size_t n;
    while ((n = fread(b, 1, sizeof b, f)) > 0)
        s.append(b, n);
    fclose(f);
    return s;
}

bool put(const std::string& path, const std::string& text)
{
    FILE* f = fopen(path.c_str(), "wb");
    if (!f)
        return false;
    bool ok = fwrite(text.data(), 1, text.size(), f) == text.size();
    return fclose(f) == 0 && ok;
}

struct Hit {
    int sig = 0;
    int code = 0;
    uintptr_t addr = 0;
};

enum class Form { Scan, Off, Nest };

char g_marker[4096];
void* g_page = nullptr;
bool g_nest = false;

void stub(int sig, siginfo_t* si, void*)
{
    Hit h;
    h.sig = sig;
    h.code = si->si_code;
    h.addr = uintptr_t(si->si_addr);
    int out = open(g_marker, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    bool ok = out >= 0 && write(out, &h, sizeof h) == ssize_t(sizeof h);
    if (g_nest) {
        fd::crash::PathScope at("music/second.flac");
        *static_cast<volatile char*>(g_page) = 1;
    }
    _exit(ok ? 0 : 4);
}

bool hit_of(const std::string& path, Hit& h)
{
    std::string s = text_of(path);
    if (s.size() != sizeof h)
        return false;
    memcpy(&h, s.data(), sizeof h);
    return true;
}

void the_crash_record_names_the_scan_file()
{
    Dir d;
    fp::crashrec::scan_open();
    fp::crashrec::arm(d.path);
    {
        fd::crash::PathScope at("music/bad.flac");
        fp::crashrec::record_now();
    }
    expect(text_of(d.rec()) == "path music/bad.flac\n", "the record names the scan file, read " + text_of(d.rec()));
    std::string got;
    expect(fp::crashrec::take(d.path, got) && got == "music/bad.flac", "take returns the file, got " + got);
    expect(!present(d.rec()), "take removes the record");
    expect(!fp::crashrec::take(d.path, got), "a second take finds no record");

    fp::crashrec::record_now();
    expect(!present(d.rec()), "a fault with the scope unset leaves no record");

    {
        fd::crash::PathScope at("music/a\tb\x7f.flac");
        fp::crashrec::record_now();
    }
    expect(text_of(d.rec()) == "path music/a_b_.flac\n", "control bytes read as _, read " + text_of(d.rec()));

    std::string name = "music/" + std::string(289, 'l') + ".flac";
    {
        fd::crash::PathScope at(name.c_str());
        fp::crashrec::record_now();
    }
    expect(text_of(d.rec()) == "path " + name.substr(0, 255) + "\n",
           "a 300 byte path is recorded cut at 255 bytes, read " + std::to_string(text_of(d.rec()).size()) + " bytes");
    expect(fp::crashrec::take(d.path, got) && got == name.substr(0, 255),
           "take returns the cut path, got " + std::to_string(got.size()) + " bytes");

    expect(put(d.rec(), "music/bad.flac\n"), "premise: a record with no path tag is written");
    expect(!fp::crashrec::take(d.path, got), "a record with no path tag is refused");
    expect(!present(d.rec()), "a refused record is removed");

    expect(put(d.rec(), "path \n"), "premise: a record with an empty path is written");
    expect(!fp::crashrec::take(d.path, got), "a record with an empty path is refused");
    expect(!present(d.rec()), "a refused empty record is removed");
}

void a_fault_off_the_scan_thread_names_nothing()
{
    Dir d;
    fp::crashrec::arm(d.path);
    fp::crashrec::scan_open();
    fd::crash::PathScope at("music/off.flac");
    std::thread([] { fp::crashrec::record_now(); }).join();
    expect(!present(d.rec()), "a fault on another thread writes no record");

    fp::crashrec::record_now();
    expect(text_of(d.rec()) == "path music/off.flac\n", "premise: a fault on the scan thread writes the record");
    unlink(d.rec().c_str());
    fp::crashrec::scan_clear();
    fp::crashrec::record_now();
    expect(!present(d.rec()), "after the scan ends the scan thread writes no record either");
}

void chain_arm(const std::string& tag, Form form, int sig, int code, const char* path)
{
    Dir d;
    std::string marker = d.path + "/marker";
    if (marker.size() >= sizeof g_marker) {
        expect(false, tag + ": premise: the marker path fits");
        return;
    }
    memcpy(g_marker, marker.c_str(), marker.size() + 1);
    g_nest = form == Form::Nest;
    pid_t pid = fork();
    if (pid == 0) {
        rlimit none{0, 0};
        setrlimit(RLIMIT_CORE, &none);
        struct sigaction sa {};
        sa.sa_sigaction = stub;
        sa.sa_flags = SA_SIGINFO;
        sigemptyset(&sa.sa_mask);
        sigaction(sig, &sa, nullptr);
        if (form == Form::Nest) {
            struct sigaction dfl {};
            dfl.sa_handler = SIG_DFL;
            sigemptyset(&dfl.sa_mask);
            sigaction(SIGSEGV, &dfl, nullptr);
        }
        fp::crashrec::install();
        if (form != Form::Off)
            fp::crashrec::scan_open();
        fp::crashrec::arm(d.path);
        fd::crash::PathScope at(path);
        alarm(5);
        if (sig == SIGSEGV)
            *static_cast<volatile char*>(g_page) = 1;
        else
            abort();
        _exit(3);
    }
    int status = 0;
    waitpid(pid, &status, 0);
    expect(!WIFSIGNALED(status) || WTERMSIG(status) != SIGALRM, tag + ": the child is not ended by its dead man");
    if (form == Form::Nest)
        expect(WIFSIGNALED(status) && WTERMSIG(status) == SIGSEGV,
               tag + ": the fault inside the previous action ends the child, status " + std::to_string(status));
    else
        expect(WIFEXITED(status) && WEXITSTATUS(status) == 0,
               tag + ": the resent signal reaches the previous action, status " + std::to_string(status));
    Hit h;
    bool hit = hit_of(marker, h);
    expect(hit && h.sig == sig && h.code == code,
           tag + ": the previous action takes the signal with its own code, marker " + (hit ? "" : "absent ") +
               std::to_string(h.sig) + " " + std::to_string(h.code));
    if (sig == SIGSEGV)
        expect(hit && h.addr == uintptr_t(g_page), tag + ": the previous action takes the fault address");
    if (form == Form::Off)
        expect(!present(d.rec()), tag + ": a fault off the scan thread writes no record");
    else
        expect(text_of(d.rec()) == "path " + std::string(path) + "\n",
               tag + ": the record names the scan file, read " + text_of(d.rec()));
}

void the_chain_resends_to_the_previous_action()
{
    g_page = mmap(nullptr, 4096, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (g_page == MAP_FAILED) {
        expect(false, "chain: premise: a PROT_NONE page");
        return;
    }
    chain_arm("segv", Form::Scan, SIGSEGV, SEGV_ACCERR, "music/segv.flac");
    chain_arm("abort", Form::Scan, SIGABRT, SI_TKILL, "music/abort.flac");
    chain_arm("segv off", Form::Off, SIGSEGV, SEGV_ACCERR, "music/segv.flac");
    chain_arm("abort off", Form::Off, SIGABRT, SI_TKILL, "music/abort.flac");
    chain_arm("nested", Form::Nest, SIGABRT, SI_TKILL, "music/abort.flac");
    munmap(g_page, 4096);
}

}

int main()
{
    the_crash_record_names_the_scan_file();
    a_fault_off_the_scan_thread_names_nothing();
    the_chain_resends_to_the_previous_action();
    printf(failed ? "crashrec: FAILED\n" : "crashrec: ok\n");
    return failed;
}
