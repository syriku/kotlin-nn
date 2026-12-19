/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.native.runtime.NativeRuntimeApi::class)
package game

import kotlinx.cinterop.*
import kotlin.native.runtime.GC

// Return an error code to the C++ host. No object may escape via the C API.
fun testHostHooks(): Int {
    if (readlnOrNull() != null) return 1
    // The test host reports an SDK error. A Kotlin exception requires
    // returning from native state before allocating its message.
    val failure = runCatching { kotlin.uuid.Uuid.generateV4() }.exceptionOrNull()
    if (failure !is IllegalStateException) return 5
    print("K/nn\u0000✓")
    for (align in intArrayOf(1, 2, 4, 8, 16, 64, 4096)) {
        val memory = nativeHeap.alloc(73, align)
        try {
            if (memory.rawPtr.toLong() % align != 0L) return 2
            val bytes = memory.reinterpret<ByteVar>().ptr
            for (i in 0 until 73) {
                if (bytes[i] != 0.toByte()) return 3
                bytes[i] = 3
            }
        } finally {
            nativeHeap.free(memory)
        }
    }
    return if (allocateLargeArray() == 42) 0 else 4
}

private fun allocateLargeArray(): Int {
    val array = ByteArray(2 * 1024 * 1024)
    array[10] = 42
    GC.collect()
    return array[10].toInt()
}

fun collectHookPages() = GC.collect()
