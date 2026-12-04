#pragma once
#include <atomic>
#include <chrono>
#include <climits>
#include <condition_variable>
#include <mutex>

struct EqGate {
    std::mutex mu;
    std::condition_variable cv;
    int calls = 0, allowed = INT_MAX;

    void hold()
    {
        std::lock_guard<std::mutex> l(mu);
        allowed = calls;
    }
    void let(int n)
    {
        std::lock_guard<std::mutex> l(mu);
        if (allowed != INT_MAX)
            allowed += n;
        cv.notify_all();
    }
    void open()
    {
        std::lock_guard<std::mutex> l(mu);
        allowed = INT_MAX;
        cv.notify_all();
    }
    void pass(const std::atomic<bool>* cancel = nullptr)
    {
        std::unique_lock<std::mutex> l(mu);
        int k = calls++;
        cv.notify_all();
        auto until = std::chrono::steady_clock::now() + std::chrono::seconds(10);
        while (k >= allowed && !(cancel && cancel->load()) && std::chrono::steady_clock::now() < until)
            cv.wait_for(l, std::chrono::milliseconds(1));
    }
    bool reached(int n)
    {
        std::unique_lock<std::mutex> l(mu);
        return cv.wait_for(l, std::chrono::seconds(10), [&] { return calls >= n; });
    }
    int count()
    {
        std::lock_guard<std::mutex> l(mu);
        return calls;
    }
};
