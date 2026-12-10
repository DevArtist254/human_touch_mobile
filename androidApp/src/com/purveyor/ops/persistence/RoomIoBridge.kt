package com.purveyor.ops.persistence

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Serialized background IO persistence bridge so Room DAOs never execute on the Android main thread
 * while maintaining strict FIFO write ordering and zero UI-thread blocking.
 */
object RoomIoBridge {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val serialIoDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val persistenceScope = CoroutineScope(SupervisorJob() + serialIoDispatcher)

    fun enqueueWrite(block: () -> Unit) {
        persistenceScope.launch {
            runCatching(block)
        }
    }

    /**
     * Suspends on the serialized IO dispatcher until all previously enqueued writes have completed.
     */
    suspend fun awaitPendingWrites() {
        withContext(serialIoDispatcher) {
            // Barrier: runs strictly after all earlier writes submitted to serialIoDispatcher.
        }
    }
}
