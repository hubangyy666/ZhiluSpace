package com.zhilu.space.benchmark

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/** 仅测试构建使用：保持前台和亮屏，避免厂商冻结后台的 instrumentation 进程。 */
class SearchBenchmarkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(TextView(this).apply {
            val subject = if (intent.getStringExtra("benchmarkKind") == "study") "学习计时与写入" else "检索性能"
            text = "正在测试$subject\n\n请保持此页面显示，暂勿操作手机。\n完成后会自动退出。"
            textSize = 19f
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        })
    }
}
