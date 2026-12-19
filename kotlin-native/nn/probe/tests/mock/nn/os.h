#pragma once

#include <stdint.h>

// Stand-in declarations for host tests only. Never add tests/mock to target
// include paths. The same tests can also build against the public headers.
namespace nn {
struct Result {
    uint32_t code;
    bool IsSuccess() const { return code == 0; }
};
namespace result::detail {
inline Result ConstructResult(uint32_t code) { return {code}; }
} // namespace result::detail

namespace os {
struct ThreadType {};
struct TlsSlot { uint32_t slot; };
ThreadType* GetCurrentThread();
uint64_t GetThreadId(const ThreadType*);
Result CreateThread(ThreadType*, void (*)(void*), void*, void*, uint64_t, int32_t);
void StartThread(ThreadType*);
void WaitThread(ThreadType*);
void DestroyThread(ThreadType*);
Result AllocateTlsSlot(TlsSlot*, void (*)(uint64_t));
void FreeTlsSlot(TlsSlot);
uint64_t GetTlsValue(TlsSlot);
void SetTlsValue(TlsSlot, uint64_t);
} // namespace os
} // namespace nn
