package com.sahad.metacreator

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ClearGate(total: Int) {
    private val mutex = Mutex()
    private var remaining = total.coerceAtLeast(1)
    private val settled = BooleanArray(total.coerceAtLeast(1))
    private val done = CompletableDeferred<Unit>()

    suspend fun arriveAndWait(slot: Int, onAllReady: suspend () -> Unit) {
        val isLast = mutex.withLock {
            if (slot !in settled.indices || settled[slot]) false
            else {
                settled[slot] = true
                remaining -= 1
                remaining <= 0
            }
        }
        if (isLast) {
            onAllReady()
            done.complete(Unit)
        } else {
            done.await()
        }
    }

    suspend fun dropOut(slot: Int, onAllReady: suspend () -> Unit) {
        val isLast = mutex.withLock {
            if (done.isCompleted || slot !in settled.indices || settled[slot]) false
            else {
                settled[slot] = true
                remaining -= 1
                remaining <= 0
            }
        }
        if (isLast) {
            onAllReady()
            done.complete(Unit)
        }
    }
}
