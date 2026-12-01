package com.zhilu.space.benchmark

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.SkipQueryVerification
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.zhilu.space.data.local.FtsSchema
import com.zhilu.space.data.local.dao.InteractionDao
import com.zhilu.space.data.local.dao.SubtitleDao
import com.zhilu.space.data.local.dao.VideoDao
import com.zhilu.space.data.local.entity.NoteEntity
import com.zhilu.space.data.local.entity.SubtitleCueEntity
import com.zhilu.space.data.local.entity.VideoEntity
import com.zhilu.space.data.local.entity.VideoInteractionEntity
import kotlinx.coroutines.Dispatchers

/** 独立磁盘库，直接使用正式 DAO / 实体 / FTS SQL，不修改日常 App 数据。 */
@Database(entities = [VideoEntity::class, SubtitleCueEntity::class, NoteEntity::class, VideoInteractionEntity::class],
    version = 1, exportSchema = false)
abstract class NetworkBenchmarkDatabase : RoomDatabase() {
    abstract fun videoDao(): VideoDao
    abstract fun subtitleDao(): SubtitleDao
    abstract fun interactionDao(): InteractionDao
    abstract fun validationDao(): NetworkValidationDao

    companion object {
        fun create(context: Context, name: String): NetworkBenchmarkDatabase =
            Room.databaseBuilder(context, NetworkBenchmarkDatabase::class.java, name)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .addCallback(object : Callback() {
                    override fun onOpen(connection: SQLiteConnection) {
                        FtsSchema.CREATE_STATEMENTS.forEach { connection.execSQL(it) }
                    }
                }).build()
    }
}

@Dao
interface NetworkValidationDao {
    @Query("DELETE FROM subtitle_cues")
    suspend fun clearCues()

    @SkipQueryVerification
    @Query("SELECT COUNT(*) FROM subtitle_fts JOIN subtitle_cues c ON c.id = subtitle_fts.rowid WHERE c.videoId = :videoId")
    suspend fun indexCount(videoId: String): Int

    @SkipQueryVerification
    @Query("SELECT COUNT(*) FROM subtitle_fts")
    suspend fun totalIndexCount(): Int
}
