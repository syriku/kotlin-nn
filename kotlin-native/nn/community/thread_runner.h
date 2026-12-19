#pragma once

#include "../probe/os_probe.h"
#include <cstddef>
#include <cstdint>

namespace nn::os {
struct ThreadType;
}

// Both the unused thread object and the backing memory belong to the host.
// Use its normal SDK rules for stack alignment, stack size and priority.
// They must remain exclusively available until this call returns.
extern "C" int knn_probe_nn_thread(nn::os::ThreadType* thread, void* stack,
                                   std::size_t stackSize, std::int32_t priority);
