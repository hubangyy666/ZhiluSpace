package com.zhilu.space.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.SkipQueryVerification
import androidx.room.Transaction
import com.zhilu.space.data.local.entity.NoteEntity
import com.zhilu.space.data.local.entity.SubtitleCueEntity
import com.zhilu.space.data.local.entity.VideoEntity
import com.zhilu.space.util.CjkTokenizer
import kotlinx.coroutines.flow.Flow

/**
 * 【数据层 · 内容类 DAO】视频、笔记、字幕、全文检索。
 *
 * 关于 @SkipQueryVerification：
 *   Room 编译期会用"它认识的表结构"校验每条 SQL，而 FTS5 虚拟表是运行时手写创建的，
 *   Room 不认识 → 编译报 "no such table: note_fts"。
 *   加上 @SkipQueryVerification 跳过校验，代价是 SQL 写错只能运行时发现，
 *   所以这几条 SQL 已经在单元测试/命令行 sqlite3 里验证过（见 docs/03 验证清单）。
 */

@Dao
interface VideoDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(videos: List<VideoEntity>)

    @Query("SELECT * FROM videos WHERE id = :id")
    fun observe(id: String): Flow<VideoEntity?>

    @Query("SELECT * FROM videos WHERE id = :id")
    suspend fun get(id: String): VideoEntity?
}

@Dao
abstract class NoteDao {

    /**
     * 注意 ORDER BY positionMs：Room Flow 发射出来的列表天然有序，
     * 直接喂给 TimelineMatcher 做二分，不需要再排序。
     */
    @Query("SELECT * FROM notes WHERE videoId = :videoId ORDER BY positionMs ASC, id ASC")
    abstract fun observeByVideo(videoId: String): Flow<List<NoteEntity>>

    @Insert
    protected abstract suspend fun insertNote(note: NoteEntity): Long

    @SkipQueryVerification
    @Query("INSERT INTO note_fts(rowid, content) VALUES (:rowId, :segmented)")
    protected abstract suspend fun insertFts(rowId: Long, segmented: String)

    /**
     * 业务表 + FTS 表在同一个事务里写入：要么都成功，要么都失败，索引永远和数据一致。
     */
    @Transaction
    open suspend fun insertWithIndex(note: NoteEntity): Long {
        val id = insertNote(note)
        insertFts(id, CjkTokenizer.segment(note.content))
        return id
    }

    /** FTS 行由触发器 notes_after_delete 自动删除 */
    @Query("DELETE FROM notes WHERE id = :id")
    abstract suspend fun delete(id: Long)
}

@Dao
abstract class SubtitleDao {

    @Query("SELECT * FROM subtitle_cues WHERE videoId = :videoId ORDER BY startMs ASC")
    abstract fun observeByVideo(videoId: String): Flow<List<SubtitleCueEntity>>

    @Query("SELECT COUNT(*) FROM subtitle_cues WHERE videoId = :videoId")
    abstract suspend fun count(videoId: String): Int

    @Query("DELETE FROM subtitle_cues WHERE videoId = :videoId")
    protected abstract suspend fun deleteByVideo(videoId: String)

    @Insert
    protected abstract suspend fun insertCue(cue: SubtitleCueEntity): Long

    @SkipQueryVerification
    @Query("INSERT INTO subtitle_fts(rowid, text) VALUES (:rowId, :segmented)")
    protected abstract suspend fun insertFts(rowId: Long, segmented: String)

    /**
     * 整体替换某个视频的字幕（先删后插，同一事务）。
     * 一部 1 小时视频约 1000 条字幕，放在一个事务里写入比逐条提交快一个数量级
     * （SQLite 每次提交都要 fsync，事务合并后只 fsync 一次）。
     */
    @Transaction
    open suspend fun replaceAll(videoId: String, cues: List<SubtitleCueEntity>) {
        deleteByVideo(videoId)
        for (cue in cues) {
            val id = insertCue(cue)
            insertFts(id, CjkTokenizer.segment(cue.text))
        }
    }
}

/** 搜索结果行：rowid JOIN 回业务表后得到 videoId + 时间点，支持"点击直接跳转" */
data class SearchHitRow(
    val refId: Long,
    val videoId: String,
    val positionMs: Long,
    val text: String,
    val videoTitle: String,
)

@Dao
interface SearchDao {

    /**
     * bm25(note_fts)：FTS5 内置相关性打分，值越小越相关，所以 ASC 排序。
     * LEFT JOIN videos：笔记对应的视频元数据可能还没缓存（极端情况），标题给空串兜底，不丢结果。
     */
    @SkipQueryVerification
    @Query(
        """
        SELECT n.id AS refId, n.videoId AS videoId, n.positionMs AS positionMs,
               n.content AS text, COALESCE(v.title, '') AS videoTitle
        FROM note_fts
        JOIN notes n ON n.id = note_fts.rowid
        LEFT JOIN videos v ON v.id = n.videoId
        WHERE note_fts MATCH :match
        ORDER BY bm25(note_fts) ASC
        LIMIT :limit
        """
    )
    suspend fun searchNotes(match: String, limit: Int): List<SearchHitRow>

    @SkipQueryVerification
    @Query(
        """
        SELECT c.id AS refId, c.videoId AS videoId, c.startMs AS positionMs,
               c.text AS text, COALESCE(v.title, '') AS videoTitle
        FROM subtitle_fts
        JOIN subtitle_cues c ON c.id = subtitle_fts.rowid
        LEFT JOIN videos v ON v.id = c.videoId
        WHERE subtitle_fts MATCH :match
        ORDER BY bm25(subtitle_fts) ASC
        LIMIT :limit
        """
    )
    suspend fun searchSubtitles(match: String, limit: Int): List<SearchHitRow>
}
