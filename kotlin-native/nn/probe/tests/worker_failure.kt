/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
@file:OptIn(
    kotlin.ExperimentalStdlibApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
)
package game

import kotlin.native.concurrent.Worker
import kotlin.native.ref.WeakReference

private var retained: WeakReference<String>? = null

// Only called by the coordinating thread. Use a non-permanent name to detect
// a leaked external reference if the worker never acquires a memory state.
fun expectFailure(seed: Int): Int {
    val count = Worker.activeWorkers.size
    val name = "failed-worker-$seed"
    retained = WeakReference(name)
    try {
        val worker = Worker.start(name = name)
        worker.requestTermination().result
        return -10
    } catch (_: IllegalStateException) {
        if (Worker.activeWorkers.size != count) return -11
        return 1
    } catch (_: Throwable) {
        return -12
    }
}

// Called from a separate C entry point, after the failing call's frame is gone.
fun nameReclaimed(): Boolean = retained?.value == null
