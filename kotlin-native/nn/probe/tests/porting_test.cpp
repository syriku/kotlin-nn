#include "Porting.h"

#include <nn/os.h>

#include <atomic>
#include <cstdlib>
#include <thread>

// Standalone test of the actual KONAN_NN branch of Porting.cpp. The mock
// intentionally leaves TLS set until the runtime clears it inside the callback.
namespace {
void check(bool ok) {
    if (!ok) std::abort();
}

std::atomic<int> allocations{0};
void (*onExit)(uint64_t) = nullptr;
struct Slot {
    uint64_t value = 0;
    ~Slot() {
        if (value) onExit(value);
        check(value == 0);
    }
};
thread_local Slot local;

struct State {
    uintptr_t id = 0;
    int step = 0;
};

constexpr int count = 8;
std::atomic<int> arrived{0};

void worker(State* state) {
    state->id = konan::currentThreadId();
    check(state->id == reinterpret_cast<uintptr_t>(nn::os::GetCurrentThread()));
    check(!konan::isOnThreadExitNotSetOrAlreadyStarted());
    ++arrived;
    while (arrived != count) std::this_thread::yield();

    konan::onThreadExit([](void* arg) {
        auto& s = *static_cast<State*>(arg);
        check(konan::isOnThreadExitNotSetOrAlreadyStarted() && s.step == 1);
        s.step = 2;
    }, state);
    check(!konan::isOnThreadExitNotSetOrAlreadyStarted());
    konan::onThreadExit([](void* arg) {
        auto& s = *static_cast<State*>(arg);
        check(konan::isOnThreadExitNotSetOrAlreadyStarted() && s.step == 0);
        s.step = 1;
    }, state);
    check(!konan::isOnThreadExitNotSetOrAlreadyStarted());
}
} // namespace

namespace nn::os {
ThreadType* GetCurrentThread() {
    static thread_local ThreadType thread;
    return &thread;
}
uint64_t GetThreadId(const ThreadType* thread) { return reinterpret_cast<uint64_t>(thread); }
Result AllocateTlsSlot(TlsSlot* slot, void (*callback)(uint64_t)) {
    check(++allocations == 1);
    slot->slot = 0; // Zero must not be mistaken for an uninitialized key.
    onExit = callback;
    return result::detail::ConstructResult(0);
}
uint64_t GetTlsValue(TlsSlot) { return local.value; }
void SetTlsValue(TlsSlot, uint64_t value) { local.value = value; }
} // namespace nn::os

namespace kotlin::internal {
[[noreturn]] void RuntimeAssertFailedPanic(bool, const char*, const char*, ...) { std::abort(); }
} // namespace kotlin::internal

int main() {
    check(!konan::isOnThreadExitNotSetOrAlreadyStarted() && allocations == 0);
    State states[count];
    std::thread threads[count];
    for (int i = 0; i < count; ++i) threads[i] = std::thread(worker, &states[i]);
    for (auto& thread : threads) thread.join();
    check(allocations == 1 && konan::isOnThreadExitNotSetOrAlreadyStarted());
    for (int i = 0; i < count; ++i) {
        check(states[i].step == 2);
        for (int j = 0; j < i; ++j) check(states[i].id != states[j].id);
    }
}
