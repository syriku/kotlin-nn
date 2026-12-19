#pragma once

#ifdef __cplusplus
extern "C" {
#endif

// Run entry(context) once on a fresh OS thread, wait for its exit (including
// TLS destructors), then return zero. On failure, no thread may remain live.
// Do not queue the work on a pool or run the entry on the calling thread.
typedef int (*KnnRunAndJoin)(void (*entry)(void*), void* context);

enum KnnOsProbeError {
    KNN_PROBE_RUNNER = 1,
    KNN_PROBE_THREAD_ID = 2,
    KNN_PROBE_TLS_ALLOC = 4,
    KNN_PROBE_TLS_ISOLATION = 8,
    KNN_PROBE_TLS_VALUE = 16,
    KNN_PROBE_TLS_EXIT = 32
};

// Returns zero on success, otherwise a bitmask of KnnOsProbeError.
int knn_probe_thread_tls(KnnRunAndJoin runAndJoin);

#ifdef __cplusplus
}
#endif
