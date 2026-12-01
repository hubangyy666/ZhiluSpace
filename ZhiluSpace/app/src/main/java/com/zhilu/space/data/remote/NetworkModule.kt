package com.zhilu.space.data.remote

import com.zhilu.space.data.remote.mock.MockBackend
import com.zhilu.space.data.remote.mock.MockServerInterceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

/**
 * 【网络层 · 构建】两个 OkHttpClient，职责分离：
 *
 *  apiClient   业务接口：挂 Mock 拦截器，超时短（接口请求应该快速失败，交给上层回滚/重试）；
 *  mediaClient 视频流/下载：不挂 Mock，读超时更长（大文件下载 + 弱网），
 *              供 ExoPlayer 的 OkHttpDataSource 和 DownloadWorker 共用连接池。
 *
 * 面试点：为什么 mediaClient 不打 BODY 日志？—— 日志拦截器会把整个响应体读进内存，
 * 几百 MB 的视频直接 OOM。这里只打 HEADERS。
 */
object NetworkModule {

    fun createApiClient(backend: MockBackend): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .addInterceptor(MockServerInterceptor(backend))
        .addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC })
        .build()

    fun createMediaClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.HEADERS })
        .build()

    fun createApi(client: OkHttpClient): ApiService = Retrofit.Builder()
        .baseUrl(MockServerInterceptor.BASE_URL)
        .client(client)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(ApiService::class.java)
}
