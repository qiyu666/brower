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

    fun search(query: String, engine: String, limit: Int = 6, onResult: (List<Hit>) -> Unit) {
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val wv = WebView(appCtx)
        wv.settings.javaScriptEnabled = true
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (!done.compareAndSet(false, true)) return
                view.evaluateJavascript(EXTRACT_JS) { json ->
                    wv.destroy()
                    main.post { onResult(parse(json, limit)) }
                }
            }
            override fun onReceivedError(view: WebView, errorCode: Int, description: String?, failingUrl: String?) {
                if (done.compareAndSet(false, true)) {
                    main.post { onResult(emptyList()) }
                }
            }
        }
        // 兜底超时
        main.postDelayed({
            if (done.compareAndSet(false, true)) {
                runCatching { wv.destroy() }
                onResult(emptyList())
            }
        }, 15000)
        wv.loadUrl(WebUtils.buildSearchUrl(query, engine))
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
        /** 提取搜索结果：{t:标题, u:链接, s:摘要}。跳过引擎自身域、过短标题、重复项。 */
        private const val EXTRACT_JS = """
        (function(){var out=[];var seen={};var ls=document.querySelectorAll('a[href]');for(var i=0;i<ls.length&&out.length<12;i++){var a=ls[i];var u=a.href||'';if(!/^https?:/i.test(u))continue;var host=(u.split('/')[2]||'').toLowerCase();if(/(google|gstatic|bing\.com|microsoft|baidu\.com|baidu\.cn|duckduckgo|yahoo|search\.)/.test(host))continue;var t=(a.innerText||a.textContent||'').trim().replace(/\s+/g,' ');if(t.length<6||t.length>160)continue;var hu=u.split('/')[2]||'';if(hu.length<4)continue;if(seen[hu+'|'+t])continue;seen[hu+'|'+t]=1;var sn='';var p=a.parentElement;var d=0;while(p&&d<4){var s2=(p.innerText||'').trim().replace(/\s+/g,' ');if(s2.length>t.length+20){sn=s2;break;}p=p.parentElement;d++;}out.push({t:t,u:u,s:sn.slice(0,300)});}return JSON.stringify(out);})()
        """
    }
}
