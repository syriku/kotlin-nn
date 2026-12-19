#include "thread_runner.h"
#include <nn/os.h>

namespace {

struct Runner {
    nn::os::ThreadType* thread;
    void* stack;
    std::size_t stackSize;
    std::int32_t priority;
};

int runAndJoin(void* state, void (*entry)(void*), void* context) {
    auto& runner = *static_cast<Runner*>(state);
    if (!nn::os::CreateThread(runner.thread, entry, context, runner.stack,
                              runner.stackSize, runner.priority).IsSuccess()) {
        return KNN_PROBE_RUNNER;
    }
    nn::os::StartThread(runner.thread);
    nn::os::WaitThread(runner.thread);
    nn::os::DestroyThread(runner.thread);
    return 0;
}

} // namespace

extern "C" int knn_probe_nn_thread(nn::os::ThreadType* thread, void* stack,
                                   std::size_t stackSize, std::int32_t priority) {
    if (!thread || !stack || !stackSize) return KNN_PROBE_RUNNER;
    Runner runner{thread, stack, stackSize, priority};
    return knn_probe_thread_tls_with_context(runAndJoin, &runner);
}
