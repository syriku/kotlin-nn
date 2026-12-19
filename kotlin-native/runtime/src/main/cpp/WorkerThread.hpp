/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
#pragma once

#include <cstdint>
#if KONAN_NN
#include <chrono>
#include <condition_variable>
#include <mutex>
#include <thread>
#else
#include "PthreadUtils.h"
#endif

namespace kotlin::worker {

// The console C++ library already supplies threading for GC and finalizers.
// Avoid depending on a second pthread ABI or guessing the layout of OS objects.
#if KONAN_NN
using Mutex = std::mutex;
using Condition = std::condition_variable;
using ThreadId = std::thread::id;
using Handle = std::thread;

// C++ mutexes and condition variables manage their own lifetimes.
inline void init(Mutex*, Condition*) {}
inline void destroy(Mutex*, Condition*) {}
inline void lock(Mutex* mutex) { mutex->lock(); }
inline void unlock(Mutex* mutex) { mutex->unlock(); }
inline void notifyOne(Condition* cond) { cond->notify_one(); }
inline void notifyAll(Condition* cond) { cond->notify_all(); }

// The caller's Locker owns the lock across the wait and switches GC state.
inline void wait(Condition* cond, Mutex* mutex) noexcept {
    std::unique_lock held(*mutex, std::adopt_lock);
    cond->wait(held);
    held.release();
}

inline void waitFor(Condition* cond, Mutex* mutex, uint64_t ns, uint64_t* elapsedUs) noexcept {
    std::unique_lock held(*mutex, std::adopt_lock);
    using Clock = std::chrono::steady_clock;
    const auto start = Clock::now();
    cond->wait_for(held, std::chrono::nanoseconds(ns));
    if (elapsedUs) {
        *elapsedUs = std::chrono::duration_cast<std::chrono::microseconds>(Clock::now() - start).count();
    }
    held.release();
}

inline ThreadId getId(const Handle& handle) { return handle.get_id(); }
inline bool isCurrent(ThreadId id) { return id == std::this_thread::get_id(); }
inline void detach(Handle& handle) { handle.detach(); }
inline void join(Handle& handle) { handle.join(); }
#else
using Mutex = pthread_mutex_t;
using Condition = pthread_cond_t;
using ThreadId = pthread_t;
using Handle = pthread_t;

inline void init(Mutex* mutex, Condition* cond) {
    pthread_mutex_init(mutex, nullptr);
    pthread_cond_init(cond, nullptr);
}

inline void destroy(Mutex* mutex, Condition* cond) {
    pthread_mutex_destroy(mutex);
    pthread_cond_destroy(cond);
}

inline void lock(Mutex* mutex) { pthread_mutex_lock(mutex); }
inline void unlock(Mutex* mutex) { pthread_mutex_unlock(mutex); }
inline void notifyOne(Condition* cond) { pthread_cond_signal(cond); }
inline void notifyAll(Condition* cond) { pthread_cond_broadcast(cond); }
inline void wait(Condition* cond, Mutex* mutex) { pthread_cond_wait(cond, mutex); }
inline void waitFor(Condition* cond, Mutex* mutex, uint64_t ns, uint64_t* elapsedUs) {
    WaitOnCondVar(cond, mutex, ns, elapsedUs);
}

inline ThreadId getId(Handle handle) { return handle; }
inline bool isCurrent(ThreadId id) { return pthread_equal(id, pthread_self()); }
inline void detach(Handle& handle) { pthread_detach(handle); }
inline void join(Handle& handle) { pthread_join(handle, nullptr); }
#endif

} // namespace kotlin::worker
