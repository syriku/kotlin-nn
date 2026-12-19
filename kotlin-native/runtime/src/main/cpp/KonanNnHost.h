/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// Optional C ABI for a statically linked game. Implement both functions of
// each selected pair in the host. May be called concurrently, including on
// GC and finalizer threads. Never throw or enter Kotlin in these functions.

// -DKONAN_NN_HOST_GC_PAGES=1. Only the page allocator uses these functions.
// Return storage aligned to at least alignof(max_align_t), or NULL on OOM.
// The runtime clears it before use. Free receives the original byte count.
void* knn_host_alloc_gc_page(size_t bytes);
void knn_host_free_gc_page(void* page, size_t bytes);

// -DKONAN_NN_HOST_LOG=1. Stream is 1 for stdout, 2 for stderr. A write is a
// borrowed UTF-8 byte span, possibly containing NULs or part of a line.
// Logging can occur while reporting fatal errors or before main().
void knn_host_write(int stream, const char* utf8, uint32_t bytes);
void knn_host_flush(void);

#ifdef __cplusplus
}
#endif
