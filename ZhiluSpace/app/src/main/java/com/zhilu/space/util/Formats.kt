package com.zhilu.space.util

import java.io.InputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** 毫秒 → "mm:ss" 或 "h:mm:ss"，用于字幕、笔记时间戳展示 */
fun formatMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0)) / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/** 学习时长展示："1小时05分" / "12分30秒" */
fun formatDuration(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return when {
        h > 0 -> "${h}小时${"%02d".format(m)}分"
        m > 0 -> "${m}分${"%02d".format(s)}秒"
        else -> "${s}秒"
    }
}

/** 学习记录按"本地自然日"聚合的 key，格式 2026-11-21 */
val DAY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
fun LocalDate.toDayKey(): String = format(DAY_FORMATTER)

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/** 分片 MD5：服务端用来校验分片是否传输完整（弱网下可能出现截断） */
fun md5(bytes: ByteArray, len: Int = bytes.size): String =
    MessageDigest.getInstance("MD5").apply { update(bytes, 0, len) }.digest().toHex()

/**
 * 整个文件的 MD5（流式计算，不把大文件读进内存）。
 * 用途：作为"文件身份"，服务端据此识别"同一个文件的续传"，杀进程后重新 init 也能拿回已传分片。
 */
fun md5(input: InputStream): String {
    val digest = MessageDigest.getInstance("MD5")
    val buf = ByteArray(64 * 1024)
    input.use {
        while (true) {
            val n = it.read(buf)
            if (n <= 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().toHex()
}
