#include "os_probe.h"
#include "../../community/thread_runner.h"
#include <nn/os.h>

#include <cstdlib>
#include <thread>

namespace {

void check(bool condition) {
    if (!condition) std::abort();
}

enum class Fault { None, NoSlot, SameId, LostValue, MissingExit, NoThread };
Fault fault = Fault::None;
void (*onExit)(uint64_t) = nullptr;
struct Slot {
    uint64_t value = 0;
    ~Slot() {
        if (value && fault != Fault::MissingExit) onExit(value);
    }
};
thread_local Slot local;

int runAndJoin(void (*entry)(void*), void* arg) {
    std::thread(entry, arg).join();
    return 0;
}

enum class State { Idle, Created, Started, Joined };
State state = State::Idle;
nn::os::ThreadType storage{};
unsigned char stack[128]; // Only check argument forwarding. std::thread provides the real stack.
constexpr int priority = 19;
std::thread worker;
void (*start)(void*) = nullptr;
void* argument = nullptr;

} // namespace

namespace nn::os {
Result CreateThread(ThreadType* thread, void (*entry)(void*), void* arg, void* memory,
                    uint64_t size, int32_t prio) {
    check(state == State::Idle && thread == &storage && memory == stack);
    check(size == sizeof(stack) && prio == priority && entry && arg);
    if (fault == Fault::NoThread) return result::detail::ConstructResult(1);
    start = entry;
    argument = arg;
    state = State::Created;
    return result::detail::ConstructResult(0);
}
void StartThread(ThreadType* thread) {
    check(state == State::Created && thread == &storage);
    worker = std::thread(start, argument);
    state = State::Started;
}
void WaitThread(ThreadType* thread) {
    check(state == State::Started && thread == &storage);
    worker.join();
    state = State::Joined;
}
void DestroyThread(ThreadType* thread) {
    check(state == State::Joined && thread == &storage && !worker.joinable());
    argument = nullptr;
    start = nullptr;
    state = State::Idle;
}
ThreadType* GetCurrentThread() {
    static thread_local ThreadType thread;
    return &thread;
}
uint64_t GetThreadId(const ThreadType* thread) {
    return fault == Fault::SameId ? 1 : reinterpret_cast<uint64_t>(thread);
}
Result AllocateTlsSlot(TlsSlot* slot, void (*callback)(uint64_t)) {
    check(!onExit);
    if (fault == Fault::NoSlot) return result::detail::ConstructResult(1);
    slot->slot = 0;
    onExit = callback;
    return result::detail::ConstructResult(0);
}
void FreeTlsSlot(TlsSlot) {
    check(onExit && local.value == 0);
    onExit = nullptr;
}
uint64_t GetTlsValue(TlsSlot) { return local.value; }
void SetTlsValue(TlsSlot, uint64_t value) {
    local.value = fault == Fault::LostValue ? 0 : value;
}
} // namespace nn::os

int main() {
    check(knn_probe_thread_tls(nullptr) == KNN_PROBE_RUNNER);
    check(knn_probe_thread_tls_with_context(nullptr, nullptr) == KNN_PROBE_RUNNER);
    check(knn_probe_thread_tls([](void (*)(void*), void*) { return 1; }) == KNN_PROBE_RUNNER);
    for (int i = 0; i < 8; ++i) check(knn_probe_thread_tls(runAndJoin) == 0);
    check(knn_probe_nn_thread(nullptr, stack, sizeof(stack), priority) == KNN_PROBE_RUNNER);
    check(knn_probe_nn_thread(&storage, nullptr, sizeof(stack), priority) == KNN_PROBE_RUNNER);
    check(knn_probe_nn_thread(&storage, stack, 0, priority) == KNN_PROBE_RUNNER);
    auto nativeProbe = [] { return knn_probe_nn_thread(&storage, stack, sizeof(stack), priority); };
    check(nativeProbe() == 0 && state == State::Idle);
    fault = Fault::NoThread;
    check(nativeProbe() == KNN_PROBE_RUNNER && state == State::Idle && !onExit);
    fault = Fault::NoSlot;
    check(knn_probe_thread_tls(runAndJoin) == KNN_PROBE_TLS_ALLOC);
    fault = Fault::SameId;
    check(knn_probe_thread_tls(runAndJoin) == KNN_PROBE_THREAD_ID);
    fault = Fault::LostValue;
    check(knn_probe_thread_tls(runAndJoin) == (KNN_PROBE_TLS_VALUE | KNN_PROBE_TLS_ISOLATION | KNN_PROBE_TLS_EXIT));
    fault = Fault::MissingExit;
    check(knn_probe_thread_tls(runAndJoin) == KNN_PROBE_TLS_EXIT);
    check(nativeProbe() == KNN_PROBE_TLS_EXIT && state == State::Idle);
    check(!onExit);
}
