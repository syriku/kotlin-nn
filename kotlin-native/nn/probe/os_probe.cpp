#include "os_probe.h"

#include <nn/os.h>

namespace {

struct Probe {
    nn::os::TlsSlot slot;
    uint64_t caller;
    int errors = 0;
    int workerExits = 0;
    int callerExits = 0;
};

// The runner must join the worker before the caller reads or releases Probe.
void onThreadExit(uint64_t value) {
    if (value != 0) ++*reinterpret_cast<int*>(value);
}

void worker(void* context) {
    auto& probe = *static_cast<Probe*>(context);
    auto* thread = nn::os::GetCurrentThread();
    if (!thread || nn::os::GetThreadId(thread) == probe.caller) {
        probe.errors |= KNN_PROBE_THREAD_ID;
    }
    if (nn::os::GetTlsValue(probe.slot) != 0) {
        probe.errors |= KNN_PROBE_TLS_ISOLATION;
    }
    const auto value = reinterpret_cast<uint64_t>(&probe.workerExits);
    nn::os::SetTlsValue(probe.slot, value);
    if (nn::os::GetTlsValue(probe.slot) != value) {
        probe.errors |= KNN_PROBE_TLS_VALUE;
        nn::os::SetTlsValue(probe.slot, 0);
    }
    // Leave the nonzero value for the OS thread-exit callback.
}

template <typename RunAndJoin>
int probeThreadTls(RunAndJoin runAndJoin) {
    auto* caller = nn::os::GetCurrentThread();
    if (!caller) return KNN_PROBE_THREAD_ID;
    Probe probe{{}, nn::os::GetThreadId(caller)};
    if (!nn::os::AllocateTlsSlot(&probe.slot, onThreadExit).IsSuccess()) {
        return KNN_PROBE_TLS_ALLOC;
    }

    const auto marker = reinterpret_cast<uint64_t>(&probe.callerExits);
    nn::os::SetTlsValue(probe.slot, marker);
    if (runAndJoin(worker, &probe) != 0) {
        probe.errors |= KNN_PROBE_RUNNER;
    } else if (probe.workerExits != 1 || probe.callerExits != 0) {
        probe.errors |= KNN_PROBE_TLS_EXIT;
    }
    if (nn::os::GetTlsValue(probe.slot) != marker) {
        probe.errors |= KNN_PROBE_TLS_ISOLATION;
    }
    nn::os::SetTlsValue(probe.slot, 0);
    nn::os::FreeTlsSlot(probe.slot);
    return probe.errors;
}

} // namespace

extern "C" int knn_probe_thread_tls(KnnRunAndJoin runAndJoin) {
    if (!runAndJoin) return KNN_PROBE_RUNNER;
    return probeThreadTls(runAndJoin);
}

extern "C" int knn_probe_thread_tls_with_context(KnnRunAndJoinWithContext runAndJoin, void* runner) {
    if (!runAndJoin) return KNN_PROBE_RUNNER;
    return probeThreadTls([&](void (*entry)(void*), void* context) {
        return runAndJoin(runner, entry, context);
    });
}
