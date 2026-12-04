#pragma once
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "remover.h"

namespace fp {

struct DelPath {
    std::string path;
    int64_t size = -1;
};

struct DelBatch {
    int64_t id = 0;
    bool album = false;
    uint32_t seq = 0;
    std::string root;
    std::vector<DelPath> paths;
    std::vector<uint64_t> ids;
    std::vector<int> errs;
};

class Deleter {
public:
    Deleter(const Remover& remover, std::function<uint32_t()> seq, std::function<void()> wake);
    ~Deleter();
    Deleter(const Deleter&) = delete;
    Deleter& operator=(const Deleter&) = delete;

    void post(DelBatch b);
    bool take(DelBatch& out);
    std::vector<DelBatch> stop();

private:
    void run();
    void log(const DelBatch& b, int64_t ms) const;

    const Remover& remover_;
    std::function<uint32_t()> seq_;
    std::function<void()> wake_;
    std::thread th_;
    std::mutex mu_;
    std::condition_variable cv_;
    std::deque<DelBatch> queued_, done_;
    std::atomic<bool> quit_{false};
};

}
