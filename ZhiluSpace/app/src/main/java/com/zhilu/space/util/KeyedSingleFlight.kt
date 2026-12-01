package com.zhilu.space.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 合并“同一 key 且仍在进行”的工作：同 key 共享 Deferred，不同 key 不串行。
 *
 * scope 由应用容器注入，工作不挂在第一个页面调用者下面。取消某个等待者不会影响其它等待者；
 * 最后一个等待者退出才取消上游。完成、失败、取消都会清理条目，不缓存结果或无限保留 key。
 * monitor 只保护 Map/引用计数，网络、解析和数据库操作全部在锁外执行。
 */
class KeyedSingleFlight<K : Any, V>(private val scope: CoroutineScope) {
    private class Flight<V>(val task: Deferred<V>, var waiters: Int)
    private val monitor = Any()
    private val flights = HashMap<K, Flight<V>>()

    suspend fun run(key: K, block: suspend () -> V): V {
        currentCoroutineContext().ensureActive()
        val flight = synchronized(monitor) {
            val active = flights[key]?.takeUnless { it.task.isCompleted }
            if (active != null) {
                active.waiters++
                active
            } else {
                val created = Flight(scope.async(start = CoroutineStart.LAZY) { block() }, 1)
                flights[key] = created
                created.task.invokeOnCompletion {
                    synchronized(monitor) {
                        // 旧任务的完成回调不能误删同 key 后来创建的新任务。
                        if (flights[key] === created) flights.remove(key)
                    }
                }
                created
            }
        }
        try {
            return flight.task.await()
        } finally {
            val cancelTask = synchronized(monitor) {
                flight.waiters--
                if (flight.waiters == 0 && !flight.task.isCompleted) {
                    if (flights[key] === flight) flights.remove(key)
                    flight.task
                } else null
            }
            cancelTask?.cancel()
        }
    }
}
