package com.zhilu.space

import com.zhilu.space.util.KeyedSingleFlight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class KeyedSingleFlightTest {
    @Test fun sameKeySharesWork_butCompletedResultIsNotCached() = runTest {
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val flight = KeyedSingleFlight<String, Int>(owner)
            val gate = CompletableDeferred<Unit>()
            var executions = 0
            val callers = List(12) { async { flight.run("course") { executions++; gate.await(); 7 } } }
            runCurrent()
            assertEquals(1, executions)
            gate.complete(Unit)
            assertEquals(List(12) { 7 }, callers.awaitAll())
            assertEquals(8, flight.run("course") { executions++; 8 })
            assertEquals(2, executions)
        } finally { owner.cancel() }
    }

    @Test fun differentKeysProceedIndependently() = runTest {
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val flight = KeyedSingleFlight<String, Int>(owner)
            val gate = CompletableDeferred<Unit>()
            val slow = async { flight.run("slow") { gate.await(); 1 } }
            runCurrent()
            val fast = async { flight.run("fast") { 2 } }
            runCurrent()
            assertEquals(2, fast.await())
            assertFalse(slow.isCompleted)
            gate.complete(Unit)
            assertEquals(1, slow.await())
        } finally { owner.cancel() }
    }

    @Test fun cancellingFirstCaller_doesNotCancelOtherWaiters() = runTest {
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val flight = KeyedSingleFlight<String, Int>(owner)
            val gate = CompletableDeferred<Unit>()
            var cancelled = false
            var executions = 0
            val first = async {
                flight.run("same") {
                    executions++
                    try { gate.await(); 4 } finally { cancelled = !gate.isCompleted }
                }
            }
            val second = async { flight.run("same") { error("Must join first work") } }
            runCurrent()
            first.cancelAndJoin()
            runCurrent()
            assertFalse(cancelled)
            gate.complete(Unit)
            assertEquals(4, second.await())
            assertEquals(1, executions)
        } finally { owner.cancel() }
    }

    @Test fun lastCallerCancellation_cancelsUpstream_andAllowsFreshRequest() = runTest {
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val flight = KeyedSingleFlight<String, Int>(owner)
            var cancelled = false
            val caller = async {
                flight.run("same") {
                    try { CompletableDeferred<Unit>().await(); 1 } finally { cancelled = true }
                }
            }
            runCurrent()
            caller.cancelAndJoin()
            runCurrent()
            assertTrue(cancelled)
            assertEquals(2, flight.run("same") { 2 })
        } finally { owner.cancel() }
    }

    @Test fun failedWorkIsShared_andNextCallCanRetry() = runTest {
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val flight = KeyedSingleFlight<String, Int>(owner)
            val gate = CompletableDeferred<Unit>()
            var executions = 0
            val callers = List(4) { async {
                runCatching { flight.run("same") { executions++; gate.await(); throw IOException("offline") } }
            } }
            runCurrent()
            gate.complete(Unit)
            assertTrue(callers.awaitAll().all { it.exceptionOrNull() is IOException })
            assertEquals(1, executions)
            assertEquals(3, flight.run("same") { executions++; 3 })
            assertEquals(2, executions)
        } finally { owner.cancel() }
    }

    @Test fun staleCancellationCleanup_doesNotRemoveReplacement() = runTest {
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val flight = KeyedSingleFlight<String, Int>(owner)
            val old = async { flight.run("same") { CompletableDeferred<Unit>().await(); 1 } }
            runCurrent()
            old.cancel() // 暂不运行旧任务的取消回调，立即创建同 key 的替代任务。
            val gate = CompletableDeferred<Unit>()
            var executions = 0
            val replacement = async { flight.run("same") { executions++; gate.await(); 2 } }
            runCurrent()
            val joined = async { flight.run("same") { error("Replacement must remain registered") } }
            runCurrent()
            gate.complete(Unit)
            assertEquals(2, replacement.await())
            assertEquals(2, joined.await())
            assertEquals(1, executions)
        } finally { owner.cancel() }
    }

    @Test fun cancelledOwner_doesNotStartWork() = runTest {
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        owner.cancel()
        val flight = KeyedSingleFlight<String, Int>(owner)
        var ran = false
        try {
            flight.run("same") { ran = true; 1 }
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertFalse(ran)
    }
}
