package com.qiyu.browser.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * 后台搜索：开一个隐藏 WebView 加载【用户配置的搜索引擎】结果页，取前 N 条（标题/链接/摘要）。
 * 无需 API key，走真实浏览器，能处理 JS 渲染的引擎。onResult 主线程回调。
 */
class WebSearcher(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val appCtx = context.applicationContext

    data class Hit(val title: String, val url: String, val snippet: String = "")

    /** 读取一个网页的正文（后台 WebView 加载 + 抽主内容，按段落切分、截断）。onResult 主线程。 */
    fun read(url: String, cap: Int = 8, onResult: (List<String>) -> Unit) {
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val wv = WebView(appCtx)
        wv.settings.javaScriptEnabled = true
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, loadedUrl: String) {
                if (!done.compareAndSet(false, true)) return
                view.evaluateJavascript(READ_TEXT_JS) { json ->
                    wv.destroy()
                    main.post { onResult(parseParagraphs(json, cap)) }
                }
            }
            override fun onReceivedError(view: WebView, errorCode: Int, description: String?, failingUrl: String?) {
                if (done.compareAndSet(false, true)) main.post { onResult(emptyList()) }
            }
        }
        main.postDelayed({ if (done.compareAndSet(false, true)) { runCatching { wv.destroy() }; onResult(emptyList()) } }, 20000)
        wv.loadUrl(url)
    }

    private fun parseParagraphs(json: String?, cap: Int): List<String> {
        var s = json?.trim() ?: return emptyList()
        if (s.isEmpty()) return emptyList()
        if (s.startsWith("\"")) { try { s = org.json.JSONArray("[" + s + "]").optString(0) } catch (e: Exception) { return emptyList() } }
        return try {
            val arr = org.json.JSONArray(s)
            val out = ArrayList<String>()
            var total = 0
            for (i in 0 until arr.length()) {
                val p = arr.optString(i).trim()
                if (p.length < 4) continue
                out.add(p)
                total += p.length
                if (out.size >= cap || total > 9000) break
            }
            out
        } catch (e: Exception) { emptyList() }
    }

    fun search(query: String, engine: String, limit: Int = 6, onResult: (List<Hit>) -> Unit) {
        // 先用用户配置的引擎扫；抽不到结果就用 DuckDuckGo HTML 兑底（服务端渲染、好抽）
        searchUrl(WebUtils.buildSearchUrl(query, engine), limit) { hits ->
            if (hits.isNotEmpty()) onResult(hits)
            else searchUrl("https://html.duckduckgo.com/html/?q=" + java.net.URLEncoder.encode(query, "UTF-8"), limit, onResult)
        }
    }

    /** 加载任意搜索结果页 URL 并抽取结果。 */
    private fun searchUrl(url: String, limit: Int, onResult: (List<Hit>) -> Unit) {
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val wv = WebView(appCtx)
        runCatching {
            wv.settings.javaScriptEnabled = true
            wv.settings.userAgentString = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
        }
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, u: String) {
                if (!done.compareAndSet(false, true)) return
                view.evaluateJavascript(EXTRACT_JS) { json -> wv.destroy(); main.post { onResult(parse(json, limit)) } }
            }
            override fun onReceivedError(view: WebView, errorCode: Int, description: String?, failingUrl: String?) {
                if (done.compareAndSet(false, true)) main.post { onResult(emptyList()) }
            }
        }
        main.postDelayed({ if (done.compareAndSet(false, true)) { runCatching { wv.destroy() }; onResult(emptyList()) } }, 15000)
        wv.loadUrl(url)
    }

    private fun parse(json: String?, limit: Int): List<Hit> {
        var s = json?.trim() ?: return emptyList()
        if (s.isEmpty()) return emptyList()
        if (s.startsWith("\"")) {
            try { s = org.json.JSONArray("[" + s + "]").optString(0) } catch (e: Exception) { return emptyList() }
        }
        return try {
            val arr = org.json.JSONArray(s)
            (0 until minOf(arr.length(), limit)).map { i ->
                val o = arr.getJSONObject(i)
                Hit(o.optString("t"), o.optString("u"), o.optString("s"))
            }
        } catch (e: Exception) { emptyList() }
    }

    companion object {
        /** 提取网页主正文为段落数组（正文区 innerText 按双空行切）。 */
        private const val READ_TEXT_JS = """
        (function(){try{var r=document.querySelector('article')||document.querySelector('main')||document.body;var t=(r.innerText||'').replace(/[ \t]+/g,' ');var ps=t.split(/\n\n+/).map(function(x){return x.trim()}).filter(function(x){return x.length>15});return JSON.stringify(ps.slice(0,40));}catch(e){return JSON.stringify([]);}})()
        """

        private const val EXTRACT_JS = """
        (function(){var out=[],seen={};
        function real(h){try{var u=new URL(h,location.href);var p=u.searchParams;var c=p.get('q')||p.get('url')||p.get('uddg')||p.get('target')||p.get('u');if(c&&/^https?:\/\//i.test(c))return c;return u.href;}catch(e){return h;}}
        var ls=document.querySelectorAll('a[href]');
        for(var i=0;i<ls.length&&out.length<12;i++){var a=ls[i];var u=real(a.href||'');if(!/^https?:\/\//i.test(u))continue;var host='';try{host=new URL(u).host.toLowerCase();}catch(e){continue;}if(/(^|\.)(google\.[a-z.]+|googleusercontent\.com|gstatic\.com|googleadservices\.com|bing\.com|microsoft\.com|baidu\.com|bdstatic\.com|duckduckgo\.com|yahoo\.com|c\.bing\.net)$/.test(host))continue;var t=(a.innerText||a.textContent||a.title||'').trim().replace(/\s+/g,' ');if(t.length<6||t.length>200)continue;if(seen[u])continue;seen[u]=1;var sn='',p=a.parentElement,d=0;while(p&&d<4){var s2=(p.innerText||'').trim().replace(/\s+/g,' ');if(s2.length>t.length+20){sn=s2;break;}p=p.parentElement;d++;}out.push({t:t,u:u,s:sn.slice(0,300)});}
        return JSON.stringify(out);})()
        """
    }
}
