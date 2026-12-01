package com.zhilu.space.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CjkTokenizerAndSrtTest {

    @Test fun segment_splitsCjkKeepsLatinWords() {
        assertEquals("二 分 查 找", CjkTokenizer.segment("二分查找"))
        assertEquals("用 ExoPlayer 做 缓 存", CjkTokenizer.segment("用ExoPlayer做缓存"))
        assertEquals("", CjkTokenizer.segment("   "))
    }

    @Test fun buildMatchQuery_phraseAndPrefix() {
        assertEquals("\"二 分\"", CjkTokenizer.buildMatchQuery("二分"))
        assertEquals("\"exo\"*", CjkTokenizer.buildMatchQuery("exo"))
        assertEquals("\"缓 存\" \"lru\"*", CjkTokenizer.buildMatchQuery("缓存  lru"))
    }

    @Test fun buildMatchQuery_stripsFtsSyntaxCharacters() {
        // 用户输入 FTS5 语法字符不应导致 SQL 语法错误
        assertEquals("\"c\"*", CjkTokenizer.buildMatchQuery("c++"))
        // 引号、括号被剔除；OR 被包在双引号里，成为普通词而不是 FTS 运算符
        assertEquals("\"a\"* \"OR\"* \"b\"*", CjkTokenizer.buildMatchQuery("a\" OR( b"))
        assertNull(CjkTokenizer.buildMatchQuery("+++ ***"))
    }

    @Test fun srt_parse_basicAndTolerant() {
        val srt = "\uFEFF1\r\n00:00:01,000 --> 00:00:04,200\r\n今天学习二分\r\n\r\n" +
            "00:00:05.5 --> 00:00:06,000\n没有序号也能解析\n\n" +
            "3\n00:00:09,000 --> 00:00:08,000\n非法区间丢弃\n"
        val cues = SrtParser.parse(srt)
        assertEquals(2, cues.size)
        assertEquals(1000L, cues[0].startMs)
        assertEquals(4200L, cues[0].endMs)
        assertEquals("今天学习二分", cues[0].text)
        assertEquals(5500L, cues[1].startMs) // ",5" 按 500ms 理解
    }
}
