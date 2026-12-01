package com.zhilu.space.ui.player

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** 状态下传、事件上报：View 负责绘制和手势，Compose / ViewModel 负责数据与播放。 */
@Composable
fun NoteTimeline(
    positionMs: Long,
    durationMs: Long,
    markers: List<NoteTimelineView.Marker>,
    activeMarkerId: Long?,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { NoteTimelineView(it) },
        update = { view ->
            view.onSeekRequested = onSeek
            view.updateTimeline(positionMs, durationMs, markers, activeMarkerId)
        },
        onRelease = { it.release() },
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
    )
}
