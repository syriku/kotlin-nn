#include "os_probe.h"
#include <nn/os.h>

#include <cstdlib>
#include <thread>

namespace {

void check(bool condition) {
    if (!condition) std::abort();
}

enum class Fault { None, NoSlot, SameId, LostValue, MissingExit };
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

} // namespace

namespace nn::os {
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
    check(knn_probe_thread_tls([](void (*)(void*), void*) { return 1; }) == KNN_PROBE_RUNNER);
    for (int i = 0; i < 8; ++i) check(knn_probe_thread_tls(runAndJoin) == 0);
    fault = Fault::NoSlot;
    check(knn_probe_thread_tls(runAndJoin) == KNN_PROBE_TLS_ALLOC);
    fault = Fault::SameId;
    check(knn_probe_thread_tls(runAndJoin) == KNN_PROBE_THREAD_ID);
    fault = Fault::LostValue;
    check(knn_probe_thread_tls(runAndJoin) == (KNN_PROBE_TLS_VALUE | KNN_PROBE_TLS_ISOLATION | KNN_PROBE_TLS_EXIT));
    fault = Fault::MissingExit;
    check(knn_probe_thread_tls(runAndJoin) == KNN_PROBE_TLS_EXIT);
    check(!onExit);
}
