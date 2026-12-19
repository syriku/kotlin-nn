/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */

#include "WorkerThread.hpp"

#include <array>
#include <cassert>
#include <future>

namespace worker = kotlin::worker;

int main() {
    worker::Mutex lock;
    worker::Condition started, resume;
    worker::init(&lock, &started);

    // A caller retains the mutex across waits. Exercise both the timed wait
    // used by delayed jobs and the untimed path used by termination futures.
    worker::lock(&lock);
    uint64_t elapsedUs = UINT64_MAX;
    worker::waitFor(&started, &lock, 1'000'000, &elapsedUs);
    assert(elapsedUs != UINT64_MAX);
    worker::waitFor(&started, &lock, 0, nullptr);

    unsigned ready = 0;
    bool released = false;
    std::array<worker::Handle, 4> handles;
    for (auto& handle : handles) {
        handle = std::thread([&] {
            worker::lock(&lock);
            ++ready;
            worker::notifyOne(&started);
            while (!released) worker::wait(&resume, &lock);
            worker::unlock(&lock);
        });
        assert(!worker::isCurrent(worker::getId(handle)));
    }
    while (ready != handles.size()) worker::wait(&started, &lock);
    released = true;
    worker::notifyAll(&resume);
    worker::unlock(&lock);

    for (auto& handle : handles) {
        auto terminating = std::move(handle);
        worker::join(terminating);
        assert(!terminating.joinable());
    }

    // If no one consumed the handle, a worker detaches itself on TLS cleanup.
    std::promise<void> done;
    auto exited = done.get_future();
    worker::lock(&lock);
    worker::Handle unjoined([&] {
        worker::lock(&lock);
        assert(worker::isCurrent(worker::getId(unjoined)));
        worker::detach(unjoined);
        worker::unlock(&lock);
        done.set_value_at_thread_exit();
    });
    worker::unlock(&lock);
    exited.get();
    assert(!unjoined.joinable());
    worker::destroy(&lock, &started);
}
