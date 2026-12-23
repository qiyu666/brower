package com.qiyu.browser.util

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.CompletableDeferred

/**
 * 用（离屏）WebView 渲染抓取 URL 的正文——JS/SPA 站点（如 Marginalia 博客、JS 导航页）也能拿到渲染后的文本。
 * 纯 HTTP 抓这类站只有标题/占位符；WebView 跑完 JS 才有正文。
 * 为逼渲染进程启动，把 1×1 的 WebView 挂到一个 1×1 窗口上（WindowManager）；附加失败则退回未附加模式（多数设备仍可渲染）。
 */
class JsPageReader(context: Context) {
    private val ctx = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var wv: WebView? = null
    private var attachedHost: FrameLayout? = null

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
                userAgentString =
                    "Mozilla/5.0 (Linux; Android 13; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            }
            wv = this
        }
        return ex
    }

    /** 把离屏 WebView 挂到 1×1 窗口，逼渲染器初始化（失败则不挂，未附加 WebView 仍可能工作）。 */
    private fun attachWindow() {
        if (attachedHost != null) return
        runCatching {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val host = FrameLayout(ctx)
            host.addView(wv!!, 1, 1)
            val lp = WindowManager.LayoutParams(
                1, 1,
                WindowManager.LayoutParams.TYPE_APPLICATION,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            )
            wm.addView(host, lp)
            attachedHost = host
        }
    }

    /** 在后台（任意线程）抓取 URL，返回 (标题, 渲染后正文)。WebView 渲染约 3.5 秒取正文；失败/超时正文为空。 */
    suspend fun fetch(url: String, timeoutMs: Long = 10000): Pair<String, String> {
        val d = CompletableDeferred<Pair<String, String>>()
        try {
            main.post {
                val v = ensureWv()
                attachWindow()
                v.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
                    override fun onPageFinished(view: WebView?, u: String?) {
                        main.postDelayed({
                            if (!d.isCompleted) {
                                v.evaluateJavascript(EXTRACT_JS) { raw ->
                                    if (!d.isCompleted) main.post { if (!d.isCompleted) d.complete(parse(raw)) }
                                }
                            }
                        }, 3500)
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
