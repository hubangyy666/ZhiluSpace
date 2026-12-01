package com.zhilu.space.study

import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.zhilu.space.benchmark.SearchBenchmarkActivity
import com.zhilu.space.benchmark.StudyBenchmarkDatabase
import com.zhilu.space.benchmark.StudyTransactionMeter
import com.zhilu.space.data.repository.StudyRepository
import com.zhilu.space.player.PlaybackSnapshot
import com.zhilu.space.util.toDayKey
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 受控采样回放 + 真正的磁盘 Room 写入。跳过的是协程等待，不是 SQL 执行。
 * 生产 StudyTimeTracker/Rules/Repository/Dao 不改动；参照方案在每个有效采样后立即落库。
 * 只量化成功的业务 SQL 写入事务，不声称实际播放、磁盘物理写次数或功耗收益。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class StudyWriteBenchmarkTest {
    private data class Frame(val wallDelta: Long, val position: Long, val playing: Boolean = true,
        val foreground: Boolean = true, val screenOn: Boolean = true, val speed: Float = 1f)
    private data class Scenario(val name: String, val frames: List<Frame>, val validMs: Long,
        val blockedMs: Long, val baselineCommits: Int, val batchBeforeStop: Int,
        val batchFinal: Int, val persistedBeforeStop: Long)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private lateinit var activity: SearchBenchmarkActivity

    @Before
    fun showForegroundPage() {
        val component = "${context.packageName}/${SearchBenchmarkActivity::class.java.name}"
        val descriptor = instrumentation.uiAutomation.executeShellCommand("am start -W -n $component --es benchmarkKind study")
        val output = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        instrumentation.waitForIdleSync()
        var resumed: SearchBenchmarkActivity? = null
        instrumentation.runOnMainSync {
            resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<SearchBenchmarkActivity>().singleOrNull()
        }
        activity = checkNotNull(resumed) { "测试页未启动：$output" }
        requireForeground(5_000)
    }

    @After
    fun closeForegroundPage() {
        if (::activity.isInitialized) instrumentation.runOnMainSync { activity.finish() }
    }

    private fun requireForeground(timeoutMs: Long = 0) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        var focused: Boolean
        do {
            focused = false
            instrumentation.runOnMainSync { focused = activity.hasWindowFocus() }
            if (focused) return
            if (SystemClock.elapsedRealtime() < end) SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < end)
        check(focused) { "测试页面失去前台焦点" }
    }

    @Test
    fun replayAndCountTransactions(): Unit = runBlocking(Dispatchers.Default) {
        val rounds = (arguments.getString("rounds") ?: "3").toInt()
        val runId = arguments.getString("runId") ?: "study-${System.currentTimeMillis()}"
        require(rounds in 1..10 && runId.matches(Regex("[A-Za-z0-9_-]+")))
        assertEquals("com.zhilu.space.benchmark", context.packageName)
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        val directory = File(requireNotNull(context.getExternalFilesDir(null)), "study-benchmark/$runId")
        check(directory.mkdirs()) { "输出目录已存在：$directory" }
        val scenarios = scenarios()
        val outcomes = JSONArray()
        val metadata = JSONObject().put("schemaVersion", 1).put("status", "running")
            .put("runId", runId).put("rounds", rounds).put("startedUtc", Instant.now().toString())
            .put("mode", "controlled_sample_replay_real_disk_room")
            .put("exitScopeOrderVersion", 2)
            .put("scope", "Virtual coroutine waiting and injected sample/clock; unmodified production StudyTimeTracker, Rules, Repository and StudyDao; real bundled SQLite disk transactions")
            .put("excludedClaims", "Not ten minutes of real playback; not physical flash writes, latency improvement or power measurement")
            .put("device", JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
                .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT)
                .put("fingerprint", Build.FINGERPRINT).put("environment", arguments.getString("environment") ?: "unknown")
                .put("debuggable", false).put("packageName", context.packageName))
            .put("foregroundActivity", activity.javaClass.name).put("keepScreenOn", true)
            .put("environmentBefore", environmentSnapshot()).put("outcomes", outcomes)
            .put("scenarios", JSONArray(scenarios.map { case ->
                val trace = case.frames.joinToString("\n") { "${it.wallDelta}|${it.position}|${it.playing}|${it.foreground}|${it.screenOn}|${it.speed}" }
                JSONObject().put("name", case.name).put("samples", case.frames.size)
                    .put("traceSha256", MessageDigest.getInstance("SHA-256").digest(trace.toByteArray(Charsets.UTF_8)).hex())
                    .put("expectedValidMs", case.validMs).put("expectedBlockedMs", case.blockedMs)
                    .put("expectedBaselineCommits", case.baselineCommits).put("expectedBatchBeforeStop", case.batchBeforeStop)
                    .put("expectedBatchFinal", case.batchFinal).put("expectedPersistedBeforeStop", case.persistedBeforeStop)
            }))
        File(directory, "metadata.json").writeText(metadata.toString(2))
        File(directory, "samples.csv").bufferedWriter().use { samples ->
            File(directory, "transactions.csv").bufferedWriter().use { transactions ->
                samples.appendLine("round,scenario,tick,logical_ms,position_ms,playing,foreground,screen_on,speed,credit_ms,valid_ms,blocked_ms,baseline_commits,batched_commits")
                transactions.appendLine("round,scenario,strategy,kind,sequence,writes_in_transaction,logical_ms,phase,sql")
                repeat(rounds) { round ->
                    for (case in scenarios) {
                        requireForeground()
                        val result = runScenario(round + 1, case, samples, transactions)
                        outcomes.put(result)
                        requireForeground()
                        samples.flush()
                        transactions.flush()
                        File(directory, "metadata.json").writeText(metadata.toString(2))
                    }
                }
            }
        }
        metadata.put("status", "completed").put("finishedUtc", Instant.now().toString())
            .put("environmentAfter", environmentSnapshot())
        File(directory, "metadata.json").writeText(metadata.toString(2))
    }

    private suspend fun runScenario(round: Int, case: Scenario, samples: java.io.Writer, transactions: java.io.Writer): JSONObject {
        val prefix = "study_benchmark_${round}_${case.name}"
        val baselineName = "${prefix}_every.db"
        val batchedName = "${prefix}_batch.db"
        context.deleteDatabase(baselineName)
        context.deleteDatabase(batchedName)
        val baselineMeter = StudyTransactionMeter()
        val batchedMeter = StudyTransactionMeter()
        val baselineDb = StudyBenchmarkDatabase.create(context, baselineName, baselineMeter)
        val batchedDb = StudyBenchmarkDatabase.create(context, batchedName, batchedMeter)
        val day = LocalDate.now()
        val key = day.toDayKey()
        val viewScheduler = TestCoroutineScheduler()
        val appScheduler = TestCoroutineScheduler()
        val viewJob = SupervisorJob()
        val appJob = SupervisorJob()
        val errors = ConcurrentLinkedQueue<Throwable>()
        val viewScope = CoroutineScope(viewJob + StandardTestDispatcher(viewScheduler))
        val appScope = CoroutineScope(appJob + StandardTestDispatcher(appScheduler) + CoroutineExceptionHandler { _, e -> errors += e })
        val foreground = MutableStateFlow(true)
        val screenOn = MutableStateFlow(true)
        val clock = AtomicLong(0)
        var snapshot = PlaybackSnapshot(true, 0, 1f)
        val tracker = StudyTimeTracker(StudyRepository(batchedDb.studyDao()), foreground, screenOn, appScope, clock::get)
        var baselineOpen = true
        var batchedOpen = true
        suspend fun drainWrites() {
            withTimeout(15_000) {
                while (appJob.children.any()) {
                    appScheduler.runCurrent()
                    delay(1) // 仅等待真实 SQLite IO 完成；不推动采样的逻辑时间。
                }
            }
            check(errors.isEmpty()) { "异步落库失败：${errors.firstOrNull()}" }
        }
        try {
            assertEquals(null, baselineDb.studyDao().get(key))
            assertEquals(null, batchedDb.studyDao().get(key))
            val reference = StudyRepository(baselineDb.studyDao())
            tracker.start(viewScope) { snapshot }
            viewScheduler.runCurrent()
            var previousPosition = 0L
            var expectedValid = 0L
            var expectedBlocked = 0L
            case.frames.forEachIndexed { index, frame ->
                clock.addAndGet(frame.wallDelta)
                foreground.value = frame.foreground
                screenOn.value = frame.screenOn
                snapshot = PlaybackSnapshot(frame.playing, frame.position, frame.speed)
                for (meter in listOf(baselineMeter, batchedMeter)) {
                    meter.logicalMs.set(clock.get())
                    meter.phase.set("tick")
                }
                val verdict = StudyTimeRules.judge(frame.wallDelta, frame.position - previousPosition,
                    frame.speed, frame.playing, frame.foreground, frame.screenOn)
                previousPosition = frame.position
                val credit = (verdict as? StudyTimeRules.Verdict.Valid)?.creditMs ?: 0L
                if (credit > 0) {
                    expectedValid += credit
                    reference.addValidMs(credit, day) // 对照：每个有效采样提交一次原业务 DAO 事务。
                } else if (frame.playing) expectedBlocked += minOf(frame.wallDelta, StudyTimeRules.MAX_CREDIT_PER_TICK_MS)
                viewScheduler.advanceTimeBy(StudyTimeRules.TICK_MS)
                viewScheduler.runCurrent()
                assertEquals("计时器累计时长", expectedValid, tracker.status.value.sessionValidMs)
                assertEquals("计时器无效时长", expectedBlocked, tracker.status.value.blockedMs)
                drainWrites()
                samples.write("$round,${case.name},${index + 1},${clock.get()},${frame.position},${frame.playing},${frame.foreground},${frame.screenOn},${frame.speed},$credit,$expectedValid,$expectedBlocked,${baselineMeter.commits.get()},${batchedMeter.commits.get()}\n")
            }
            assertEquals(case.validMs, expectedValid)
            assertEquals(case.blockedMs, expectedBlocked)
            assertEquals(case.baselineCommits, baselineMeter.commits.get())
            assertEquals(case.batchBeforeStop, batchedMeter.commits.get())
            val beforeStop = batchedDb.studyDao().get(key)?.validMs ?: 0L
            assertEquals(case.persistedBeforeStop, beforeStop)
            baselineMeter.phase.set("exit")
            batchedMeter.phase.set("exit")
            val cancelBeforeStop = case.name == "short_exit_7"
            if (cancelBeforeStop) {
                viewScope.cancel()
                viewScheduler.runCurrent()
            }
            tracker.stop() // 尾数写入还排在独立 appScheduler 中，尚未执行。
            val queuedExitWrite = appJob.children.any()
            assertEquals(case.validMs > beforeStop, queuedExitWrite)
            viewScope.cancel() // 模拟页面作用域立即销毁，随后才放行应用级写入。
            viewScheduler.runCurrent()
            assertTrue(viewJob.isCancelled)
            assertTrue(appJob.isActive)
            assertEquals(case.batchBeforeStop, batchedMeter.commits.get())
            drainWrites()
            assertEquals(case.batchFinal, batchedMeter.commits.get())
            assertEquals(case.validMs, baselineDb.studyDao().get(key)?.validMs ?: 0L)
            assertEquals(case.validMs, batchedDb.studyDao().get(key)?.validMs ?: 0L)
            tracker.stop()
            tracker.stop()
            drainWrites()
            assertEquals("重复退出不重复落库", case.batchFinal, batchedMeter.commits.get())
            baselineDb.close(); baselineOpen = false
            batchedDb.close(); batchedOpen = false
            baselineMeter.phase.set("reopen")
            batchedMeter.phase.set("reopen")
            val reopenedBaseline = StudyBenchmarkDatabase.create(context, baselineName, baselineMeter)
            val reopenedBatch = StudyBenchmarkDatabase.create(context, batchedName, batchedMeter)
            val reopenedBaselineMs: Long
            val reopenedBatchMs: Long
            try {
                reopenedBaselineMs = reopenedBaseline.studyDao().get(key)?.validMs ?: 0L
                reopenedBatchMs = reopenedBatch.studyDao().get(key)?.validMs ?: 0L
                assertEquals(case.validMs, reopenedBaselineMs)
                assertEquals(case.validMs, reopenedBatchMs)
            } finally { reopenedBaseline.close(); reopenedBatch.close() }
            for ((strategy, meter) in listOf("EVERY_VALID_TICK" to baselineMeter, "BATCH_10_SECONDS" to batchedMeter)) {
                assertEquals("写入SQL与成功业务提交一一对应", meter.writes.get(), meter.commits.get())
                assertEquals(0, meter.rollbacks.get())
                assertEquals(0, meter.autoCommitWrites.get())
                meter.events.forEach { event ->
                    transactions.write("$round,${case.name},$strategy,${event.kind},${event.sequence},${event.writesInTransaction},${event.logicalMs},${event.phase},${csv(event.sql)}\n")
                }
            }
            assertEquals(day, LocalDate.now()) // 避免将跨自然日变动误当成丢时长。
            return JSONObject().put("round", round).put("scenario", case.name).put("samples", case.frames.size)
                .put("validMs", expectedValid).put("blockedMs", expectedBlocked)
                .put("baselineCommits", baselineMeter.commits.get()).put("baselineWrites", baselineMeter.writes.get())
                .put("batchBeforeStop", case.batchBeforeStop).put("batchFinal", batchedMeter.commits.get())
                .put("batchWrites", batchedMeter.writes.get()).put("persistedBeforeStop", beforeStop)
                .put("persistedAfterReopenBaseline", reopenedBaselineMs).put("persistedAfterReopenBatch", reopenedBatchMs)
                .put("queuedExitWrite", queuedExitWrite).put("viewScopeCancelledBeforeExitWrite", true)
                .put("viewScopeCancelledBeforeStop", cancelBeforeStop)
                .put("repeatStopDidNotWrite", true).put("verified", true)
        } finally {
            viewScope.cancel(); appScope.cancel()
            if (baselineOpen) baselineDb.close()
            if (batchedOpen) batchedDb.close()
            context.deleteDatabase(baselineName)
            context.deleteDatabase(batchedName)
        }
    }

    private fun scenarios(): List<Scenario> {
        fun continuous(ticks: Int, speed: Float = 1f) = (1..ticks).map { Frame(1000, (it * 1000 * speed).toLong(), speed = speed) }
        val mixed = mutableListOf<Frame>()
        var position = 0L
        fun add(count: Int, increment: Long = 1000, playing: Boolean = true, fg: Boolean = true,
            screen: Boolean = true, speed: Float = 1f) {
            repeat(count) { position += increment; mixed += Frame(1000, position, playing, fg, screen, speed) }
        }
        add(10); add(5, 0, playing = false); add(5, fg = false); add(5, screen = false)
        add(5, 0); add(1, 60_000); add(1, -30_000); add(10, 2000, speed = 2f); add(18)
        return listOf(
            Scenario("continuous_600_1x", continuous(600), 600_000, 0, 600, 60, 60, 600_000),
            Scenario("continuous_600_2x", continuous(600, 2f), 600_000, 0, 600, 60, 60, 600_000),
            Scenario("exit_607", continuous(607), 607_000, 0, 607, 60, 61, 600_000),
            Scenario("short_exit_7", continuous(7), 7000, 0, 7, 0, 1, 0),
            Scenario("mixed_60", mixed, 38_000, 17_000, 38, 3, 4, 30_000),
            Scenario("delayed_tick_cap", listOf(Frame(9000, 9000)), 2000, 0, 1, 0, 1, 0),
            Scenario("no_valid_20", (1..20).map { Frame(1000, 0, playing = false) }, 0, 0, 0, 0, 0, 0),
        )
    }

    private fun environmentSnapshot(): JSONObject {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return JSONObject().put("batteryLevel", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1))
            .put("batteryTemperatureTenthsC", battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1))
    }

    private fun csv(value: String) = "\"${value.replace("\"", "\"\"")}\""
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
}
