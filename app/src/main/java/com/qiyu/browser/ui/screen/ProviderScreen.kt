package com.qiyu.browser.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qiyu.browser.model.ModelProvider
import com.qiyu.browser.util.AiClient
import com.qiyu.browser.util.AppStrings
import com.qiyu.browser.viewmodel.SettingsViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/** 统一供应商管理页：列表 + 每个供应商的配置（基本信息/价格/模型）。替代原散落在“AI 助手”里的设置项。 */
@Composable
fun ProviderScreen(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val providers by viewModel.providers.collectAsStateWithLifecycle()
    val activeId by viewModel.activeProviderId.collectAsStateWithLifecycle()
    var openId by remember { mutableStateOf<Long?>(null) }   // null=列表；-1=新增；否则=某供应商详情
    val editing = if (openId == null || openId == -1L) null else providers.find { it.id == openId }
    val scope = rememberCoroutineScope()
    // 批量删除
    var selectionMode by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var confirmDelete by remember { mutableStateOf<List<Long>?>(null) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("←", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { if (openId == null) onBack() else openId = null })
            Spacer(Modifier.width(8.dp))
            Text(
                if (openId == null) AppStrings.t("ai_provider_title")
                else (providers.find { it.id == openId }?.name ?: AppStrings.t("ai_add_provider")),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface
            )
            if (openId == null) {
                if (selectionMode) {
                    TextButton(onClick = { if (selected.isNotEmpty()) confirmDelete = selected.toList() }) {
                        Text(
                            if (selected.isEmpty()) AppStrings.t("ai_delete_selected")
                            else AppStrings.t("ai_delete_selected") + "(${selected.size})",
                            color = Color(0xFFE57373),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    TextButton(onClick = { selectionMode = false; selected = emptySet() }) {
                        Text(AppStrings.t("ai_batch_done"), style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    TextButton(onClick = { selectionMode = true; selected = emptySet() }) {
                        Text(AppStrings.t("ai_batch_manage"), style = MaterialTheme.typography.bodyMedium)
                    }
                    IconButton(onClick = { openId = -1L }) {
                        Icon(Icons.Filled.Add, AppStrings.t("ai_add_provider"), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                    }
                }
            }
        }
        if (openId == null) {
            ProviderListView(
                providers, activeId, selectionMode, selected,
                onOpen = { openId = it },
                onToggleSelect = { selected = if (it in selected) selected - it else selected + it },
                onActivate = { viewModel.activateProvider(it) }
            )
        } else {
            ProviderDetailView(
                existing = editing,
                viewModel = viewModel,
                activeId = activeId,
                scope = scope,
                onBackTo = { openId = null },
                onActivate = { viewModel.activateProvider(it) }
            )
        }
        confirmDelete?.let { ids ->
            AlertDialog(
                onDismissRequest = { confirmDelete = null },
                title = { Text("${AppStrings.t("ai_delete_selected")}（${ids.size}）") },
                text = { Text(AppStrings.t("ai_batch_delete_confirm")) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDelete = null; selected = emptySet(); selectionMode = false
                        scope.launch { ids.forEach { viewModel.deleteProvider(it) } }
                    }) { Text("删除", color = Color(0xFFE57373)) }
                },
                dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(AppStrings.t("ai_batch_done")) } }
            )
        }
    }
}

