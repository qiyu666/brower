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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.net.Uri
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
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
    var showCreate by remember { mutableStateOf(false) }
    var createPick by remember { mutableStateOf<ContainerEngine.DistroInfo?>(null) }
    var createName by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var createJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var ptyReady by remember { mutableStateOf(false) }
    val lastEnterAt = remember { longArrayOf(0L) }   // 防连点：几百 ms 内重复“进入”忽略，避免连开多个 proot 崩溃
    var pendingDel by remember { mutableStateOf<String?>(null) }   // 待确认删除的容器 key

    // 容器导入 / 导出
    var importBusy by remember { mutableStateOf(false) }
    var importProg by remember { mutableStateOf(0) }
    var importCancel by remember { mutableStateOf(false) }
    var exportKey by remember { mutableStateOf("") }
    var exportBusy by remember { mutableStateOf(false) }
    var exportProg by remember { mutableStateOf(0) }
    var exportCancel by remember { mutableStateOf(false) }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { u ->
            importBusy = true; importProg = 0; importCancel = false
            scope.launch {
                var err = ""; var key = ""
                try {
                    key = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(u)!!.use { ins ->
                            engine.importInstance(ins, { p, _ -> main.post { importProg = p } }, { importCancel })
                        }
                    }
                } catch (e: Exception) { err = e.message ?: "导入失败" }
                importBusy = false
                main.post {
                    android.widget.Toast.makeText(context, if (err.isEmpty()) "已导入容器 $key" else err,
                        if (err.isEmpty()) android.widget.Toast.LENGTH_SHORT else android.widget.Toast.LENGTH_LONG).show()
                    if (err.isEmpty()) tick++
                }
            }
        }
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
        uri?.let { u ->
            val key = exportKey
            exportBusy = true; exportProg = 0; exportCancel = false
            scope.launch {
                var ok = false; var err = ""
                try {
                    ok = withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(u)!!.use { os ->
                            engine.exportInstance(key, os, { p, _ -> main.post { exportProg = p } }, { exportCancel })
                        }
                    }
                } catch (e: Exception) { ok = false; err = e.message ?: "导出失败" }
                exportBusy = false
                main.post {
                    val msg = if (exportCancel) "已取消导出" else if (ok) "已导出 $key.tar.gz" else (if (err.isNotEmpty()) "导出失败: $err" else "导出失败")
                    android.widget.Toast.makeText(context, msg, if (ok) android.widget.Toast.LENGTH_SHORT else android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    fun startImport() { importPicker.launch(arrayOf("application/gzip", "application/x-tar", "application/octet-stream", "*/*")) }
    fun startExport(key: String) { exportKey = key; exportPicker.launch(key + ".tar.gz") }

    // 重命名容器
    var renameKey by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    fun openRename(key: String) {
        renameKey = key
        renameText = engine.containerName(key)
    }

    // 下载某发行版 rootfs（仅当尚无实例时可下；下载中不可重复）
    fun startDownload(d: ContainerEngine.DistroInfo) {
        if (downloadingIds.contains(d.id)) return
        scope.launch {
            downloadingIds.add(d.id); dlProgress[d.id] = 0; dlSpeed[d.id] = 0L; dlVersion++
            val ok = engine.downloadAndExtract(d) { p, sp -> main.post { dlProgress[d.id] = p; dlSpeed[d.id] = sp; dlVersion++ } }
            downloadingIds.remove(d.id); dlVersion++
            if (ok) tick++
        }
    }

    // 容器文件浏览器（浏览某容器 rootfs；设备文件已移到主菜单“设备文件”）
    var fileBrowserRoot by remember { mutableStateOf<java.io.File?>(null) }
    var fileBrowserTitle by remember { mutableStateOf("") }
    fun openContainerFiles(key: String) {
        fileBrowserTitle = "容器文件 · " + engine.containerName(key).ifEmpty { key }
        fileBrowserRoot = engine.containerDir(key)
    }

    // 展平为“每实例一张卡 + 无实例发行版一张下载卡 + 有实例发行版一张新建卡”，再两两成行
    val rows = remember(dlVersion, tick) {
        val cells = buildList {
            for (d in engine.distros) {
                val insts = engine.instancesOf(d)
                if (d.importOnly && insts.isEmpty()) continue
                for (k in insts) add(CellInstance(d, k))
                if (!d.importOnly && insts.isEmpty()) add(CellDownload(d))   // 无实例 → 下载卡；新建改为顶部“创建容器”按钮
            }
        }
        cells.chunked(2)
    }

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
            tick++; dlVersion++
            main.post {
                if (reason.isNullOrEmpty()) android.widget.Toast.makeText(context, "${verb}完成", android.widget.Toast.LENGTH_SHORT).show()
                else android.widget.Toast.makeText(context, "${verb}失败: $reason", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    fun deleteInstance(key: String) {
        scope.launch {
            // 先关该容器的 shell/ssh（proot 进程占着 rootfs 文件，不先关就删不净），再稍等释放
            if (active?.second == key) { pty?.finish(); pty = null; active = null }
            ssh?.close(); ssh = null
            kotlinx.coroutines.delay(400)
            val ok = withContext(Dispatchers.IO) { engine.deleteInstance(key) }
            tick++; dlVersion++
            main.post {
                android.widget.Toast.makeText(context, if (ok) "已删除" else "删除失败（可能有进程占用），请再试一次或重启 App 后再删", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    fun createOne(d: ContainerEngine.DistroInfo, name: String = "") {
        creating = true
        createJob = scope.launch {
            try {
                val key = withContext(Dispatchers.IO) { engine.createInstance(d) { p, _ -> main.post { dlProgress[d.id] = p } } }
                if (name.isNotBlank()) engine.setContainerName(key, name)
                tick++; dlVersion++
            } catch (e: kotlinx.coroutines.CancellationException) {
                tick++; dlVersion++
                main.post { android.widget.Toast.makeText(context, "已取消创建", android.widget.Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) {
                tick++; dlVersion++
                main.post { android.widget.Toast.makeText(context, "创建失败: " + (e.message ?: e.javaClass.simpleName), android.widget.Toast.LENGTH_LONG).show() }
            } finally {
                main.post { creating = false; createJob = null }
            }
        }
    }

    // 取消卡住的“创建中”（重下载可能几十秒）：取消协程 + 清理半成品 + 复位
    fun cancelCreate() { createJob?.cancel() }

    @Composable
    fun cellView(cell: ContainerCell) {
        when (cell) {
            is CellInstance -> {
                val idx = engine.instancesOf(cell.d).indexOf(cell.key) + 1
                InstanceCard(
                    accent = distroColor(cell.d.id),
                    name = engine.containerName(cell.key).ifEmpty { "容器 #$idx" },
                    systemLabel = AppStrings.t(cell.d.labelKey),
                    space = engine.humanSize(engine.instanceSize(cell.key)),
                    usable = engine.isUsable(cell.key),
                    active = active?.second == cell.key,
                    onEnter = { enterInstance(cell.d, cell.key) },
                    onExport = { startExport(cell.key) },
                    onFiles = { openContainerFiles(cell.key) },
                    onRename = { openRename(cell.key) },
                    onDelete = { pendingDel = cell.key },
                    onRecreate = if (cell.d.importOnly) null else ({ recreateOne(cell.key) })
                )
            }
            is CellDownload -> DownloadCard(
                accent = distroColor(cell.d.id),
                systemLabel = AppStrings.t(cell.d.labelKey),
                sizeText = AppStrings.t(cell.d.sizeKey),
                isDl = downloadingIds.contains(cell.d.id),
                progress = dlProgress[cell.d.id] ?: 0,
                speed = dlSpeed[cell.d.id] ?: 0L,
                onDownload = { startDownload(cell.d) }
            )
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
            fileBrowserRoot != null -> {
                FileBrowserView(fileBrowserRoot!!, fileBrowserTitle) { fileBrowserRoot = null }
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showOnboarding = true }) {
                            Text(AppStrings.t("ob_reconfig"))
                        }
                        OutlinedButton(onClick = { startImport() }, shape = RoundedCornerShape(10.dp)) {
                            Text(AppStrings.t("container_import"))
                        }
                        OutlinedButton(
                            onClick = {
                                createPick = engine.distros.firstOrNull { !it.importOnly && engine.isReady(it.id) }
                                createName = ""
                                showCreate = true
                            },
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(AppStrings.t("container_create"))
                        }
                    }
                }
                items(rows, key = { r -> r.joinToString("|") { it.cellKey() } }) { r ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Row(Modifier.weight(1f)) { cellView(r[0]) }
                        if (r.size > 1) Row(Modifier.weight(1f)) { cellView(r[1]) } else Row(Modifier.weight(1f)) { }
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
    // 创建容器：选系统（仅已下载 base 的可选）+ 自定义名（顶部“创建容器”按钮触发）
    if (showCreate) {
        val pick = createPick
        val free = engine.freeSpace()
        val pickReady = pick != null && engine.isReady(pick.id)
        Dialog(onDismissRequest = { if (!creating) showCreate = false }) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.padding(24.dp).fillMaxWidth()
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("创建容器", style = MaterialTheme.typography.titleMedium)
                    Text("选择系统：", style = MaterialTheme.typography.labelMedium)
                    engine.distros.filter { !it.importOnly }.forEach { d ->
                        val ready = engine.isReady(d.id)
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = !creating) { createPick = d }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                Modifier.size(20.dp).clip(CircleShape)
                                    .border(2.dp, if (createPick?.id == d.id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                            ) {
                                if (createPick?.id == d.id) {
                                    Box(Modifier.fillMaxSize().padding(5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(AppStrings.t(d.labelKey), style = MaterialTheme.typography.bodyMedium)
                                Text(AppStrings.t(d.sizeKey) + if (ready) "" else "（未下载）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (ready) 0.5f else 0.85f))
                            }
                        }
                    }
                    TextField(
                        value = createName,
                        onValueChange = { createName = it },
                        label = { Text("容器名（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("剩余可用约 ${engine.humanSize(free)}" + (if (pickReady) "" else "；所选系统未下载，无法创建"),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (pickReady) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f) else MaterialTheme.colorScheme.error)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (creating) {
                            OutlinedButton(onClick = { cancelCreate(); showCreate = false }) { Text("取消创建") }
                        } else {
                            TextButton(onClick = { showCreate = false }) { Text("取消") }
                            Button(onClick = { createOne(pick!!, createName); showCreate = false }, enabled = pickReady) { Text("创建") }
                        }
                    }
                }
            }
        }
    }

    // 导入 / 导出 进度对话框
    if (importBusy) {
        AlertDialog(
            onDismissRequest = { importCancel = true },
            title = { Text("正在导入容器…") },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("导入中 $importProg%", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(progress = { importProg / 100f }, Modifier.fillMaxWidth())
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { importCancel = true }) { Text("取消") } }
        )
    }
    if (exportBusy) {
        AlertDialog(
            onDismissRequest = { exportCancel = true },
            title = { Text("正在导出 $exportKey …") },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("导出中 $exportProg%", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(progress = { exportProg / 100f }, Modifier.fillMaxWidth())
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { exportCancel = true }) { Text("取消") } }
        )
    }
    if (renameKey != null) {
        val key = renameKey!!
        AlertDialog(
            onDismissRequest = { renameKey = null },
            title = { Text("重命名容器") },
            text = {
                TextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("名称（留空 = 容器 #N）") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    engine.setContainerName(key, renameText)
                    renameKey = null
                    tick++
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renameKey = null }) { Text("取消") } }
        )
    }

    // 删除容器确认
    if (pendingDel != null) {
        val key = pendingDel!!
        AlertDialog(
            onDismissRequest = { pendingDel = null },
            title = { Text("删除容器？") },
            text = { Text("将删除容器「$key」及其 rootfs 数据，不可恢复。确认删除？") },
            confirmButton = {
                TextButton(onClick = { pendingDel = null; deleteInstance(key) }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { pendingDel = null }) { Text("取消") } }
        )
    }
}

/** 字节/秒 格式化成人类可读（xx KB/s 或 x.x MB/s）。 */
private fun fmtSpeed(bps: Long): String {
    if (bps <= 0) return ""
    return if (bps >= 1024L * 1024L) "%.1f MB/s".format(bps / 1048576.0)
    else "%.0f KB/s".format(bps / 1024.0)
}

@Composable
private fun InstanceCard(
    accent: Color,
    name: String,
    systemLabel: String,
    space: String,
    usable: Boolean,
    active: Boolean,
    onEnter: () -> Unit,
    onExport: () -> Unit,
    onFiles: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onRecreate: (() -> Unit)?
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // 容器名（+ 活动指示灯）
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (active) Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(accent))
            }
            // 系统 / 已占用
            Text("系统：$systemLabel", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            Text("已占用：$space", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            // 主操作：进入
            Button(onClick = onEnter, enabled = usable, shape = RoundedCornerShape(9.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp), modifier = Modifier.fillMaxWidth()) {
                Text(if (usable) AppStrings.t("container_enter") else "已损坏，先重建", style = MaterialTheme.typography.bodyMedium)
            }
            // 次操作：导出 / 文件 / 重命名 / 重建
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = onExport) { Text(AppStrings.t("container_export"), style = MaterialTheme.typography.bodySmall) }
                IconButton(onClick = onFiles) { Icon(Icons.Default.Folder, "文件", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), modifier = Modifier.size(17.dp)) }
                IconButton(onClick = onRename) { Icon(Icons.Default.Edit, "重命名", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), modifier = Modifier.size(17.dp)) }
                onRecreate?.let { rb -> TextButton(onClick = rb) { Text("重建", style = MaterialTheme.typography.bodySmall) } }
            }
            // 删除（醒目：整行红色按钮 + 删前确认）
            Button(onClick = onDelete, shape = RoundedCornerShape(9.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp), modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Delete, null, Modifier.size(16.dp), tint = Color.White)
                Spacer(Modifier.size(6.dp))
                Text("删除容器", style = MaterialTheme.typography.bodyMedium, color = Color.White)
            }
        }
    }
}

