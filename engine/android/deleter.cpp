#include "deleter.h"

#include <cerrno>
#include <chrono>
#include <pthread.h>

#include "../funeos/player/core/log.h"

namespace fp {

Deleter::Deleter(const Remover& remover, std::function<uint32_t()> seq, std::function<void()> wake)
    : remover_(remover), seq_(std::move(seq)), wake_(std::move(wake))
{
}

Deleter::~Deleter()
{
    stop();
}

void Deleter::post(DelBatch b)
{
    b.errs.assign(b.paths.size(), EBUSY);
    {
        std::lock_guard<std::mutex> l(mu_);
        queued_.push_back(std::move(b));
        if (!th_.joinable()) {
            th_ = std::thread([this] { run(); });
            pthread_setname_np(th_.native_handle(), "fp-del");
        }
    }
    cv_.notify_all();
}

bool Deleter::take(DelBatch& out)
{
    std::lock_guard<std::mutex> l(mu_);
    if (done_.empty())
        return false;
    out = std::move(done_.front());
    done_.pop_front();
    return true;
}

std::vector<DelBatch> Deleter::stop()
{
    bool first;
    {
        std::lock_guard<std::mutex> l(mu_);
        first = !quit_;
        quit_ = true;
    }
    cv_.notify_all();
    if (th_.joinable()) {
        if (first)
            remover_.release();
        th_.join();
    }
    std::lock_guard<std::mutex> l(mu_);
    std::vector<DelBatch> left;
    for (DelBatch& b : done_)
        left.push_back(std::move(b));
    for (DelBatch& b : queued_)
        left.push_back(std::move(b));
    done_.clear();
    queued_.clear();
    return left;
}

void Deleter::run()
{
    std::unique_lock<std::mutex> l(mu_);
    for (;;) {
        cv_.wait(l, [this] { return quit_ || !queued_.empty(); });
        if (quit_)
            return;
        DelBatch b = std::move(queued_.front());
        queued_.pop_front();
        l.unlock();
        auto t0 = std::chrono::steady_clock::now();
        for (size_t i = 0; i < b.paths.size() && !quit_ && seq_() == b.seq; i++)
            b.errs[i] = remover_.unlink(b.paths[i].path, b.paths[i].size);
        log(b, std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count());
        l.lock();
        done_.push_back(std::move(b));
        l.unlock();
        wake_();
        l.lock();
    }
}

void Deleter::log(const DelBatch& b, int64_t ms) const
{
    std::string line = "funeplayer: delete " + b.root.substr(b.root.rfind('/') + 1) + ":";
    for (size_t i = 0; i < b.paths.size(); i++) {
        const std::string& p = b.paths[i].path;
        line += i ? ", " : " ";
        line += p.size() > b.root.size() ? p.substr(b.root.size() + 1) : p;
        line += b.errs[i] ? " kept " + std::to_string(b.errs[i]) : std::string(" done");
    }
    fd::log_info("%s, %lld ms\n", line.c_str(), static_cast<long long>(ms));
}

}
