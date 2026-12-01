package com.zhilu.space.ui.home

import android.os.Trace
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import com.zhilu.space.BuildConfig

/** 同时包住原版和优化版卡片，测量组合之后真正执行的 measure / placement。 */
internal fun Modifier.traceHomeCardLayout(): Modifier {
    if (BuildConfig.BUILD_TYPE != "benchmark") return this
    return layout { measurable, constraints ->
        val placeable = try {
            Trace.beginSection("HomeCard.measure")
            measurable.measure(constraints)
        } finally {
            Trace.endSection()
        }
        layout(placeable.width, placeable.height) {
            try {
                Trace.beginSection("HomeCard.place")
                placeable.placeRelative(0, 0)
            } finally {
                Trace.endSection()
            }
        }
    }
}
