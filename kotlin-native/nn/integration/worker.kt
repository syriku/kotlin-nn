/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
@file:OptIn(
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
)
package game

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.concurrent.withWorker

// Exercise the runtime's legacy Worker implementation without exposing Worker over C.
fun runWorker(seed: Int): Int = try {
    val delayed = AtomicInt(0)
    val answer = withWorker(name = "knn-worker") {
        val expectedWorker = id
        executeAfter(2_000) {
            delayed.store(if (Worker.current.id == expectedWorker) 1 else -1)
        }
        execute(TransferMode.SAFE, { seed }) { tick(it) }.result
    } // requestTermination().result must wait for delayed work.
    if (delayed.load() == 1) answer else -1
} catch (_: Exception) {
    -2
}
