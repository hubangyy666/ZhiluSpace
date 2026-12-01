package com.zhilu.space.benchmark

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.SkipQueryVerification
import androidx.room.Transaction
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.zhilu.space.data.local.FtsSchema
import com.zhilu.space.data.local.dao.SearchDao
import com.zhilu.space.data.local.dao.SearchHitRow
import com.zhilu.space.data.local.dao.VideoDao
import com.zhilu.space.data.local.entity.NoteEntity
import com.zhilu.space.data.local.entity.SubtitleCueEntity
import com.zhilu.space.data.local.entity.VideoEntity
import com.zhilu.space.util.CjkTokenizer
import kotlinx.coroutines.Dispatchers

/** 仅 benchmark 构建包含：复用正式实体、SearchDao、分词和 FTS SQL，独立磁盘库。 */
@Database(
    entities = [VideoEntity::class, NoteEntity::class, SubtitleCueEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class SearchBenchmarkDatabase : RoomDatabase() {
    abstract fun searchDao(): SearchDao
    abstract fun videoDao(): VideoDao
    abstract fun benchmarkDao(): SearchBenchmarkDao

    companion object {
        fun create(context: Context, name: String): SearchBenchmarkDatabase =
            Room.databaseBuilder(context, SearchBenchmarkDatabase::class.java, name)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .addCallback(object : Callback() {
                    override fun onOpen(connection: SQLiteConnection) {
                        FtsSchema.CREATE_STATEMENTS.forEach { connection.execSQL(it) }
                    }
                })
                .build()
    }
}

@Dao
abstract class SearchBenchmarkDao {
    @Insert
    protected abstract suspend fun insertNotes(rows: List<NoteEntity>)

    @Insert
    protected abstract suspend fun insertCues(rows: List<SubtitleCueEntity>)

    @SkipQueryVerification
    @Query("INSERT INTO note_fts(rowid, content) VALUES (:id, :text)")
    protected abstract suspend fun indexNote(id: Long, text: String)

    @SkipQueryVerification
    @Query("INSERT INTO subtitle_fts(rowid, text) VALUES (:id, :text)")
    protected abstract suspend fun indexCue(id: Long, text: String)

    @Transaction
    open suspend fun seedNotes(rows: List<NoteEntity>) {
        insertNotes(rows)
        rows.forEach { indexNote(it.id, CjkTokenizer.segment(it.content)) }
    }

    @Transaction
    open suspend fun seedCues(rows: List<SubtitleCueEntity>) {
        insertCues(rows)
        rows.forEach { indexCue(it.id, CjkTokenizer.segment(it.text)) }
    }

    @Query("SELECT COUNT(*) FROM notes")
    abstract suspend fun noteCount(): Int

    @Query("SELECT COUNT(*) FROM subtitle_cues")
    abstract suspend fun cueCount(): Int

    @SkipQueryVerification
    @Query("SELECT COUNT(*) FROM note_fts")
    abstract suspend fun noteIndexCount(): Int

    @SkipQueryVerification
    @Query("SELECT COUNT(*) FROM subtitle_fts")
    abstract suspend fun cueIndexCount(): Int

    // 两组查询的投影、JOIN、排序、LIMIT 一致，仅匹配方式不同。
    @Query("""
        SELECT n.id AS refId, n.videoId, n.positionMs, n.content AS text,
               COALESCE(v.title, '') AS videoTitle
        FROM notes n LEFT JOIN videos v ON v.id = n.videoId
        WHERE n.content LIKE :pattern ESCAPE '\'
        ORDER BY n.id ASC LIMIT :limit
    """)
    abstract suspend fun likeNotes(pattern: String, limit: Int): List<SearchHitRow>

    @Query("""
        SELECT c.id AS refId, c.videoId, c.startMs AS positionMs, c.text,
               COALESCE(v.title, '') AS videoTitle
        FROM subtitle_cues c LEFT JOIN videos v ON v.id = c.videoId
        WHERE c.text LIKE :pattern ESCAPE '\'
        ORDER BY c.id ASC LIMIT :limit
    """)
    abstract suspend fun likeCues(pattern: String, limit: Int): List<SearchHitRow>

    @SkipQueryVerification
    @Query("""
        SELECT n.id AS refId, n.videoId, n.positionMs, n.content AS text,
               COALESCE(v.title, '') AS videoTitle
        FROM note_fts JOIN notes n ON n.id = note_fts.rowid
        LEFT JOIN videos v ON v.id = n.videoId
        WHERE note_fts MATCH :match
        ORDER BY n.id ASC LIMIT :limit
    """)
    abstract suspend fun ftsNotesById(match: String, limit: Int): List<SearchHitRow>

    @SkipQueryVerification
    @Query("""
        SELECT c.id AS refId, c.videoId, c.startMs AS positionMs, c.text,
               COALESCE(v.title, '') AS videoTitle
        FROM subtitle_fts JOIN subtitle_cues c ON c.id = subtitle_fts.rowid
        LEFT JOIN videos v ON v.id = c.videoId
        WHERE subtitle_fts MATCH :match
        ORDER BY c.id ASC LIMIT :limit
    """)
    abstract suspend fun ftsCuesById(match: String, limit: Int): List<SearchHitRow>
}
