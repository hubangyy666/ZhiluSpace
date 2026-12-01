package com.zhilu.space.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.filled.Info
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import com.zhilu.space.ui.components.TinyTag
import com.zhilu.space.ui.theme.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.media3.ui.PlayerView
import com.zhilu.space.data.local.entity.CommentStatus
import com.zhilu.space.data.local.entity.DownloadEntity
import com.zhilu.space.data.local.entity.DownloadStatus
import com.zhilu.space.ui.appViewModel
import com.zhilu.space.util.formatDuration
import com.zhilu.space.util.formatMs

/**
 * 【UI · 播放页】视频 + 字幕叠加层 + 互动栏 + 字幕/笔记/评论三个 Tab。
 *
 * UI 只做两件事：把 ViewModel 的 StateFlow 渲染出来、把用户操作转发给 ViewModel。
 * 字幕高亮/自动滚动完全由 activeCueIndex / activeNoteIndex 驱动（它们已经 distinctUntilChanged）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(onBack: () -> Unit) {
    val vm = appViewModel { c -> PlayerViewModel(c, createSavedStateHandle()) }
    val uriHandler = LocalUriHandler.current

    val video by vm.video.collectAsStateWithLifecycle()
    val interaction by vm.interaction.collectAsStateWithLifecycle()
    val cues by vm.cues.collectAsStateWithLifecycle()
    val notes by vm.notes.collectAsStateWithLifecycle()
    val comments by vm.comments.collectAsStateWithLifecycle()
    val download by vm.download.collectAsStateWithLifecycle()
    val activeCue by vm.activeCueIndex.collectAsStateWithLifecycle()
    val activeNote by vm.activeNoteIndex.collectAsStateWithLifecycle()
    val study by vm.studyStatus.collectAsStateWithLifecycle()
    val playingLocal by vm.playingLocal.collectAsStateWithLifecycle()
    val playerError by vm.playerError.collectAsStateWithLifecycle()

    val snackbar = remember { SnackbarHostState() }
    var commentDraft by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showCredit by remember { mutableStateOf(false) }
    // 记笔记弹窗：保存的是"点击按钮那一刻"抓取的时间戳
    var noteAt by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is PlayerViewModel.UiEvent.Message -> snackbar.showSnackbar(e.text)
                is PlayerViewModel.UiEvent.RefillComment -> commentDraft = e.text
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("正在学习", style = MaterialTheme.typography.titleMedium) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // ---------------- 视频区域 + 自绘字幕叠加层 ----------------
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
                AndroidView(
                    factory = { ctx -> PlayerView(ctx).apply { player = vm.playerManager.player } },
                    onRelease = { it.player = null }, // 离开页面解绑，避免 PlayerView 持有已释放的播放器
                    modifier = Modifier.fillMaxSize(),
                )
                // 字幕不用 ExoPlayer 自带的字幕轨道渲染，而是用匹配结果自己画：
                // 这样"画面字幕"和"下方字幕列表高亮"来自同一个 activeCueIndex，保证完全一致。
                cues.getOrNull(activeCue)?.let { cue ->
                    Text(
                        cue.text,
                        color = Color.White,
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)
                            .background(Color(0x99000000), RoundedCornerShape(4.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                playerError?.let {
                    Text(it, color = Color.White, modifier = Modifier.align(Alignment.Center).padding(16.dp))
                }
            }

            PlayerNoteTimeline(vm)

            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(video?.title?.substringAfter("讲：") ?: "加载课程…", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(video?.author ?: "", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    if (video?.author == "MIT OpenCourseWare") {
                        IconButton(onClick = { showCredit = true }) { Icon(Icons.Filled.Info, "课程来源与授权", tint = Muted, modifier = Modifier.size(20.dp)) }
                    }
                }
                Spacer(Modifier.height(9.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TinyTag(when (playingLocal) { true -> "离线播放"; false -> "在线播放"; null -> "准备中" })
                    Spacer(Modifier.width(10.dp))
                    Text("本次专注 ${formatDuration(study.sessionValidMs)}", style = MaterialTheme.typography.bodySmall, color = Forest, modifier = Modifier.weight(1f))
                    Text(if (study.counting) "● 计时中" else "已暂停计时", style = MaterialTheme.typography.labelSmall, color = if (study.counting) Forest else Muted)
                }
            }

            // ---------------- 互动栏 ----------------
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val liked = interaction?.liked == true
                val favorited = interaction?.favorited == true
                ActionButton(
                    icon = { Icon(if (liked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp, null, tint = if (liked) MaterialTheme.colorScheme.primary else Muted) },
                    label = "点赞 ${interaction?.likeCount ?: 0}",
                    onClick = vm::toggleLike,
                )
                ActionButton(
                    icon = { Icon(if (favorited) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder, null, tint = if (favorited) MaterialTheme.colorScheme.tertiary else Muted) },
                    label = "收藏 ${interaction?.favoriteCount ?: 0}",
                    onClick = vm::toggleFavorite,
                )
                ActionButton(
                    icon = { Icon(Icons.Filled.Download, null) },
                    label = downloadLabel(download),
                    onClick = vm::download,
                )
                ActionButton(
                    icon = { Icon(Icons.Filled.EditNote, null) },
                    label = "记笔记",
                    onClick = { noteAt = vm.captureNotePosition() },
                )
            }

            TabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background, divider = { HorizontalDivider(color = SoftOutline) }) {
                Tab(tab == 0, onClick = { tab = 0 }, text = { Text("字幕 ${cues.size}") })
                Tab(tab == 1, onClick = { tab = 1 }, text = { Text("笔记 ${notes.size}") })
                Tab(tab == 2, onClick = { tab = 2 }, text = { Text("评论 ${comments.size}") })
            }

            when (tab) {
                0 -> TimelineList(
                    items = cues.map { it.startMs to it.text },
                    activeIndex = activeCue,
                    emptyText = "暂无字幕（离线且未缓存过字幕）",
                    onClick = { vm.seekTo(cues[it].startMs) },
                )
                1 -> TimelineList(
                    items = notes.map { it.positionMs to it.content },
                    activeIndex = activeNote,
                    emptyText = "点击「记笔记」，会自动记录当前视频时间点",
                    onClick = { vm.seekTo(notes[it].positionMs) },
                    onDelete = { vm.deleteNote(notes[it].id) },
                )
                else -> Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = commentDraft, onValueChange = { commentDraft = it },
                            modifier = Modifier.weight(1f), placeholder = { Text("说点什么…") }, maxLines = 3,
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { vm.sendComment(commentDraft); commentDraft = "" }) { Text("发送") }
                    }
                    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        itemsIndexed(comments, key = { _, item -> item.localId }) { _, cmt ->
                            Column {
                                Text(
                                    cmt.author + if (cmt.status == CommentStatus.SENDING) "  · 发送中…" else "",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(cmt.content, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCredit) AlertDialog(
        onDismissRequest = { showCredit = false },
        title = { Text("课程来源") },
        text = { Text("MIT 6.006 · Introduction to Algorithms\nSpring 2020\n\nErik Demaine / Jason Ku / Justin Solomon\n\nMIT OpenCourseWare\nCC BY-NC-SA 4.0（署名、非商业性使用、相同方式共享）") },
        confirmButton = { TextButton(onClick = {
            uriHandler.openUri("https://ocw.mit.edu/courses/6-006-introduction-to-algorithms-spring-2020/")
        }) { Text("访问原课程") } },
        dismissButton = { TextButton(onClick = { showCredit = false }) { Text("关闭") } },
    )

    noteAt?.let { pos ->
        NoteDialog(
            positionMs = pos,
            onDismiss = { noteAt = null; vm.playerManager.play() },
            onSave = { text -> vm.saveNote(pos, text); noteAt = null },
        )
    }
}

/** 在独立组合范围订阅高频位置，避免整个播放页随每个 tick 重组。 */
@Composable
private fun PlayerNoteTimeline(vm: PlayerViewModel) {
    val position by vm.positionMs.collectAsStateWithLifecycle()
    val duration by vm.durationMs.collectAsStateWithLifecycle()
    val notes by vm.notes.collectAsStateWithLifecycle()
    val activeNote by vm.activeNoteIndex.collectAsStateWithLifecycle()
    val markers = remember(notes) { notes.map { NoteTimelineView.Marker(it.id, it.positionMs) } }
    NoteTimeline(position, duration, markers, notes.getOrNull(activeNote)?.id, vm::seekFromTimeline)
}

