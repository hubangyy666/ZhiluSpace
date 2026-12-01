package com.zhilu.space.study

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 【学习时长 · 环境信号】屏幕亮灭 + App 前后台，两个应用级单例（AppContainer 中创建）。
 */

/**
 * 屏幕状态监听。
 * - 初始值用 PowerManager.isInteractive（注册广播前屏幕状态也要正确）；
 * - SCREEN_ON/OFF 是"受保护广播"，只能动态注册（Manifest 静态注册收不到）；
 * - 用 applicationContext 注册、随进程存活，不需要反注册，也不会泄漏 Activity。
 */
class ScreenStateMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val _isScreenOn = MutableStateFlow(
        (appContext.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    )
    val isScreenOn: StateFlow<Boolean> = _isScreenOn

    init {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_ON -> _isScreenOn.value = true
                    Intent.ACTION_SCREEN_OFF -> _isScreenOn.value = false
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        // Android 14 起动态注册必须声明 exported 标志；系统广播用 NOT_EXPORTED 即可收到
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }
}

/**
 * App 前后台监听：ProcessLifecycleOwner 代表"整个进程"的生命周期，
 * 任意一个 Activity 可见 = 前台；所有 Activity 都不可见 = 后台。
 * 注意：ON_STOP 会延迟 700ms 派发（为了屏蔽旋转屏幕时 Activity 重建造成的抖动）。
 * 必须在主线程 addObserver（AppContainer 在 Application.onCreate 主线程创建本类）。
 */
class AppForegroundMonitor {
    private val _isForeground = MutableStateFlow(false)
    val isForeground: StateFlow<Boolean> = _isForeground

    init {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                _isForeground.value = true
            }

            override fun onStop(owner: LifecycleOwner) {
                _isForeground.value = false
            }
        })
    }
}
