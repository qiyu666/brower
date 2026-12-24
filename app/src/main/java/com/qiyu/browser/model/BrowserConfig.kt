package com.qiyu.browser.model

data class BrowserConfig(
    val homePage: String = "",
    val searchEngine: String = "google",
    val fontSize: Int = 100,
    val darkMode: String = "auto",
    val dataSaver: Boolean = false,
    val autoPlayVideos: Boolean = false,
    val blockPopups: Boolean = true,
    val blockAds: Boolean = true,
    val language: String = "en",
    val useDesktopMode: Boolean = false,
    val downloadDir: String = "default",
    val aiBaseUrl: String = "",
    val aiApiKey: String = "",
    val aiModel: String = "",
    val aiContainerExec: Boolean = false
)
