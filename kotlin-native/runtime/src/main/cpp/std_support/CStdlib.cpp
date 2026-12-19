/*
 * Copyright 2010-2022 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license
 * that can be found in the LICENSE file.
 */

#include "std_support/CStdlib.hpp"

#if KONAN_NN
#include <cstdlib>
#include <cstring>
#include <limits>
#include <memory>
#else
#include <mm_malloc.h>
#endif

#include "Alignment.hpp"
#include "KAssert.h"

using namespace kotlin;

void* std_support::aligned_malloc(std::size_t alignment, std::size_t size) noexcept {
    // Enforcing alignment requirements of std::aligned_alloc.
    RuntimeAssert(IsValidAlignment(alignment), "Invalid alignment %zu", alignment);
    RuntimeAssert(IsAligned(size, alignment), "Size %zu must be aligned to %zu", size, alignment);
#if KONAN_NN
    // Clang's _mm_malloc uses posix_memalign, which a console CRT may lack.
    // Reserve one pointer before the returned address for the original block.
    if (!IsValidAlignment(alignment)) return nullptr;
    const auto extra = sizeof(void*) + alignment - 1;
    if (size > std::numeric_limits<std::size_t>::max() - extra) return nullptr;
    void* block = std::malloc(size + extra);
    if (!block) return nullptr;
    void* ptr = static_cast<char*>(block) + sizeof(block);
    auto space = size + alignment - 1;
    if (!std::align(alignment, size, ptr, space)) {
        std::free(block);
        return nullptr;
    }
    std::memcpy(static_cast<char*>(ptr) - sizeof(block), &block, sizeof(block));
    return ptr;
#else
    return ::_mm_malloc(size, alignment);
#endif
}

void std_support::aligned_free(void* ptr) noexcept {
#if KONAN_NN
    if (!ptr) return;
    void* block;
    std::memcpy(&block, static_cast<char*>(ptr) - sizeof(block), sizeof(block));
    std::free(block);
#else
    return ::_mm_free(ptr);
#endif
}
