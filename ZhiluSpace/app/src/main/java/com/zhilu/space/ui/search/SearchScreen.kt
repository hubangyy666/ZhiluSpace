package com.zhilu.space.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import com.zhilu.space.ui.components.*
import com.zhilu.space.ui.theme.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zhilu.space.data.local.dao.SearchHitRow
import com.zhilu.space.data.repository.SearchRepository
import com.zhilu.space.ui.appViewModel
import com.zhilu.space.util.formatMs
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn

/**
 * 【UI · 全文检索】输入 → 300ms 防抖 → FTS5 查询 → 点击结果跳转视频时间点。
 *
 * debounce(300)：用户连续打字时不每个字符都查库，停顿 300ms 才查；
 * mapLatest：新关键词到来时取消上一次还没完成的查询，避免旧结果覆盖新结果（经典竞态）。
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class SearchViewModel(private val repo: SearchRepository) : ViewModel() {
    val query = MutableStateFlow("")

    val result: StateFlow<SearchRepository.SearchResult?> = query
        .debounce(300)
        .distinctUntilChanged()
        .mapLatest { q -> if (q.isBlank()) null else repo.search(q) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

@Composable
fun SearchScreen(onOpenAt: (videoId: String, positionMs: Long) -> Unit) {
    val vm = appViewModel { c -> SearchViewModel(c.searchRepository) }
    val query by vm.query.collectAsStateWithLifecycle()
    val result by vm.result.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        PageHeading("找回一闪而过的灵感", "搜一句字幕，回到那个知识点", "知识检索 / SEARCH")
        OutlinedTextField(
            value = query, onValueChange = { vm.query.value = it },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Forest) },
            placeholder = { Text("搜索字幕或我的笔记") },
            singleLine = true, shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = SoftOutline,
                unfocusedContainerColor = Color.White, focusedContainerColor = Color.White),
            modifier = Modifier.fillMaxWidth(),
        )
        val r = result
        when {
            query.isBlank() -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                SectionHeading("试试这些关键词", "字幕与笔记都能搜")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("algorithm", "data", "sorting").forEach { word ->
                        SuggestionChip(onClick = { vm.query.value = word }, label = { Text(word) })
                    }
                }
                LearningEmptyState("学过的知识，随时找回来", "看过的课程字幕和你的笔记都会留在这里。\n即使离线，也能继续检索与复习。")
            }
            r == null -> Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(26.dp))
            }
            r.isEmpty -> LearningEmptyState("暂时没有找到", "换个关键词试试，或先观看课程、写下第一条笔记。")
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (r.notes.isNotEmpty()) {
                    item { SectionHeading("我的笔记", "${r.notes.size} 条结果") }
                    items(r.notes, key = { "n${it.refId}" }) { hit -> HitItem(hit, query, "笔记") { onOpenAt(hit.videoId, hit.positionMs) } }
                }
                if (r.subtitles.isNotEmpty()) {
                    item { SectionHeading("课程字幕", "${r.subtitles.size} 条结果") }
                    items(r.subtitles, key = { "s${it.refId}" }) { hit -> HitItem(hit, query, "字幕") { onOpenAt(hit.videoId, hit.positionMs) } }
                }
            }
        }
    }
}

@Composable
private fun HitItem(hit: SearchHitRow, query: String, kind: String, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Color.White, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.dp, SoftOutline)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TinyTag(kind)
                Spacer(Modifier.weight(1f))
                Text("${formatMs(hit.positionMs)}  ↗", color = Forest, style = MaterialTheme.typography.labelMedium)
            }
            Spacer(Modifier.height(9.dp))
            Text(highlight(hit.text, query), style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            Text(hit.videoTitle.ifEmpty { hit.videoId }, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * 关键词高亮：在原文中（忽略大小写）标出每个关键词。
 * 没用 FTS5 的 highlight() 函数，因为 FTS 表里存的是"切分后带空格"的文本，直接展示会很怪；
 * 展示用业务表原文，高亮在 UI 层做。
 */
private fun highlight(text: String, query: String): AnnotatedString {
    val terms = query.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
    return buildAnnotatedString {
        append(text)
        terms.forEach { term ->
            var start = text.indexOf(term, ignoreCase = true)
            while (start >= 0) {
                addStyle(SpanStyle(color = Forest, fontWeight = FontWeight.Bold), start, start + term.length)
                start = text.indexOf(term, start + term.length, ignoreCase = true)
            }
        }
    }
}