/**
 * 字幕/笔记通用的时间轴列表：高亮当前项，并在高亮变化时自动滚动。
 *
 * 细节：用户正在手动滑动列表时（isScrollInProgress）不自动滚动，否则会和用户"抢"列表。
 */
@Composable
private fun TimelineList(
    items: List<Pair<Long, String>>,
    activeIndex: Int,
    emptyText: String,
    onClick: (Int) -> Unit,
    onDelete: ((Int) -> Unit)? = null,
) {
    val listState: LazyListState = rememberLazyListState()
    LaunchedEffect(activeIndex) {
        if (activeIndex >= 0 && !listState.isScrollInProgress) {
            listState.animateScrollToItem((activeIndex - 2).coerceAtLeast(0))
        }
    }
    if (items.isEmpty()) {
        Text(emptyText, Modifier.fillMaxWidth().padding(24.dp), textAlign = TextAlign.Center, color = Muted)
        return
    }
    LazyColumn(state = listState, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        itemsIndexed(items) { index, (ms, text) ->
            val active = index == activeIndex
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                    .background(if (active) Mint else Color.White)
                    .clickable { onClick(index) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(formatMs(ms), color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, modifier = Modifier.width(50.dp))
                Text(
                    text, Modifier.weight(1f),
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (onDelete != null) {
                    IconButton(onClick = { onDelete(index) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.Delete, "删除", tint = Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionButton(icon: @Composable () -> Unit, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(shape = RoundedCornerShape(14.dp), color = Color.White, border = BorderStroke(1.dp, SoftOutline)) {
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { icon() }
        }
        Spacer(Modifier.height(5.dp))
        Text(label, fontSize = 11.sp, color = Muted)
    }
}

private fun downloadLabel(d: DownloadEntity?): String = when (d?.status) {
    null -> "离线下载"
    DownloadStatus.COMPLETED -> "已下载"
    DownloadStatus.RUNNING -> if (d.totalBytes > 0) "${d.downloadedBytes * 100 / d.totalBytes}%" else "下载中"
    DownloadStatus.QUEUED -> "等待中"
    DownloadStatus.PAUSED -> "已暂停"
    DownloadStatus.FAILED -> "失败"
}

@Composable
private fun NoteDialog(positionMs: Long, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("记录笔记 @ ${formatMs(positionMs)}") },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, placeholder = { Text("这一刻的要点…") }, minLines = 3)
        },
        confirmButton = { TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
