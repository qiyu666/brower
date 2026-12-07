package com.qiyu.browser.util

import android.os.Handler
import android.os.Looper
import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 后台搜索/读页：纯 HTTP（不走 WebView，避免老 WebView 加载/JS 问题）。
 * 搜索用 DuckDuckGo html 结果页解析，取不到再试 Bing；读页用 HTTP 拉 HTML 转纯文本段落。
 * onResult 一律主线程回调。
 */
class WebSearcher(@Suppress("UNUSED_PARAMETER") context: Context) {
    private val main = Handler(Looper.getMainLooper())

    data class Hit(val title: String, val url: String, val snippet: String = "")

    private val UA = "Mozilla/5.0 (Linux; Android 13; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    fun search(query: String, engine: String, limit: Int = 6, onResult: (List<Hit>) -> Unit) {
        Thread {
            // 国内网络优先 cn.bing.com（可通），再试 DuckDuckGo / www.bing.com
            val hits = runCatching { bingSearch("https://cn.bing.com/search?q=", query, limit) }.getOrDefault(emptyList())
                .ifEmpty { runCatching { ddgSearch(query, limit) }.getOrDefault(emptyList()) }
                .ifEmpty { runCatching { bingSearch("https://www.bing.com/search?q=", query, limit) }.getOrDefault(emptyList()) }
            main.post { onResult(hits) }
        }.apply { isDaemon = true }.start()
    }

    fun read(url: String, cap: Int = 8, onResult: (List<String>) -> Unit) {
        Thread {
            val paras = runCatching { htmlToParagraphs(httpGet(url), cap) }.getOrDefault(emptyList())
            main.post { onResult(paras) }
        }.apply { isDaemon = true }.start()
    }

    // ---- 搜索：DuckDuckGo html ----
    private fun ddgSearch(query: String, limit: Int): List<Hit> {
        val html = httpGet("https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(query, "UTF-8"))
        val out = ArrayList<Hit>()
        // 先抓标题链接
        val reA = Regex("""<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        for (m in reA.findAll(html)) {
            if (out.size >= limit) break
            val href = m.groupValues[1].replace("&amp;", "&")
            val u = uddg(href) ?: href
            if (!u.startsWith("http")) continue
            val title = stripTags(m.groupValues[2]).trim()
            if (title.length < 3 || out.any { it.url == u }) continue
            out.add(Hit(title, u))
        }
        // 附上 snippet（按顺序取 result__snippet，数量尽量与结果对齐）
        val snippets = Regex("""<a[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(html).map { stripTags(it.groupValues[1]).trim() }.toList()
        for (i in out.indices) if (i < snippets.size) out[i] = out[i].copy(snippet = snippets[i].take(300))
        return out
    }

    // ---- 搜索：Bing html（cn.bing.com / www.bing.com）----
    private fun bingSearch(baseUrl: String, query: String, limit: Int): List<Hit> {
        val html = httpGet(baseUrl + URLEncoder.encode(query, "UTF-8"))
        val out = ArrayList<Hit>()
        val hrefRe = Regex("""href="(https?://[^"]+)"""")
        val h2Re = Regex("""<h2[^>]*>(.*?)</h2>""", RegexOption.DOT_MATCHES_ALL)
        for (b in html.split(Regex("""class="b_algo""""))) {
            if (out.size >= limit) break
            var u: String? = null
            for (m in hrefRe.findAll(b)) {
                val cand = m.groupValues[1].replace("&amp;", "&")
                val host = runCatching { URL(cand).host.lowercase() }.getOrDefault("")
                if (host.contains("bing.com") || host.contains("microsoft")) continue
                u = cand; break
            }
            if (u == null) continue
            val title = stripTags(h2Re.find(b)?.groupValues?.get(1) ?: "").trim()
            if (title.length < 3 || out.any { it.url == u }) continue
            out.add(Hit(title, u))
        }
        return out
    }

    private fun httpGet(rawUrl: String): String {
        val conn = URL(rawUrl).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.requestMethod = "GET"
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml")
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        try {
            if (conn.responseCode !in 200..299) return ""
            return conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
        } finally { conn.disconnect() }
    }

    /** 从 DDG 的 //duckduckgo.com/l/?uddg=真实URL 里解出真实 URL。 */
    private fun uddg(href: String): String? {
        val i = href.indexOf("uddg=")
        if (i < 0) return null
        var v = href.substring(i + 5)
        val amp = v.indexOf('&'); if (amp >= 0) v = v.substring(0, amp)
        return try { URLDecoder.decode(v, "UTF-8") } catch (e: Exception) { v }
    }

    private fun stripTags(s: String): String =
        s.replace(Regex("(?is)<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .replace(Regex("\\s+"), " ").trim()

    /** HTML → 纯文本段落（去脚本/样式，按块级标签切段，过滤过短行）。 */
    private fun htmlToParagraphs(html: String, cap: Int): List<String> {
        var s = html
        s = s.replace(Regex("(?is)<script.*?</script>"), " ")
        s = s.replace(Regex("(?is)<style.*?</style>"), " ")
        s = s.replace(Regex("(?is)<(br|/p|/div|/li|/tr|/h[1-6]|/article|/section)[^>]*>"), "\n")
        s = s.replace(Regex("(?s)<[^>]+>"), " ")
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
        val out = ArrayList<String>()
        var total = 0
        for (line in s.split(Regex("\\n+"))) {
            val t = line.replace(Regex("[ \\t\\u00a0]+"), " ").trim()
            if (t.length < 20) continue
            out.add(t)
            total += t.length
            if (out.size >= cap || total > 9000) break
        }
        return out
    }
}