@Composable
private fun DownloadCard(
    accent: Color, systemLabel: String, sizeText: String,
    isDl: Boolean, progress: Int, speed: Long, onDownload: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    Text(systemLabel.take(1).uppercase(), color = accent, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
                Column(Modifier.weight(1f)) {
                    Text(systemLabel, style = MaterialTheme.typography.titleSmall)
                    Text(sizeText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                }
            }
            if (isDl) {
                Text("下载中 $progress%" + (if (speed > 0) " · " + fmtSpeed(speed) else ""),
                    style = MaterialTheme.typography.labelSmall, color = accent)
                LinearProgressIndicator(progress = progress / 100f, modifier = Modifier.fillMaxWidth(), color = accent)
            } else {
                Button(onClick = onDownload, shape = RoundedCornerShape(9.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(AppStrings.t("container_download"), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** 容器列表页的网格单元格：实例卡 / 下载卡。 */
sealed class ContainerCell {
    abstract fun cellKey(): String
}
data class CellInstance(val d: ContainerEngine.DistroInfo, val key: String) : ContainerCell() {
    override fun cellKey() = "i" + key
}
data class CellDownload(val d: ContainerEngine.DistroInfo) : ContainerCell() {
    override fun cellKey() = "d" + d.id
}

/** 发行版配色（Alpine 青、Debian 红、Ubuntu 橙），用于列表页图标/进度/强调。 */
private fun distroColor(id: String): Color = when (id) {
    "alpine" -> Color(0xFF4FD6BE)
    "debian" -> Color(0xFFED1954)
    "ubuntu" -> Color(0xFFE95420)
    else -> Color(0xFF5CCFE6)
}

/** 终端额外按键（退格/Tab/Esc/Ctrl-C/方向键等），点击把对应字节喂进 PTY。 */
@Composable
private fun TermKey(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(32.dp)
    ) {
        Text(label, color = Color(0xFF4FC3F7), fontSize = 13.sp, fontFamily = FontFamily.Monospace)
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
            listOf("ESC" to "\u001b", "/" to "/", "-" to "-", "HOME" to "\u001b[H", "↑" to "\u001b[A", "END" to "\u001b[F", "PGUP" to "\u001b[5~"), onKey
        )
        ExtraRow(
            listOf("⇥" to "\t", "⌫" to "\u007f", "^C" to "\u0003", "←" to "\u001b[D", "↓" to "\u001b[B", "→" to "\u001b[C", "PGDN" to "\u001b[6~"), onKey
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
