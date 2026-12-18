package com.qiyu.browser.ui.screen

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.qiyu.browser.util.AppStrings
import com.qiyu.browser.util.ContainerEngine
import com.qiyu.browser.util.PtyTerminal
import com.qiyu.browser.util.SshContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContainerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val engine = remember { ContainerEngine(context) }
    val scope = rememberCoroutineScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    val prefs = remember { context.getSharedPreferences("nova_settings", Context.MODE_PRIVATE) }
    var showOnboarding by remember { mutableStateOf(!prefs.getBoolean("container_onboarded", false)) }
    val im = remember { context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager }
    val fieldFocus = remember { FocusRequester() }
    var input by remember { mutableStateOf("") }

    val downloadingIds = remember { mutableSetOf<String>() }
    val dlProgress = remember { mutableMapOf<String, Int>() }
    val dlSpeed = remember { mutableMapOf<String, Long>() }
    var dlVersion by remember { mutableIntStateOf(0) }   // 集合普通 remember 不自动观察，改后 bump 本值触发重算
    var active by remember { mutableStateOf<Pair<ContainerEngine.DistroInfo, String>?>(null) }
    var pty by remember { mutableStateOf<PtyTerminal?>(null) }
    var ssh by remember { mutableStateOf<SshContainer?>(null) }
    var sshBusy by remember { mutableStateOf(false) }
    var cmd by remember { mutableStateOf("") }
    var seq by remember { mutableIntStateOf(0) }
    var tick by remember { mutableIntStateOf(0) }
    var createFor by remember { mutableStateOf<ContainerEngine.DistroInfo?>(null) }
    var creating by remember { mutableStateOf(false) }
    var ptyReady by remember { mutableStateOf(false) }
    val lastEnterAt = remember { longArrayOf(0L) }   // 防连点：几百 ms 内重复“进入”忽略，避免连开多个 proot 崩溃
    // 进入容器后轮询 pty.hasOutput：首条提示符出来前显示“正在启动”，出来后清除
    LaunchedEffect(active) {
        val p = pty ?: return@LaunchedEffect
        ptyReady = false
        while (p.isRunning() && !p.hasOutput) kotlinx.coroutines.delay(400)
        ptyReady = true
    }

    LaunchedEffect(Unit) { tick++ }

    // 进入某容器实例（key = 容器目录名；基础=d.id，副本=d.id-N）
    fun enterInstance(d: ContainerEngine.DistroInfo, key: String) {
        val now = System.currentTimeMillis()
        if (now - lastEnterAt[0] < 400) return   // 防连点：400ms 内重复点忽略
        lastEnterAt[0] = now
        if (!engine.isUsable(key)) {
            android.widget.Toast.makeText(context, "该容器已损坏（缺 shell），请先点上方『重新下载/重新复制』重建", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        ssh?.close(); ssh = null
        pty?.finish(); pty = null
        active = Pair(d, key)
        scope.launch { engine.ensureFakerootAsync(key); engine.provisionSystemEtcAsync(key); engine.provisionLdconfigAsync(key) }
        val pt = PtyTerminal(context, key)
        pt.onShellFinished = { pty = null; active = null }
        pt.onTap = {
            main.post {
                runCatching { fieldFocus.requestFocus() }
                main.postDelayed({
                    val target = (context as? android.app.Activity)?.window?.currentFocus
                    if (target != null) runCatching { im.showSoftInput(target, android.view.inputmethod.InputMethodManager.SHOW_FORCED) }
                }, 100)
            }
        }
        pty = pt
        seq++
    }

    fun recreateOne(key: String) {
        val verb = if (key.contains("-")) "重新复制" else "重新下载"
        main.post { android.widget.Toast.makeText(context, "${verb}中（下载/复制 rootfs，可能要几十秒）…", android.widget.Toast.LENGTH_LONG).show() }
        scope.launch {
            val reason = runCatching { engine.recreateInstance(key) }.getOrNull()
            tick++
            main.post {
                if (reason.isNullOrEmpty()) android.widget.Toast.makeText(context, "${verb}完成", android.widget.Toast.LENGTH_SHORT).show()
                else android.widget.Toast.makeText(context, "${verb}失败: $reason", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    fun deleteInstance(key: String) {
        scope.launch {
            withContext(Dispatchers.IO) { engine.deleteInstance(key) }
            if (active?.second == key) { pty?.finish(); pty = null; active = null }
            tick++
            main.post { android.widget.Toast.makeText(context, "已删除", android.widget.Toast.LENGTH_SHORT).show() }
        }
    }

    fun cleanOne(key: String) {
        scope.launch {
            main.post { android.widget.Toast.makeText(context, "清理/修复中…", android.widget.Toast.LENGTH_SHORT).show() }
            val ok = withContext(Dispatchers.IO) { engine.cleanOrRepair(key) }
            tick++
            main.post { android.widget.Toast.makeText(context, if (ok) "已清理垃圾并修复 dpkg" else "清理完成（部分可能仍异常，可试重新下载）", android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    fun createOne(d: ContainerEngine.DistroInfo) {
        creating = true
        scope.launch {
            val r = runCatching { engine.createInstance(d) { p, _ -> main.post { dlProgress[d.id] = p } } }
            creating = false
            createFor = null
            tick++
            r.onFailure { e -> main.post { android.widget.Toast.makeText(context, "创建失败: " + (e.message ?: e.javaClass.simpleName), android.widget.Toast.LENGTH_LONG).show() } }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopAppBar(
            title = { Text(AppStrings.t("container")) },
            navigationIcon = {
                IconButton(onClick = {
                    pty?.finish()
                    pty = null
                    ssh?.close()
                    ssh = null
                    active = null
                    onBack()
                }) {
                    Icon(Icons.Default.ArrowBack, null)
                }
            }
        )

        when {
            showOnboarding -> {
                ContainerOnboarding(onDone = {
                    prefs.edit().putBoolean("container_onboarded", true).apply()
                    showOnboarding = false
                })
            }
            ssh != null -> {
                val s = ssh!!
                SshTerminalPanel(s, onClose = { s.close(); ssh = null })
            }
            active != null && pty != null -> {
            val p = pty!!
            Column(Modifier.fillMaxWidth().background(Color(0xFF000000))) {
                if (!ptyReady) Text("正在启动容器（首次约 10 秒，请耐心等待）…", color = Color(0xFF999999), modifier = Modifier.padding(10.dp))
                key(seq) {
                    AndroidView(
                        factory = {
                            val v = p.view(it)
                            // 终端 view 不抢焦点，否则会把焦点从隐藏输入框夺走，导致键盘无目标弹不出
                            runCatching { v.isFocusable = false; v.isFocusableInTouchMode = false }
                            v
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clickable {
                                runCatching { fieldFocus.requestFocus() }
                                main.postDelayed({
                                    val target = (context as? android.app.Activity)?.window?.currentFocus
                                    if (target != null) runCatching { im.showSoftInput(target, android.view.inputmethod.InputMethodManager.SHOW_FORCED) }
                                }, 120)
                            },
                        update = { _ -> }
                    )
                }
                // 隐藏输入目标：软键盘焦点落点；把“输入行”的增/删差异喂进 PTY（含键盘退格），回车执行
                TextField(
                    input,
                    { newText ->
                        val old = input
                        input = newText
                        val delta = when {
                            newText.length > old.length && newText.startsWith(old) -> newText.substring(old.length)
                            newText.length < old.length && old.startsWith(newText) -> "\u007f".repeat(old.length - newText.length)
                            else -> newText
                        }
                        if (delta.isNotEmpty()) p.send(delta)
                    },
                    modifier = Modifier.fillMaxWidth().height(1.dp).imePadding().focusRequester(fieldFocus),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { input = ""; p.send("\n") }),
                    colors = TextFieldDefaults.colors(
                        cursorColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        focusedTextColor = Color.Transparent,
                        unfocusedTextColor = Color.Transparent
                    )
                )
                // Termux 风格快捷键（键盘弹出时自动挡在键盘上方）
                TermuxExtraKeys { p.send(it) }
            }
            }
            else -> {
            LazyColumn(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Text(
                        AppStrings.t("container_hint"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
                item {
                    TextButton(onClick = { showOnboarding = true }) {
                        Text(AppStrings.t("ob_reconfig"))
                    }
                }
                items(engine.distros) { d ->
                    val instances = engine.instancesOf(d)
                    val baseReady = instances.isNotEmpty() && engine.isReady(d.id)
                    val activeKey = active?.let { if (it.first.id == d.id) it.second else null }
                    key(listOf(d.id, dlVersion)) {
                    DistroCard(
                        distro = d,
                        instances = instances,
                        activeKey = activeKey,
                        isDl = downloadingIds.contains(d.id),
                        progress = dlProgress[d.id] ?: 0,
                        speedBps = dlSpeed[d.id] ?: 0L,
                        baseReady = baseReady,
                        creating = creating,
                        onDownload = {
                            if (!downloadingIds.contains(d.id) && !baseReady) {
                                scope.launch {
                                    downloadingIds.add(d.id); dlProgress[d.id] = 0; dlSpeed[d.id] = 0L; dlVersion++
                                    val ok = engine.downloadAndExtract(d) { p, sp -> main.post { dlProgress[d.id] = p; dlSpeed[d.id] = sp; dlVersion++ } }
                                    downloadingIds.remove(d.id); dlVersion++
                                    if (ok) tick++
                                }
                            }
                        },
                        onEnter = { key -> enterInstance(d, key) },
                        onDelete = { key -> deleteInstance(key) },
                        onCreate = { createFor = d },
                        checkUsable = { engine.isUsable(it) },
                        onRecreate = { key -> recreateOne(key) },
                        onClean = { key -> cleanOne(key) }
                    )
                    }
                }
                item {
                    Text(
                        AppStrings.t("container_note"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        }
        }
    }
    if (createFor != null) {
        val d = createFor!!
        val baseBytes = engine.instanceSize(d.id)
        val free = engine.freeSpace()
        val enough = free >= baseBytes
        Dialog(onDismissRequest = { if (!creating) createFor = null }) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.padding(24.dp).fillMaxWidth()
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("新建容器", style = MaterialTheme.typography.titleMedium)
                    Text("会新建一个独立容器，额外占用约 ${engine.humanSize(baseBytes)}（按当前基础容器实际大小）。\n设备剩余可用约 ${engine.humanSize(free)}。",
                        style = MaterialTheme.typography.bodyMedium)
                    if (!enough) Text("⚠ 剩余空间可能不足，创建可能失败；建议先清理空间或用更小的 Alpine。",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { if (!creating) createFor = null }) { Text("取消") }
                        Button(onClick = { createOne(d) }, enabled = !creating && enough) { Text(if (creating) "创建中…" else "创建") }
                    }
                }
            }
        }
    }
}

/** 字节/秒 格式化成人类可读（xx KB/s 或 x.x MB/s）。 */
private fun fmtSpeed(bps: Long): String {
    if (bps <= 0) return ""
    return if (bps >= 1024L * 1024L) "%.1f MB/s".format(bps / 1048576.0)
    else "%.0f KB/s".format(bps / 1024.0)
}

@Composable
private fun DistroCard(
    distro: ContainerEngine.DistroInfo,
    instances: List<String>,
    activeKey: String?,
    isDl: Boolean,
    progress: Int,
    speedBps: Long,
    baseReady: Boolean,
    creating: Boolean,
    onDownload: () -> Unit,
    onEnter: (String) -> Unit,
    onDelete: (String) -> Unit,
    onCreate: () -> Unit,
    checkUsable: (String) -> Boolean,
    onRecreate: (String) -> Unit,
    onClean: (String) -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(AppStrings.t(distro.labelKey), style = MaterialTheme.typography.titleMedium)
                    Text(AppStrings.t(distro.sizeKey), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
                when {
                    isDl -> Text(
                        AppStrings.t("container_downloading").replace("{p}", progress.toString())
                            + (if (speedBps > 0) "  ·  " + fmtSpeed(speedBps) else ""),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    else -> Text("${instances.size} 个容器", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
            }
            if (!baseReady) {
                TextButton(onClick = onDownload) { Text(AppStrings.t("container_download")) }
            } else {
                instances.forEachIndexed { i, key ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            Text("容器 #${i + 1}${if (i == 0) "（基础）" else ""}", style = MaterialTheme.typography.bodyMedium)
                            if (key == activeKey) {
                                Text("●", color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.align(Alignment.TopEnd))
                            }
                        }
                        if (checkUsable(key)) {
                            TextButton(onClick = { onEnter(key) }) { Text(AppStrings.t("container_enter")) }
                        } else if (i > 0) {
                            TextButton(onClick = { onRecreate(key) }) { Text("重新复制") }
                        }
                        // 基础容器始终提供「重新下载」（强制重拉源 tar、替换 rootfs），即使“看起来可用”也能刷新
                        if (i == 0) {
                            TextButton(onClick = { onRecreate(key) }) { Text("重新下载") }
                        }
                        TextButton(onClick = { onDelete(key) }) { Text("删") }
                        TextButton(onClick = { onClean(key) }) { Text("清理") }
                    }
                }
                TextButton(onClick = onCreate, enabled = !creating) {
                    Text(if (creating) "创建中…" else "＋ 新建容器（多占一份空间）")
                }
            }
        }
    }
}

/** 终端额外按键（退格/Tab/Esc/Ctrl-C/方向键等），点击把对应字节喂进 PTY。 */
@Composable
private fun TermKey(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(32.dp)
    ) {
        Text(
            label,
            color = Color(0xFF4FC3F7),
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

/** Termux 风格快捷键行（两行）：键盘弹出时通过 imePadding 挡在软键盘上方。 */
@Composable
private fun TermuxExtraKeys(onKey: (String) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .imePadding()
            .background(Color(0xFF101014))
            .padding(horizontal = 2.dp, vertical = 2.dp)
    ) {
        ExtraRow(
            listOf(
                "ESC" to "\u001b", "/" to "/", "-" to "-", "HOME" to "\u001b[H",
                "↑" to "\u001b[A", "END" to "\u001b[F", "PGUP" to "\u001b[5~"
            ), onKey
        )
        ExtraRow(
            listOf(
                "⇥" to "\t", "⌫" to "\u007f", "^C" to "\u0003", "←" to "\u001b[D",
                "↓" to "\u001b[B", "→" to "\u001b[C", "PGDN" to "\u001b[6~"
            ), onKey
        )
    }
}

@Composable
private fun ExtraRow(keys: List<Pair<String, String>>, onKey: (String) -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        keys.forEach { (label, code) ->
            Text(
                label,
                color = Color(0xFF9FA8DA),
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f).clickable { onKey(code) }.padding(vertical = 6.dp)
            )
        }
    }
}

/** SSH 终端面板：xterm.js 真终端（WebView，维护屏幕缓冲/光标/颜色）+ 特殊按键 + 断开。 */
@Composable
private fun SshTerminalPanel(ssh: SshContainer, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val main = remember { Handler(Looper.getMainLooper()) }
    val webRef = remember { mutableStateOf<WebView?>(null) }
    var ready by remember { mutableStateOf(false) }
    val pending = remember { java.util.concurrent.ConcurrentLinkedQueue<String>() }

    fun flushToWebView(wv: WebView) {
        var item = pending.poll()
        while (item != null) {
            wv.evaluateJavascript("window.termWrite('$item')", null)
            item = pending.poll()
        }
    }
    fun emit(b64: String) {
        val wv = webRef.value
        if (ready && wv != null) wv.evaluateJavascript("window.termWrite('$b64')", null)
        else pending.offer(b64)
    }

    LaunchedEffect(ssh) {
        ssh.onOutput = { b64 -> main.post { emit(b64) } }
        ssh.onResult = { msg ->
            main.post {
                emit(android.util.Base64.encodeToString((msg + "\r\n").toByteArray(), android.util.Base64.NO_WRAP))
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0B0B0B))) {
            AndroidView(
                factory = { c ->
                    WebView(c).apply {
                        layoutParams = android.view.ViewGroup.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                        setBackgroundColor(android.graphics.Color.BLACK)
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = true
                        settings.allowFileAccessFromFileURLs = true
                        settings.allowUniversalAccessFromFileURLs = true
                        settings.domStorageEnabled = true
                        settings.defaultTextEncodingName = "utf-8"
                        settings.setSupportZoom(false)
                        isFocusableInTouchMode = true
                        addJavascriptInterface(Bridge(ssh), "AppBridge")
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                ready = true
                                view?.evaluateJavascript("window.termFit(); window.termFocus();", null)
                                flushToWebView(view!!)
                            }
                        }
                        loadUrl("file:///android_asset/terminal/terminal.html")
                        webRef.value = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF101014)).padding(horizontal = 3.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            TermKey("ESC") { ssh.send("\u001b") }
            TermKey("^C") { ssh.send("\u0003") }
            TermKey("Tab") { ssh.send("\t") }
            TermKey("←") { ssh.send("\u001b[D") }
            TermKey("↑") { ssh.send("\u001b[A") }
            TermKey("↓") { ssh.send("\u001b[B") }
            TermKey("→") { ssh.send("\u001b[C") }
            TermKey("断开") { onClose() }
        }
    }
}

/** WebView 与 Kotlin 的桥：键盘输入回传 + 终端尺寸变化。 */
private class Bridge(private val ssh: SshContainer) {
    @android.webkit.JavascriptInterface
    fun onData(d: String) { ssh.send(d) }

    @android.webkit.JavascriptInterface
    fun onResize(cols: Int, rows: Int) { ssh.resize(cols, rows) }
}
