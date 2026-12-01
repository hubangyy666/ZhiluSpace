package com.zhilu.space.network

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import com.zhilu.space.benchmark.NetworkBenchmarkDatabase
import com.zhilu.space.data.remote.ApiService
import com.zhilu.space.data.remote.dto.SubtitleDto
import com.zhilu.space.data.repository.SubtitleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class RepositoryNetworkTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val srt = "1\n00:00:01,000 --> 00:00:03,000\n学习算法 algorithm\n"

    private inner class Fixture : AutoCloseable {
        val name = "network_correctness_${SystemClock.elapsedRealtimeNanos()}.db"
        val db = NetworkBenchmarkDatabase.create(context, name)
        val server = MockWebServer().apply { start() }
        val cancelled = CountDownLatch(1)
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun callFailed(call: Call, ioe: IOException) {
                if (call.isCanceled()) cancelled.countDown()
            }
        }).build()
        val api: ApiService = Retrofit.Builder()
            .baseUrl(server.url("/api/").newBuilder().host("127.0.0.1").build())
            .client(client).addConverterFactory(GsonConverterFactory.create()).build().create(ApiService::class.java)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repo = SubtitleRepository(api, db.subtitleDao(), scope)
        fun response(delayMs: Long = 0) = MockResponse().setHeader("Content-Type", "application/json")
            .setBody(Gson().toJson(SubtitleDto("course", "srt", srt))).setHeadersDelay(delayMs, TimeUnit.MILLISECONDS)
        suspend fun validateOneCue() {
            val rows = db.subtitleDao().observeByVideo("course").first()
            assertEquals(1, rows.size)
            assertEquals("学习算法 algorithm", rows.single().text)
            assertEquals(1_000L, rows.single().startMs)
            assertEquals(1, db.validationDao().indexCount("course"))
        }
        override fun close() {
            scope.cancel()
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            server.shutdown()
            client.dispatcher.executorService.shutdown()
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun concurrentSuccess_isPersistedOnce_andCachedReadDoesNotRequestAgain(): Unit = runBlocking(Dispatchers.Default) {
        Fixture().use { f ->
            f.server.enqueue(f.response(200))
            val results = coroutineScope { List(8) { async { f.repo.ensureSubtitles("course") } }.awaitAll() }
            assertTrue(results.all { it })
            assertEquals(1, f.server.requestCount)
            f.validateOneCue()
            assertTrue(f.repo.ensureSubtitles("course"))
            assertEquals(1, f.server.requestCount)
        }
    }

    @Test fun failure_isSharedWithoutCaching_andNextCallCanRetry(): Unit = runBlocking(Dispatchers.Default) {
        Fixture().use { f ->
            f.server.enqueue(MockResponse().setResponseCode(503).setHeadersDelay(200, TimeUnit.MILLISECONDS))
            val results = coroutineScope { List(8) { async { f.repo.ensureSubtitles("course") } }.awaitAll() }
            assertTrue(results.none { it })
            assertEquals(1, f.server.requestCount)
            assertEquals(0, f.db.subtitleDao().count("course"))
            assertEquals(0, f.db.validationDao().totalIndexCount())
            f.server.enqueue(f.response())
            assertTrue(f.repo.ensureSubtitles("course"))
            assertEquals(2, f.server.requestCount)
            f.validateOneCue()
        }
    }

    @Test fun cancellingLastCaller_cancelsRealHttp_andNextRequestCanSucceed(): Unit = runBlocking(Dispatchers.Default) {
        Fixture().use { f ->
            f.server.enqueue(f.response(5_000))
            val pending = async { f.repo.ensureSubtitles("course") }
            assertNotNull(f.server.takeRequest(5, TimeUnit.SECONDS))
            pending.cancelAndJoin()
            assertTrue("Underlying OkHttp Call must be cancelled", f.cancelled.await(3, TimeUnit.SECONDS))
            assertEquals(0, f.db.subtitleDao().count("course"))
            f.server.enqueue(f.response())
            assertTrue(f.repo.ensureSubtitles("course"))
            assertEquals(2, f.server.requestCount)
            f.validateOneCue()
        }
    }
}
