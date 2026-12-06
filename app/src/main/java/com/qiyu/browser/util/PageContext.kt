package com.qiyu.browser.util

/** 当前网页上下文：URL、标题、正文（已按段落切分并编号用列表下标 0..n-1）、选中文字。 */
data class PageContext(
    val url: String,
    val title: String,
    val paragraphs: List<String>,
    val selection: String = ""
) {
    /** 组装成给模型的用户消息：编号段落 + 选中文字 + 用户问题。 */
    fun buildPrompt(question: String): String {
        val sb = StringBuilder()
        sb.append("【网页上下文】\n")
        sb.append("URL: ").append(url).append('\n')
        sb.append("标题: ").append(title).append('\n')
        sb.append("正文（已编号，回答中引用某段时用 [n] 标注，n 为段落编号）：\n")
        if (paragraphs.isEmpty()) sb.append("（无正文）\n")
        paragraphs.forEachIndexed { i, p -> sb.append('[').append(i + 1).append("] ").append(p).append('\n') }
        if (selection.isNotBlank()) sb.append("选中文字: ").append(selection).append('\n')
        sb.append("用户问题: ").append(question)
        sb.append("\n请基于以上内容回答；引用某段正文时用 [n] 标注对应段落编号。")
        return sb.toString()
    }

    /** 是否属于「问这页」用户消息（用于渲染引用时定位来源）。 */
    fun isAskPage() = url.isNotEmpty()
}
