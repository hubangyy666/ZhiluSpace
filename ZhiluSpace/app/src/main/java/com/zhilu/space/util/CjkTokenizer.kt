package com.zhilu.space.util

/**
 * ╔══════════════════════════════════════════════════════════════╗
 * ║  【FTS5 难点 ★★】中文分词：为什么要自己把中文"按字切开"？        ║
 * ╚══════════════════════════════════════════════════════════════╝
 *
 * 背景：FTS5 默认分词器 unicode61 是按"空格/标点"切词的，
 * 对英文 "binary search" 能切出 binary、search 两个词；
 * 但中文没有空格，"二分查找算法" 会被当成"一整个词"。
 * 结果：搜 "二分" 搜不到 "二分查找算法" —— 这是中文 FTS 最常见的坑。
 *
 * 可选方案对比：
 *  1. trigram 分词器（SQLite 3.34+）：按 3 字符滑窗切，支持子串匹配；
 *     缺点：少于 3 个字的查询（"缓存"、"二分"）直接无法走索引，中文里 2 字词非常多。
 *  2. 接入结巴/ICU 等真正的中文分词：效果最好，但要编译自定义 tokenizer（C 扩展），工程成本高。
 *  3. ✅ 本项目：应用层"单字切分"（unigram）——入库前把每个汉字两边加空格：
 *        "二分查找算法" → "二 分 查 找 算 法"
 *     查询时同样切分并包成"短语查询"：  "二 分"  →  FTS5 语法 "\"二 分\""
 *     短语查询要求 token 相邻且有序，所以等价于"子串匹配"，1 个字也能搜。
 *     缺点：索引体积比按词大一些、相关性排序粗糙一些；对学习笔记/字幕这种短文本完全够用。
 *
 * 关键点：**入库切分规则和查询切分规则必须完全一致**，否则永远匹配不上。
 * 所以两边都调用这一个 [segment] 函数。
 */
object CjkTokenizer {

    /** 把文本中的 CJK 字符逐字用空格隔开；英文/数字保持原样，交给 unicode61 按词切 */
    fun segment(text: String): String {
        val sb = StringBuilder(text.length * 2)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isCjk(cp)) {
                sb.append(' ').appendCodePoint(cp).append(' ')
            } else {
                sb.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        // 多个连续空白压缩成一个，减少无意义的 token 分隔
        return sb.toString().trim().replace(Regex("""\s+"""), " ")
    }

    /**
     * 把用户输入转成 FTS5 MATCH 表达式。
     *
     * 规则：
     *  - 按空白拆成多个关键词，关键词之间是隐式 AND（FTS5 中空格连接的多个短语 = AND）；
     *  - 每个关键词切分后用双引号包成"短语"，防止用户输入里的 AND、OR、NOT、星号、括号等
     *    被 FTS5 当成语法解析 → 语法错误崩溃（这是线上真实踩坑点：搜 "c++" 直接 SQLiteException）；
     *  - 关键词内的双引号按 FTS5 规则转义成两个双引号；
     *  - 纯英文/数字关键词加前缀匹配 *：输入 "exo" 也能命中 "ExoPlayer"。
     *
     * @return null 表示没有有效关键词（例如只输入了标点），调用方应直接返回空结果
     */
    fun buildMatchQuery(userInput: String): String? {
        val terms = userInput.trim().split(Regex("""\s+"""))
            .map { it.filter { ch -> ch.isLetterOrDigit() || isCjk(ch.code) } } // 去掉标点和特殊符号
            .filter { it.isNotEmpty() }
        if (terms.isEmpty()) return null
        return terms.joinToString(" ") { term ->
            val seg = segment(term).replace("\"", "\"\"")
            val hasCjk = term.any { isCjk(it.code) }
            if (hasCjk) "\"$seg\"" else "\"$seg\"*"
        }
    }

    private fun isCjk(codePoint: Int): Boolean {
        val script = Character.UnicodeScript.of(codePoint)
        return script == Character.UnicodeScript.HAN ||
            script == Character.UnicodeScript.HIRAGANA ||
            script == Character.UnicodeScript.KATAKANA ||
            script == Character.UnicodeScript.HANGUL
    }
}
