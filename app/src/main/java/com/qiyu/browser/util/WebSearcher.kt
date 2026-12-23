package com.qiyu.browser.util

import android.os.Handler
import android.os.Looper
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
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
            // 选“能纯 HTTP 稳定抓取”的解析器；Google/Baidu/Yahoo 的 SERP 纯 HTTP 常拿不到有效结果（JS/验证页），
            // 直接走可稳定抓取的 DuckDuckGo html 端点，保证结果与 query 相关而非“相关/热门”页脚链接。
            var hits = when (engine) {
                "bing" -> fetchBing(query, limit, "https://www.bing.com/search?q=", dbg)
                "duckduckgo" -> fetchDdg(query, limit, dbg)
                "google" -> { val g = fetchGoogle(query, limit, dbg); if (g.isNotEmpty()) g else fetchDdg(query, limit, dbg) }
                else -> fetchDdg(query, limit, dbg)   // baidu/yahoo/未知 → 可靠源
            }
            // 结果太少（<2）再兜底：DDG html → cn.bing
            if (hits.size < 2 && engine != "duckduckgo") { val d = fetchDdg(query, limit, dbg); if (d.size > hits.size) hits = d }
            if (hits.size < 2) { val b = fetchBing(query, limit, "https://cn.bing.com/search?q=", dbg); if (b.size > hits.size) hits = b }
            lastDebug = dbg.toString()
            main.post { onResult(hits) }
        }.apply { isDaemon = true }.start()
    }

    private fun fetchGoogle(query: String, limit: Int, dbg: StringBuilder): List<Hit> = runCatching {
        val html = httpGet(WebUtils.buildSearchUrl(query, "google"))
        val out = googleParse(html, limit)
        dbg.append("google:${html.length}b/${out.size} ")
        out
    }.getOrDefault(emptyList())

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

    /** 供 agent 工具循环同步调用：搜索（suspend 包装）。 */
    suspend fun searchSuspend(query: String, engine: String, limit: Int): List<Hit> {
        val d = CompletableDeferred<List<Hit>>()
        search(query, engine, limit) { hits -> d.complete(hits) }
        return d.await()
    }

    /** 供 agent 工具循环同步调用：读多页正文（suspend 包装）。 */
    suspend fun readPagesSuspend(urls: List<String>, capPer: Int): List<String> {
        val d = CompletableDeferred<List<String>>()
        readPages(urls, capPer) { paras -> d.complete(paras) }
        return d.await()
    }

    private fun fetchBing(query: String, limit: Int, baseUrl: String, dbg: StringBuilder): List<Hit> {
        val tag = if (baseUrl.contains("cn.")) "cn.bing" else "bing"
        val r = runCatching {
            val html = httpGet(baseUrl + URLEncoder.encode(query, "UTF-8"))
            val out = bingParse(html, limit)
            dbg.append("$tag:${html.length}b/${out.size} ")
            out
        }
        return r.getOrDefault(emptyList())
    }

    private fun fetchDdg(query: String, limit: Int, dbg: StringBuilder): List<Hit> {
        val r = runCatching {
            val html = httpGet("https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(query, "UTF-8"))
            val out = ddgParse(html, limit)
            dbg.append("ddg:${html.length}b/${out.size} ")
            out
        }
        return r.getOrDefault(emptyList())
    }

    /** Bing 结果：只解析 b_algo 有机结果块（不做通用全页链接兑底，避免抓到“相关/热门”无关链接；抓不到交给 DDG 兜底）。 */
    private fun bingParse(html: String, limit: Int): List<Hit> {
        val out = ArrayList<Hit>()
        val hrefRe = Regex("""href="(https?://[^"]+)"""")
        val h2Re = Regex("""<h2[^>]*>(.*?)</h2>""", RegexOption.DOT_MATCHES_ALL)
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
        return out
    }

    /** Google 有机结果：<a href=真实URL> 直接包 <h3>标题</h3>（纯 HTTP 常拿到验证/同意页 → 多为 0，交给 DDG 兜底）。 */
    private fun googleParse(html: String, limit: Int): List<Hit> {
        val out = ArrayList<Hit>()
        val reA = Regex("""<a[^>]*href="(https?://[^"]+)"[^>]*>\s*<h3[^>]*>(.*?)</h3>""", RegexOption.DOT_MATCHES_ALL)
        for (m in reA.findAll(html)) {
            if (out.size >= limit) break
            val u = decode(m.groupValues[1])
            if (!isRealLink(u)) continue
            val title = cleanText(m.groupValues[2])
            if (title.length < 3 || out.any { it.url == u }) continue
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
        repeat(2) { attempt ->
            var conn: HttpURLConnection? = null
            try {
                conn = URL(rawUrl).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 12000
                conn.readTimeout = 18000
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", UA)
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml")
                conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                if (conn.responseCode in 200..299) {
                    val t = runCatching { conn.inputStream.bufferedReader(Charsets.UTF_8).readText() }.getOrDefault("")
                    if (t.isNotBlank()) return t
                }
            } catch (e: Exception) {
                // 首次抓取失败（慢/瞬时抖动/被拦）→ 下方延时重试
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
            if (attempt == 0) runCatching { Thread.sleep(2000) }   // 隔 2 秒再试一次
        }
        return ""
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
    private fun deEntities(x: String): String = x
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&#34;", "\"")

    private fun htmlToParagraphs(html: String, cap: Int): List<String> {
        // 先抽 title / meta description 等元信息（SPA/JS 渲染站也能拿到一句概括）
        val heads = ArrayList<String>()
        Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)?.trim()?.let { if (it.length >= 3) heads.add(deEntities(it)) }
        Regex("(?is)<meta\\b[^>]*>").findAll(html).forEach { m ->
            val tag = m.value
            val key = Regex("(?is)(?:name|property)\\s*=\\s*[\"']([^\"']+)[\"']").find(tag)?.groupValues?.get(1)?.lowercase() ?: ""
            if (key == "description" || key == "og:description" || key == "og:title" || key == "keywords") {
                Regex("(?is)content\\s*=\\s*[\"']([^\"']*)[\"']").find(tag)?.groupValues?.get(1)?.trim()?.let { if (it.length >= 4) heads.add(deEntities(it)) }
            }
        }
        var s = html
        s = s.replace(Regex("(?is)<script.*?</script>"), " ")
        s = s.replace(Regex("(?is)<style.*?</style>"), " ")
        s = s.replace(Regex("(?is)<link[^>]*>"), " ")
        s = s.replace(Regex("(?is)<meta[^>]*>"), " ")
        s = s.replace(Regex("(?is)<(br|/p|/div|/li|/tr|/h[1-6]|/article|/section|/title)[^>]*>"), "\n")
        s = s.replace(Regex("(?s)<[^>]*>"), " ")
        s = deEntities(s)
        val out = ArrayList<String>()
        var total = 0
        for (h in heads.distinct()) { out.add(h); total += h.length; if (out.size >= cap) return out }
        for (line in s.split(Regex("\\n+"))) {
            val t = line.replace(Regex("[ \\t\\u00a0]+"), " ").trim()
            if (t.length < 20) continue
            out.add(t); total += t.length
            if (out.size >= cap || total > 9000) break
        }
        return out
    }
}
