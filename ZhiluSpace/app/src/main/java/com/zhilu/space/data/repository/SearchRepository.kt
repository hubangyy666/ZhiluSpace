package com.zhilu.space.data.repository

import com.zhilu.space.data.local.dao.SearchDao
import com.zhilu.space.data.local.dao.SearchHitRow
import com.zhilu.space.util.CjkTokenizer
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * 【Repository · 全文检索】笔记 + 字幕的 FTS5 离线检索。
 *
 * 流程：用户输入 → CjkTokenizer.buildMatchQuery（中文单字切分 + 短语包裹 + 转义）
 *      → 笔记、字幕两张 FTS 表并行查询 → 按 bm25 排好序的结果（含 videoId + positionMs）
 *      → UI 点击直接导航到播放页并 seekTo(positionMs)。
 *
 * 为什么不用 LIKE '%关键词%'？
 *  - LIKE 前置 % 无法走索引，必然全表扫描，数据量大了线性变慢；
 *  - FTS 是倒排索引：关键词 → 包含它的 rowid 列表，查询复杂度与命中数相关而不是总数据量；
 *  - FTS5 还自带 bm25 相关性排序，LIKE 没有。
 */
class SearchRepository(private val searchDao: SearchDao) {

    data class SearchResult(val notes: List<SearchHitRow>, val subtitles: List<SearchHitRow>) {
        val isEmpty get() = notes.isEmpty() && subtitles.isEmpty()
    }

    suspend fun search(input: String, limit: Int = 50): SearchResult {
        val match = CjkTokenizer.buildMatchQuery(input) ?: return SearchResult(emptyList(), emptyList())
        return coroutineScope {
            val notes = async { runCatching { searchDao.searchNotes(match, limit) }.getOrDefault(emptyList()) }
            val subs = async { runCatching { searchDao.searchSubtitles(match, limit) }.getOrDefault(emptyList()) }
            SearchResult(notes.await(), subs.await())
        }
    }
}
