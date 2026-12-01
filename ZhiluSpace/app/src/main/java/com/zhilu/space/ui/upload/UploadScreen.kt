package com.zhilu.space.ui.upload

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.*
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.ui.unit.sp
import com.zhilu.space.R
import com.zhilu.space.ui.components.*
import com.zhilu.space.ui.theme.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zhilu.space.data.local.entity.UploadStatus
import com.zhilu.space.data.local.entity.UploadTaskEntity
import com.zhilu.space.data.repository.UploadRepository
import com.zhilu.space.ui.appViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 【UI · 视频发布】选择文件 → 创建分片上传任务 → 观察 Room 中的任务进度。
 *
 * 注意用的是 OpenDocument（ACTION_OPEN_DOCUMENT）而不是 GetContent：
 * 只有 OpenDocument 返回的 uri 才能 takePersistableUriPermission，
 * 这是"杀进程后 Worker 仍能读文件继续上传"的前提。
 */
class UploadViewModel(private val repo: UploadRepository) : ViewModel() {
    val tasks: StateFlow<List<UploadTaskEntity>> =
        repo.observeTasks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val message = MutableStateFlow<String?>(null)

    fun create(uri: Uri, title: String) = viewModelScope.launch {
        runCatching { repo.createTask(uri, title) }
            .onSuccess { message.value = "已创建上传任务" }
            .onFailure { message.value = "创建失败：${it.message}" }
    }

    fun pause(id: Long) = viewModelScope.launch { repo.pause(id) }
    fun resume(id: Long) = viewModelScope.launch { repo.resume(id) }
    fun delete(id: Long) = viewModelScope.launch { repo.delete(id) }
}

@Composable
fun UploadScreen() {
    val vm = appViewModel { c -> UploadViewModel(c.uploadRepository) }
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var title by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { vm.create(uri, title); title = "" }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { PageHeading("好内容，值得被分享", "记录你的方法，让知识继续生长", "学习分享 / CREATE") }
        item {
            SoftPanel(Modifier.fillMaxWidth(), color = Peach) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("分享一份收获", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(6.dp))
                        Text("一段视频，一种方法，\n也许就是新的启发。", style = MaterialTheme.typography.bodyMedium, color = Ink.copy(alpha = .7f))
                    }
                    AsyncImage(model = R.drawable.illustration_unboxing, contentDescription = null,
                        modifier = Modifier.size(110.dp, 110.dp), contentScale = ContentScale.Fit)
                }
            }
        }
        item {
            SoftPanel(Modifier.fillMaxWidth()) {
                Text("准备你的学习视频", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true,
                    label = { Text("起一个标题") }, placeholder = { Text("留空则使用文件名") },
                    shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = SoftOutline))
                Spacer(Modifier.height(14.dp))
                Button(onClick = { picker.launch(arrayOf("video/*")) }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Icon(Icons.Filled.CloudUpload, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("选择视频，开始上传")
                }
                Spacer(Modifier.height(10.dp))
                Text("上传进度会自动保留，可随时暂停、继续。", style = MaterialTheme.typography.bodySmall, color = Muted)
                message?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Forest, style = MaterialTheme.typography.bodySmall) }
            }
        }
        item { SectionHeading("上传记录", "${tasks.size} 个视频") }
        if (tasks.isEmpty()) item {
            Text("还没有上传记录，第一份分享就从这里开始。", color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 20.dp))
        }
        items(tasks, key = { it.id }) { task ->
            UploadTaskCard(task, onPause = { vm.pause(task.id) }, onResume = { vm.resume(task.id) }, onDelete = { vm.delete(task.id) })
        }
    }
}

@Composable
private fun UploadTaskCard(task: UploadTaskEntity, onPause: () -> Unit, onResume: () -> Unit, onDelete: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(16.dp)) {
            Text(task.title, style = MaterialTheme.typography.titleSmall)
            Text(
                "${task.fileName} · ${"%.1f".format(task.fileSize / 1024f / 1024f)}MB · 分片 ${task.uploadedChunks}/${task.totalChunks}",
                style = MaterialTheme.typography.bodySmall, color = Muted,
            )
            Spacer(Modifier.size(6.dp))
            LinearProgressIndicator(
                progress = { if (task.totalChunks == 0) 0f else task.uploadedChunks.toFloat() / task.totalChunks },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(statusLabel(task), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                when (task.status) {
                    UploadStatus.UPLOADING, UploadStatus.HASHING, UploadStatus.QUEUED, UploadStatus.WAITING_RETRY ->
                        TextButton(onClick = onPause) { Text("暂停") }
                    UploadStatus.PAUSED, UploadStatus.FAILED -> OutlinedButton(onClick = onResume) { Text("继续") }
                    UploadStatus.SUCCESS -> Unit
                }
                TextButton(onClick = onDelete) { Text("删除") }
            }
            task.errorMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}

private fun statusLabel(t: UploadTaskEntity) = when (t.status) {
    UploadStatus.QUEUED -> "排队中（等待网络）"
    UploadStatus.HASHING -> "计算文件指纹…"
    UploadStatus.UPLOADING -> "上传中"
    UploadStatus.PAUSED -> "已暂停"
    UploadStatus.WAITING_RETRY -> "等待自动重试"
    UploadStatus.SUCCESS -> "发布完成 · 回首页刷新查看"
    UploadStatus.FAILED -> "失败"
}
