package com.qiyu.browser.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import com.qiyu.browser.model.Conversation
import com.qiyu.browser.model.ModelProvider
import com.qiyu.browser.ui.component.MarkdownText
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import com.qiyu.browser.util.AppStrings
import com.qiyu.browser.util.PendingSummarize
import com.qiyu.browser.util.PageContext
import com.qiyu.browser.viewmodel.AiChatViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiChatScreen(
    onBack: () -> Unit,
    onNavigateToSettings: () -> Unit,
    getPageContext: ((PageContext?) -> Unit) -> Unit = {},
    onOpenUrl: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val vm: AiChatViewModel = viewModel()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val streamingText by vm.streamingText.collectAsStateWithLifecycle()
    val streamingReasoning by vm.streamingReasoning.collectAsStateWithLifecycle()
    val streaming by vm.streaming.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val conversations by vm.conversations.collectAsStateWithLifecycle()
    val currentId by vm.currentId.collectAsStateWithLifecycle()
    val activeProvider by vm.activeProvider.collectAsStateWithLifecycle()
    val providers by vm.providers.collectAsStateWithLifecycle()
    val activeProviderId by vm.activeProviderId.collectAsStateWithLifecycle()
    val searching by vm.searching.collectAsStateWithLifecycle()
    val searchMode by vm.searchMode.collectAsStateWithLifecycle()
    val aiCtKey by vm.aiContainerKey.collectAsStateWithLifecycle()
    var showCtPick by remember { mutableStateOf(false) }
    val containerExecOn = vm.isContainerExecEnabled()
    val agenticMode by vm.agenticMode.collectAsStateWithLifecycle()
    var showModePick by remember { mutableStateOf(false) }
    val configured = vm.isConfigured()
    var input by remember { mutableStateOf("") }
    var showList by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    var modelList by remember { mutableStateOf<List<String>?>(null) }
    var showAddProvider by remember { mutableStateOf(false) }
    var showAddModel by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // 从浏览器「一键总结」进来：自动抓当前页 + 发默认总结
    LaunchedEffect(Unit) {
        if (PendingSummarize.fire) {
            PendingSummarize.fire = false
            getPageContext { ctx ->
                ctx?.let { page -> scope.launch { vm.send(page.buildPrompt(AppStrings.t("ai_page_default_q"))) } }
            }
        }
    }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    var pendingImage by remember { mutableStateOf<String?>(null) }
    var viewImage by remember { mutableStateOf<String?>(null) }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch { pendingImage = imageToDataUrl(context, uri) }
    }

    val count = messages.size + if (streaming) 1 else 0
    LaunchedEffect(count, streamingText) {
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    Scaffold(
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) }
                Icon(Icons.Filled.AutoAwesome, null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(AppStrings.t("ai_chat"), style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f))
                Row(
                    modifier = Modifier
                        .clickable { showPicker = true }
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        activeProvider?.let { it.name + if (it.model.isNotBlank()) " · " + it.model else "" }
                            ?: AppStrings.t("ai_select_model"),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (activeProvider != null) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 110.dp)
                    )
                    Icon(Icons.Filled.ExpandMore, null, Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                }
                IconButton(onClick = { showList = true }) {
                    Icon(Icons.Filled.Chat, AppStrings.t("ai_conversations"))
                }
                IconButton(onClick = { vm.newConversation() }) {
                    Icon(Icons.Filled.Add, AppStrings.t("ai_new_chat"))
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!configured) {
                Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Filled.AutoAwesome, null, modifier = Modifier.size(56.dp),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f))
                    Spacer(Modifier.height(16.dp))
                    Text(AppStrings.t("ai_not_configured"), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = onNavigateToSettings) { Text(AppStrings.t("ai_config_cta")) }
                }
            } else {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    if (messages.isEmpty() && !streaming) {
                        EmptyChatState()
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            state = listState,
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(count, key = { i -> val m = messages.getOrNull(i); if (m != null) "m" + m.id else "streaming" }) { i ->
                                val m = messages.getOrNull(i)
                                if (m != null) {
                                    if (m.role == "user") {
                                        if (m.content.startsWith(PAGE_CTX_MARK)) PageUserBubble(m.content)
                                        else if (m.content.startsWith(SEARCH_MARK)) SearchUserBubble(m.content)
                                        else UserBubble(m.content, m.image) { viewImage = it }
                                    } else {
                                        val prevCtx = messages.subList(0, i).asReversed()
                                            .firstOrNull { it.role == "user" && it.content.startsWith(PAGE_CTX_MARK) }
                                        AssistantBubble(
                                            m.content, m.reasoning, pageCites(m.content, prevCtx?.content),
                                            m.sources,
                                            onFeed = { url -> vm.feedSource(url) },
                                            fetcher = { url, cb -> vm.fetchSourceText(url) { cb(it) } },
                                            onOpen = onOpenUrl
                                        )
                                    }
                                } else {
                                    StreamingBubble(streamingText, streamingReasoning)
                                }
                            }
                        }
                    }
                }
            }

            if (error != null) {
                Text(error!!, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            if (pendingImage != null) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DataUrlImage(pendingImage!!, 48.dp, 48.dp, 8.dp) { viewImage = pendingImage }
                    Spacer(Modifier.width(8.dp))
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { pendingImage = null }) {
                        Text("✕", style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    }
                }
            }
            if (searching) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(AppStrings.t("ai_searching"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                DropdownMenu(expanded = showModePick, onDismissRequest = { showModePick = false }) {
                    DropdownMenuItem(text = { Text("AI 对话") }, onClick = { vm.setAiMode(0); showModePick = false })
                    DropdownMenuItem(text = { Text("联网搜索") }, onClick = { vm.setAiMode(1); showModePick = false })
                    DropdownMenuItem(text = { Text("Agnes 模式（容器操作）") }, onClick = { vm.setAiMode(2); showModePick = false })
                }
                Row(
                    modifier = Modifier
                        .background(
                            if (agenticMode || searchMode) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                            else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(14.dp)
                        )
                        .clickable { showModePick = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.AutoAwesome, null, Modifier.size(16.dp),
                        tint = if (agenticMode || searchMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                    Spacer(Modifier.width(4.dp))
                    Text(if (agenticMode) "Agnes" else if (searchMode) AppStrings.t("ai_mode_search") else AppStrings.t("ai_mode_chat"),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (agenticMode || searchMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    Spacer(Modifier.width(2.dp))
                    Icon(Icons.Filled.ExpandMore, null, Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                }
                if (containerExecOn || agenticMode) {
                    Spacer(Modifier.width(6.dp))
                    val ctOpts = remember(showCtPick) { vm.availableContainers() }
                    val ctName = aiCtKey?.let { k -> ctOpts.firstOrNull { it.first == k }?.second ?: k }
                    DropdownMenu(expanded = showCtPick, onDismissRequest = { showCtPick = false }) {
                        DropdownMenuItem(
                            text = { Text(if (aiCtKey == null) "不连接容器" else "断开容器连接") },
                            onClick = { vm.setAiContainerKey(null); showCtPick = false })
                        ctOpts.forEach { (k, n) ->
                            DropdownMenuItem(
                                text = { Text("📦 " + n + "（" + k + "）") },
                                onClick = { vm.setAiContainerKey(k); showCtPick = false })
                        }
                    }
                    Row(
                        modifier = Modifier
                            .background(
                                if (aiCtKey != null) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(14.dp))
                            .clickable { showCtPick = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("📦 " + (ctName ?: "选容器"),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (aiCtKey != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Filled.ExpandMore, null, Modifier.size(14.dp),
                            tint = if (aiCtKey != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                    }
                }
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { imagePicker.launch("image/*") }) {
                        Icon(Icons.Default.Add, AppStrings.t("ai_attach_image"),
                            Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    }
                    Spacer(Modifier.width(4.dp))
                    OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    enabled = configured,
                    maxLines = 4,
                    placeholder = { Text(AppStrings.t("ai_input_hint")) }
                )
                Spacer(Modifier.width(8.dp))
                if (streaming) {
                    IconButton(onClick = { vm.stop() }) { Icon(Icons.Default.Stop, AppStrings.t("ai_stop")) }
                } else {
                    IconButton(
                        onClick = {
                            val msg = input
                            val img = pendingImage
                            if (msg.isNotBlank() || img != null) {
                                input = ""; pendingImage = null
                                scope.launch { vm.smartSend(msg, img) }
                            }
                        },
                        enabled = configured && (input.isNotBlank() || pendingImage != null)
                    ) { Icon(Icons.Default.Send, AppStrings.t("ai_send")) }
                }
                }
            }
        }
    }

    if (showList) {
        ConversationDialog(
            conversations = conversations,
            currentId = currentId,
            onPick = { id -> vm.switchConversation(id); showList = false },
            onNew = { vm.newConversation(); showList = false },
            onDelete = { id -> scope.launch { vm.deleteConversation(id) } },
            onClose = { showList = false }
        )
    }

    if (showPicker) {
        ProviderPicker(
            providers = providers,
            activeId = activeProviderId,
            activeModels = vm.providerModels(activeProviderId),
            onSwitch = { vm.switchProvider(it) },
            onFetchModels = { prov -> vm.fetchModels(prov, { modelList = it }, { _ -> }) },
            onAdd = { showPicker = false; onNavigateToSettings() },
            onAddModel = { showAddModel = true },
            onDelete = { vm.deleteProvider(it) },
            onClose = { showPicker = false }
        )
    }
    if (modelList != null && activeProviderId != 0L) {
        ModelListDialog(
            models = modelList ?: emptyList(),
            onPick = { m -> vm.setProviderModel(activeProviderId, m); modelList = null },
            onClose = { modelList = null }
        )
    }
    if (showAddProvider) {
        AddProviderDialog(
            onAdd = { n, u, k, m -> vm.addProvider(n, u, k, m); showAddProvider = false },
            onClose = { showAddProvider = false }
        )
    }

    if (showAddModel) {
        AddModelDialog(
            onAdd = { m -> vm.addModel(activeProviderId, m); showAddModel = false; showPicker = false },
            onClose = { showAddModel = false }
        )
    }

    viewImage?.let { ImageViewerDialog(it) { viewImage = null } }
}

@Composable
private fun AddModelDialog(onAdd: (String) -> Unit, onClose: () -> Unit) {
    var model by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp))
                .padding(12.dp)
        ) {
            Text(AppStrings.t("ai_add_model"), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp))
            OutlinedTextField(model, { model = it },
                label = { Text(AppStrings.t("ai_model")) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onClose) { Text(AppStrings.t("ai_cancel")) }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { val m = model.trim(); if (m.isNotEmpty()) onAdd(m) }) {
                    Text(AppStrings.t("ai_save"))
                }
            }
        }
    }
}

