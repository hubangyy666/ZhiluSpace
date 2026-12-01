package com.zhilu.space.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.zhilu.space.data.local.dao.CommentDao
import com.zhilu.space.data.local.dao.DownloadDao
import com.zhilu.space.data.local.dao.InteractionDao
import com.zhilu.space.data.local.dao.NoteDao
import com.zhilu.space.data.local.dao.SearchDao
import com.zhilu.space.data.local.dao.StudyDao
import com.zhilu.space.data.local.dao.SubtitleDao
import com.zhilu.space.data.local.dao.UploadDao
import com.zhilu.space.data.local.dao.VideoDao
import com.zhilu.space.data.local.entity.CommentEntity
import com.zhilu.space.data.local.entity.DownloadEntity
import com.zhilu.space.data.local.entity.NoteEntity
import com.zhilu.space.data.local.entity.StudyDailyEntity
import com.zhilu.space.data.local.entity.SubtitleCueEntity
import com.zhilu.space.data.local.entity.UploadTaskEntity
import com.zhilu.space.data.local.entity.VideoEntity
import com.zhilu.space.data.local.entity.VideoInteractionEntity
import kotlinx.coroutines.Dispatchers

/**
 * 【数据层 · 数据库入口】
 *
 * 关键配置说明：
 *  1. setDriver(BundledSQLiteDriver())：使用 APK 内置的 SQLite（开启了 FTS5），
 *     不依赖系统 SQLite —— 系统 SQLite 在部分机型上没有 FTS5 模块。
 *  2. setQueryCoroutineContext(Dispatchers.IO)：所有 suspend DAO 在 IO 线程执行。
 *  3. Callback.onOpen 每次打开数据库都执行 CREATE ... IF NOT EXISTS（幂等），
 *     比只在 onCreate 里建更稳：老版本用户升级上来、或者 FTS 表被意外删掉都能自愈。
 *  4. fallbackToDestructiveMigration：Demo 项目简化处理；
 *     面试被问"线上怎么迁移"：写 Migration(from, to) + exportSchema 做 schema diff 评审 + MigrationTestHelper 测试。
 */
@Database(
    entities = [
        VideoEntity::class,
        NoteEntity::class,
        SubtitleCueEntity::class,
        VideoInteractionEntity::class,
        CommentEntity::class,
        DownloadEntity::class,
        UploadTaskEntity::class,
        StudyDailyEntity::class,
    ],
    version = 1,
    // Demo 不导出 schema；生产项目应开启，并用 Room Gradle 插件 room { schemaDirectory("$projectDir/schemas") }
    // 把每个版本的 schema JSON 提交进仓库，用于迁移评审和 MigrationTestHelper 测试
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun videoDao(): VideoDao
    abstract fun noteDao(): NoteDao
    abstract fun subtitleDao(): SubtitleDao
    abstract fun searchDao(): SearchDao
    abstract fun interactionDao(): InteractionDao
    abstract fun commentDao(): CommentDao
    abstract fun downloadDao(): DownloadDao
    abstract fun uploadDao(): UploadDao
    abstract fun studyDao(): StudyDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "zhilu.db")
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .addCallback(object : Callback() {
                    override fun onOpen(connection: SQLiteConnection) {
                        FtsSchema.CREATE_STATEMENTS.forEach { connection.execSQL(it) }
                    }

                    override fun onDestructiveMigration(connection: SQLiteConnection) {
                        FtsSchema.DROP_STATEMENTS.forEach { connection.execSQL(it) }
                    }
                })
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
