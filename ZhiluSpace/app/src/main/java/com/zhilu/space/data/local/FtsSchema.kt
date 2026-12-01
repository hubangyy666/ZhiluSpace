package com.zhilu.space.data.local

/**
 * ╔══════════════════════════════════════════════════════════════════╗
 * ║  【FTS5 难点 ★★】为什么 FTS5 表要手写 SQL，而不是用 Room 的 @Fts4？   ║
 * ╚══════════════════════════════════════════════════════════════════╝
 *
 * 1. Room 只提供 @Fts3/@Fts4 注解，没有 @Fts5。FTS5 相比 FTS4 的优势：
 *    - 内置 bm25() 相关性排序（FTS4 要自己用 matchinfo 算）；
 *    - 短语/前缀查询语法更统一，highlight()/snippet() 更好用；
 *    所以这里用 RoomDatabase.Callback 在 onOpen 时执行 CREATE VIRTUAL TABLE。
 *
 * 2. Android 系统自带的 SQLite 并不保证编译了 FTS5 模块（不少机型报 "no such module: fts5"），
 *    所以 AppDatabase 用了 androidx.sqlite:sqlite-bundled（BundledSQLiteDriver），
 *    把一个开启了 FTS5 的 SQLite 打进 APK，行为在所有机型上一致。代价：APK 增加约 1MB/ABI。
 *
 * 3. 数据同步策略（"写入走 Kotlin，删除走触发器"）：
 *    - 写入：中文需要先在 Kotlin 里做单字切分（CjkTokenizer.segment），SQL 触发器做不到，
 *      所以在 DAO 的 @Transaction 里"写业务表 + 写 FTS 表"放在同一个事务，保证原子性；
 *    - 删除：用 AFTER DELETE 触发器自动删 FTS 行（rowid = 业务表主键），
 *      不管从哪个入口删除业务数据，都不会在索引里留下"孤儿"，搜出来点进去却找不到。
 *
 * 4. rowid 约定：FTS 表的 rowid = 业务表自增主键，查询时 JOIN 回业务表拿 videoId/positionMs，
 *    这样搜索结果能直接"跳转到视频的对应时间点"。
 */
object FtsSchema {

    const val NOTE_FTS = "note_fts"
    const val SUBTITLE_FTS = "subtitle_fts"

    // unicode61：按 Unicode 字符类别切词；英文自动转小写，所以搜 "exoplayer" 能命中 "ExoPlayer"
    val CREATE_STATEMENTS = listOf(
        "CREATE VIRTUAL TABLE IF NOT EXISTS $NOTE_FTS USING fts5(content, tokenize = 'unicode61')",
        "CREATE VIRTUAL TABLE IF NOT EXISTS $SUBTITLE_FTS USING fts5(text, tokenize = 'unicode61')",
        """CREATE TRIGGER IF NOT EXISTS notes_after_delete AFTER DELETE ON notes BEGIN
             DELETE FROM $NOTE_FTS WHERE rowid = old.id;
           END""",
        """CREATE TRIGGER IF NOT EXISTS cues_after_delete AFTER DELETE ON subtitle_cues BEGIN
             DELETE FROM $SUBTITLE_FTS WHERE rowid = old.id;
           END""",
    )

    /** 破坏性迁移时 Room 只会删除它认识的表，FTS 虚拟表要我们自己清理，否则 rowid 会和新数据错配 */
    val DROP_STATEMENTS = listOf(
        "DROP TABLE IF EXISTS $NOTE_FTS",
        "DROP TABLE IF EXISTS $SUBTITLE_FTS",
    )
}
