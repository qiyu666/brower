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
    val currency: String = "$"
)
