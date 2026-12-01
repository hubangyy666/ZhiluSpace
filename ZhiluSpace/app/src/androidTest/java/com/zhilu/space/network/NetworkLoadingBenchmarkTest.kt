package com.zhilu.space.network

import android.content.pm.ApplicationInfo
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.zhilu.space.benchmark.NetworkBenchmarkDatabase
import com.zhilu.space.benchmark.SearchBenchmarkActivity
import com.zhilu.space.data.local.entity.SubtitleCueEntity
import com.zhilu.space.data.remote.ApiService
import com.zhilu.space.data.remote.dto.SubtitleDto
import com.zhilu.space.data.remote.dto.VideoDto
import com.zhilu.space.data.repository.SubtitleRepository
import com.zhilu.space.data.repository.VideoRepository
import com.zhilu.space.util.SrtParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 同一测试协议分别构建原版/优化版 APK，调用当次 APK 的正式 Repository。
 * 真实 Retrofit + OkHttp + loopback HTTP + 磁盘 Room / FTS；不降低原 Mock 延迟制造收益。
 * 反射只用于在计时外适配新增的作用域构造参数，网络和落库均走正式方法。
 */
@RunWith(AndroidJUnit4::class)
class NetworkLoadingBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val arguments get() = InstrumentationRegistry.getArguments()
    private val gson = Gson()
    private val cases = listOf("cold_subtitles_3", "cached_subtitles_during_miss", "same_video_refresh_8", "same_subtitle_failure_8")

    private data class Corpus(val id: String, val raw: String, val cues: List<SubtitleCueEntity>)
    private data class Outcome(val elapsedNs: Long, val requestCount: Int, val returned: Int)
    private data class HttpSample(val path: String, val elapsedNs: Long, val headersNs: Long, val failed: Boolean)

    private class HttpRecorder : EventListener.Factory {
        val samples = ConcurrentLinkedQueue<HttpSample>()
        override fun create(call: Call): EventListener = object : EventListener() {
            private var start = 0L
            private var headers = 0L
            override fun callStart(call: Call) { start = SystemClock.elapsedRealtimeNanos() }
            override fun responseHeadersEnd(call: Call, response: Response) {
                headers = SystemClock.elapsedRealtimeNanos() - start
            }
            override fun callEnd(call: Call) = finish(call, false)
            override fun callFailed(call: Call, ioe: IOException) = finish(call, true)
            private fun finish(call: Call, failed: Boolean) {
                samples += HttpSample(call.request().url.encodedPath,
                    SystemClock.elapsedRealtimeNanos() - start, headers, failed)
            }
        }
    }

    @Test fun measureProductionRepositories(): Unit = runBlocking(Dispatchers.Default) {
        val variant = arguments.getString("variant") ?: error("variant required")
        val rounds = (arguments.getString("rounds") ?: "3").toInt()
        val iterations = (arguments.getString("iterations") ?: "20").toInt()
        val warmups = (arguments.getString("warmups") ?: "2").toInt()
        val delays = (arguments.getString("delays") ?: "0,300").split(',').map(String::toLong)
        val runId = arguments.getString("runId") ?: error("runId required")
        require(variant in listOf("baseline", "optimized") && rounds in 1..10 && iterations in 1..200)
        require(warmups in 0..20 && delays.distinct() == delays && delays.all { it in 0L..2_000L })
        require(runId.matches(Regex("[A-Za-z0-9_-]+")))
        assertEquals("com.zhilu.space.benchmark", context.packageName)
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        val subtitleCtor = SubtitleRepository::class.java.constructors.single { !it.isSynthetic }
        val videoCtor = VideoRepository::class.java.constructors.single { !it.isSynthetic }
        assertEquals(if (variant == "baseline") 2 else 3, subtitleCtor.parameterCount)
        assertEquals(if (variant == "baseline") 3 else 4, videoCtor.parameterCount)
        val directory = File(context.getExternalFilesDir(null), "network-benchmark/$runId")
        check(directory.mkdirs()) { "Output already exists: $directory" }
        val corpus = loadCorpus()
        val metadata = JSONObject().put("protocolVersion", 1).put("status", "running")
            .put("runId", runId).put("variant", variant).put("rounds", rounds)
            .put("iterations", iterations).put("warmups", warmups).put("delaysMs", JSONArray(delays))
            .put("scenarios", JSONArray(cases)).put("startedUtc", Instant.now().toString())
            .put("mode", "real_loopback_http_fixed_headers_delay_real_disk_room")
            .put("excluded", "No internet RTT, DNS/TLS, real user traffic, first video frame, frame rate or power claim")
            .put("device", JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
                .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT)
                .put("fingerprint", Build.FINGERPRINT).put("environment", arguments.getString("environment") ?: "unknown"))
            .put("corpus", JSONArray(corpus.map { JSONObject().put("id", it.id)
                .put("cues", it.cues.size).put("sha256", sha256(it.raw)) }))
            .put("okhttpMaxRequestsPerHost", 5).put("correctnessChecks", 0)
            .put("environmentBefore", environmentSnapshot())
        val metadataFile = File(directory, "metadata.json")
        metadataFile.writeText(metadata.toString(2))
        val databaseName = "network_$runId.db"
        val db = NetworkBenchmarkDatabase.create(context, databaseName)
        val recorder = HttpRecorder()
        val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS).eventListenerFactory(recorder).build()
        val server = MockWebServer()
        val latency = AtomicReference(0L)
        val failSubtitles = AtomicBoolean(false)
        val firstAccepted = AtomicReference<CountDownLatch?>(null)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val parts = request.path!!.substringBefore('?').trim('/').split('/')
                val id = parts.getOrNull(2)
                val item = corpus.firstOrNull { it.id == id }
                    ?: return MockResponse().setResponseCode(404)
                val response = MockResponse().setHeader("Content-Type", "application/json; charset=utf-8")
                    .setHeadersDelay(latency.get(), TimeUnit.MILLISECONDS)
                if (parts.last() == "subtitles") {
                    if (id == corpus.first().id) firstAccepted.get()?.countDown()
                    if (failSubtitles.get()) return response.setResponseCode(503).setBody("{\"error\":\"controlled failure\"}")
                    return response.setBody(gson.toJson(SubtitleDto(id!!, "srt", item.raw)))
                }
                return response.setBody(gson.toJson(VideoDto(item.id, "网络测试课程", "MIT", "benchmark",
                    "http://127.0.0.1/test.mp4", 3_000_000, 20, 5, 3, false, false)))
            }
        }
        server.start()
        val api = Retrofit.Builder().baseUrl(server.url("/api/").newBuilder().host("127.0.0.1").build())
            .client(client).addConverterFactory(GsonConverterFactory.create()).build().create(ApiService::class.java)
        var rowCount = 0
        var checks = 0
        try {
            ActivityScenario.launch(SearchBenchmarkActivity::class.java).use {
                // 数据库首次打开、协议序列化、连接建立均在正式采样前预热。
                db.validationDao().clearCues()
                File(directory, "samples.csv").bufferedWriter().use { samples ->
                    File(directory, "http.csv").bufferedWriter().use { http ->
                        samples.appendLine("round,delay_ms,scenario,iteration,elapsed_ns,requests,client_calls,returned,correct")
                        http.appendLine("round,delay_ms,scenario,iteration,path,elapsed_ns,headers_ns,failed")
                        for (round in 1..rounds) for (delay in delays) {
                            latency.set(delay)
                            // 轮换场景顺序，避免固定执行顺序把热状态全部偏给某个场景。
                            val orderedCases = cases.drop((round - 1) % cases.size) + cases.take((round - 1) % cases.size)
                            for (case in orderedCases) {
                                for (iteration in -warmups until iterations) {
                                    db.validationDao().clearCues()
                                    recorder.samples.clear()
                                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                                    val subtitles = (if (subtitleCtor.parameterCount == 2) subtitleCtor.newInstance(api, db.subtitleDao())
                                        else subtitleCtor.newInstance(api, db.subtitleDao(), scope)) as SubtitleRepository
                                    val videos = (if (videoCtor.parameterCount == 3) videoCtor.newInstance(api, db.videoDao(), db.interactionDao())
                                        else videoCtor.newInstance(api, db.videoDao(), db.interactionDao(), scope)) as VideoRepository
                                    try {
                                        val result = execute(case, subtitles, videos, db, corpus, server, failSubtitles, firstAccepted)
                                        val httpRows = recorder.samples.toList()
                                        assertEquals(result.requestCount, httpRows.size)
                                        assertTrue(httpRows.all { !it.failed && it.elapsedNs > 0 && it.headersNs > 0 })
                                        if (case in listOf("same_video_refresh_8", "same_subtitle_failure_8")) {
                                            if (variant == "baseline") assertEquals(8, result.requestCount)
                                            else if (delay > 0) assertEquals(1, result.requestCount)
                                        }
                                        checks++
                                        if (iteration >= 0) {
                                            samples.appendLine("$round,$delay,$case,$iteration,${result.elapsedNs},${result.requestCount},${httpRows.size},${result.returned},true")
                                            httpRows.forEach { h -> http.appendLine("$round,$delay,$case,$iteration,${h.path},${h.elapsedNs},${h.headersNs},${h.failed}") }
                                            rowCount++
                                        }
                                    } finally { scope.cancel() }
                                }
                                samples.flush()
                                http.flush()
                                Log.i("ZhiluNetworkBench", "$variant round=$round delay=$delay scenario=$case completed rows=$rowCount")
                            }
                        }
                    }
                }
            }
            assertEquals(rounds * delays.size * cases.size * iterations, rowCount)
            metadata.put("status", "complete").put("finishedUtc", Instant.now().toString())
                .put("rows", rowCount).put("correctnessChecks", checks)
                .put("environmentAfter", environmentSnapshot())
            metadataFile.writeText(metadata.toString(2))
        } finally {
            firstAccepted.set(null)
            server.shutdown()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            db.close()
            context.deleteDatabase(databaseName)
        }
    }

    private suspend fun execute(
        case: String, subtitles: SubtitleRepository, videos: VideoRepository, db: NetworkBenchmarkDatabase,
        corpus: List<Corpus>, server: MockWebServer, fail: AtomicBoolean,
        accepted: AtomicReference<CountDownLatch?>,
    ): Outcome {
        val before = server.requestCount
        fail.set(case == "same_subtitle_failure_8")
        var returned = 0
        val elapsed: Long
        try {
            when (case) {
                "cold_subtitles_3" -> {
                    val start = SystemClock.elapsedRealtimeNanos()
                    val results = simultaneous(3) { subtitles.ensureSubtitles(corpus[it].id) }
                    elapsed = SystemClock.elapsedRealtimeNanos() - start
                    assertTrue(results.all { it })
                    returned = results.count { it }
                    corpus.forEach { validateCues(db, it) }
                    assertEquals(3, server.requestCount - before)
                }
                "cached_subtitles_during_miss" -> {
                    val hot = corpus[1]
                    db.subtitleDao().replaceAll(hot.id, hot.cues)
                    val latch = CountDownLatch(1)
                    accepted.set(latch)
                    elapsed = coroutineScope {
                        val loading = async { subtitles.ensureSubtitles(corpus[0].id) }
                        check(withContext(Dispatchers.IO) { latch.await(5, TimeUnit.SECONDS) }) { "Cold request never reached server" }
                        val start = SystemClock.elapsedRealtimeNanos()
                        assertTrue(subtitles.ensureSubtitles(hot.id))
                        val duration = SystemClock.elapsedRealtimeNanos() - start
                        assertTrue(loading.await())
                        duration
                    }
                    returned = 1
                    validateCues(db, hot)
                    validateCues(db, corpus[0])
                    assertEquals(1, server.requestCount - before)
                }
                "same_video_refresh_8" -> {
                    val start = SystemClock.elapsedRealtimeNanos()
                    simultaneous(8) { videos.refreshVideo(corpus[0].id) }
                    elapsed = SystemClock.elapsedRealtimeNanos() - start
                    assertEquals("网络测试课程", db.videoDao().get(corpus[0].id)!!.title)
                    assertEquals(20, db.interactionDao().get(corpus[0].id)!!.likeCount)
                    returned = 8
                }
                "same_subtitle_failure_8" -> {
                    val start = SystemClock.elapsedRealtimeNanos()
                    val results = simultaneous(8) { subtitles.ensureSubtitles(corpus[0].id) }
                    elapsed = SystemClock.elapsedRealtimeNanos() - start
                    assertTrue(results.none { it })
                    assertEquals(0, db.subtitleDao().count(corpus[0].id))
                    assertEquals(0, db.validationDao().totalIndexCount())
                }
                else -> error(case)
            }
            return Outcome(elapsed, server.requestCount - before, returned)
        } finally { fail.set(false); accepted.set(null) }
    }

    private suspend fun <T> simultaneous(count: Int, action: suspend (Int) -> T): List<T> = coroutineScope {
        val ready = CompletableDeferred<Unit>()
        val tasks = (0 until count).map { index -> async { ready.await(); action(index) } }
        ready.complete(Unit)
        tasks.awaitAll()
    }

    private suspend fun validateCues(db: NetworkBenchmarkDatabase, expected: Corpus) {
        val rows = db.subtitleDao().observeByVideo(expected.id).first()
        assertEquals(expected.cues.size, rows.size)
        assertEquals(expected.cues.map { "${it.cueIndex}|${it.startMs}|${it.endMs}|${it.text}" },
            rows.map { "${it.cueIndex}|${it.startMs}|${it.endMs}|${it.text}" })
        assertEquals(expected.cues.size, db.validationDao().indexCount(expected.id))
    }

    private fun loadCorpus(): List<Corpus> {
        val catalog = context.assets.open("courses/mit_6_006_s20/catalog.json").bufferedReader().use { it.readText() }
        return JsonParser.parseString(catalog).asJsonArray.take(3).map { item ->
            val id = item.asJsonObject["id"].asString
            val asset = item.asJsonObject["subtitleAsset"].asString
            val raw = context.assets.open(asset).bufferedReader().use { it.readText() }
            val cues = SrtParser.parse(raw).map { SubtitleCueEntity(videoId = id, cueIndex = it.index,
                startMs = it.startMs, endMs = it.endMs, text = it.text) }
            check(cues.isNotEmpty())
            Corpus(id, raw, cues)
        }
    }

    private fun sha256(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun environmentSnapshot(): JSONObject {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val power = context.getSystemService(PowerManager::class.java)
        return JSONObject().put("batteryLevel", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1)
            .put("batteryTemperatureTenthsC", battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1)
            .put("thermalStatus", if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else -1)
    }
}
