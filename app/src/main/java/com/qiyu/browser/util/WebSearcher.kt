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
 * 国内优先 cn.bing.com，再 DuckDuckGo / www.bing.com；读页 HTTP 拉 HTML 转文本段落。
 * lastDebug 记录各引擎命中情况，供 UI 诊断。onResult 主线程回调。
 */
class WebSearcher(@Suppress("UNUSED_PARAMETER") context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val UA = "Mozilla/5.0 (Linux; Android 13; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    var lastDebug = ""

    data class Hit(val title: String, val url: String, val snippet: String = "")

    fun search(query: String, engine: String, limit: Int = 6, onResult: (List<Hit>) -> Unit) {
        Thread {
            val dbg = StringBuilder()
            // 1) 用户设置的引擎（buildSearchUrl 构造 URL，通用解析）
            var hits = engineSearch(query, engine, limit, dbg)
            // 2) 取不到再兜底：DuckDuckGo html → cn.bing
            if (hits.isEmpty()) { val h = tryDdg(query, limit, dbg); if (h.isNotEmpty()) hits = h }
            if (hits.isEmpty()) { val h = tryBing("cn.bing", "https://cn.bing.com/search?q=", query, limit, dbg); if (h.isNotEmpty()) hits = h }
            lastDebug = dbg.toString()
            main.post { onResult(hits) }
        }.apply { isDaemon = true }.start()
    }

    /** 用用户选的引擎构造搜索 URL 并抓取解析（引擎 HTML 解析不了会拿到 0，由后续兜底接手）。 */
    private fun engineSearch(query: String, engine: String, limit: Int, dbg: StringBuilder): List<Hit> {
        val url = WebUtils.buildSearchUrl(query, engine)
        return runCatching {
            val html = httpGet(url)
            val out = bingParse(html, limit)
            dbg.append("$engine:${html.length}b/${out.size} ")
            out
        }.getOrDefault(emptyList())
    }

    fun read(url: String, cap: Int = 8, onResult: (List<String>) -> Unit) {
        Thread {
            val paras = runCatching { htmlToParagraphs(httpGet(url), cap) }.getOrDefault(emptyList())
            main.post { onResult(paras) }
        }.apply { isDaemon = true }.start()
    }

    /** 抓取多页正文（前 N 条结果页）合并返回，避开“第 1 条不相关”。 */
    fun readPages(urls: List<String>, capPer: Int = 5, onResult: (List<String>) -> Unit) {
        Thread {
            val all = ArrayList<String>()
            for (u in urls) {
                val paras = runCatching { htmlToParagraphs(httpGet(u), capPer) }.getOrDefault(emptyList())
                for (p in paras) all.add(p)
            }
            main.post { onResult(all.take(capPer * urls.size)) }
        }.apply { isDaemon = true }.start()
    }

    private fun tryBing(tag: String, baseUrl: String, query: String, limit: Int, dbg: StringBuilder): List<Hit> {
        val r = runCatching {
            val html = httpGet(baseUrl + URLEncoder.encode(query, "UTF-8"))
            val out = bingParse(html, limit)
            dbg.append("$tag:${html.length}b/${out.size} ")
            out
        }
        return r.getOrDefault(emptyList())
    }

    private fun tryDdg(query: String, limit: Int, dbg: StringBuilder): List<Hit> {
        val r = runCatching {
            val html = httpGet("https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(query, "UTF-8"))
            val out = ddgParse(html, limit)
            dbg.append("ddg:${html.length}b/${out.size} ")
            out
        }
        return r.getOrDefault(emptyList())
    }

    /** Bing 结果：先按 b_algo 块解析，空则用通用 <a href=真实URL> 兜底。 */
    private fun bingParse(html: String, limit: Int): List<Hit> {
        val out = ArrayList<Hit>()
        val hrefRe = Regex("""href="(https?://[^"]+)"""")
        val h2Re = Regex("""<h2[^>]*>(.*?)</h2>""", RegexOption.DOT_MATCHES_ALL)
        // 1) b_algo 块
        for (b in html.split(Regex("""class="b_algo""""))) {
            if (out.size >= limit) break
            var u: String? = null
            for (m in hrefRe.findAll(b)) {
                val cand = decode(m.groupValues[1])
                if (!isRealLink(cand)) continue
                u = cand; break
            }
            if (u == null) continue
            val title = cleanText(h2Re.find(b)?.groupValues?.get(1) ?: "")
            if (title.length < 3 || out.any { it.url == u }) continue
            out.add(Hit(title, u))
        }
        if (out.isNotEmpty()) return out
        // 2) 通用：整页 <a href=真实URL>TEXT</a>
        val reA = Regex("""<a[^>]*href="(https?://[^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        for (m in reA.findAll(html)) {
            if (out.size >= limit) break
            val u = decode(m.groupValues[1])
            if (!isRealLink(u)) continue
            val title = cleanText(m.groupValues[2])
            if (title.length < 4 || out.any { it.url == u }) continue
            out.add(Hit(title, u))
        }
        return out
    }

    /** DuckDuckGo html：result__a（uddg 解包）。 */
    private fun ddgParse(html: String, limit: Int): List<Hit> {
        val out = ArrayList<Hit>()
        val reA = Regex("""<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        for (m in reA.findAll(html)) {
            if (out.size >= limit) break
            val href = m.groupValues[1].replace("&amp;", "&")
            val u = uddg(href) ?: href
            if (!isRealLink(u)) continue
            val title = cleanText(m.groupValues[2])
            if (title.length < 3 || out.any { it.url == u }) continue
            out.add(Hit(title, u))
        }
        return out
    }

    private fun isRealLink(u: String): Boolean {
        if (!u.startsWith("http")) return false
        val host = runCatching { URL(u).host.lowercase() }.getOrDefault("")
        val skip = listOf("bing.com", "microsoft", "duckduckgo.com", "google", "javascript")
        if (skip.any { host.contains(it) }) return false
        if (Regex("""\.(css|js|png|jpe?g|gif|svg|ico|woff2?)$""").containsMatchIn(u)) return false
        return host.isNotEmpty()
    }

    private fun httpGet(rawUrl: String): String {
        val conn = URL(rawUrl).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 12000
        conn.readTimeout = 18000
        conn.requestMethod = "GET"
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml")
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        try {
            if (conn.responseCode !in 200..299) return ""
            return conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
        } catch (e: Exception) {
            return ""
        } finally { conn.disconnect() }
    }

    private fun uddg(href: String): String? {
        val i = href.indexOf("uddg=")
        if (i < 0) return null
        var v = href.substring(i + 5)
        val amp = v.indexOf('&'); if (amp >= 0) v = v.substring(0, amp)
        return try { URLDecoder.decode(v, "UTF-8") } catch (e: Exception) { v }
    }

    private fun decode(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
    private fun cleanText(s: String) =
        s.replace(Regex("(?is)<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
            .replace(Regex("\\s+"), " ").trim()

    /** HTML → 纯文本段落。 */
    private fun htmlToParagraphs(html: String, cap: Int): List<String> {
        var s = html
        s = s.replace(Regex("(?is)<script.*?</script>"), " ")
        s = s.replace(Regex("(?is)<style.*?</style>"), " ")
        s = s.replace(Regex("(?is)<(br|/p|/div|/li|/tr|/h[1-6]|/article|/section)[^>]*>"), "\n")
        s = s.replace(Regex("(?s)<[^>]+>"), " ")
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
        val out = ArrayList<String>(); var total = 0
        for (line in s.split(Regex("\\n+"))) {
            val t = line.replace(Regex("[ \\t\\u00a0]+"), " ").trim()
            if (t.length < 20) continue
            out.add(t); total += t.length
            if (out.size >= cap || total > 9000) break
        }
        return out
    }
}
