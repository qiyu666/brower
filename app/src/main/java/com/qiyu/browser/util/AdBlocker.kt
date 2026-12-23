package com.qiyu.browser.util

import android.net.Uri

/**
 * 广告与追踪拦截块单（内嵌默认列表 + URL 路径模式）。
 * 命中 → [WebViewManager] 在 shouldInterceptRequest 里对子资源返回空响应（拦截）。
 * 仅拦"嵌入页面"的广告/追踪子资源，不拦你主动导航的主文档（避免把你访问的站点本身挡掉）。
 */
object AdBlocker {

    /** 常见广告/追踪域名（子域匹配：命中 .doubleclick.net、doubleclick.net 等）。 */
    private val AD_TRACK_DOMAINS = setOf(
        // 谷歌广告
        "googlesyndication.com", "googleadservices.com", "doubleclick.net", "google-analytics.com",
        "googletagmanager.com", "googletagservices.com", "googleadsserving.cn", "adsafeprotected.com",
        "admob.com", "adservice.google.com", "admeasurement.cn", "google.com/m/adsense",
        // 脸书/追踪
        "facebook.net", "fbsbx.com", "fbcdn.net", "facebook.com/tr", "connect.facebook.net",
        // 常见广告网络
        "adroll.com", "adform.net", "adform.com", "adocean.pl", "taboola.com", "outbrain.com",
        "criteo.com", "criteo.net", "pubmatic.com", "rubiconproject.com", "indexww.com", "openx.net",
        "openx.com", "media.net", "adcolony.com", "unityads.unity3d.com", "applovin.com", "moloco.com",
        "inmobi.com", "domob.com", "topon.com", "pangolin-sdk-toutiao.cn", "anythink.com",
        "mintedlabs.com", "admostream.com",
        // 追踪/指纹
        "scorecardresearch.com", "demdex.net", "bluekai.com", "lotame.com", "amobee.com",
        "doubleverify.com", "moatads.com", "quantserve.com", "hotjar.com", "mixpanel.com", "segment.com",
        "segment.io", "fullstory.com", "amplitude.com", "klaviyo.com", "branch.io", "branchmetrics.com",
        "kochava.com", "tenjin.io", "adjust.com", "appsflyer.com", "sentry.io", "nr-data.net",
        "mc.yandex.ru", "yastatic.net",
        // 国内常见
        "ad.qq.com", "pubads.gdt.qq.com", "tongji.qq.com", "ads.baidu.com", "cpro.baidu.com",
        "huitun.com", "union.360.cn", "go.39.net", "sinaads.com", "wanxiang.tv", "ad.cmul.com",
        "ad.wangsu.com", "ads.wpscdn.cn"
    )

    /** URL 路径/查询命中即拦（广告位、追踪像素等）。 */
    private val AD_TRACK_PATTERNS = listOf(
        "/ads/", "/ad/", "/banner", "/pixel", "/adsense", "/doubleclick", "/track", "/tracking",
        "/collect", "/ga.js", "/analytics", "/advert", "/sponsor", "adserver", "ad-slot", "adsbygoogle",
        "googleads", "adswizz", "taboola_load", "outbrain", "criteo.js"
    )

    private val LOWER_HOST_CACHE = HashMap<String, Boolean>()

    /** 该 URL 是否应拦截（广告/追踪）。主文档请勿调用（拦截只对子资源）。 */
    fun isBlocked(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        var host: String? = null
        try {
            val u = Uri.parse(url)
            host = u.host?.lowercase()
            if (host != null) {
                val v = hitDomain(host)
                if (v) return true
            }
        } catch (_: Exception) {
            // 非标准 URL：退化为纯文本路径模式匹配
        }
        val lower = url.lowercase()
        return AD_TRACK_PATTERNS.any { p -> lower.contains(p) }
    }

    private fun hitDomain(host: String): Boolean {
        LOWER_HOST_CACHE[host]?.let { return it }
        // 逐级父域匹配：a.b.doubleclick.net 命中 doubleclick.net
        var probe = host
        var hit = false
        while (probe.isNotEmpty()) {
            if (AD_TRACK_DOMAINS.contains(probe)) { hit = true; break }
            val dot = probe.lastIndexOf('.')
            if (dot <= 0) break
            probe = probe.substring(dot + 1)
        }
        LOWER_HOST_CACHE[host] = hit
        return hit
    }
}
