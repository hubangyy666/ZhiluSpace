package com.zhilu.space.di

import android.content.Context
import androidx.work.WorkManager
import com.zhilu.space.data.local.AppDatabase
import com.zhilu.space.data.remote.ApiService
import com.zhilu.space.data.remote.NetworkModule
import com.zhilu.space.data.remote.mock.MockBackend
import com.zhilu.space.data.repository.DownloadRepository
import com.zhilu.space.data.repository.InteractionRepository
import com.zhilu.space.data.repository.NoteRepository
import com.zhilu.space.data.repository.SearchRepository
import com.zhilu.space.data.repository.StudyRepository
import com.zhilu.space.data.repository.SubtitleRepository
import com.zhilu.space.data.repository.UploadRepository
import com.zhilu.space.data.repository.VideoRepository
import com.zhilu.space.player.MediaCacheManager
import com.zhilu.space.study.AppForegroundMonitor
import com.zhilu.space.study.ScreenStateMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

/**
 * 【阅读顺序 #2】依赖容器 —— 整个项目的"依赖关系图"，读懂它就知道每个类从哪来。
 *
 *   ApiService ─┐
 *   Room DAO   ─┼─▶ Repository ─▶ ViewModel ─▶ Compose UI
 *   WorkManager ┘        ▲
 *   MediaCacheManager ───┘（双层缓存）
 *
 * 全部用 by lazy：第一次用到才创建，加快冷启动（Application.onCreate 里不做重活）。
 * 例外：ScreenStateMonitor / AppForegroundMonitor 需要尽早注册监听，并且必须在主线程创建，所以立即初始化。
 *
 * appScope：应用级协程作用域（SupervisorJob：一个子任务失败不影响其它任务）。
 * 用于"必须跑完、不能随页面销毁而取消"的工作：点赞/评论同步、学习时长最后一次落库。
 */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val database: AppDatabase by lazy { AppDatabase.create(appContext) }

    private val mockBackend by lazy { MockBackend(appContext) }
    private val apiClient: OkHttpClient by lazy { NetworkModule.createApiClient(mockBackend) }
    val mediaClient: OkHttpClient by lazy { NetworkModule.createMediaClient() }
    val api: ApiService by lazy { NetworkModule.createApi(apiClient) }

    val mediaCacheManager by lazy { MediaCacheManager(appContext, mediaClient) }
    private val workManager by lazy { WorkManager.getInstance(appContext) }

    val screenStateMonitor = ScreenStateMonitor(appContext)
    val appForegroundMonitor = AppForegroundMonitor()

    val videoRepository by lazy { VideoRepository(api, database.videoDao(), database.interactionDao(), appScope) }
    val noteRepository by lazy { NoteRepository(database.noteDao()) }
    val subtitleRepository by lazy { SubtitleRepository(api, database.subtitleDao(), appScope) }
    val searchRepository by lazy { SearchRepository(database.searchDao()) }
    val interactionRepository by lazy {
        InteractionRepository(api, database.interactionDao(), database.commentDao(), appScope)
    }
    val downloadRepository by lazy { DownloadRepository(database.downloadDao(), workManager, mediaCacheManager) }
    val uploadRepository by lazy { UploadRepository(appContext, database.uploadDao(), workManager) }
    val studyRepository by lazy { StudyRepository(database.studyDao()) }
}