@Composable
private fun ConversationDialog(
    conversations: List<Conversation>,
    currentId: Long?,
    onPick: (Long) -> Unit,
    onNew: () -> Unit,
    onDelete: (Long) -> Unit,
    onClose: () -> Unit
) {
    Dialog(onDismissRequest = onClose) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp))
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    AppStrings.t("ai_conversations"),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onNew) { Icon(Icons.Filled.Add, AppStrings.t("ai_new_chat")) }
                IconButton(onClick = onClose) { Icon(Icons.Default.ArrowBack, null, modifier = Modifier.size(20.dp)) }
            }
            if (conversations.isEmpty()) {
                Text(AppStrings.t("ai_no_conversations"), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 24.dp))
            } else {
                Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    conversations.forEach { c ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(c.id) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                c.title,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (c.id == currentId) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { onDelete(c.id) }, modifier = Modifier.size(24.dp)) {
                                Icon(
                                    Icons.Filled.Delete, null,
                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DataUrlImage(dataUrl: String, w: Dp, h: Dp, radius: Dp = 10.dp, onClick: (() -> Unit)? = null) {
    val bmp = remember(dataUrl) {
        try {
            val b64 = dataUrl.substringAfter("base64,")
            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) {
            null
        }
    }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .width(w)
                .height(h)
                .clip(RoundedCornerShape(radius))
                .clickable { onClick?.invoke() },
            contentScale = ContentScale.Crop
        )
    }
}

@Composable
private fun ZoomableImage(bitmap: Bitmap) {
    var scale by remember { mutableFloatStateOf(1f) }
    var tx by remember { mutableFloatStateOf(0f) }
    var ty by remember { mutableFloatStateOf(0f) }
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(bitmap) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(0.5f, 8f)
                    tx += pan.x
                    ty += pan.y
                }
            }
            .graphicsLayer {
                translationX = tx
                translationY = ty
                scaleX = scale
                scaleY = scale
            }
    )
}

