package com.zhilu.space.search

import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.zhilu.space.benchmark.SearchBenchmarkActivity
import com.zhilu.space.benchmark.SearchBenchmarkDatabase
import com.zhilu.space.data.local.entity.NoteEntity
import com.zhilu.space.data.local.entity.SubtitleCueEntity
import com.zhilu.space.data.local.entity.VideoEntity
import com.zhilu.space.data.repository.SearchRepository
import com.zhilu.space.util.CjkTokenizer
import com.zhilu.space.util.SrtParser
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 磁盘 Room + APK 自带 SQLite 的预热对照实验，不是页面延迟或冷启动测试。
 * 8 个中文关键词等权：每种命中率各 2 个。只对该受控语料验证 LIKE 与 MATCH 等价。
 * 所有完整结果校验、计数检查、数据生成、日志和写报告均在计时范围之外。
 */
@RunWith(AndroidJUnit4::class)
class SearchBenchmarkTest {
    private data class QueryCase(val text: String, val category: String, val denominator: Int)
    private enum class Method { LIKE_ID, FTS_ID, FTS_BM25 }
    private val queries = listOf(
        QueryCase("缓存", "common_10pct", 10), QueryCase("协程", "common_10pct", 10),
        QueryCase("二分查找", "medium_1pct", 100), QueryCase("断点续传", "medium_1pct", 100),
        QueryCase("事务隔离", "rare_0.1pct", 1000), QueryCase("乐观更新", "rare_0.1pct", 1000),
        QueryCase("量子纠缠", "absent", 0), QueryCase("星际航行", "absent", 0),
    )
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private lateinit var foregroundActivity: SearchBenchmarkActivity

    @Before
    fun keepBenchmarkInForeground() {
        // 部分厂商限制 instrumentation 从后台 startActivity；通过系统 shell 显式启动测试专用页。
        val component = "${context.packageName}/${SearchBenchmarkActivity::class.java.name}"
        val descriptor = instrumentation.uiAutomation.executeShellCommand("am start -W -n $component")
        val launchOutput = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        instrumentation.waitForIdleSync()
        var activity: SearchBenchmarkActivity? = null
        instrumentation.runOnMainSync {
            activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<SearchBenchmarkActivity>().singleOrNull()
        }
        foregroundActivity = checkNotNull(activity) { "测试专用页面未到前台：$launchOutput" }
        requireForeground(timeoutMs = 5_000)
    }

    @After
    fun closeBenchmarkActivity() {
        if (::foregroundActivity.isInitialized) {
            instrumentation.runOnMainSync { foregroundActivity.finish() }
        }
    }

