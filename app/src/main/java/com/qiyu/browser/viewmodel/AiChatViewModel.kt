package com.qiyu.browser.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.qiyu.browser.NovaBrowserApp
import com.qiyu.browser.model.AiMessage
import com.qiyu.browser.model.ChatMessage
import com.qiyu.browser.model.Conversation
import com.qiyu.browser.model.ModelProvider
import com.qiyu.browser.util.AiClient
import com.qiyu.browser.util.AppStrings
import com.qiyu.browser.util.WebSearcher
import com.qiyu.browser.util.JsPageReader
import com.qiyu.browser.util.ContainerEngine
import org.json.JSONArray
import org.json.JSONObject
import com.qiyu.browser.data.local.UsageStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AiChatViewModel(application: Application) : AndroidViewModel(application) {

    private val settings = (application as NovaBrowserApp).settingsRepository
    private val conv = (application as NovaBrowserApp).conversationRepository
    private val usageDao = (application as NovaBrowserApp).database.usageStatsDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    val conversations: StateFlow<List<Conversation>> = _conversations

    private val _currentId = MutableStateFlow<Long?>(null)
    val currentId: StateFlow<Long?> = _currentId

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages

    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText

    private val _streamingReasoning = MutableStateFlow("")
    val streamingReasoning: StateFlow<String> = _streamingReasoning

    private val _streaming = MutableStateFlow(false)
    val streaming: StateFlow<Boolean> = _streaming

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching
    private val _searchMode = MutableStateFlow(false)   // 搜索模式：开时才联网搜索；关=纯 AI 对话
    val searchMode: StateFlow<Boolean> = _searchMode
    fun toggleSearchMode() { _searchMode.value = !_searchMode.value }

    // Agnes 模式：AI 可在选定容器里 读/写/删文件 + 执行命令 + 起/停常驻服务。
    private val _agenticMode = MutableStateFlow(false)
    val agenticMode: StateFlow<Boolean> = _agenticMode
    /** 三态模式：0=AI对话 1=联网搜索 2=Agnes。 */
    fun setAiMode(mode: Int) {
        _agenticMode.value = (mode == 2)
        _searchMode.value = (mode == 1)
    }
    fun setAgenticMode(on: Boolean) {
        _agenticMode.value = on
        if (on) _searchMode.value = false
    }

    /** “AI 可在容器执行命令”开关是否开。 */
    fun isContainerExecEnabled() = settings.config.value.aiContainerExec

    // 用户在 AI 界面选中的“已连接”容器；非空时 AI 在该容器直接执行命令。
    private val _aiContainerKey = MutableStateFlow<String?>(null)
    val aiContainerKey: StateFlow<String?> = _aiContainerKey
    fun setAiContainerKey(key: String?) { _aiContainerKey.value = key }
    /** 可选的容器实例（键, 显示名），供 AI 界面选择。 */
    fun availableContainers(): List<Pair<String, String>> = containerEngine.listContainers()

    private var job: Job? = null

    val providers: StateFlow<List<ModelProvider>> = settings.providers
    val activeProviderId: StateFlow<Long> = settings.activeProviderId
    val activeProvider: StateFlow<ModelProvider?> =
        settings.providers.combine(settings.activeProviderId) { list, id -> list.find { it.id == id } }
            .stateIn(scope, SharingStarted.Eagerly, null)

    init {
        scope.launch { conv.observeConversations().collect { _conversations.value = it } }
        scope.launch {
            _currentId.flatMapLatest { cid ->
                val base: Flow<List<AiMessage>> = if (cid == null) emptyFlow() else conv.observeMessages(cid)
                base.map { list -> list.map { ChatMessage(it.role, it.content, it.image, it.reasoning, it.sources, it.id) } }
            }.collect { _messages.value = it }
        }
        scope.launch {
            val list = conv.observeConversations().first()
            _currentId.value = if (list.isEmpty()) newId() else list.first().id
        }
    }

    private suspend fun newId(): Long = conv.insertConversation(Conversation(title = AppStrings.t("ai_new_chat")))

    fun effectiveProvider(): ModelProvider? =
        settings.providers.value.find { it.id == settings.activeProviderId.value }

    fun isConfigured(): Boolean {
        val p = effectiveProvider()
        return p != null && p.baseUrl.isNotBlank() && p.model.isNotBlank()
    }

    fun activeModelName(): String =
        effectiveProvider()?.let { it.name + " · " + it.model } ?: settings.config.value.aiModel

    fun switchProvider(id: Long) {
        stop()
        settings.setActiveProvider(id)
        settings.syncGlobalFromProvider(id)
    }

    fun setProviderModel(providerId: Long, model: String) {
        val p = settings.providers.value.find { it.id == providerId } ?: return
        settings.upsertProvider(p.copy(model = model))
    }

    fun addProvider(name: String, baseUrl: String, apiKey: String, model: String) {
        val id = System.currentTimeMillis()
        val u = AiClient.normalizeBaseUrl(baseUrl)
        settings.upsertProvider(ModelProvider(id, name.ifBlank { "自定义" }, u, apiKey, model, false))
        settings.setActiveProvider(id)
    }

    /** 同供应商下的多个模型条目（同 baseUrl）；用于“切换同供应商模型”。 */
    fun providerModels(providerId: Long): List<ModelProvider> {
        val src = settings.providers.value.find { it.id == providerId } ?: return emptyList()
        if (src.baseUrl.isBlank()) return listOf(src)
        return settings.providers.value.filter { it.baseUrl == src.baseUrl }
    }

    /** 在指定供应商下新增一个模型条目并切为激活，返回新条目 id。 */
    fun addModel(providerId: Long, model: String) {
        val id = settings.addModelToProvider(providerId, model)
        if (id != 0L) settings.setActiveProvider(id)
    }

    fun deleteProvider(id: Long) {
        settings.deleteProvider(id)
    }

    fun fetchModels(provider: ModelProvider, onResult: (List<String>) -> Unit, onError: (String) -> Unit) {
        scope.launch {
            try { onResult(AiClient.fetchModels(provider.baseUrl, provider.apiKey)) }
            catch (e: Exception) {
                val preset = AiClient.presetModels(provider.baseUrl)
                if (preset.isNotEmpty()) onResult(preset) else onError(e.message ?: AppStrings.t("ai_error"))
            }
        }
    }

    fun newConversation() {
        stop()
        scope.launch { _currentId.value = newId() }
    }

    fun switchConversation(id: Long) {
        if (_currentId.value == id) return
        stop()
        _currentId.value = id
    }

    fun deleteConversation(id: Long) {
        stop()
        scope.launch {
            conv.deleteConversation(id)
            if (_currentId.value == id) {
                val rest = conv.observeConversations().first().filter { it.id != id }
                _currentId.value = rest.firstOrNull()?.id ?: newId()
            }
        }
    }

    fun send(text: String, image: String? = null, context: String = "") {
        val t = text.trim()
        if ((t.isEmpty() && image == null) || _streaming.value || !isConfigured()) return
        _error.value = null
        val p = effectiveProvider() ?: return
        _streaming.value = true
        _streamingText.value = ""
        _streamingReasoning.value = context   // web 搜索过程先显示在“思考过程”面板
        job = scope.launch {
            val cid = _currentId.value ?: newId().also { _currentId.value = it }
            val isFirst = conv.getMessages(cid).isEmpty()
            conv.addMessage(AiMessage(conversationId = cid, role = "user", content = t, image = image))
            if (isFirst && t.isNotEmpty()) {
                conv.getConversation(cid)?.let { c ->
                    conv.updateConversation(c.copy(title = t.take(24), updatedAt = System.currentTimeMillis()))
                }
            }
            val base = conv.getMessages(cid).takeLast(HISTORY_LIMIT).map { ChatMessage(it.role, it.content) }
            val req = if (image != null && base.isNotEmpty()) {
                val last = base.last()
                base.dropLast(1) + ChatMessage(last.role, last.content, image)
            } else base
            val userTargets = extractWebTargets(t)
            val fetchUrls = userTargets.map { if (it.startsWith("http")) it else "https://$it" }
            var ctxReq = context
            if (fetchUrls.isNotEmpty()) {
                _streamingReasoning.value = (if (context.isNotBlank()) context + "\n" else "") + "🔗 访问指定网页: " + fetchUrls.joinToString("、")
                val paras = runCatching { searcher.readPagesSuspend(fetchUrls, 4) }.getOrDefault(emptyList())
                ctxReq = buildString {
                    if (context.isNotBlank()) { append(context); append('\n') }
                    if (paras.isEmpty()) append("（未能获取到上述网页正文，可能未上线/被反爬/需登录）\n")
                    append("用户指定访问的网页正文：\n")
                    append(paras.joinToString("\n"))
                }
            }
            val reqFinalRaw = if (ctxReq.isNotBlank()) listOf(ChatMessage("system", ctxReq)) + req else req
            val reqFinal = compressMessages(reqFinalRaw, p)
            val reasoningBuilder = StringBuilder(ctxReq)
            var upTokens = 0; var ucTokens = 0; var utTokens = 0; var ucCached = 0
            try {
                val full = AiClient.streamChat(
                    p.baseUrl, p.apiKey, p.model, reqFinal,
                    onDelta = { d -> _streamingText.value += d },
                    onReasoning = { r ->
                        reasoningBuilder.append(r)
                        _streamingReasoning.value = reasoningBuilder.toString()
                    },
                    onUsage = { pr, co, to, ca -> upTokens = pr; ucTokens = co; utTokens = to; ucCached = ca }
                )
                val reasoning = reasoningBuilder.toString().ifEmpty { null }
                if (full.isNotEmpty() || reasoning != null) {
                    conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = full, reasoning = reasoning))
                }
                if (utTokens > 0) {
                    runCatching { usageDao.insert(UsageStats(provider = p.name, model = p.model, promptTokens = upTokens, completionTokens = ucTokens, totalTokens = utTokens, cachedTokens = ucCached)) }
                }
            } catch (e: CancellationException) {
                val partial = _streamingText.value
                val reasoning = reasoningBuilder.toString().ifEmpty { null }
                if (partial.isNotEmpty() || reasoning != null) {
                    conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = partial, reasoning = reasoning))
                }
            } catch (e: Exception) {
                val partial = _streamingText.value
                val reasoning = reasoningBuilder.toString().ifEmpty { null }
                if (partial.isNotEmpty() || reasoning != null) {
                    conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = partial, reasoning = reasoning))
                }
                _error.value = e.message ?: AppStrings.t("ai_error")
            } finally {
                _streaming.value = false
                _streamingText.value = ""
                _streamingReasoning.value = ""
            }
        }
    }

    /** 把已抓取的某来源正文交给 AI 继续分析（二次抓取 → 交给模型）。 */
    fun feedSource(url: String) {
        if (url.isBlank() || _streaming.value || _searching.value || !isConfigured()) return
        _error.value = null
        scope.launch {
            val paras = runCatching { readUrlParas(url, 8) }.getOrDefault(emptyList())
            val text = paras.joinToString("\n")
            val prompt = if (text.isEmpty())
                "（来源 $url 未能获取到正文）请基于你已有的知识说明这个来源，或换个角度回答。"
            else "以下是来源 $url 的正文，请基于它继续分析/回答：\n$text"
            send(prompt)
        }
    }

    /** 联网搜索后回答：先后台搜索（用户配置的引擎），把结果喂给模型。 */
    private val searcher = WebSearcher(getApplication())
    private val containerEngine = ContainerEngine(getApplication())
    private val jsReader = JsPageReader(getApplication())

    /** 抓一个 URL 的正文：优先 WebView 渲染（JS/SPA 也能拿到），失败回退纯 HTTP。 */
    suspend fun readUrlParas(url: String, cap: Int = 6): List<String> {
        val (t, x) = runCatching { jsReader.fetch(url) }.getOrDefault("" to "")
        if (x.isNotBlank() && x.length >= 20) {
            val out = ArrayList<String>()
            if (t.isNotBlank()) out.add(t)
            out.add(x.take(6000))
            return out
        }
        return runCatching { searcher.readPagesSuspend(listOf(url), cap) }.getOrDefault(emptyList())
    }

    /** 供 UI 二次抓取/交给AI：返回该来源的正文段落（主线程回调）。 */
    fun fetchSourceText(url: String, cb: (List<String>) -> Unit) {
        scope.launch { cb(readUrlParas(url, 8)) }
    }

    /** 联网（agent）：模型自己决定调哪个工具、调几次（web_search / web_read），资料足够后作答；短消息或非搜索模式走普通问答。 */
    fun smartSend(question: String, image: String? = null) {
        val q = question.trim()
        if ((q.isEmpty() && image == null) || _streaming.value || _searching.value || !isConfigured()) return
        val ctKey = _aiContainerKey.value
        if (_agenticMode.value) {
            if (ctKey == null) { _error.value = "Agnes 模式需要先选一个容器（点下方 📦 选容器）"; return }
            askAgnes(ctKey, q, image); return
        }
        if (ctKey != null) { askContainer(ctKey, q, image); return }
        if (q.length < 6) { send(q, image); return }
        if (!_searchMode.value) { send(q, image); return }
        val p = effectiveProvider() ?: run { send(q, image); return }
        _error.value = null
        _streaming.value = true
        _streamingText.value = ""
        _streamingReasoning.value = ""
        _searching.value = true
        job = scope.launch {
            val cid = _currentId.value ?: newId().also { _currentId.value = it }
            conv.addMessage(AiMessage(conversationId = cid, role = "user", content = q, image = image))
            val thinking = StringBuilder()
            var full = ""
            var reasoning: String? = null
            var sourcesJson: String? = null
            try {
                val containerBlock = buildContainerBlock()
                val msgs = mutableListOf(ChatMessage("system", agentProtocol(q, containerBlock)), ChatMessage("user", q))
                if (image != null) msgs.add(ChatMessage("user", "", image))
                // 基础联网：抓用户指定的网址/域名(含路径，如 gitee.com/qiyu1373) + 搜索，喂给模型；不靠模型自觉
                val userTargets = extractWebTargets(q)
                if (userTargets.isNotEmpty()) thinking.append("🔗 访问指定: ${userTargets.joinToString("、")}\n")
                val searchTerm = if (userTargets.isNotEmpty()) userTargets.joinToString(" ") else q
                val baseHits = runCatching { searcher.searchSuspend(searchTerm, settings.config.value.searchEngine, 6) }.getOrDefault(emptyList())
                thinking.append("🔍 搜索: 「$searchTerm」→ ${if (baseHits.isEmpty()) "无结果（诊断: ${searcher.lastDebug}）" else "${baseHits.size} 条结果"}\n")
                val targetFetch = userTargets.map { if (it.startsWith("http")) it else "https://$it" }
                val hitUrls = baseHits.take(2).map { it.url }.filter { h -> targetFetch.none { t -> h.startsWith(t) || t.startsWith(h) } }.distinct()
                val readUrls = (targetFetch + hitUrls).distinct().take(6)
                // 用户指定网址走 WebView 渲染(JS/SPA 也能拿到正文)，搜索结果走纯 HTTP
                val targetParas = targetFetch.flatMap { runCatching { readUrlParas(it, 6) }.getOrDefault(emptyList()) }
                val hitParas = if (hitUrls.isNotEmpty()) runCatching { searcher.readPagesSuspend(hitUrls, 4) }.getOrDefault(emptyList()) else emptyList()
                val baseParas = targetParas + hitParas
                if (readUrls.isNotEmpty()) {
                    thinking.append("📄 读取: ${readUrls.joinToString("、")}\n")
                    if (baseParas.isEmpty()) thinking.append("（未能获取到上述网址/域名的正文，可能站点未上线、被反爬或需登录）\n")
                    val note = if (baseParas.isEmpty()) "注意：指定的网站/域名未能获取到正文（可能未上线/被反爬/需登录）\n" else ""
                    msgs.add(ChatMessage("assistant", "我已联网搜索并尝试访问相关内容。"))
                    msgs.add(ChatMessage("user", "自动联网结果（可继续用 [TOOL] 深挖，或基于此直接作答；网站正文为空就说明未能访问到）：\n$note" + agentMaterial(q, baseHits, baseParas)))
                }
                val gathered = agentMaterial(q, baseHits, baseParas)
                sourcesJson = buildSourcesJson(baseHits, readUrls)
                var answered = false
                for (round in 1..AGENT_MAX_ROUNDS) {
                    val resp = runCatching { AiClient.chatOnce(p.baseUrl, p.apiKey, p.model, msgs) }.getOrDefault("")
                    val calls = agentTools(resp)
                    if (calls.isEmpty()) { full = resp; answered = !resp.contains("[TOOL]"); break }
                    agentStep(thinking, calls)
                    _streamingReasoning.value = thinking.toString()
                    msgs.add(ChatMessage("assistant", resp))
                    msgs.add(ChatMessage("user", "工具结果：\n" + agentToolResults(calls)))
                }
                // 模型一直调到上限 / 或答案残留 [TOOL] / 或只回一句短答案（stub）→ 强制重写完整答案
                val isStub = full.isBlank() || full.trim().length < 40
                if (!answered || isStub) {
                    val forced = runCatching {
                        AiClient.chatOnce(p.baseUrl, p.apiKey, p.model,
                            msgs + ChatMessage("system", "不要调用任何工具（不要输出 [TOOL]）。请基于以上已获取的资料，用中文写一份完整、详细、有条理的回答。若某些网站/域名未能获取到内容，就如实说明「未能访问到该网站」，再基于搜索结果/已有知识给出能确定的部分，不要编造，不要只回一句话。"))
                    }.getOrDefault(full)
                    if (forced.isNotBlank() && forced.trim().length >= full.trim().length) full = forced
                }
                if (thinking.isEmpty()) thinking.append("未调用联网工具（基于模型知识直接作答）")
                reasoning = thinking.toString()
                if (full.isBlank()) {
                    // 模型没给出有效回答 → 至少把抓到的资料附上
                    full = "（AI 未能生成回答，以下是本次联网获取到的资料）\n" + gathered
                }
                _streamingText.value = full
                conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = full, reasoning = reasoning, sources = sourcesJson))
            } catch (e: CancellationException) {
                val r = thinking.toString().ifEmpty { null }
                if (full.isNotEmpty() || r != null) conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = full, reasoning = r, sources = sourcesJson))
            } catch (e: Exception) {
                val r = thinking.toString().ifEmpty { null }
                if (full.isNotEmpty() || r != null) conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = full, reasoning = r, sources = sourcesJson))
                _error.value = e.message ?: AppStrings.t("ai_error")
            } finally {
                _streaming.value = false
                _searching.value = false
                _streamingText.value = ""
                _streamingReasoning.value = ""
            }
        }
    }

    /** 容器快路径：把用户的话翻译成一条 shell 命令，在选定容器里【实际执行】并回报真实输出（不靠模型自觉用工具）。 */
    private fun askContainer(key: String, q: String, image: String?) {
        val p = effectiveProvider() ?: run { _error.value = "未配置 AI 提供商"; return }
        _error.value = null
        _streaming.value = true
        _streamingText.value = ""
        _streamingReasoning.value = ""
        _searching.value = true
        job = scope.launch {
            val cid = _currentId.value ?: newId().also { _currentId.value = it }
            conv.addMessage(AiMessage(conversationId = cid, role = "user", content = q, image = image))
            val thinking = StringBuilder()
            try {
                // 1. 探测系统 + 列出当前常驻服务
                val osinfo = withContext(Dispatchers.IO) {
                    containerEngine.runCommandInContainer(key, "cat /etc/os-release 2>/dev/null; cat /etc/alpine-release 2>/dev/null; echo ---; uname -m", 30)
                }
                val runningSvc = containerEngine.runningServices(key)
                thinking.append("🔍 探测容器 ").append(key).append(" 系统：\n").append(osinfo.take(400)).append('\n')
                _streamingReasoning.value = thinking.toString()
                // 2. 让模型决定 模式(ONCE/SERVICE/STOP) + 命令/目标
                val svcList = if (runningSvc.isEmpty()) "（无）" else runningSvc.joinToString("\n") { it }
                val cmdSys = "你在一台 Linux 容器（键：" + key + "）里响应用户运维请求。容器系统信息：\n" + osinfo.take(400) +
                    "\n本容器当前正在运行的常驻服务：\n" + svcList +
                    "\n用户请求：「" + q + "」\n" +
                    "请只输出两行（不要解释、不要代码围栏）：\n" +
                    "第一行：ONCE / SERVICE / STOP 之一。\n" +
                    "  · ONCE = 跑完即结束的命令（Alpine 装包 apk add；Debian/Ubuntu 用 apt-get update && apt-get install -y；也可 curl/git/查看信息），第二行放这条命令。\n" +
                    "  · SERVICE = 需长期/常驻运行的命令（http.server、监听端口、sshd、后台服务），第二行放启动命令（原样，不要自己加 & 或 nohup，会被常驻持有）。\n" +
                    "  · STOP = 用户要停止常驻服务，第二行放 all（停本容器全部）或某服务关键词。\n" +
                    "第二行：对应的命令或目标。"
                val out = try { AiClient.chatOnce(p.baseUrl, p.apiKey, p.model,
                    listOf(ChatMessage("system", cmdSys), ChatMessage("user", "输出模式与命令"))) } catch (e: Exception) { "" }
                val lines = out.trim().lineSequence().filter { it.isNotBlank() }.map { it.trim() }.toList()
                val modeU = (lines.getOrNull(0) ?: "").uppercase()
                val body = lines.getOrNull(1).orEmpty()
                when {
                    modeU.contains("SERVICE") -> {
                        if (body.isBlank()) {
                            conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = "没拿到要常驻运行的命令。请更具体一点（如「启动 6580 端口的 http 服务」）。", reasoning = thinking.toString()))
                            return@launch
                        }
                        val tag = q.take(16)
                        val svcId = withContext(Dispatchers.IO) { containerEngine.startService(key, body, tag) }
                        val started = !svcId.startsWith("!")
                        thinking.append(if (started) "▶ 启动常驻服务 " + svcId + "（" + key + "）: " + body + "\n" else "启动失败: " + svcId + "\n")
                        _streamingReasoning.value = thinking.toString()
                        val log = if (started) withContext(Dispatchers.IO) { containerEngine.serviceLog(svcId) } else ""
                        val full = if (started) "已在你连接的容器（$key）里【启动常驻服务】：\n\n命令：\n```\n$body\n```\n服务：" + svcId +
                            "\n\n当前日志：\n```\n" + (if (log.isBlank()) "（暂无输出，服务刚启动，稍后刷新）" else log) + "\n```\n\n该服务会持续运行，直到你停止它或关闭 App。要停止说「停止那个服务」。"
                            else "启动常驻服务失败：" + svcId
                        _streamingText.value = full
                        conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = full, reasoning = thinking.toString()))
                    }
                    modeU.contains("STOP") -> {
                        val n = withContext(Dispatchers.IO) { containerEngine.stopServicesInContainer(key) }
                        thinking.append("⏹ 停止 ").append(key).append(" 里 ").append(n).append(" 个常驻服务\n")
                        val full = "已停止容器（$key）里的常驻服务，共 " + n + " 个。" + (if (n == 0) "（本容器没有正在运行的服务）" else "")
                        _streamingText.value = full
                        conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = full, reasoning = thinking.toString()))
                    }
                    else -> {
                        val cmd = body.ifBlank { extractCommand(out) }
                        if (cmd.isBlank()) {
                            conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = "未能从你的请求生成可执行命令。请换种说法（如「安装 X」「curl 某地址」）。模型原始输出：\n" + out.take(400), reasoning = thinking.toString()))
                            return@launch
                        }
                        thinking.append("⚙ 在容器 ").append(key).append(" 执行：").append(cmd).append('\n')
                        _streamingReasoning.value = thinking.toString()
                        val result = withContext(Dispatchers.IO) { containerEngine.runCommandInContainer(key, cmd, 180) }
                        thinking.append(result.take(800)).append('\n')
                        val summary = try { AiClient.chatOnce(p.baseUrl, p.apiKey, p.model, listOf(
                            ChatMessage("system", "根据命令与输出，用一句话说明刚在容器里做了什么、是否成功；若失败指出可能原因。只回一句。"),
                            ChatMessage("user", "命令：$cmd\n输出：" + result))) } catch (e: Exception) { null }
                        val sumPart = if (summary != null && summary.isNotBlank()) "\n" + summary.trim() else ""
                        val full = "已在你连接的容器（$key）里执行：\n\n```\n$cmd\n```\n\n执行结果：\n```\n" + result.take(2000) + "\n```\n" + sumPart
                        _streamingText.value = full
                        conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = full, reasoning = thinking.toString()))
                    }
                }
            } catch (e: CancellationException) {
                val partial = _streamingText.value
                if (partial.isNotEmpty()) conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = partial, reasoning = thinking.toString()))
            } catch (e: Exception) {
                _error.value = e.message ?: AppStrings.t("ai_error")
            } finally {
                _streaming.value = false
                _searching.value = false
                _streamingText.value = ""
                _streamingReasoning.value = ""
            }
        }
    }

    /** Agnes 模式的容器工具（OpenAI function-calling schema）。 */
    private fun containerTools(): List<JSONObject> {
        fun t(name: String, desc: String, vararg p: Pair<String, String>): JSONObject {
            val props = JSONObject(); val req = ArrayList<String>()
            for ((pn, pd) in p) { props.put(pn, JSONObject().put("type", "string").put("description", pd)); req.add(pn) }
            return JSONObject().put("type", "function").put("function", JSONObject().put("name", name).put("description", desc)
                .put("parameters", JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(req))))
        }
        return listOf(
            t("shell", "在容器里执行一条 shell 命令并返回输出（装包 apk add/apt-get、curl、mkdir 等）", "command" to "要执行的命令"),
            t("read_file", "读容器内文件内容", "path" to "容器内路径（如 /etc/hosts）"),
            t("write_file", "写/改容器内文件（提供完整内容）", "path" to "路径（相对路径=工作目录 /workspace；绝对路径=指定位置）", "content" to "完整文件内容"),
            t("delete_file", "删除容器内文件/目录", "path" to "路径"),
            t("list_dir", "列容器内目录内容", "path" to "目录路径（默认 /）"),
            t("start_service", "启动一个常驻后台服务（App 持有，持续运行）", "command" to "启动命令（如 python3 -m http.server 6580）"),
            t("stop_service", "停止常驻服务", "target" to "端口号或服务 id；all=全部")
        )
    }

    /** 在容器里执行一个工具调用（映射到 ContainerEngine）。 */
    private suspend fun execTool(key: String, c: AiClient.ToolCall): String {
        val a = runCatching { JSONObject(c.argsJson) }.getOrDefault(JSONObject())
        return withContext(Dispatchers.IO) {
            when (c.name) {
                "shell" -> containerEngine.runCommandInContainer(key, a.optString("command"), 180)
                "read_file" -> containerEngine.readContainerFile(key, a.optString("path"))
                "write_file" -> { val pp = a.optString("path"); containerEngine.writeContainerFile(key, if (pp.startsWith("/")) pp else "workspace/" + pp, a.optString("content")) }
                "delete_file" -> containerEngine.deleteContainerFile(key, a.optString("path"))
                "list_dir" -> containerEngine.listContainerDir(key, a.optString("path").ifBlank { "/" })
                "start_service" -> { val id = containerEngine.startService(key, a.optString("command"), a.optString("tag").ifBlank { "svc" }); if (id.startsWith("!")) id else "已启动 " + id + "（" + a.optString("command") + "）" }
                "stop_service" -> "停止 " + containerEngine.stopServicesBy(key, a.optString("target")) + " 个服务"
                else -> "未知工具: " + c.name
            }
        }
    }

    /** 粗略估算 agent 消息的 token（字符数/3，CJK 保守）。 */
    private fun agentTokens(msgs: List<JSONObject>): Int {
        var chars = 0
        for (m in msgs) {
            chars += m.optString("content", "").length
            val tc = m.optJSONArray("tool_calls")
            if (tc != null) for (i in 0 until tc.length()) chars += tc.optJSONObject(i)?.optJSONObject("function")?.optString("arguments", "").orEmpty().length
        }
        return chars / 3
    }
    private fun maxContextOf(p: ModelProvider): Int = if (p.maxContext > 0) p.maxContext else 32768

    /** 超预算时裁剪旧的工具调用（保留 system + 最近几条）。 */
    private fun trimAgentMsgs(msgs: MutableList<JSONObject>) {
        if (msgs.size <= 8) return
        val sys = msgs.firstOrNull()
        val keep = msgs.takeLast(6)
        msgs.clear()
        if (sys != null) msgs.add(sys)
        msgs.add(JSONObject().put("role", "system").put("content", "（较早的 agent 步骤已省略，以下是最近的）"))
        msgs.addAll(keep)
    }

    /** 从模型文本里解析 [TOOL] 行 → (工具名, 参数json)。没有则空。 */
    private fun parseToolCalls(resp: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for (line in resp.lineSequence()) {
            val i = line.indexOf("[TOOL]")
            if (i < 0) continue
            val rest = line.substring(i + 6).trim()
            if (rest.isEmpty()) continue
            val sp = rest.indexOf(' ')
            val name = (if (sp > 0) rest.substring(0, sp) else rest).trim()
            val argStart = rest.indexOf('{')
            val args = if (argStart >= 0) rest.substring(argStart).trim() else "{}"
            out.add(name to args)
            if (out.size >= 5) break
        }
        return out
    }

    /** 按名+json 参数在容器里执行一个工具。 */
    private suspend fun execToolByName(key: String, name: String, argsJson: String): String {
        val a = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
        return withContext(Dispatchers.IO) {
            when (name) {
                "shell" -> containerEngine.runCommandInContainer(key, a.optString("command"), 180)
                "read_file" -> containerEngine.readContainerFile(key, a.optString("path"))
                "write_file" -> { val pp = a.optString("path"); containerEngine.writeContainerFile(key, if (pp.startsWith("/")) pp else "workspace/" + pp, a.optString("content")) }
                "delete_file" -> containerEngine.deleteContainerFile(key, a.optString("path"))
                "list_dir" -> containerEngine.listContainerDir(key, a.optString("path").ifBlank { "workspace" })
                "start_service" -> { val id = containerEngine.startService(key, a.optString("command"), "svc"); if (id.startsWith("!")) id else "已启动 " + id + "（" + a.optString("command") + "）" }
                "stop_service" -> "停止 " + containerEngine.stopServicesBy(key, a.optString("target")) + " 个服务"
                else -> "未知工具: " + name
            }
        }
    }

    /** Agnes 模式：在选定容器里，把用户的话翻译成 文件/命令 动作（EXEC/SERVICE/STOP/READ/WRITE/DELETE/LS）并实际执行。 */
    private fun askAgnes(key: String, q: String, image: String?) {
        val p = effectiveProvider() ?: run { _error.value = "未配置 AI 提供商"; return }
        _error.value = null
        _streaming.value = true
        _streamingText.value = ""
        _streamingReasoning.value = ""
        _searching.value = true
        job = scope.launch {
            val cid = _currentId.value ?: newId().also { _currentId.value = it }
            conv.addMessage(AiMessage(conversationId = cid, role = "user", content = q, image = image))
            val thinking = StringBuilder()
            // 对话历史（保持连贯：让模型知道之前干了什么、文件在哪）
            val history = conv.getMessages(cid).dropLast(1).takeLast(5).joinToString("\n") { it.role + ": " + it.content.take(200) }
            try {
                val osinfo = withContext(Dispatchers.IO) {
                    containerEngine.runCommandInContainer(key, "cat /etc/os-release 2>/dev/null; cat /etc/alpine-release 2>/dev/null; echo ---; uname -m", 30)
                }
                thinking.append("⚙ 容器 ").append(key).append("：").append(osinfo.lineSequence().firstOrNull().orEmpty()).append('\n')
                _streamingReasoning.value = thinking.toString()
                withContext(Dispatchers.IO) { containerEngine.ensureWorkDir(key) }
                val wd = containerEngine.workDir()
                val sys = "你是容器操作助手，在容器「$key」里为用户操作。你的【工作目录是 " + wd + "】：交付/创建的文件默认写这里（相对路径落这里）；读/查看可访问容器内任意路径（不限工作目录）。\n" +
                    "你有这些工具，需要时【每行一个】调用（格式：[TOOL] 工具名 {参数json}，可一次多行、分多轮）：\n" +
                    "  [TOOL] shell {\"command\":\"apk add git\"}   执行命令\n" +
                    "  [TOOL] write_file {\"path\":\"site/index.html\",\"content\":\"完整内容\"}   写/改文件（相对=工作目录）\n" +
                    "  [TOOL] read_file {\"path\":\"/etc/hosts\"}    [TOOL] list_dir {\"path\":\"\"}（空=列工作目录）\n" +
                    "  [TOOL] delete_file {\"path\":\"...\"}    [TOOL] start_service {\"command\":\"python3 -m http.server 6580\"}    [TOOL] stop_service {\"target\":\"6580\" 或 all}\n" +
                    "全部完成后，不再写 [TOOL]，直接用一句中文总结（说明交付文件在工作目录哪个位置）。" +
                    (if (history.isNotBlank()) "\n之前对话（供参考，以最新说法为准）：\n" + history.take(300) else "")
                val amsgs = ArrayList<ChatMessage>()
                amsgs.add(ChatMessage("system", sys))
                amsgs.add(ChatMessage("user", q))
                var finalAnswer = ""
                var usedTools = 0
                for (round in 1..10) {
                    var resp = try { AiClient.chatOnce(p.baseUrl, p.apiKey, p.model, amsgs) } catch (e: Exception) { "" }.trim()
                    var calls = parseToolCalls(resp)
                    if (calls.isEmpty() && resp.isBlank()) {
                        resp = try { AiClient.chatOnce(p.baseUrl, p.apiKey, p.model, amsgs + ChatMessage("user", "请务必输出一行 [TOOL] ... 或一句中文总结，不要留空。")) } catch (e: Exception) { "" }.trim()
                        calls = parseToolCalls(resp)
                    }
                    if (calls.isEmpty()) {
                        finalAnswer = resp.trim()
                        if (finalAnswer.isEmpty() && usedTools == 0) finalAnswer = "模型没有给出有效动作/回答（该模型可能太弱或不支持，可换更强模型或换个说法）。"
                        break
                    }
                    amsgs.add(ChatMessage("assistant", resp))
                    val results = StringBuilder()
                    for ((name, args) in calls) {
                        val out = execToolByName(key, name, args)
                        usedTools++
                        thinking.append("⚙ ").append(name).append(" ").append(args.take(100)).append("\n   → ").append(out.take(200)).append('\n')
                        results.append("[").append(name).append("] ").append(out.take(3000)).append('\n')
                    }
                    _streamingReasoning.value = thinking.toString()
                    _streamingText.value = "已执行 " + usedTools + " 步（继续中…）"
                    amsgs.add(ChatMessage("user", "工具结果：\n" + results + "\n（若任务已完成，下一步直接给中文总结，不要再写 [TOOL]）"))
                    if (amsgs.size > 20) { val keep = amsgs.first(); val recent = amsgs.takeLast(6); amsgs.clear(); amsgs.add(keep); amsgs.addAll(recent) }
                }
                val full = finalAnswer.ifBlank { "已完成 " + usedTools + " 步容器操作（交付文件见工作目录 " + wd + "）。" }
                _streamingText.value = full
                conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = full, reasoning = thinking.toString()))
            } catch (e: CancellationException) {
                val partial = _streamingText.value
                if (partial.isNotEmpty()) conv.addMessage(AiMessage(conversationId = cid, role = "assistant", content = partial, reasoning = thinking.toString()))
            } catch (e: Exception) {
                _error.value = e.message ?: AppStrings.t("ai_error")
            } finally {
                _streaming.value = false
                _searching.value = false
                _streamingText.value = ""
                _streamingReasoning.value = ""
            }
        }
    }

    /** 粗略估算 token 数（CJK≈1/字，ASCII≈4字/token）。 */
    private fun estimateTokens(s: String): Int {
        var cjk = 0; var other = 0
        for (ch in s) if (ch.code > 127) cjk++ else other++
        return cjk + other / 4 + 4
    }
    private fun estimateMsgTokens(msgs: List<ChatMessage>): Int =
        msgs.sumOf { 8 + estimateTokens(it.content) + estimateTokens(it.reasoning ?: "") }

    /** 上下文 > 模型最大上下文的 90%（默认 32k）时，摘要较早消息、保留最近几条，避免 token 溢出。 */
    private suspend fun compressMessages(msgs: List<ChatMessage>, p: ModelProvider): List<ChatMessage> {
        val maxCtx = if (p.maxContext > 0) p.maxContext else 32768
        if (estimateMsgTokens(msgs) <= maxCtx * 0.9) return msgs
        val sys = msgs.filter { it.role == "system" }
        val rest = msgs.filter { it.role != "system" }
        if (rest.size <= 4) return msgs
        val oldText = rest.dropLast(4).joinToString("\n") { it.role + ": " + it.content }.take(8000)
        val summary = try { AiClient.chatOnce(p.baseUrl, p.apiKey, p.model, listOf(
            ChatMessage("system", "把下面的对话历史压缩成尽量短的要点（保留：用户意图/已完成的操作与路径/关键数据/待办）。只回要点。"),
            ChatMessage("user", oldText))) } catch (e: Exception) { "" }
        val out = ArrayList<ChatMessage>()
        out.addAll(sys)
        out.add(ChatMessage("system", "（较早对话已压缩）" + (if (summary.isNotBlank()) summary else oldText.take(600))))
        out.addAll(rest.takeLast(4))
        return out
    }

    /** 从模型输出里提取一条 shell 命令（优先第一个代码围栏，否则第一行非空文本）。 */
    private fun extractCommand(s: String): String {
        var t = s.trim()
        val fence = Regex("```[a-zA-Z]*\n?(.*?)```", RegexOption.DOT_MATCHES_ALL).find(t)
        if (fence != null) t = fence.groupValues[1].trim()
        t = t.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: t
        return t
    }

    /** agent 工具协议：告诉模型可用 web_search / web_read，以及何时直接作答。 */
    private fun agentProtocol(q: String, containerBlock: String = ""): String =
        "你是联网问答助手，可调用工具收集资料再作答。\n" +
        "工具（需要时每行一个，一次最多 3 行，可分多轮）：\n" +
        "[TOOL] web_search {\"query\":\"关键词\"}\n" +
        "[TOOL] web_read {\"url\":\"https://…\"}\n" +
        "[TOOL] web_read {\"urls\":[\"https://…\",\"https://…\"]}\n" +
        containerBlock +
        "工作方式：\n" +
        "- 先 web_search 拿一批结果，再挑 1-3 个相关页用 web_read 读正文（或读某平台主页，如 github.com/账号）；资料不够可再搜/再读。\n" +
        "- 资料足够后，直接输出最终答案，不要再输出任何 [TOOL] 行。\n" +
        "要求：\n" +
        "- 搜索词具体中性（人名/平台/主题），别加\"是谁/真实身份/查询\"这类意图词。\n" +
        "- 最终答案：用中文，基于工具资料写一份完整、详细、有条理的回答（不要只回一句话），必要时标注来源 URL；资料不足就如实说明，别臆造。\n" +
        "用户问题：$q"

    /** 拼“AI 可用容器”块（开关开 + 有容器时）：告诉模型可用 container_exec 在哪个容器跑命令。 */
    private fun buildContainerBlock(): String {
        if (!settings.config.value.aiContainerExec) return ""
        val all = runCatching { containerEngine.listContainers() }.getOrDefault(emptyList())
        val toolLine = "[TOOL] container_exec {\"container\":\"<容器键>\",\"cmd\":\"<shell 命令>\"} → 在本浏览器的 Linux 容器里【实际执行】shell 命令并返回真实输出（apt/apk 装包、curl、跑脚本、查 os-release 等）。"
        val selected = _aiContainerKey.value
        if (selected != null) {
            val nm = all.firstOrNull { it.first == selected }?.second ?: selected
            return toolLine + "\n你已连接到容器 " + selected + "（" + nm + "）。用户要装软件/跑命令/查看/执行时，【立即】用 container_exec 在这个容器键（" + selected + "）上把命令跑掉并回报真实输出。你有这个能力，不要回复说“无法访问本地/proot 容器环境”。"
        }
        if (all.isEmpty())
            return toolLine + "\n当前没有已创建的容器实例。若用户要在容器里操作，请告诉他先在「容器」页创建/下载一个；不要假设能执行，也不要说无法访问。"
        val list = all.joinToString("、") { "${it.first}（${it.second}）" }
        return toolLine +
            "\n当前可用容器：" + list + "\n" +
            "用户要「在容器里」装/跑/查/执行时，直接用 container_exec 实际执行并回报输出（需判断包管理器可先跑 `cat /etc/os-release`）。你有这个能力，不要说无法访问本地/容器环境。\n"
    }

    /** 解析模型输出里的 [TOOL] 行 → 工具调用；没有则返回空（=该轮为最终答案）。 */
    private fun agentTools(resp: String): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        for (line in resp.lineSequence()) {
            val i = line.indexOf("[TOOL]")
            if (i < 0) continue
            var rest = line.substring(i + 5).trim()
            if (rest.isEmpty()) continue
            val name: String
            val args: JSONObject
            if (rest.startsWith("{")) {
                val o = try { JSONObject(rest) } catch (e: Exception) { JSONObject() }
                name = o.optString("tool")
                args = o.optJSONObject("args") ?: JSONObject()
            } else {
                val sp = rest.indexOfFirst { it.isWhitespace() }
                name = rest.substring(0, if (sp > 0) sp else rest.length).trim()
                args = if (sp >= 0) try { JSONObject(rest.substring(sp + 1).trim()) } catch (e: Exception) { JSONObject() } else JSONObject()
            }
            if (name == "web_search" || name == "web_read" || name == "container_exec") out.add(JSONObject().put("tool", name).put("args", args))
            if (out.size >= AGENT_MAX_TOOLS_PER_ROUND) break
        }
        return out
    }

    /** 执行一轮工具调用（web_search / web_read），返回喂回模型的结果文本。 */
    private suspend fun agentToolResults(calls: List<JSONObject>): String {
        val parts = ArrayList<String>()
        for (c in calls) {
            val args = c.optJSONObject("args") ?: JSONObject()
            val res: String = when (c.getString("tool")) {
                "web_search" -> {
                    val qy = args.optString("query").ifBlank { args.optString("keyword") }
                    if (qy.isBlank()) "（web_search 缺 query）" else {
                        val hits = searcher.searchSuspend(qy, settings.config.value.searchEngine, 6)
                        if (hits.isEmpty()) "（无结果，诊断: ${searcher.lastDebug}）"
                        else hits.mapIndexed { i, h -> "[S${i + 1}] ${h.title} <${h.url}>" }.joinToString("\n")
                    }
                }
                "web_read" -> {
                    val urlsArr = args.optJSONArray("urls")
                    val urls = (if (urlsArr != null) (0 until urlsArr.length()).map { urlsArr.getString(it) } else emptyList())
                        .ifEmpty { listOf(args.optString("url")) }
                        .filter { it.isNotBlank() }
                    if (urls.isEmpty()) "（web_read 缺 url）"
                    else {
                        val paras = searcher.readPagesSuspend(urls, 4)
                        if (paras.isEmpty()) "（抓取为空，可能被反爬/需登录）" else paras.joinToString("\n")
                    }
                }
                "container_exec" -> {
                    if (!settings.config.value.aiContainerExec) "（未开启「AI 可在容器执行命令」，需先在设置里打开）"
                    else {
                        val key = args.optString("container").ifBlank { args.optString("key") }
                        val cmd = args.optString("cmd").ifBlank { args.optString("command") }
                        if (cmd.isBlank()) "（container_exec 缺 cmd）"
                        else {
                            val raw = withContext(Dispatchers.IO) { containerEngine.runCommandInContainer(key, cmd, 120) }
                            raw.take(6000)
                        }
                    }
                }
                else -> "未知工具"
            }
            parts.add(res)
        }
        return parts.joinToString("\n---\n")
    }

    /** 把一轮工具调用记到“思考过程”（供 UI 展示做了什么）。 */
    private fun agentStep(sb: StringBuilder, calls: List<JSONObject>) {
        for (c in calls) {
            val args = c.optJSONObject("args") ?: JSONObject()
            sb.append(when (c.getString("tool")) {
                "web_search" -> "🔍 搜索: " + args.optString("query").ifBlank { args.optString("keyword") }
                "container_exec" -> "⚙ 容器执行 [" + args.optString("container") + "]: " + args.optString("cmd").ifBlank { args.optString("command") }
                else -> "📄 读取: " + args.optString("url").ifBlank { args.optString("urls", "") }
            }).append('\n')
        }
    }

    /** 把本次联网用到的来源（搜索结果 + 读过的网页）编成 JSON，存到助手消息 sources。 */
    private fun buildSourcesJson(hits: List<WebSearcher.Hit>, readUrls: List<String>): String? {
        val parts = ArrayList<String>()
        val seen = HashSet<String>()
        for ((ix, h) in hits.withIndex()) if (seen.add(h.url))
            parts.add(JSONObject().put("i", "S${ix + 1}").put("kind", "search").put("url", h.url).put("title", h.title).toString())
        for ((ix, u) in readUrls.withIndex()) if (seen.add(u) && u.contains("://"))
            parts.add(JSONObject().put("i", "P${ix + 1}").put("kind", "page").put("url", u).put("title", "").toString())
        return if (parts.isEmpty()) null else "[" + parts.joinToString(",") + "]"
    }

    /** 把自动联网的搜索结果 + 网页正文拼成喂给模型的素材（受 [CONTEXT_BUDGET] 上限约束）。 */
    private fun agentMaterial(q: String, hits: List<WebSearcher.Hit>, paras: List<String>): String {
        val sb = StringBuilder()
        sb.append("搜索结果：\n")
        if (hits.isEmpty()) sb.append("（无结果）\n")
        hits.forEachIndexed { i, h -> sb.append("[S${i + 1}] ${h.title} <${h.url}>\n") }
        if (paras.isNotEmpty()) {
            sb.append("\n网页正文：\n")
            paras.forEachIndexed { i, p -> sb.append("[P${i + 1}] ${p}\n") }
        }
        val out = sb.toString()
        return if (out.length > CONTEXT_BUDGET) out.substring(0, CONTEXT_BUDGET) + "\n…（已按上下文预算截断，可用「重新抓取/交给 AI」继续）" else out
    }

    /** 抽取文本里的网址/域名目标（含路径，如 gitee.com/qiyu1373、https://x.com/a、qiyu666.dpdns.org）。 */
    private fun extractWebTargets(s: String): List<String> {
        val full = Regex("https?://[A-Za-z0-9./_%?&=~#-]+").findAll(s)
            .map { it.value.trimEnd(',', '.', '，', '。', '）', ')', '>') }.toList()
        val bare = Regex("(?<![A-Za-z0-9.])[A-Za-z0-9][A-Za-z0-9-]*(?:\\.[A-Za-z0-9-]+)+(/[A-Za-z0-9/._%?&=-]*)?")
            .findAll(s).map { it.value.lowercase() }
            .filter { v ->
                val host = v.substringBefore('/')
                val tld = host.substringAfterLast('.')
                tld.length >= 2 && tld.all { c -> c in 'a'..'z' } && host !in setOf("com.example", "org.example", "example.com")
            }
            .filter { b -> full.none { f -> f.contains(b) } }
        return (full + bare).distinct()
    }

    fun stop() {
        job?.cancel()
    }

    override fun onCleared() {
        scope.cancel()
        super.onCleared()
    }

    companion object {
        private const val HISTORY_LIMIT = 40
        private const val AGENT_MAX_ROUNDS = 5
        private const val AGENT_MAX_TOOLS_PER_ROUND = 3
        private const val CONTEXT_BUDGET = 16000
    }
}
