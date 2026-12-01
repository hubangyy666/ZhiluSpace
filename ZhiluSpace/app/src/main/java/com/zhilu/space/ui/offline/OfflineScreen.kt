package com.zhilu.space.ui.offline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.zhilu.space.R
import com.zhilu.space.ui.components.*
import com.zhilu.space.ui.theme.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zhilu.space.data.local.entity.DownloadEntity
import com.zhilu.space.data.local.entity.DownloadStatus
import com.zhilu.space.data.repository.DownloadRepository
import com.zhilu.space.player.MediaCacheManager
import com.zhilu.space.ui.appViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 【UI · 离线页】第二层缓存（离线下载）的管理界面 + 两层缓存占用对比。
 *
 * 验收"双层缓存隔离"：
 *  1. 在线看几个视频 → 在线缓存占用上涨；
 *  2. 下载一个视频 → 离线占用上涨；
 *  3. 点"清空在线缓存" → 在线缓存归零，离线下载完好，断网仍可播放。
 */
class OfflineViewModel(private val repo: DownloadRepository) : ViewModel() {
    val downloads: StateFlow<List<DownloadEntity>> =
        repo.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val stats = MutableStateFlow(DownloadRepository.StorageStats(0, 0))

    fun refreshStats() = viewModelScope.launch { stats.value = repo.storageStats() }

    fun clearOnlineCache() = viewModelScope.launch {
        repo.clearOnlineCache()
        stats.value = repo.storageStats()
    }

    fun pause(id: String) = viewModelScope.launch { repo.pause(id) }
    fun resume(id: String) = viewModelScope.launch { repo.resume(id) }
    fun delete(id: String) = viewModelScope.launch { repo.delete(id); stats.value = repo.storageStats() }
}

@Composable
fun OfflineScreen(onPlay: (String) -> Unit, onExplore: () -> Unit) {
    val vm = appViewModel { c -> OfflineViewModel(c.downloadRepository) }
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val stats by vm.stats.collectAsStateWithLifecycle()
    LaunchedEffect(downloads) { vm.refreshStats() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { PageHeading("把好课装进口袋", "提前存好课程，没网络也能安心学", "离线收藏 / OFFLINE") }
        item {
            SoftPanel(Modifier.fillMaxWidth(), color = Forest) {
                Text("我的离线空间", color = Color.White.copy(alpha = .75f), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(mb(stats.offlineBytes), color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text("${downloads.count { it.status == DownloadStatus.COMPLETED }} 节已下载", color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
                HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = .15f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("在线播放缓存", color = Color.White, style = MaterialTheme.typography.bodySmall)
                        Text("${mb(stats.onlineCacheBytes)} / ${mb(MediaCacheManager.ONLINE_CACHE_MAX_BYTES)}", color = Color.White.copy(alpha = .65f), style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(onClick = vm::clearOnlineCache, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text("清理缓存") }
                }
            }
        }
        item { SectionHeading("我的下载", "${downloads.size} 个任务") }
        if (downloads.isEmpty()) item {
            LearningEmptyState("想看的课，提前收藏", "在课程播放页点击「离线下载」，\n让学习不受网络影响。", illustration = R.drawable.illustration_unboxing,
                action = { Button(onClick = onExplore) { Text("去发现好课") } })
        }
        items(downloads, key = { it.videoId }) { d ->
            SoftPanel(Modifier.fillMaxWidth().clickable(enabled = d.status == DownloadStatus.COMPLETED) { onPlay(d.videoId) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CourseCover(d.videoId, Modifier.size(96.dp, 64.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.title.substringAfter("讲：", d.title), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(statusLabel(d.status), style = MaterialTheme.typography.bodySmall, color = Forest)
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (d.status != DownloadStatus.COMPLETED) {
                    LinearProgressIndicator(progress = { if (d.totalBytes > 0) (d.downloadedBytes.toFloat() / d.totalBytes).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth().height(5.dp))
                    Spacer(Modifier.height(6.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${mb(d.downloadedBytes)} / ${if (d.totalBytes > 0) mb(d.totalBytes) else "待获取"}", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f))
                    when (d.status) {
                        DownloadStatus.RUNNING, DownloadStatus.QUEUED -> TextButton(onClick = { vm.pause(d.videoId) }) { Text("暂停") }
                        DownloadStatus.PAUSED, DownloadStatus.FAILED -> TextButton(onClick = { vm.resume(d.videoId) }) { Text("继续") }
                        DownloadStatus.COMPLETED -> TextButton(onClick = { onPlay(d.videoId) }) { Text("播放") }
                    }
                    TextButton(onClick = { vm.delete(d.videoId) }) { Text("删除", color = Muted) }
                }
                d.errorMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

private fun statusLabel(s: DownloadStatus) = when (s) {
    DownloadStatus.QUEUED -> "等待下载"
    DownloadStatus.RUNNING -> "下载中"
    DownloadStatus.PAUSED -> "已暂停"
    DownloadStatus.COMPLETED -> "已下载 · 可离线观看"
    DownloadStatus.FAILED -> "失败"
}

private fun mb(bytes: Long) = "%.1fMB".format(bytes / 1024f / 1024f)
