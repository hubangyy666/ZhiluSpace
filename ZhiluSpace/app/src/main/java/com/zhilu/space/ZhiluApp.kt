package com.zhilu.space

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import com.zhilu.space.di.AppContainer

/**
 * 【阅读顺序 #1】应用入口。
 *
 * 创建全局依赖容器 [AppContainer]，并为 Compose 图片提供共享加载器。
 *
 * 为什么用"手写依赖容器"而不是 Hilt？
 * - 简历技术栈没有 Hilt，项目规模也不大，手写容器 = 依赖关系一眼可见，方便复盘；
 * - 面试被问到可以说：生产项目会换成 Hilt，好处是编译期校验依赖图、作用域管理（@Singleton/@ViewModelScoped）。
 *
 * 踩坑点：Worker 被系统在"进程被杀后"重新拉起时，会先走 Application.onCreate，
 * 所以 Worker 里通过 applicationContext 拿 container 是安全的。
 */
class ZhiluApp : Application(), ImageLoaderFactory {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    // 由 Coil 首次使用时创建应用级单例；列表项离开组合再进入时仍可复用已解码图片。
    // AsyncImage 从布局约束获取目标像素尺寸，后台采样解码；不在主线程读取整张原图。
    // 本项目只加载打包资源，不需要额外的图片磁盘副本；强引用 LRU 缓存限制为 16 MiB。
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizeBytes(16 * 1024 * 1024).build() }
        .diskCache(null)
        .crossfade(false)
        .build()
}
