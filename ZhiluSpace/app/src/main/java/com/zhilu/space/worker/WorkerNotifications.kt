package com.zhilu.space.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo

/**
 * 【Worker 公共】前台通知。
 *
 * 为什么下载/上传要 setForeground？
 *  - 普通 Worker 最长执行 10 分钟，且容易被系统在 Doze/省电策略下中断；
 *  - 提升为前台服务后（带常驻通知），长时间大文件传输更稳定，用户也能看到进度。
 *
 * 踩坑点：
 *  - Android 14+ 必须给 ForegroundInfo 传 foregroundServiceType，并在 Manifest 给
 *    SystemForegroundService 声明 dataSync 类型，否则崩溃；
 *  - Android 12+ 从后台启动前台服务可能抛 ForegroundServiceStartNotAllowedException，
 *    所以调用 setForeground 要 try-catch，失败就以普通 Worker 继续跑（不影响断点续传正确性）。
 */
object WorkerNotifications {
    private const val CHANNEL_ID = "transfer"

    fun foregroundInfo(context: Context, notificationId: Int, title: String, progress: Int): ForegroundInfo {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "下载与上传", NotificationManager.IMPORTANCE_LOW))
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setProgress(100, progress.coerceIn(0, 100), progress < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }
}
