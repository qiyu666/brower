package com.qiyu.browser.model

/** 一个模型供应商（OpenAI 兼容端点）。builtin=true 为内置，不可删除。 */
data class ModelProvider(
    val id: Long,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val builtin: Boolean = false,
    val price: Double = 0.0,       // 输入(prompt) 每 1M token 价格（0=不计费，可留空）
    val priceOut: Double = 0.0,    // 输出(completion) 每 1M token 价格（0=不计费，可留空）
    val priceCache: Double = 0.0,  // 输入缓存命中 每 1M token 价格（0=不计费，可留空）
    val priceHigh: Double = 0.0,        // 高峰期 输入价（0=不计高峰，可留空）
    val priceOutHigh: Double = 0.0,     // 高峰期 输出价
    val priceCacheHigh: Double = 0.0,   // 高峰期 缓存命中价
    val highPeakHour: Int = -1,         // 高峰起时（0-23，本地时）；<0 表示不计高峰
    val lowPeakHour: Int = -1,          // 空闲起时（0-23，本地时）；<0 表示不计
    val currency: String = "$",
    val maxContext: Int = 0        // 模型最大上下文（token）；0=未知（压缩时用默认值）
)
