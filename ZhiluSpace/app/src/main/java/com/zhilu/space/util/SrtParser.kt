package com.zhilu.space.util

/**
 * SRT 字幕解析器。
 *
 * SRT 格式示例：
 * ```
 * 1
 * 00:00:01,000 --> 00:00:04,200
 * 今天我们来学习二分查找
 *
 * 2
 * 00:00:04,500 --> 00:00:08,000
 * 先看循环不变量
 * ```
 *
 * 设计取舍：
 * - 字幕在"下载/首次播放"时解析一次并存入 Room（持久化 + FTS 索引），
 *   之后播放直接读库，不再重复解析，也让离线状态下字幕可用；
 * - 解析时宽容处理：兼容 "\r\n"、BOM、序号缺失、"." 作为毫秒分隔符（部分工具导出的 SRT 不规范）；
 * - 解析失败的单条字幕直接跳过，而不是整个文件失败（一条坏数据不应该让整集没字幕）。
 */
object SrtParser {

    data class Cue(val index: Int, val startMs: Long, val endMs: Long, val text: String)

    // 时间轴行：00:00:01,000 --> 00:00:04,200
    private val TIME_LINE = Regex(
        """(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})"""
    )

    fun parse(raw: String): List<Cue> {
        val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val blocks = text.split(Regex("""\n\s*\n"""))
        val result = ArrayList<Cue>(blocks.size)
        for (block in blocks) {
            val lines = block.trim().lines().filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            // 找到时间轴所在行（序号行可能缺失）
            val timeLineIdx = lines.indexOfFirst { TIME_LINE.containsMatchIn(it) }
            if (timeLineIdx < 0) continue
            val m = TIME_LINE.find(lines[timeLineIdx]) ?: continue
            val g = m.groupValues
            val start = toMs(g[1], g[2], g[3], g[4])
            val end = toMs(g[5], g[6], g[7], g[8])
            if (end < start) continue // 非法区间直接丢弃
            val content = lines.drop(timeLineIdx + 1).joinToString("\n").trim()
            if (content.isEmpty()) continue
            result += Cue(index = result.size, startMs = start, endMs = end, text = content)
        }
        // 保证按开始时间有序 —— 后续二分查找的前提条件！
        return result.sortedBy { it.startMs }.mapIndexed { i, c -> c.copy(index = i) }
    }

    private fun toMs(h: String, m: String, s: String, ms: String): Long {
        // "5" 毫秒位不足 3 位时按小数理解：",5" = 500ms
        val millis = ms.padEnd(3, '0').toLong()
        return ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + millis
    }
}
