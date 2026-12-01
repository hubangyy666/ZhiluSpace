package com.zhilu.space

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import com.zhilu.space.ui.AppNavHost
import com.zhilu.space.ui.theme.ZhiluTheme
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.toArgb
import com.zhilu.space.ui.theme.Canvas

/**
 * 单 Activity + Compose Navigation 架构，所有页面都是 Composable。
 * 这里唯一的额外工作：Android 13+ 申请通知权限（下载/上传的前台进度通知需要）。
 * 拒绝了也不影响功能，只是看不到通知。
 */
class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* 结果不影响主流程 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Canvas.toArgb()
        window.navigationBarColor = Canvas.toArgb()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            ZhiluTheme {
                AppNavHost()
            }
        }
    }
}
