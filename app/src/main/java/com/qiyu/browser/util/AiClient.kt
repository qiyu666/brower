package com.qiyu.browser.util

import com.qiyu.browser.model.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object AiClient {

    /** 拉取模型列表（IO 线程）。base 需为 OpenAI 兼容根地址（含 /v1）。 */
    suspend fun fetchModels(baseUrl: String, apiKey: String): List<String> =
        withContext(Dispatchers.IO) {
            val conn = URL(normalize(baseUrl) + "/models").openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.requestMethod = "GET"
            conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim())
            conn.setRequestProperty("Accept", "application/json")
            try {
                if (conn.responseCode != 200) throw IOException("HTTP " + conn.responseCode)
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val arr = json.optJSONArray("data") ?: JSONArray()
                val list = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val id = arr.optJSONObject(i)?.optString("id", "") ?: ""
                    if (id.isNotEmpty()) list.add(id)
                }
                list
            } finally {
                conn.disconnect()
            }
        }

    /** 拉取某模型的最大上下文（token）：GET /models，读目标模型 id 的 context_length/context_window/max_context/max_input_tokens；找不到返回 null。 */
    suspend fun fetchModelMaxContext(baseUrl: String, apiKey: String, model: String): Int? =
        withContext(Dispatchers.IO) {
            val conn = URL(normalize(baseUrl) + "/models").openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000; conn.readTimeout = 20_000
            conn.requestMethod = "GET"
            conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim())
            conn.setRequestProperty("Accept", "application/json")
            try {
                if (conn.responseCode != 200) return@withContext null
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val arr = json.optJSONArray("data") ?: JSONArray()
                val fields = arrayOf("context_length", "context_window", "max_context", "max_input_tokens", "max_tokens")
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "")
                    val m = o.optString("model", id)
                    val hit = (id == model || m == model || (model.isNotEmpty() && (id.contains(model) || m.contains(model))))
                    if (hit) { for (f in fields) { val v = o.optInt(f, 0); if (v > 0) return@withContext v } }
                }
                // 兑底：目标模型没列出但其它模型带 context 字段 → 取第一个
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    for (f in fields) { val v = o.optInt(f, 0); if (v > 0) return@withContext v }
                }
                null
            } catch (e: Exception) { null }
            finally { conn.disconnect() }
        }

    /** 流式对话：逐块回调 [onDelta]（正文）+ [onReasoning]（思考过程），返回全文；取消时抛 CancellationException。 */
    suspend fun streamChat(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<ChatMessage>,
        onDelta: (String) -> Unit,
        onReasoning: (String) -> Unit = { },
        onUsage: (prompt: Int, completion: Int, total: Int, cached: Int) -> Unit = { _, _, _, _ -> }
    ): String = withContext(Dispatchers.IO) {
        val conn = URL(normalize(baseUrl) + "/chat/completions").openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 120_000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim())
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Accept", "text/event-stream")

        val body = JSONObject().apply {
            put("model", model)
            put("stream", true)
            put("stream_options", JSONObject().put("include_usage", true))
            val ma = JSONArray()
            for (m in messages) {
                val obj = JSONObject()
                obj.put("role", m.role)
                val img = m.image
                if (img != null) {
                    val parts = JSONArray()
                    if (m.content.isNotBlank()) parts.put(JSONObject().put("type", "text").put("text", m.content))
                    parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", img)))
                    obj.put("content", parts)
                } else {
                    obj.put("content", m.content)
                }
                ma.put(obj)
            }
            put("messages", ma)
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }

        if (conn.responseCode != 200) {
            val err = try { conn.errorStream?.bufferedReader()?.readText().orEmpty() } catch (e: Exception) { "" }
            val msg = try {
                val j = JSONObject(err)
                j.optJSONObject("error")?.optString("message", err) ?: j.optString("message", err)
            } catch (e: Exception) { err }
            throw IOException("HTTP " + conn.responseCode + (if (msg.isNotBlank()) " " + msg.take(200) else ""))
        }

        val sb = StringBuilder()
        conn.inputStream.bufferedReader().use { reader ->
            var line = reader.readLine()
            while (line != null) {
                ensureActive()
                if (line.startsWith("data:")) {
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    try {
                        val obj = JSONObject(data)
                        // 用量统计：OpenAI 兼容在最后一帧带 usage（需 stream_options.include_usage）
                        obj.optJSONObject("usage")?.let { u ->
                            val p = u.optInt("prompt_tokens", 0)
                            val c = u.optInt("completion_tokens", 0)
                            val t = u.optInt("total_tokens", p + c)
                            // 缓存命中 token：OpenAI/DeepSeek 在 prompt_tokens_details.cached_tokens，兼容顶层 cached_tokens
                            val cachedDetails = u.optJSONObject("prompt_tokens_details")?.optInt("cached_tokens", 0) ?: 0
                            val cached = maxOf(cachedDetails, u.optInt("cached_tokens", 0), 0)
                            if (t > 0) onUsage(p, c, t, cached)
                        }
                        val deltaObj = obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                        if (deltaObj != null) {
                            // JSON null 会被 optString 强转成 "null"，必须用 isNull 过滤（否则思考区狂刷 null）
                            val r1 = if (deltaObj.isNull("reasoning_content")) "" else deltaObj.optString("reasoning_content", "")
                            val r2 = if (deltaObj.isNull("reasoning")) "" else deltaObj.optString("reasoning", "")
                            val reasoning = r1.ifEmpty { r2 }
                            if (reasoning.isNotEmpty() && reasoning != "null") onReasoning(reasoning)
                            val content = if (deltaObj.isNull("content")) "" else deltaObj.optString("content", "")
                            if (content.isNotEmpty() && content != "null") {
                                sb.append(content)
                                onDelta(content)
                            }
                        }
                    } catch (e: Exception) {
                        // 忽略单条格式错误
                    }
                }
                line = reader.readLine()
            }
        }
        sb.toString()
    }

    /** 各常用端点的预设模型（远端获取失败或无密钥时兜底）。 */
    /** 非流式单轮对话，返回正文（用于"让模型把用户问题转成搜索词"这类小调用）。 */
    suspend fun chatOnce(baseUrl: String, apiKey: String, model: String, messages: List<ChatMessage>): String =
        withContext(Dispatchers.IO) {
            val conn = URL(normalize(baseUrl) + "/chat/completions").openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim())
            conn.setRequestProperty("Content-Type", "application/json")
            val ma = JSONArray()
            for (m in messages) ma.put(JSONObject().put("role", m.role).put("content", m.content))
            val body = JSONObject().put("model", model).put("stream", false).put("messages", ma)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            try {
                if (conn.responseCode != 200) throw IOException("HTTP " + conn.responseCode)
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "") ?: ""
            } finally { conn.disconnect() }
        }

    /** 工具调用（OpenAI 兼容 tools / tool_calls）。 */
    data class ToolCall(val id: String, val name: String, val argsJson: String)
    data class LlmResult(val content: String, val toolCalls: List<ToolCall>)

    /** 非流式对话 + 工具调用（OpenAI 兼容）。[messages] 为原始 JSON（可含 assistant 的 tool_calls、role=tool 的结果）；[tools] 为空则退化为普通对话。 */
    suspend fun chatWithTools(
        baseUrl: String, apiKey: String, model: String,
        messages: List<JSONObject>, tools: List<JSONObject>,
        timeoutMs: Int = 120_000
    ): LlmResult = withContext(Dispatchers.IO) {
        val conn = URL(normalize(baseUrl) + "/chat/completions").openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000; conn.readTimeout = timeoutMs
        conn.requestMethod = "POST"; conn.doOutput = true
        conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim())
        conn.setRequestProperty("Content-Type", "application/json")
        val body = JSONObject().put("model", model).put("stream", false).put("messages", JSONArray(messages))
        if (tools.isNotEmpty()) body.put("tools", JSONArray(tools))
        try {
            if (conn.responseCode != 200) throw IOException("HTTP " + conn.responseCode)
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val msg = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message") ?: JSONObject()
            val rawC = if (msg.isNull("content")) "" else msg.optString("content", "")
            val content = if (rawC == "null") "" else rawC
            val calls = ArrayList<ToolCall>()
            val tcs = msg.optJSONArray("tool_calls")
            if (tcs != null) for (i in 0 until tcs.length()) {
                val o = tcs.optJSONObject(i) ?: continue
                val fn = o.optJSONObject("function")
                calls.add(ToolCall(o.optString("id", ""), fn?.optString("name", "") ?: "", fn?.optString("arguments", "") ?: ""))
            }
            LlmResult(content, calls)
        } catch (e: Exception) { LlmResult("", emptyList()) }
        finally { conn.disconnect() }
    }

    fun presetModels(baseUrl: String): List<String> {
        val u = baseUrl.lowercase()
        return when {
            u.contains("deepseek") -> listOf("deepseek-chat", "deepseek-reasoner")
            u.contains("dashscope") || u.contains("qwen") -> listOf("qwen-plus", "qwen-turbo", "qwen-max", "qwen-long")
            u.contains("openai") -> listOf("gpt-4o", "gpt-4o-mini", "gpt-4-turbo", "gpt-3.5-turbo")
            else -> emptyList()
        }
    }

    /** 归一化 base URL：去首尾空白与结尾斜杠。 */
    private fun normalize(baseUrl: String): String = baseUrl.trim().trimEnd('/')

    /** 归一化用户输入的接口地址：补 https://，并为已知云厂商补全 OpenAI 兼容后缀（deepseek/openai→/v1，dashscope→/compatible-mode/v1）。 */
    fun normalizeBaseUrl(input: String): String {
        var s = input.trim()
        if (s.isEmpty()) return s
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://" + s
        s = s.trimEnd('/')
        val host = s.substringAfter("://").substringBefore("/").substringBefore(":").lowercase()
        return when {
            host.contains("dashscope") -> if (s.endsWith("/compatible-mode/v1")) s else s + "/compatible-mode/v1"
            host.contains("deepseek") -> if (s.endsWith("/v1")) s else s + "/v1"
            host.contains("openai") -> if (s.endsWith("/v1")) s else s + "/v1"
            else -> s
        }
    }
}
