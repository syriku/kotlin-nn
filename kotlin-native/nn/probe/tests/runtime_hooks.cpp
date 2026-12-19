/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
#if !defined(KNN_QEMU_OS) || !defined(__linux__) || !defined(__aarch64__)
#error This test double requires the Linux/AArch64 QEMU harness
#endif

#include "game_api.h"
#include <nn/crypto.h>
#include "KonanNnHost.h"

#include <atomic>
#include <cstddef>
#include <cstdio>
#include <cstdlib>
#include <cstring>

namespace {
struct alignas(std::max_align_t) Header { size_t size; };
std::atomic<unsigned> allocations{0}, releases{0}, messages{0};
} // namespace

extern "C" void* knn_host_alloc_gc_page(size_t size) {
    if (size > SIZE_MAX - sizeof(Header)) return nullptr;
    auto* base = static_cast<Header*>(std::malloc(sizeof(Header) + size));
    if (!base) return nullptr;
    ++allocations;
    base->size = size;
    // The allocator must clear this before using the page.
    return std::memset(base + 1, 0x5a, size);
}

extern "C" void knn_host_free_gc_page(void* page, size_t size) {
    auto* base = static_cast<Header*>(page) - 1;
    if (base->size != size) std::abort();
    ++releases;
    std::free(base);
}

extern "C" void knn_host_write(int stream, const char* data, uint32_t size) {
    constexpr char expected[] = "K/nn\0\xe2\x9c\x93";
    if (stream == 1 && size == sizeof(expected) - 1 && !std::memcmp(data, expected, size)) {
        ++messages;
    } else {
        std::fwrite(data, 1, size, stderr);
    }
}

extern "C" void knn_host_flush() { std::fflush(stderr); }

// Exercise only the error path. Do not include this file in a target library.
nn::Result nn::crypto::GenerateCryptographicallyRandomBytes(void*, uint64_t) {
    return nn::result::detail::ConstructResult(1);
}

int main() {
    auto game = game_symbols()->kotlin.root.game;
    int result = game.testHostHooks();
    game.collectHookPages();
    std::printf("result=%d logs=%u allocations=%u frees=%u\n", result, messages.load(), allocations.load(), releases.load());
    return result || messages != 1 || allocations == 0 || releases == 0 || releases > allocations;
}
