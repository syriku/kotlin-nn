/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
)
package game

import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.invoke

fun tick(input: Int): Int = input + 1

// Keep the exception inside Kotlin. A host callback may synchronously re-enter tick.
private fun checked(input: Int, callback: CPointer<CFunction<(Int) -> Int>>): Int {
    require(input >= 0)
    return callback(input)
}

fun dispatch(input: Int, callback: CPointer<CFunction<(Int) -> Int>>): Int =
    try {
        checked(input, callback)
    } catch (_: IllegalArgumentException) {
        -1
    }

// Only called by the coordinating thread, in separate C API calls so that
// temporaries from constructing the cycle cannot keep it alive during collection.
private class Node(val id: Int) {
    var next: Node? = null
}

private var root: Node? = null
private var witness: WeakReference<Node>? = null

fun keepCycle(id: Int) {
    val first = Node(id)
    val second = Node(id + 1)
    first.next = second
    second.next = first
    root = first
    witness = WeakReference(first)
}

fun dropCycle() { root = null }

fun collectAndRead(): Int {
    GC.collect()
    return witness?.value?.next?.id ?: -1
}
