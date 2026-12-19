// Linux QEMU only. This file must never be part of a target archive.
#if !defined(KNN_QEMU_OS) || !defined(__linux__) || !defined(__aarch64__)
#error This test double requires the Linux/AArch64 QEMU harness
#endif

#include <nn/os.h>

#include <atomic>
#include <cstdlib>
#include <pthread.h>

namespace {
std::atomic<int> exits{0};
thread_local bool watched = false;
pthread_key_t key;
void (*onExit)(uint64_t) = nullptr;

void check(bool ok) {
    if (!ok) std::abort();
}

void runExit(void* data) {
    onExit(reinterpret_cast<uint64_t>(data));
    if (watched) ++exits;
}
} // namespace

void watchWorkerExit() { watched = true; }
int workerExits() { return exits.load(); }

namespace nn::os {
ThreadType* GetCurrentThread() {
    static thread_local ThreadType local{};
    return &local;
}

uint64_t GetThreadId(const ThreadType* thread) {
    return reinterpret_cast<uint64_t>(thread);
}

void SetThreadName(ThreadType* thread, const char* name) {
    check(thread == GetCurrentThread() && name != nullptr);
}

// Porting.cpp allocates one persistent key on first use. Deliberately give it ID 0.
Result AllocateTlsSlot(TlsSlot* slot, void (*callback)(uint64_t)) {
    check(!onExit && callback && pthread_key_create(&key, runExit) == 0);
    onExit = callback;
    slot->slot = 0;
    return result::detail::ConstructResult(0);
}

uint64_t GetTlsValue(TlsSlot slot) {
    check(slot.slot == 0);
    return reinterpret_cast<uint64_t>(pthread_getspecific(key));
}

void SetTlsValue(TlsSlot slot, uint64_t value) {
    check(slot.slot == 0 && pthread_setspecific(key, reinterpret_cast<void*>(value)) == 0);
}
} // namespace nn::os
