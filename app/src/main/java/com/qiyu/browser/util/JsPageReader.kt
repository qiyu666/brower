package com.qiyu.browser.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred

/**
 * 用（离屏）WebView 渲染抓取 URL 的正文——JS/SPA 站点也能拿到渲染后的文本（纯 HTTP 抓不到的那种）。
 * 例：aiit.cc.cd 这类"个人导航页"的链接是 JS 动态加载的，纯 HTTP 只拿到标题/占位符；WebView 渲染后 body 才有内容。
 * 失败/超时 → 返回 (title, "")，调用方据此回退到纯 HTTP。
 */
class JsPageReader(context: Context) {
    private val ctx = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var wv: WebView? = null

    /** 提取渲染后正文：{t:标题, x:body 文本(≤12000 字符)}。 */
    private val EXTRACT_JS = """
        (function(){try{
          var b=document.body;
          var x=(b&&(b.innerText||b.textContent)||'').replace(/[\\r\\n\\t]+/g,' ').replace(/\\s{2,}/g,' ').trim();
          return JSON.stringify({t:document.title,x:x.substring(0,12000)});
        }catch(e){return 'null';}})()
    """.trimIndent()

    private fun ensureWv(): WebView {
        val ex = wv ?: WebView(ctx).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                cacheMode = WebSettings.LOAD_NORMAL
                userAgentString = "Mozilla/5.0 (Linux; Android 13; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            }
            wv = this
        }
        return ex
    }

    /** 在后台（任意线程）抓取 URL，返回 (标题, 正文)。WebView 渲染约 3 秒取正文；失败/超时正文为空。 */
    suspend fun fetch(url: String, timeoutMs: Long = 9000): Pair<String, String> {
        val d = CompletableDeferred<Pair<String, String>>()
        try {
            main.post {
                val v = ensureWv()
                v.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
                    override fun onPageFinished(view: WebView?, u: String?) {
                        main.postDelayed({
                            if (!d.isCompleted) {
                                v.evaluateJavascript(EXTRACT_JS) { raw ->
                                    if (!d.isCompleted) {
                                        val (t, x) = parse(raw)
                                        main.post { if (!d.isCompleted) d.complete(t to x) }
                                    }
                                }
                            }
                        }, 3000)   // 等 JS 渲染
                    }
                }
                v.loadUrl(url)
                main.postDelayed({ if (!d.isCompleted) d.complete("" to "") }, timeoutMs)
            }
        } catch (e: Exception) {
            return "" to ""
        }
        return runCatching { d.await() }.getOrDefault("" to "")
    }

    private fun parse(raw: String?): Pair<String, String> {
        if (raw.isNullOrBlank() || raw == "null") return "" to ""
        return try {
            val o = org.json.JSONObject(raw)
            o.optString("t") to o.optString("x")
        } catch (e: Exception) { "" to raw }
    }
}
