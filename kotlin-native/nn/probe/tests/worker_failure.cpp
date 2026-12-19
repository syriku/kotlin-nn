/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
#if !defined(KNN_QEMU_OS) || !defined(__linux__) || !defined(__aarch64__)
#error This thread creation failure test requires the Linux/AArch64 QEMU harness
#endif

#include "game_api.h"

#include <cerrno>
#include <cstdio>
#include <pthread.h>

// With -static-libstdc++ and --wrap=pthread_create, libstdc++ itself turns
// EAGAIN into std::system_error. Never fail calls made on GC threads.
static thread_local bool failNext = false;
static thread_local int injected = 0;

extern "C" int __real_pthread_create(pthread_t*, const pthread_attr_t*, void* (*)(void*), void*);
extern "C" int __wrap_pthread_create(pthread_t* thread, const pthread_attr_t* attr, void* (*routine)(void*), void* data) {
    if (failNext) {
        failNext = false;
        ++injected;
        return EAGAIN;
    }
    return __real_pthread_create(thread, attr, routine, data);
}

int main() {
    const auto game = game_symbols()->kotlin.root.game;
    // Complete lazy initialization before arming the first injection.
    if (game.tick(41) != 42 || game.runWorker(41) != 42) return 1;
    constexpr int rounds = 50;
    for (int i = 0; i < rounds; ++i) {
        failNext = true;
        const int result = game.expectFailure(i);
        if (result != 1 || failNext || injected != i + 1) {
            std::fprintf(stderr, "round=%d result=%d injected=%d\n", i, result, injected);
            return 2;
        }
        game.keepCycle(i);
        if (game.collectAndRead() != i + 1 || !game.nameReclaimed()) return 3;
        if (game.runWorker(i) != i + 1) return 4;
        game.dropCycle();
        if (game.collectAndRead() != -1) return 5;
    }
    std::printf("EAGAINs=%d caught=%d namesReclaimed=%d retries=%d GC=%d ok\n",
                injected, rounds, rounds, rounds, rounds * 2);
}