    private fun requireForeground(timeoutMs: Long = 0) {
        var focused = false
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            instrumentation.runOnMainSync { focused = foregroundActivity.hasWindowFocus() }
            if (focused) break
            if (SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        check(focused) { "测试页面失去前台焦点，本轮不能作为正式性能结果" }
    }

    @Test
    fun benchmarkSearch(): Unit = runBlocking(Dispatchers.Default) {
        val sizes = (arguments.getString("sizes") ?: "10000,100000").split(',').map { it.toInt() }
        val iterations = (arguments.getString("iterations") ?: "200").toInt()
        val warmups = (arguments.getString("warmups") ?: "20").toInt()
        val seed = (arguments.getString("seed") ?: "20261130").toInt()
        val runId = arguments.getString("runId") ?: "run-${System.currentTimeMillis()}"
        require(runId.matches(Regex("[A-Za-z0-9_-]+")))
        require(sizes.isNotEmpty() && sizes.distinct().size == sizes.size && sizes.all { it in 100..200000 })
        require(iterations in 1..2000 && warmups in 0..200)
        assertEquals("只允许测试独立 benchmark 包", "com.zhilu.space.benchmark", context.packageName)
        assertEquals("性能测试包必须不可调试", 0, context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)

        val directory = File(requireNotNull(context.getExternalFilesDir(null)), "search-benchmark/$runId")
        check(directory.mkdirs()) { "输出目录已存在或无法创建：$directory" }
        val metadata = JSONObject()
            .put("schemaVersion", 1).put("status", "running").put("runId", runId)
            .put("foregroundActivity", foregroundActivity.javaClass.name).put("keepScreenOn", true)
            .put("startedUtc", Instant.now().toString()).put("seed", seed)
            .put("iterationsPerKeywordPerMethod", iterations).put("warmupsPerKeywordPerMethod", warmups)
            .put("limitPerTable", LIMIT).put("sizes", JSONArray(sizes))
            .put("keywords", JSONArray(queries.map { JSONObject().put("text", it.text)
                .put("category", it.category).put("denominator", it.denominator) }))
            .put("device", JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
                .put("fingerprint", Build.FINGERPRINT).put("android", Build.VERSION.RELEASE)
                .put("sdk", Build.VERSION.SDK_INT).put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
                .put("environment", arguments.getString("environment") ?: "unknown")
                .put("debuggable", false).put("packageName", context.packageName))
            .put("scope", "warm-cache repository search; both tables in parallel; keyword preprocessing, Room scheduling and result mapping included; debounce/UI/seek excluded")
            .put("fixture", "80% subtitles / 20% notes; English SRT fragments plus controlled Chinese keywords; fixed seed; not production user data")
            .put("methods", JSONObject().put("LIKE_ID", "LIKE substring, id ASC, same projection/JOIN/LIMIT")
                .put("FTS_ID", "MATCH, id ASC, same projection/JOIN/LIMIT")
                .put("FTS_BM25", "unmodified production SearchRepository + SearchDao with bm25 ordering"))
            .put("environmentBefore", environmentSnapshot())
        val datasets = JSONArray()
        metadata.put("datasets", datasets)
        File(directory, "metadata.json").writeText(metadata.toString(2))

        val corpusDigest = MessageDigest.getInstance("SHA-256")
        val corpus = (1..8).flatMap { number ->
            val name = "courses/mit_6_006_s20/lecture_${number.toString().padStart(2, '0')}.srt"
            val raw = context.assets.open(name).bufferedReader().use { it.readText() }
            corpusDigest.update(raw.toByteArray(Charsets.UTF_8))
            SrtParser.parse(raw).map { it.text.replace('\n', ' ') }
        }
        check(corpus.isNotEmpty() && corpus.none { text -> queries.any { it.text in text } })
        metadata.put("corpusSha256", corpusDigest.digest().hex()).put("corpusCueCount", corpus.size)

        File(directory, "samples.csv").bufferedWriter().use { writer ->
            writer.appendLine("total_rows,keyword,category,iteration,method,order_in_pair,duration_ns,note_results,subtitle_results")
            for (size in sizes) {
                val name = "search_benchmark_$size.db"
                context.deleteDatabase(name)
                val database = SearchBenchmarkDatabase.create(context, name)
                var dataset = JSONObject()
                try {
                    Log.i(TAG, "Preparing $size rows")
                    dataset = seedDatabase(database, size, seed, corpus)
                    datasets.put(dataset)
                    validate(database, size)
                    dataset.put("validatedBefore", true)
                    File(directory, "metadata.json").writeText(metadata.toString(2))
                    val production = SearchRepository(database.searchDao())
                    requireForeground()
                    repeat(warmups) { round ->
                        queries.forEachIndexed { q, query ->
                            rotatedMethods(round + q).forEach { search(database, production, it, query.text, LIMIT) }
                        }
                    }
                    Log.i(TAG, "Measuring $size rows: $iterations samples/keyword/method")
                    val random = Random(seed + size)
                    repeat(iterations) { round ->
                        queries.indices.shuffled(random).forEach { q ->
                            val query = queries[q]
                            rotatedMethods(round + q).forEachIndexed { order, method ->
                                val started = SystemClock.elapsedRealtimeNanos()
                                val result = search(database, production, method, query.text, LIMIT)
                                val duration = SystemClock.elapsedRealtimeNanos() - started
                                // 校验在计时结束后，不能把吞异常得到的空列表当成快查询。
                                assertEquals(expected(size / 5, query).coerceAtMost(LIMIT), result.notes.size)
                                assertEquals(expected(size - size / 5, query).coerceAtMost(LIMIT), result.subtitles.size)
                                writer.appendLine("$size,${query.text},${query.category},$round,$method,$order,$duration,${result.notes.size},${result.subtitles.size}")
                            }
                        }
                    }
                    writer.flush()
                    requireForeground()
                    validate(database, size) // 正式测量后再次调用不吞异常的 DAO，确认索引及返回值仍正确。
                    dataset.put("validatedAfter", true)
                        .put("databaseBytesAfterClose", JSONObject.NULL)
                } finally {
                    database.close()
                    dataset.put("databaseBytesAfterClose", context.getDatabasePath(name).length())
                    context.deleteDatabase(name) // 仅删除本测试包内的专用库。
                }
            }
        }
        metadata.put("status", "completed").put("finishedUtc", Instant.now().toString())
            .put("environmentAfter", environmentSnapshot())
        File(directory, "metadata.json").writeText(metadata.toString(2))
        Log.i(TAG, "Completed. Reports: ${directory.absolutePath}")
    }

    private fun rotatedMethods(offset: Int) = Method.entries.indices.map { Method.entries[(it + offset) % Method.entries.size] }

    private suspend fun search(
        db: SearchBenchmarkDatabase, production: SearchRepository, method: Method, input: String, limit: Int,
    ): SearchRepository.SearchResult {
        if (method == Method.FTS_BM25) return production.search(input, limit)
        val query = if (method == Method.FTS_ID) requireNotNull(CjkTokenizer.buildMatchQuery(input))
            else "%${input.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")}%"
        val dao = db.benchmarkDao()
        return coroutineScope {
            val notes = async { if (method == Method.LIKE_ID) dao.likeNotes(query, limit) else dao.ftsNotesById(query, limit) }
            val cues = async { if (method == Method.LIKE_ID) dao.likeCues(query, limit) else dao.ftsCuesById(query, limit) }
            SearchRepository.SearchResult(notes.await(), cues.await())
        }
    }

    private suspend fun validate(db: SearchBenchmarkDatabase, size: Int) {
        val dao = db.benchmarkDao()
        val notes = size / 5
        val cues = size - notes
        assertEquals(notes, dao.noteCount())
        assertEquals(cues, dao.cueCount())
        assertEquals(notes, dao.noteIndexCount())
        assertEquals(cues, dao.cueIndexCount())
        for (query in queries) {
            val match = requireNotNull(CjkTokenizer.buildMatchQuery(query.text))
            val allNotes = dao.likeNotes("%${query.text}%", Int.MAX_VALUE)
            val allCues = dao.likeCues("%${query.text}%", Int.MAX_VALUE)
            assertEquals(expected(notes, query), allNotes.size)
            assertEquals(expected(cues, query), allCues.size)
            assertEquals("笔记全部命中行一致：${query.text}", allNotes, dao.ftsNotesById(match, Int.MAX_VALUE))
            assertEquals("字幕全部命中行一致：${query.text}", allCues, dao.ftsCuesById(match, Int.MAX_VALUE))
            assertEquals(allNotes.take(LIMIT), dao.ftsNotesById(match, LIMIT))
            assertEquals(allCues.take(LIMIT), dao.ftsCuesById(match, LIMIT))
            // 生产 DAO 必须直接执行成功，完整候选集合一致；bm25 的 top50 顺序允许不同。
            assertEquals(allNotes.toSet(), db.searchDao().searchNotes(match, Int.MAX_VALUE).toSet())
            assertEquals(allCues.toSet(), db.searchDao().searchSubtitles(match, Int.MAX_VALUE).toSet())
            val rankedNotes = db.searchDao().searchNotes(match, LIMIT)
            val rankedCues = db.searchDao().searchSubtitles(match, LIMIT)
            assertEquals(allNotes.size.coerceAtMost(LIMIT), rankedNotes.size)
            assertEquals(allCues.size.coerceAtMost(LIMIT), rankedCues.size)
            assertTrue(allNotes.containsAll(rankedNotes))
            assertTrue(allCues.containsAll(rankedCues))
            assertTrue((allNotes + allCues).all { it.videoId.startsWith("bench_video_") && it.positionMs >= 0 && it.videoTitle.isNotBlank() })
        }
    }

    private fun expected(count: Int, query: QueryCase) = if (query.denominator == 0) 0 else count / query.denominator

    private suspend fun seedDatabase(db: SearchBenchmarkDatabase, size: Int, seed: Int, corpus: List<String>): JSONObject {
        db.videoDao().upsertAll((0 until 100).map { id ->
            VideoEntity("bench_video_$id", "构造课程 $id", "benchmark", "测试语料", "https://invalid.example/$id",
                10_000_000L, 0, updatedAt = 0)
        })
        val digest = MessageDigest.getInstance("SHA-256")
        val noteCount = size / 5
        val dao = db.benchmarkDao()
        suspend fun seedTable(count: Int, isNote: Boolean) {
            val random = Random(seed + size + if (isNote) 1 else 2)
            val placements = queries.map { query ->
                (0 until count).shuffled(random).take(expected(count, query)).toHashSet()
            }
            fun text(index: Int): String {
                val body = (0..random.nextInt(1, 4)).joinToString(" ") { corpus[random.nextInt(corpus.size)] }
                val words = queries.indices.filter { index in placements[it] }.joinToString("；") { queries[it].text }
                return "$body；学习记录$index；$words"
            }
            for (start in 0 until count step 500) {
                val indices = start until minOf(start + 500, count)
                if (isNote) {
                    val rows = indices.map { i -> NoteEntity(id = i + 1L, videoId = "bench_video_${i % 100}",
                        positionMs = (i / 100) * 2000L, content = text(i), createdAt = 0) }
                    rows.forEach { digest.update("note|${it.id}|${it.videoId}|${it.positionMs}|${it.content}\n".toByteArray(Charsets.UTF_8)) }
                    dao.seedNotes(rows)
                } else {
                    val rows = indices.map { i -> SubtitleCueEntity(id = i + 1L, videoId = "bench_video_${i % 100}",
                        cueIndex = i / 100, startMs = (i / 100) * 2000L, endMs = (i / 100) * 2000L + 1500, text = text(i)) }
                    rows.forEach { digest.update("cue|${it.id}|${it.videoId}|${it.startMs}|${it.text}\n".toByteArray(Charsets.UTF_8)) }
                    dao.seedCues(rows)
                }
            }
        }
        seedTable(noteCount, true)
        seedTable(size - noteCount, false)
        return JSONObject().put("totalRows", size).put("noteRows", noteCount).put("subtitleRows", size - noteCount)
            .put("sha256", digest.digest().hex()).put("expectedHits", JSONArray(queries.map { query ->
                JSONObject().put("keyword", query.text).put("notes", expected(noteCount, query))
                    .put("subtitles", expected(size - noteCount, query))
            }))
    }

    private fun environmentSnapshot(): JSONObject {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val power = context.getSystemService(PowerManager::class.java)
        return JSONObject().put("batteryLevel", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1))
            .put("batteryTemperatureTenthsC", battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1))
            .put("plugged", battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1))
            .put("thermalStatus", if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else -1)
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }

    companion object {
        private const val TAG = "SearchBenchmark"
        private const val LIMIT = 50
    }
}
