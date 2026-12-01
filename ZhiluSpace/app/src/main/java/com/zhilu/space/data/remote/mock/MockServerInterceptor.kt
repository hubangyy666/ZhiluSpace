package com.zhilu.space.data.remote.mock

import com.google.gson.Gson
import com.zhilu.space.data.remote.dto.InitUploadReq
import com.zhilu.space.data.remote.dto.PostCommentReq
import com.zhilu.space.data.remote.dto.SetActiveReq
import com.zhilu.space.util.md5
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.net.SocketTimeoutException
import kotlin.random.Random

/**
 * 【Mock 后端 · 网络层】OkHttp 拦截器版"假服务器"。
 *
 * 为什么 Mock 放在 OkHttp 拦截器，而不是写一个 FakeRepository？
 *  - Retrofit 的序列化、异常类型（HttpException/IOException）、线程模型全部是真实的，
 *    客户端的错误处理、重试、回滚逻辑能被完整演练；
 *  - 换真实后端只需删掉拦截器，Repository/ViewModel 一行不改。
 *
 * 只拦截 host = [MOCK_HOST] 的请求；视频文件下载等其它请求直接放行（chain.proceed）。
 */
class MockServerInterceptor(private val backend: MockBackend) : Interceptor {

    private val gson = Gson()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != MOCK_HOST) return chain.proceed(request)

        val weak = MockNetworkConfig.weakNetwork.value
        // 1) 模拟网络延迟
        Thread.sleep(if (weak) Random.nextLong(600, 2000) else Random.nextLong(80, 250))

        val failRoll = Random.nextDouble()
        val fail = weak && failRoll < MockNetworkConfig.FAILURE_RATE_WEAK
        // 2) 失败类型 A：请求根本没到服务端
        if (fail && failRoll < MockNetworkConfig.FAILURE_RATE_WEAK / 2) {
            throw SocketTimeoutException("模拟弱网：请求超时（服务端未收到）")
        }

        val (code, body) = try {
            route(request)
        } catch (e: IllegalArgumentException) {
            400 to mapOf("error" to e.message)
        } catch (e: IllegalStateException) {
            409 to mapOf("error" to e.message)
        }

        // 3) 失败类型 B：服务端已经处理成功，但响应在回来的路上丢了（最难处理的一种）
        if (fail) throw SocketTimeoutException("模拟弱网：响应丢失（服务端已处理）")

        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "ERROR")
            .body(gson.toJson(body).toResponseBody(jsonType))
            .build()
    }

    /** 简单的路由表：根据 method + path 分发到 MockBackend */
    private fun route(req: Request): Pair<Int, Any?> {
        val seg = req.url.pathSegments.dropWhile { it == "api" } // 去掉 /api 前缀
        val method = req.method
        fun <T> bodyAs(cls: Class<T>): T = gson.fromJson(readBody(req).toString(Charsets.UTF_8), cls)
        fun ok(any: Any?) = if (any == null) 404 to mapOf("error" to "not found") else 200 to any

        return when {
            method == "GET" && seg == listOf("videos") -> {
                val page = req.url.queryParameter("page")?.toInt() ?: 1
                val size = req.url.queryParameter("pageSize")?.toInt() ?: 10
                ok(backend.getVideos(page, size))
            }
            method == "GET" && seg.size == 2 && seg[0] == "videos" -> ok(backend.getVideo(seg[1]))
            method == "GET" && seg.size == 3 && seg[2] == "subtitles" -> ok(backend.getSubtitles(seg[1]))
            method == "POST" && seg.size == 3 && seg[2] == "like" ->
                ok(backend.setLike(seg[1], bodyAs(SetActiveReq::class.java).active))
            method == "POST" && seg.size == 3 && seg[2] == "favorite" ->
                ok(backend.setFavorite(seg[1], bodyAs(SetActiveReq::class.java).active))
            method == "GET" && seg.size == 3 && seg[2] == "comments" -> ok(backend.getComments(seg[1]))
            method == "POST" && seg.size == 3 && seg[2] == "comments" ->
                ok(backend.postComment(seg[1], bodyAs(PostCommentReq::class.java)))
            method == "POST" && seg == listOf("upload", "init") ->
                ok(backend.initUpload(bodyAs(InitUploadReq::class.java)))
            method == "PUT" && seg.size == 4 && seg[0] == "upload" && seg[2] == "chunks" -> {
                val bytes = readBody(req)
                ok(backend.receiveChunk(seg[1], seg[3].toInt(), req.header("Content-MD5"), md5(bytes)))
            }
            method == "POST" && seg.size == 3 && seg[0] == "upload" && seg[2] == "complete" ->
                ok(backend.completeUpload(seg[1]))
            else -> 404 to mapOf("error" to "no route: $method ${req.url.encodedPath}")
        }
    }

    private fun readBody(req: Request): ByteArray {
        val buffer = Buffer()
        req.body?.writeTo(buffer)
        return buffer.readByteArray()
    }

    companion object {
        const val MOCK_HOST = "mock.zhilu.space"
        const val BASE_URL = "https://$MOCK_HOST/api/"
    }
}
