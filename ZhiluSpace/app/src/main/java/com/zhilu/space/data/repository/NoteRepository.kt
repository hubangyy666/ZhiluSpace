package com.zhilu.space.data.repository

import com.zhilu.space.data.local.dao.NoteDao
import com.zhilu.space.data.local.entity.NoteEntity
import kotlinx.coroutines.flow.Flow

/**
 * 【Repository · 时序笔记】
 *
 * 笔记纯本地存储（简历描述是"离线复盘"，笔记属于个人学习资料，离线可写可查）。
 * observeNotes 返回按 positionMs 升序的 Flow —— ViewModel 拿到后直接构建 TimelineMatcher。
 */
class NoteRepository(private val noteDao: NoteDao) {

    fun observeNotes(videoId: String): Flow<List<NoteEntity>> = noteDao.observeByVideo(videoId)

    /**
     * @param positionMs 必须是"用户点击记笔记按钮那一刻"的播放位置，由 ViewModel 提前抓取好传进来
     */
    suspend fun addNote(videoId: String, positionMs: Long, content: String): Long =
        noteDao.insertWithIndex(NoteEntity(videoId = videoId, positionMs = positionMs, content = content.trim()))

    suspend fun deleteNote(id: Long) = noteDao.delete(id)
}
