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
import com.qiyu.browser.data.local.UsageStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
                base.map { list -> list.map { ChatMessage(it.role, it.content, it.image, it.reasoning) } }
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
            val reqFinal = if (context.isNotBlank()) listOf(ChatMessage("system", context)) + req else req
            val reasoningBuilder = StringBuilder(context)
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

    /** 联网搜索后回答：先后台搜索（用户配置的引擎），把结果喂给模型。 */
    private val searcher = WebSearcher(getApplication())

    /** 自动联网：问题足够长就搜索 + 读首条结果页正文，一起喂模型；短消息走普通问答。 */
    fun smartSend(question: String, image: String? = null) {
        val q = question.trim()
        if ((q.isEmpty() && image == null) || _streaming.value || _searching.value || !isConfigured()) return
        if (q.length < 6) { send(q, image); return }
        if (!_searchMode.value) { send(q, image); return }   // 非搜索模式：纯对话不联网
        val p = effectiveProvider() ?: run { send(q, image); return }
        _error.value = null
        _searching.value = true
        scope.launch {
            // 1) AI 先想：把用户问题转成简洁搜索词（失败退回原问句）
            val query = runCatching {
                val plan = listOf(
                    ChatMessage("system", "你是搜索助手。把用户的问题转成一条简洁、能搜到答案的搜索关键词或短语（尽量短）。只输出关键词本身，不要解释、不要引号、不要换行。"),
                    ChatMessage("user", q)
                )
                AiClient.chatOnce(p.baseUrl, p.apiKey, p.model, plan).trim().trim('"', ' ').take(80).ifBlank { q }
            }.getOrDefault(q)
            // 2) 用 AI 给的词搜索
            val engine = settings.config.value.searchEngine
            searcher.search(query, engine, 6) { hits ->
                val urls = hits.take(3).map { it.url }.distinct()
                if (urls.isNotEmpty()) {
                    searcher.readPages(urls) { paras ->
                        scope.launch { _searching.value = false; send(q, image, buildWebPrompt(q, query, hits, paras, searcher.lastDebug)) }
                    }
                } else {
                    scope.launch { _searching.value = false; send(q, image, buildWebPrompt(q, query, hits, emptyList(), searcher.lastDebug)) }
                }
            }
        }
    }

    private fun buildWebPrompt(q: String, query: String, hits: List<WebSearcher.Hit>, paras: List<String>, debug: String): String {
        val sb = StringBuilder()
        sb.append("【系统已联网】\n")
        sb.append("搜索词: ").append(query).append('\n')
        sb.append("搜索结果（引用用 [S#]）：\n")
        if (hits.isEmpty()) { sb.append("（本次搜索未取到结果；诊断: ").append(debug).append("）\n") }
        hits.forEachIndexed { i, h -> sb.append("[S").append(i + 1).append("] ").append(h.title).append(" <").append(h.url).append(">")
            .append(if (h.snippet.isNotBlank()) " ｜ " + h.snippet.take(200) else "").append('\n') }
        if (paras.isNotEmpty()) {
            sb.append("网页正文（前 3 条结果页，引用用 [P#]）：\n")
            paras.forEachIndexed { i, pr -> sb.append("[P").append(i + 1).append("] ").append(pr).append('\n') }
        }
        sb.append("【用户问题】").append(q)
        sb.append("\n请基于以上搜索结果与网页正文回答用户问题；引用时用 [S#]（搜索结果）或 [P#]（网页正文段落）。")
        return sb.toString()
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
    }
}
