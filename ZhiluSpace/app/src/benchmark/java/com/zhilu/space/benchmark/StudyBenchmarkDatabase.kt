package com.zhilu.space.benchmark

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.zhilu.space.data.local.dao.StudyDao
import com.zhilu.space.data.local.entity.StudyDailyEntity
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers

/** 独立磁盘库，复用业务实体和原 StudyDao，避免改动用户的学习数据。 */
@Database(entities = [StudyDailyEntity::class], version = 1, exportSchema = false)
abstract class StudyBenchmarkDatabase : RoomDatabase() {
    abstract fun studyDao(): StudyDao

    companion object {
        fun create(context: Context, name: String, meter: StudyTransactionMeter): StudyBenchmarkDatabase =
            Room.databaseBuilder(context, StudyBenchmarkDatabase::class.java, name)
                .setDriver(MeteredStudyDriver(meter))
                .setQueryCoroutineContext(Dispatchers.IO)
                .build()
    }
}

/** 在原生 SQLiteStatement.step() 成功后计数，记录真实 DML 与成功提交，不计建库/内部事务。 */
class StudyTransactionMeter {
    data class Event(val kind: String, val sequence: Int, val writesInTransaction: Int,
        val logicalMs: Long, val phase: String, val sql: String)

    val logicalMs = AtomicLong(0)
    val phase = AtomicReference("setup")
    val writes = AtomicInteger(0)
    val commits = AtomicInteger(0)
    val rollbacks = AtomicInteger(0)
    val autoCommitWrites = AtomicInteger(0)
    val events = ConcurrentLinkedQueue<Event>()

    fun record(kind: String, sequence: Int, writesInTransaction: Int, sql: String) {
        events += Event(kind, sequence, writesInTransaction, logicalMs.get(), phase.get(), sql)
    }
}

private class MeteredStudyDriver(private val meter: StudyTransactionMeter) : SQLiteDriver {
    private val delegate = BundledSQLiteDriver()
    override fun open(fileName: String): SQLiteConnection = MeteredConnection(delegate.open(fileName), meter)
}

private class MeteredConnection(
    private val delegate: SQLiteConnection, private val meter: StudyTransactionMeter,
) : SQLiteConnection by delegate {
    private var inTransaction = false
    private var pendingStudyWrites = 0

    override fun prepare(sql: String): SQLiteStatement {
        val normalized = sql.replace('`', ' ').replace('"', ' ').trim()
            .replace(Regex("\\s+"), " ").uppercase(Locale.ROOT)
        val isStudyWrite = listOf("INSERT", "REPLACE", "UPDATE", "DELETE").any { normalized.startsWith(it) } &&
            Regex("\\bSTUDY_DAILY\\b").containsMatchIn(normalized)
        val statement = delegate.prepare(sql)
        return object : SQLiteStatement by statement {
            override fun step(): Boolean {
                val result = statement.step() // 先执行成功，不能把未执行或抛异常的语句当成果。
                when {
                    normalized.startsWith("BEGIN") -> {
                        inTransaction = true
                        pendingStudyWrites = 0
                    }
                    normalized.startsWith("ROLLBACK") -> {
                        if (pendingStudyWrites > 0) meter.rollbacks.incrementAndGet()
                        inTransaction = false
                        pendingStudyWrites = 0
                    }
                    normalized == "COMMIT" || normalized.startsWith("COMMIT ") ||
                        normalized == "END" || normalized.startsWith("END ") -> {
                        if (pendingStudyWrites > 0) {
                            val sequence = meter.commits.incrementAndGet()
                            meter.record("COMMIT", sequence, pendingStudyWrites, sql)
                        }
                        inTransaction = false
                        pendingStudyWrites = 0
                    }
                    isStudyWrite -> {
                        val sequence = meter.writes.incrementAndGet()
                        if (inTransaction) pendingStudyWrites++ else meter.autoCommitWrites.incrementAndGet()
                        meter.record("WRITE", sequence, pendingStudyWrites, sql)
                    }
                }
                return result
            }
        }
    }
}
