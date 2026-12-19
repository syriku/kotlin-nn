// Host owns startup and the final link. No exception may escape a C ABI call.
#include "game_api.h"

#include <atomic>
#include <cstdio>
#include <thread>

#ifndef KNN_TEST_ROUNDS
#define KNN_TEST_ROUNDS 4
#endif

#ifdef KNN_QEMU_MAIN
// Count actual throws from the statically linked code, including under -opt.
// The Linux test linker redirects __cxa_throw here with --wrap.
static std::atomic<int> throwsSeen{0};
extern "C" [[noreturn]] void __real___cxa_throw(void*, void*, void (*)(void*));
extern "C" [[noreturn]] void __wrap___cxa_throw(void* object, void* type, void (*destroy)(void*)) {
    ++throwsSeen;
    __real___cxa_throw(object, type, destroy);
}
#endif

#ifdef KNN_QEMU_OS
void watchWorkerExit();
int workerExits();
#endif

namespace {
std::atomic<int> callbacks{0};

extern "C" {
static game_KInt callBackIntoKotlin(game_KInt value) noexcept {
    ++callbacks;
    return game_symbols()->kotlin.root.game.tick(value);
}
} // extern "C"
} // namespace

// Call once after the host's thread subsystem is ready. Keep the library loaded.
extern "C" int knn_test_game() {
    const auto game = game_symbols()->kotlin.root.game;
    if (game.tick(41) != 42) return 1;

    constexpr int rounds = KNN_TEST_ROUNDS;
    static_assert(rounds > 0 && rounds <= 1000000);
    constexpr int callsPerThread = 20;
    std::atomic<int> errors{0};
    for (int round = 0; round < rounds; ++round) {
#ifdef KNN_TEST_WORKER
        if (game.runWorker(round) != round + 1) ++errors;
#endif
        game.keepCycle(round);

        std::atomic<int> ready{0};
        std::atomic<bool> start{false};
        auto worker = [&] {
#ifdef KNN_QEMU_OS
            watchWorkerExit();
#endif
            if (game.tick(round) != round + 1) ++errors;
            ++ready;
            while (!start.load()) std::this_thread::yield();
            auto* cb = reinterpret_cast<void*>(&callBackIntoKotlin);
            for (int i = 0; i < callsPerThread; ++i) {
                if (game.dispatch(i, cb) != i + 1) ++errors;
                if (game.dispatch(-1 - i, cb) != -1) ++errors;
            }
        };
        std::thread a(worker);
        std::thread b(worker);
        while (ready.load() != 2) std::this_thread::yield();
        // Both foreign threads have entered Kotlin and are currently in native code.
        if (game.collectAndRead() != round + 1) ++errors;
        start.store(true);
        a.join();
        b.join();
#ifdef KNN_QEMU_OS
        if (workerExits() != (round + 1) * 2) ++errors;
#endif
        game.dropCycle();
        if (game.collectAndRead() != -1) ++errors;
    }
    if (callbacks.load() != rounds * 2 * callsPerThread) ++errors;
#ifdef KNN_QEMU_MAIN
    if (throwsSeen.load() != rounds * 2 * callsPerThread) ++errors;
    std::printf("throws=%d ", throwsSeen.load());
#endif
#ifdef KNN_QEMU_OS
    std::printf("tlsExits=%d ", workerExits());
#endif
    std::printf("workers=%d callbacks=%d caught-tests=%d cycles=%d collections=%d errors=%d\n",
                rounds * 2, callbacks.load(), rounds * 2 * callsPerThread, rounds, rounds * 2, errors.load());
    return errors.load() ? 2 : 0;
}

#ifdef KNN_QEMU_MAIN
int main() { return knn_test_game(); }
#endif