@Composable
private fun ImageViewerDialog(dataUrl: String, onClose: () -> Unit) {
    val bmp = remember(dataUrl) {
        try {
            val b64 = dataUrl.substringAfter("base64,")
            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) {
            null
        }
    }
    Dialog(onDismissRequest = onClose) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (bmp != null) ZoomableImage(bmp)
            Text(
                "✕",
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .clickable(onClick = onClose)
                    .padding(20.dp)
            )
        }
    }
}

@Composable
private fun UserBubble(content: String, image: String? = null, onImageClick: ((String) -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalAlignment = Alignment.End) {
        if (image != null) {
            DataUrlImage(image, 160.dp, 120.dp, 12.dp) { onImageClick?.invoke(image) }
            if (content.isNotBlank()) Spacer(Modifier.height(6.dp))
        }
        if (content.isNotBlank() || image == null) {
            Text(
                content,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun ThinkingBlock(reasoning: String, defaultExpanded: Boolean = false) {
    var expanded by remember { mutableStateOf(defaultExpanded) }
    Column(
        modifier = Modifier
            .widthIn(max = 440.dp)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.ExpandMore, null, Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
            Spacer(Modifier.width(4.dp))
            Text(AppStrings.t("ai_reasoning"), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            Spacer(Modifier.weight(1f))
            Text(if (expanded) "−" else "+", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
        }
        if (expanded) {
            Text(
                reasoning,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun AssistantBubble(content: String, reasoning: String? = null, cites: List<Pair<Int, String>> = emptyList(), sources: String? = null, onFeed: ((String) -> Unit)? = null, fetcher: ((String, (List<String>) -> Unit) -> Unit)? = null, onOpen: ((String) -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalAlignment = Alignment.Start) {
        if (!reasoning.isNullOrBlank()) {
            // agent 联网工具步骤（🔍搜索/📄读取）默认展开，免得看不到“思考过程”
            ThinkingBlock(reasoning, defaultExpanded = reasoning.contains("🔍 搜索") || reasoning.contains("📄 读取"))
            Spacer(Modifier.height(6.dp))
        }
        Column(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            if (content.isNotBlank()) MarkdownText(content)
        }
        SourceBlock(parseSources(sources), onFeed, fetcher, onOpen)
        if (cites.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(AppStrings.t("ai_page_cites"), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary)
                cites.forEach { (n, txt) ->
                    Text("[$n] " + txt, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                        modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}

@Composable
private fun StreamingBubble(text: String, reasoning: String = "") {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalAlignment = Alignment.Start) {
        if (reasoning.isNotBlank()) {
            ThinkingBlock(reasoning, defaultExpanded = true)
            Spacer(Modifier.height(6.dp))
        }
        if (text.isBlank()) {
            if (reasoning.isBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(AppStrings.t("ai_thinking"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .widthIn(max = 440.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                MarkdownText(text)
                Text("▍", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun EmptyChatState() {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Filled.AutoAwesome, null, Modifier.size(46.dp),
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f))
        Spacer(Modifier.height(12.dp))
        Text(AppStrings.t("ai_empty_hint"), style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f))
    }
}

@Composable
private fun ProviderPicker(
    providers: List<ModelProvider>,
    activeId: Long,
    activeModels: List<ModelProvider>,
    onSwitch: (Long) -> Unit,
    onFetchModels: (ModelProvider) -> Unit,
    onAdd: () -> Unit,
    onAddModel: () -> Unit,
    onDelete: (Long) -> Unit,
    onClose: () -> Unit
) {
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp))
                .padding(12.dp)
        ) {
            Text(AppStrings.t("ai_model_provider"), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp))
            Column(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                providers.forEach { p ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onSwitch(p.id) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.AutoAwesome, null,
                            tint = if (p.id == activeId) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.bodyLarge,
                                color = if (p.id == activeId) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface)
                            Text(p.model.ifBlank { p.baseUrl }, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (!p.builtin) {
                            IconButton(onClick = { onDelete(p.id) }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Filled.Delete, null,
                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                    modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    if (p.id == activeId) {
                        Column(Modifier.fillMaxWidth().padding(start = 26.dp, bottom = 4.dp)) {
                            activeModels.forEach { m ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable { onSwitch(m.id) }
                                        .padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (m.id == activeId) {
                                        Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(m.model.ifBlank { AppStrings.t("ai_model") },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (m.id == activeId) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { onFetchModels(p) }) { Text(AppStrings.t("ai_fetch")) }
                                TextButton(onClick = { onAddModel() }) { Text(AppStrings.t("ai_add_model")) }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onAdd) { Text(AppStrings.t("ai_add_provider")) }
                TextButton(onClick = onClose) { Text(AppStrings.t("ai_close")) }
            }
        }
    }
}

@Composable
private fun ModelListDialog(models: List<String>, onPick: (String) -> Unit, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp))
                .padding(12.dp)
        ) {
            Text(AppStrings.t("ai_fetch"), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp))
            if (models.isEmpty()) {
                Text(AppStrings.t("ai_no_models"), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 16.dp))
            } else {
                Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    models.forEach { m ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(m) }.padding(vertical = 8.dp)) {
                            Text(m, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) { Text(AppStrings.t("ai_close")) }
        }
    }
}

@Composable
private fun AddProviderDialog(onAdd: (String, String, String, String) -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp))
                .padding(12.dp)
        ) {
            Text(AppStrings.t("ai_add_provider"), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp))
            OutlinedTextField(name, { name = it }, label = { Text(AppStrings.t("ai_provider_name")) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text(AppStrings.t("ai_base_url")) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(apiKey, { apiKey = it }, label = { Text(AppStrings.t("ai_api_key")) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(model, { model = it }, label = { Text(AppStrings.t("ai_model")) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onClose) { Text(AppStrings.t("ai_cancel")) }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { if (baseUrl.isNotBlank() || model.isNotBlank()) onAdd(name, baseUrl, apiKey, model) }) {
                    Text(AppStrings.t("ai_save"))
                }
            }
        }
    }
}

/** 读取并缩放图片为 base64 data URL（JPEG，最长边 1024px），供多模态发送；IO 线程执行。 */
suspend fun imageToDataUrl(context: Context, uri: Uri): String? =
    withContext(Dispatchers.IO) {
        try {
            val raw = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                ?: return@withContext null
            val maxSide = maxOf(raw.width, raw.height)
            val bmp = if (maxSide > 1024) {
                val f = 1024f / maxSide
                Bitmap.createScaledBitmap(raw, (raw.width * f).toInt(), (raw.height * f).toInt(), true)
            } else raw
            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, bos)
            "data:image/jpeg;base64," + android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        }
    }

private const val PAGE_CTX_MARK = "【网页上下文】"

private fun pageCites(answer: String, ctx: String?): List<Pair<Int, String>> {
    if (ctx.isNullOrBlank() || !ctx.startsWith(PAGE_CTX_MARK)) return emptyList()
    val map = HashMap<Int, String>()
    for (line in ctx.lines()) {
        val a = line.indexOf('['); if (a < 0) continue
        val b = line.indexOf(']', a); if (b < 0) continue
        val n = line.substring(a + 1, b).toIntOrNull() ?: continue
        if (n > 0) map[n] = line.substring(b + 1).trimStart(' ', '\t')
    }
    val refs = LinkedHashSet<Int>()
    var i = answer.indexOf('[')
    while (i >= 0) {
        val c = answer.indexOf(']', i)
        if (c < 0) break
        answer.substring(i + 1, c).toIntOrNull()?.let { refs.add(it) }
        i = answer.indexOf('[', c + 1)
    }
    return refs.sorted().mapNotNull { n -> map[n]?.let { n to it } }.toList()
}

private fun countBracketed(s: String): Int {
    var c = 0; var i = s.indexOf('[')
    while (i >= 0) { val b = s.indexOf(']', i); if (b < 0) break; s.substring(i + 1, b).toIntOrNull()?.let { c++ }; i = s.indexOf('[', b + 1) }
    return c
}


@Composable
private fun PageUserBubble(content: String) {
    val lines = content.lineSequence().toList()
    val title = lines.firstOrNull { it.startsWith("标题: ") }?.removePrefix("标题: ") ?: ""
    val q = lines.firstOrNull { it.startsWith("用户问题: ") }?.removePrefix("用户问题: ") ?: ""
    val cnt = countBracketed(content)
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalAlignment = Alignment.End) {
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AutoAwesome, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f))
                Spacer(Modifier.width(6.dp))
                Text(title.ifBlank { AppStrings.t("ai_page_attached") },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(4.dp))
            Text(q.ifBlank { AppStrings.t("ai_page_default_q") },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.height(2.dp))
            Text(AppStrings.t("ai_page_ctx_count").replace("{n}", cnt.toString()),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f))
        }
    }
}

private const val SEARCH_MARK = "【联网搜索】"

@Composable
private fun SearchUserBubble(content: String) {
    val lines = content.lines()
    val q = lines.firstOrNull { it.startsWith("【用户问题】") }?.removePrefix("【用户问题】")?.trim() ?: ""
    val results = ArrayList<Pair<String, String>>()
    for (l in lines) {
        if (l.startsWith("[S") && l.contains("]")) {
            val ti = l.indexOf(']')
            var rest = l.substring(ti + 1).trim()
            var url = ""
            val lt = rest.indexOf('<'); val gt = rest.lastIndexOf('>')
            if (lt >= 0 && gt > lt) { url = rest.substring(lt + 1, gt); rest = rest.substring(0, lt).trim() }
            results.add(rest to url)
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalAlignment = Alignment.End) {
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Search, null, Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f))
                Spacer(Modifier.width(6.dp))
                Text(AppStrings.t("ai_web_search"), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f))
            }
            if (q.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(q, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimary)
            }
            if (results.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(AppStrings.t("ai_results_count").replace("{n}", results.size.toString()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f))
                results.take(4).forEach { (t, u) ->
                    Text((if (t.isBlank()) u else t), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}

/** 一条联网来源。 */
private data class Src(val label: String, val url: String, val title: String)

/** 把 AiMessage.sources(JSON 数组 [{i,kind,url,title}]) 解析成列表。 */
private fun parseSources(json: String?): List<Src> {
    if (json.isNullOrBlank()) return emptyList()
    return try {
        val arr = JSONArray(json)
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Src(o.optString("i"), o.optString("url"), o.optString("title"))
        }.filter { it.url.isNotBlank() }
    } catch (e: Exception) { emptyList() }
}

/** 来源块：可点引用 + 二次抓取（抓取该来源正文展开）+ 交给 AI + 打开。 */
@Composable
private fun SourceBlock(srcs: List<Src>, onFeed: ((String) -> Unit)?, fetcher: ((String, (List<String>) -> Unit) -> Unit)?, onOpen: ((String) -> Unit)?) {
    if (srcs.isEmpty()) return
    val context = LocalContext.current
    Spacer(Modifier.height(8.dp))
    Text("📚 来源（" + srcs.size + "）", style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary)
    Column {
        srcs.forEach { s ->
            SourceRow(s, onFeed, fetcher) { url ->
                onOpen?.invoke(url) ?: runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        }
    }
}

@Composable
private fun SourceRow(s: Src, onFeed: ((String) -> Unit)?, fetcher: ((String, (List<String>) -> Unit) -> Unit)?, onOpen: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var fetched by remember { mutableStateOf(false) }
    val label = if (s.title.isNotBlank()) s.title else s.url
    Row(
        Modifier.fillMaxWidth()
            .clickable {
                open = !open
                if (open && !fetched) {
                    fetched = true
                    fetcher?.invoke(s.url) { text = it.joinToString("\n") }
                }
            }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("[${s.label}] ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f))
        if (open) Icon(Icons.Default.ExpandMore, "", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
    }
    if (open) {
        Column(Modifier.padding(start = 8.dp, top = 4.dp)) {
            if (text.isEmpty()) Text(if (fetched) "（该来源未能抓取到正文，可能被反爬/需登录）" else "抓取中…",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
            else Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 10, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f))
            Spacer(Modifier.height(4.dp))
            Row {
                TextButton(onClick = { onFeed?.invoke(s.url) }) { Text("🔁 交给 AI 分析") }
                TextButton(onClick = { onOpen(s.url) }) { Text("🔗 打开") }
            }
        }
    }
}
