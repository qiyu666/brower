package com.qiyu.browser.ui.screen

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qiyu.browser.util.AppStrings
import com.qiyu.browser.util.ContainerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContainerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val engine = remember { ContainerEngine(context) }
    val scope = rememberCoroutineScope()
    val main = remember { Handler(Looper.getMainLooper()) }

    var downloading by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0) }
    var active by remember { mutableStateOf<ContainerEngine.DistroInfo?>(null) }
    var out by remember { mutableStateOf("") }
    var cmd by remember { mutableStateOf("") }
    var proc by remember { mutableStateOf<Process?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val focusReq = remember { FocusRequester() }
    val termScroll = rememberScrollState()

    LaunchedEffect(Unit) { tick++ }
    // 进终端后自动聚焦输入行（自动弹键盘）
    LaunchedEffect(active) {
        if (active != null) {
            delay(500)
            focusReq.requestFocus()
        }
    }
    // 输出变化自动滚到最底部
    LaunchedEffect(out) {
        if (out.isNotEmpty()) termScroll.scrollTo(termScroll.maxValue)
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
                    proc?.destroy()
                    proc = null
                    active = null
                    onBack()
                }) {
                    Icon(Icons.Default.ArrowBack, null)
                }
            }
        )

        if (active != null) {
            // 终端输出（点一下可聚焦到下方输入行打字）
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomStart) {
                Text(
                    out,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = Color(0xFFE0E0E0),
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(termScroll)
                        .background(Color(0xFF101014))
                        .padding(10.dp)
                        .clickable { focusReq.requestFocus() }
                )
            }
            // 输入行：回车提交，无「运行」按钮；你打的命令会喂给前台程序（apt 的 y/n、sudo 等）
            val send = {
                val p = proc
                val c = cmd
                if (p != null && c.isNotBlank()) {
                    out += "~ $ " + c + "\n"
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            val os = p.outputStream
                            os.write(c.toByteArray())
                            os.write("\n".toByteArray())
                            os.flush()
                        }.onFailure { main.post { out += "[写入失败: ${it.message}]\n" } }
                    }
                    cmd = ""
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF101014))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("~ $ ", color = Color(0xFF4FC3F7), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                TextField(
                    cmd,
                    { cmd = it },
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusReq)
                        .background(Color.Transparent),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                    colors = TextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = Color(0xFF4FC3F7),
                        focusedLabelColor = Color.White,
                        unfocusedLabelColor = Color.White,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        color = Color.White
                    )
                )
            }
        } else {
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
                items(engine.distros) { d ->
                    val ready = engine.isReady(d.id)
                    val isDl = downloading == d.id
                    ContainerRow(
                        title = AppStrings.t(d.labelKey),
                        sizeNote = AppStrings.t(d.sizeKey),
                        ready = ready,
                        isDl = isDl,
                        progress = progress,
                        onDownload = {
                            if (isDl || ready) return@ContainerRow
                            scope.launch {
                                downloading = d.id
                                progress = 0
                                val ok = engine.downloadAndExtract(d) { p -> main.post { progress = p } }
                                downloading = null
                                if (ok) tick++
                            }
                        },
                        onEnter = {
                            when (val r = engine.launchShell(d)) {
                                is Process -> {
                                    proc = r
                                    active = d
                                    cmd = ""
                                    out = "~ $ "
                                    // stdout：所有输出直接进终端
                                    scope.launch(Dispatchers.IO) {
                                        runCatching {
                                            r.inputStream.bufferedReader().forEachLine { l -> main.post { out += l + "\n" } }
                                        }
                                    }
                                    scope.launch(Dispatchers.IO) {
                                        runCatching {
                                            r.errorStream.bufferedReader().forEachLine { l ->
                                                if (l.startsWith("proot warning")) return@forEachLine
                                                main.post { out += l + "\n" }
                                            }
                                        }
                                    }
                                    scope.launch(Dispatchers.IO) {
                                        val code = runCatching { r.waitFor() }.getOrDefault(-1)
                                        main.post { out += "\n[进程已结束，退出码 $code] " }
                                    }
                                }
                                else -> {
                                    active = d
                                    out = (r as String).removePrefix("!") + "\n"
                                    cmd = ""
                                }
                            }
                        }
                    )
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

@Composable
private fun ContainerRow(
    title: String,
    sizeNote: String,
    ready: Boolean,
    isDl: Boolean,
    progress: Int,
    onDownload: () -> Unit,
    onEnter: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(sizeNote, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
            when {
                isDl -> {
                    Text(
                        AppStrings.t("container_downloading").replace("{p}", progress.toString()),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                ready -> {
                    TextButton(onClick = onEnter) { Text(AppStrings.t("container_enter")) }
                }
                else -> {
                    TextButton(onClick = onDownload) { Text(AppStrings.t("container_download")) }
                }
            }
        }
    }
}
