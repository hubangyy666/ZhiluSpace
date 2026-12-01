package com.zhilu.space.ui.home

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.map
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.zhilu.space.R
import com.zhilu.space.data.local.entity.VideoEntity
import com.zhilu.space.data.remote.mock.MockNetworkConfig
import com.zhilu.space.data.repository.VideoRepository
import com.zhilu.space.ui.appViewModel
import com.zhilu.space.ui.components.*
import com.zhilu.space.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class HomeViewModel(repo: VideoRepository) : ViewModel() {
    // executor 重载在后台处理整批分页事件；cachedIn 放在转换之后，滚回同一页不再格式化。
    val feed: Flow<PagingData<HomeCourseItem>> = repo.feed()
        .map { page -> page.map(Dispatchers.Default.asExecutor()) { it.toHomeCourseItem() } }
        .cachedIn(viewModelScope)
}

private enum class HomeContentType { Search, Hero, Categories, Course, RefreshState, AppendState, Footer }

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun HomeScreen(onOpenVideo: (String) -> Unit, onSearch: () -> Unit) {
    val vm = appViewModel { c -> HomeViewModel(c.videoRepository) }
    val items = vm.feed.collectAsLazyPagingItems()
    val weak by MockNetworkConfig.weakNetwork.collectAsState()
    var showOptions by remember { mutableStateOf(false) }
    var category by rememberSaveable { mutableIntStateOf(0) }
    val first = items.itemSnapshotList.items.firstOrNull()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).background(Forest, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.AutoStories, null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("知录空间", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text("把热爱，学成自己的", style = MaterialTheme.typography.labelSmall, color = Muted)
            }
            IconButton(onClick = { showOptions = true }, modifier = Modifier.background(Color.White, CircleShape)) {
                Icon(Icons.Filled.MoreHoriz, "更多选项", tint = Forest)
            }
        }
        LazyColumn(modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("home_feed"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "search", contentType = HomeContentType.Search) {
                Surface(onClick = onSearch, shape = RoundedCornerShape(15.dp), color = Color.White, border = BorderStroke(1.dp, SoftOutline)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Search, null, tint = Muted, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("搜索知识、字幕与灵感笔记", style = MaterialTheme.typography.bodyMedium, color = Muted)
                    }
                }
            }
            item(key = "hero", contentType = HomeContentType.Hero) { LearningHero(first != null) { first?.let { onOpenVideo(it.id) } } }
            item(key = "categories", contentType = HomeContentType.Categories) {
                SectionHeading("今天，学点新知识", "MIT 开放课程")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("全部课程", "算法基础", "数据结构").forEachIndexed { index, label ->
                        FilterChip(selected = category == index, onClick = { category = index }, label = { Text(label) },
                            shape = CircleShape, border = null,
                            colors = FilterChipDefaults.filterChipColors(containerColor = Color.White, selectedContainerColor = Forest, selectedLabelColor = Color.White))
                    }
                }
            }
            when (val refresh = items.loadState.refresh) {
                is LoadState.Loading -> if (items.itemCount == 0) item(key = "refresh", contentType = HomeContentType.RefreshState) {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) }
                }
                is LoadState.Error -> if (items.itemCount == 0) item(key = "refresh", contentType = HomeContentType.RefreshState) {
                    ErrorRetry("课程暂时没有加载出来，稍后再试一次。") { items.retry() }
                }
                else -> Unit
            }
            items(count = items.itemCount, key = items.itemKey { it.id }, contentType = { HomeContentType.Course }) { index ->
                items[index]?.let { video ->
                    val structure = video.isStructure
                    if (category == 0 || (category == 2 && structure) || (category == 1 && !structure)) {
                        VideoCard(video) { onOpenVideo(video.id) }
                    }
                }
            }
            when (items.loadState.append) {
                is LoadState.Loading -> item(key = "append", contentType = HomeContentType.AppendState) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                is LoadState.Error -> item(key = "append", contentType = HomeContentType.AppendState) { ErrorRetry("加载更多课程失败") { items.retry() } }
                else -> Unit
            }
            if (items.itemCount > 0) item(key = "footer", contentType = HomeContentType.Footer) {
                Text("慢慢积累，每一步都算数。", Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
    if (showOptions) AlertDialog(
        onDismissRequest = { showOptions = false }, title = { Text("演示选项") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("模拟弱网", Modifier.weight(1f)); Switch(checked = weak, onCheckedChange = MockNetworkConfig::setWeakNetwork)
                }
                Text("用于体验网络不佳时的加载、重试与同步反馈。", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        },
        confirmButton = { TextButton(onClick = { items.refresh(); showOptions = false }) { Text("刷新课程") } },
        dismissButton = { TextButton(onClick = { showOptions = false }) { Text("完成") } },
    )
}

@Composable
private fun LearningHero(enabled: Boolean, onStart: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(176.dp).clip(RoundedCornerShape(24.dp)).background(Mint)) {
        Box(Modifier.align(Alignment.CenterEnd).offset(x = 28.dp, y = 22.dp).size(160.dp).background(Peach, CircleShape))
        AsyncImage(model = R.drawable.illustration_reading, contentDescription = null,
            modifier = Modifier.align(Alignment.BottomEnd).size(150.dp, 156.dp), contentScale = ContentScale.Fit)
        Column(Modifier.padding(20.dp).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("留一点时间，给成长", style = MaterialTheme.typography.labelSmall, color = Forest)
                Spacer(Modifier.height(7.dp))
                Text("让每次学习\n都有迹可循", style = MaterialTheme.typography.headlineSmall, color = Ink)
            }
            Button(onClick = onStart, enabled = enabled, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), modifier = Modifier.height(36.dp)) {
                Text("开始学习", fontSize = 12.sp); Spacer(Modifier.width(6.dp))
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun VideoCard(video: HomeCourseItem, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.traceHomeCardLayout(), color = Color.White, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.dp, SoftOutline)) {
        Row(Modifier.fillMaxWidth().padding(11.dp), verticalAlignment = Alignment.CenterVertically) {
            CourseCover(video.id, Modifier.size(122.dp, 85.dp), duration = video.duration, playIcon = true)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                TinyTag(video.badge)
                Spacer(Modifier.height(5.dp))
                Text(video.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(video.authorLine, style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun ErrorRetry(message: String, onRetry: () -> Unit) {
    SoftPanel(Modifier.fillMaxWidth()) {
        Text(message, color = Muted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(10.dp))
        TextButton(onClick = onRetry) { Text("重新加载") }
    }
}