@Composable
private fun ProviderListView(
    providers: List<ModelProvider>,
    activeId: Long,
    selectionMode: Boolean,
    selected: Set<Long>,
    onOpen: (Long) -> Unit,
    onToggleSelect: (Long) -> Unit,
    onActivate: (Long) -> Unit
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        providers.forEach { p ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { if (selectionMode) onToggleSelect(p.id) else onOpen(p.id) }
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Avatar(p.name.ifBlank { p.baseUrl })
                Spacer(Modifier.width(12.dp))
                if (selectionMode) Checkbox(checked = p.id in selected, onCheckedChange = { onToggleSelect(p.id) })
                Column(Modifier.weight(1f)) {
                    Text(p.name.ifBlank { p.baseUrl }, style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        (if (p.model.isNotBlank()) p.model else p.baseUrl) + if (p.id == activeId) " · " + AppStrings.t("ai_active") else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (p.id == activeId) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                if (!selectionMode) {
                    if (p.id == activeId) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary)
                    IconButton(onClick = { onActivate(p.id) }) {
                        Icon(Icons.Filled.Key, AppStrings.t("ai_active"), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (providers.isEmpty()) {
            Text(AppStrings.t("ai_no_models"), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ProviderDetailView(
    existing: ModelProvider?,
    viewModel: SettingsViewModel,
    activeId: Long,
    scope: kotlinx.coroutines.CoroutineScope,
    onBackTo: () -> Unit,
    onActivate: (Long) -> Unit
) {
    val pid = existing?.id ?: -1L
    var name by remember(pid) { mutableStateOf(existing?.name ?: "") }
    var key by remember(pid) { mutableStateOf(existing?.apiKey ?: "") }
    var url by remember(pid) { mutableStateOf(existing?.baseUrl ?: "") }
    var price by remember(pid) { mutableStateOf((existing?.price?.takeIf { it > 0.0 })?.let { "%.2f".format(it) } ?: "") }
    var priceOut by remember(pid) { mutableStateOf((existing?.priceOut?.takeIf { it > 0.0 })?.let { "%.2f".format(it) } ?: "") }
    var priceCache by remember(pid) { mutableStateOf((existing?.priceCache?.takeIf { it > 0.0 })?.let { "%.2f".format(it) } ?: "") }
    var priceHigh by remember(pid) { mutableStateOf((existing?.priceHigh?.takeIf { it > 0.0 })?.let { "%.2f".format(it) } ?: "") }
    var priceOutHigh by remember(pid) { mutableStateOf((existing?.priceOutHigh?.takeIf { it > 0.0 })?.let { "%.2f".format(it) } ?: "") }
    var priceCacheHigh by remember(pid) { mutableStateOf((existing?.priceCacheHigh?.takeIf { it > 0.0 })?.let { "%.2f".format(it) } ?: "") }
    var highPeakHour by remember(pid) { mutableStateOf(existing?.highPeakHour?.takeIf { it >= 0 }?.toString() ?: "") }
    var lowPeakHour by remember(pid) { mutableStateOf(existing?.lowPeakHour?.takeIf { it >= 0 }?.toString() ?: "") }
    var currency by remember(pid) { mutableStateOf(existing?.currency ?: "$") }
    var maxCtx by remember(pid) { mutableStateOf(existing?.maxContext ?: 0) }
    var maxCtxMsg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var showKey by remember { mutableStateOf(false) }
    var remoteModels by remember { mutableStateOf<List<String>?>(null) }
    var fetching by remember { mutableStateOf(false) }
    var newModel by remember { mutableStateOf("") }

    val pIn = price.toDoubleOrNull() ?: 0.0
    val pOut = priceOut.toDoubleOrNull() ?: 0.0
    val pCache = priceCache.toDoubleOrNull() ?: 0.0
    val pHigh = priceHigh.toDoubleOrNull() ?: 0.0
    val pOutHigh = priceOutHigh.toDoubleOrNull() ?: 0.0
    val pCacheHigh = priceCacheHigh.toDoubleOrNull() ?: 0.0
    val highHour = highPeakHour.trim().toIntOrNull() ?: -1
    val lowHour = lowPeakHour.trim().toIntOrNull() ?: -1
    val provModels = if (pid > 0L) viewModel.providerModels(pid) else emptyList()

    fun save() {
        val base = AiClient.normalizeBaseUrl(url)
        if (pid > 0L && existing != null) {
            viewModel.updateProvider(pid) {
                it.copy(name = name.ifBlank { it.name }, baseUrl = base, apiKey = key,
                    price = pIn, priceOut = pOut, priceCache = pCache, priceHigh = pHigh, priceOutHigh = pOutHigh, priceCacheHigh = pCacheHigh, highPeakHour = highHour, lowPeakHour = lowHour, currency = currency.ifBlank { "$" })
            }
        } else {
            viewModel.addProvider(name, base, key,
                model = "", price = pIn, priceOut = pOut, priceCache = pCache, priceHigh = pHigh, priceOutHigh = pOutHigh, priceCacheHigh = pCacheHigh, highPeakHour = highHour, lowPeakHour = lowHour, currency = currency.ifBlank { "$" })
        }
        onBackTo()
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        // 基本信息
        SectionHead(AppStrings.t("ai_basic"))
        OutlinedTextField(name, { name = it }, label = { Text(AppStrings.t("ai_provider_name")) },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(key, { key = it }, label = { Text(AppStrings.t("ai_api_key")) },
            singleLine = true, visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showKey = !showKey }) {
                    Icon(Icons.Filled.Visibility, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                }
            }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(url, { url = it }, label = { Text(AppStrings.t("ai_base_url")) },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(AppStrings.t("ai_activate"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface)
            Switch(checked = pid != -1L && activeId == pid, onCheckedChange = { if (it) onActivate(pid) },
                enabled = pid != -1L)
        }
        if (pid > 0L) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("最大上下文：" + (if (maxCtx > 0) "$maxCtx tokens" else "未拉取") + (if (maxCtxMsg.isNotEmpty()) "（$maxCtxMsg)" else ""),
                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                TextButton(onClick = {
                    maxCtxMsg = "拉取中…"
                    scope.launch {
                        val r = viewModel.fetchProviderMaxContext(pid)
                        if (r != null) { maxCtx = r; maxCtxMsg = "" } else maxCtxMsg = "拉取失败"
                    }
                }) { Text("拉取") }
            }
        }

        Spacer(Modifier.height(16.dp))
        // 价格
        SectionHead(AppStrings.t("ai_price"))
        OutlinedTextField(price, { price = it }, label = { Text(AppStrings.t("ai_price")) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(priceOut, { priceOut = it }, label = { Text(AppStrings.t("ai_price_out")) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(priceCache, { priceCache = it }, label = { Text(AppStrings.t("ai_price_cache")) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(priceHigh, { priceHigh = it }, label = { Text(AppStrings.t("ai_price_high")) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(priceOutHigh, { priceOutHigh = it }, label = { Text(AppStrings.t("ai_price_out_high")) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(priceCacheHigh, { priceCacheHigh = it }, label = { Text(AppStrings.t("ai_price_cache_high")) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(highPeakHour, { highPeakHour = it }, label = { Text(AppStrings.t("ai_peak_high")) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(lowPeakHour, { lowPeakHour = it }, label = { Text(AppStrings.t("ai_peak_low")) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(currency, { currency = it }, label = { Text(AppStrings.t("ai_currency")) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())

        Spacer(Modifier.height(16.dp))
        // 模型
        SectionHead(AppStrings.t("ai_model_list") + " (" + provModels.size + ")")
        if (pid > 0L) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    remoteModels = null; fetching = true
                    scope.launch {
                        try { remoteModels = AiClient.fetchModels(AiClient.normalizeBaseUrl(url), key) }
                        catch (e: Exception) { remoteModels = AiClient.presetModels(AiClient.normalizeBaseUrl(url)) }
                        fetching = false
                    }
                }) {
                    Icon(Icons.Filled.Cloud, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(AppStrings.t("ai_fetch"))
                }
                if (fetching) Text(AppStrings.t("ai_fetching"), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
            }
            // 该供应商已有模型（可切换/删除）
            provModels.forEach { m ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onActivate(m.id) }
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (m.id == activeId) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                    Text(m.model.ifBlank { AppStrings.t("ai_model") }, Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (m.id == activeId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!m.builtin) {
                        IconButton(onClick = { viewModel.deleteProvider(m.id) }, modifier = Modifier.size(22.dp)) {
                            Icon(Icons.Filled.Delete, null, Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            // 添加模型
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(newModel, { newModel = it }, label = { Text(AppStrings.t("ai_add_model")) },
                    singleLine = true, modifier = Modifier.weight(1f))
                TextButton(onClick = { val m = newModel.trim(); if (m.isNotEmpty()) { viewModel.addModelToProvider(pid, m); newModel = "" } }) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            // 拉取到的候选模型
            remoteModels?.takeIf { it.isNotEmpty() }?.let { list ->
                Spacer(Modifier.height(8.dp))
                Text(AppStrings.t("ai_fetch"), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                list.forEach { m ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable {
                            viewModel.addModelToProvider(pid, m); remoteModels = null
                        }.padding(vertical = 6.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(m, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { viewModel.addModelToProvider(pid, m); remoteModels = null }) {
                            Text(AppStrings.t("ai_add_model"), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        } else {
            Text(AppStrings.t("ai_save_first"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
        }

        Spacer(Modifier.height(16.dp))
        // 保存
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { onBackTo() }) { Text(AppStrings.t("ai_cancel")) }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { save() }) { Text(AppStrings.t("ai_save")) }
        }
    }
}

@Composable
private fun SectionHead(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(vertical = 8.dp))
}

@Composable
private fun Avatar(seed: String) {
    val palette = listOf(0xFF3B82F6, 0xFF8B5CF6, 0xFFEF4444, 0xFFF59E0B, 0xFF10B981, 0xFFEC4899, 0xFF06B6D4, 0xFFF97316)
    val idx = if (seed.isEmpty()) 0 else ((seed.hashCode() % palette.size) + palette.size) % palette.size
    val c = Color(palette[idx])
    Box(Modifier.size(40.dp).background(c, CircleShape), contentAlignment = Alignment.Center) {
        Text((seed.firstOrNull()?.uppercase() ?: "?"), color = Color.White, fontWeight = FontWeight.Bold)
    }
}
