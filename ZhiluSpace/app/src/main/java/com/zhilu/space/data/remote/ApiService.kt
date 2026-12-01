package com.zhilu.space.data.remote

import com.zhilu.space.data.remote.dto.ActiveResultDto
import com.zhilu.space.data.remote.dto.ChunkResp
import com.zhilu.space.data.remote.dto.CommentDto
import com.zhilu.space.data.remote.dto.CompleteUploadResp
import com.zhilu.space.data.remote.dto.InitUploadReq
import com.zhilu.space.data.remote.dto.InitUploadResp
import com.zhilu.space.data.remote.dto.PageDto
import com.zhilu.space.data.remote.dto.PostCommentReq
import com.zhilu.space.data.remote.dto.SetActiveReq
import com.zhilu.space.data.remote.dto.SubtitleDto
import com.zhilu.space.data.remote.dto.VideoDto
import okhttp3.RequestBody
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * 【网络层 · 接口定义】Retrofit 接口。
 * 所有请求都会被 MockServerInterceptor 拦截并返回模拟数据，没有真实后端。
 * 换成真实后端时，只需要去掉拦截器、改 baseUrl，业务代码一行不用动 —— 这就是 Mock 放在拦截器层的好处。
 */
interface ApiService {

    @GET("videos")
    suspend fun getVideos(@Query("page") page: Int, @Query("pageSize") pageSize: Int): PageDto<VideoDto>

    @GET("videos/{id}")
    suspend fun getVideo(@Path("id") id: String): VideoDto

    @GET("videos/{id}/subtitles")
    suspend fun getSubtitles(@Path("id") id: String): SubtitleDto

    @POST("videos/{id}/like")
    suspend fun setLike(@Path("id") id: String, @Body req: SetActiveReq): ActiveResultDto

    @POST("videos/{id}/favorite")
    suspend fun setFavorite(@Path("id") id: String, @Body req: SetActiveReq): ActiveResultDto

    @GET("videos/{id}/comments")
    suspend fun getComments(@Path("id") id: String): List<CommentDto>

    @POST("videos/{id}/comments")
    suspend fun postComment(@Path("id") id: String, @Body req: PostCommentReq): CommentDto

    // ---------------- 分片上传三步走：init → chunk × N → complete ----------------

    /** 初始化/查询上传会话。同一个 fileMd5 重复 init 返回同一个 uploadId 和已收分片 → 断点续传 */
    @POST("upload/init")
    suspend fun initUpload(@Body req: InitUploadReq): InitUploadResp

    /** 上传单个分片：PUT 天然幂等，同一分片重传会覆盖，不会重复 */
    @PUT("upload/{uploadId}/chunks/{index}")
    suspend fun uploadChunk(
        @Path("uploadId") uploadId: String,
        @Path("index") index: Int,
        @Header("Content-MD5") chunkMd5: String,
        @Body body: RequestBody,
    ): ChunkResp

    @POST("upload/{uploadId}/complete")
    suspend fun completeUpload(@Path("uploadId") uploadId: String): CompleteUploadResp
}
