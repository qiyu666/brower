package com.qiyu.browser.ui.screen

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qiyu.browser.util.AppStrings
import com.qiyu.browser.util.ContainerEngine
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

    var downloading by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0) }
    var active by remember { mutableStateOf<ContainerEngine.DistroInfo?>(null) }
    var out by remember { mutableStateOf("") }
    var cmd by remember { mutableStateOf("") }
    var proc by remember { mutableStateOf<Process?>(null) }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { tick++ }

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
            // 终端
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopStart) {
                Text(
                    out,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = Color(0xFFE0E0E0),
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .background(Color(0xFF101014))
                        .padding(10.dp)
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1A1A20))
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("$ ", color = Color(0xFF4FC3F7), fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                TextField(
                    cmd,
                    { cmd = it },
                    modifier = Modifier
                        .weight(1f)
                        .background(Color.Transparent, RoundedCornerShape(8.dp))
                        .padding(horizontal = 6.dp),
                    singleLine = true,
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
                TextButton(onClick = {
                    val p = proc
                    val line = cmd
                    if (p != null && line.isNotBlank()) {
                        main.post { out += "$ " + line + "\n" }
                        scope.launch(Dispatchers.IO) {
                            try {
                                val os = p.outputStream
                                os.write((line + "\n").toByteArray())
                                os.flush()
                            } catch (e: Exception) {
                                main.post { out += "[写入失败: ${e.message}]\n" }
                            }
                        }
                        cmd = ""
                    }
                }) { Text(AppStrings.t("container_run")) }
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
                                    out = "[已启动 ${AppStrings.t(d.labelKey)}，正在连接…]\n"
                                    // 启动自动探测：跑一条命令验证 shell 是否真的起来了
                                    scope.launch(Dispatchers.IO) {
                                        runCatching {
                                            val os = r.outputStream
                                            os.write("echo '== 容器就绪 =='; cat /etc/os-release 2>/dev/null | head -1; echo PATH=\$PATH; echo done\n".toByteArray())
                                            os.flush()
                                        }
                                    }
                                    scope.launch(Dispatchers.IO) {
                                        runCatching {
                                            r.inputStream.bufferedReader().forEachLine { l -> main.post { out += l + "\n" } }
                                        }
                                        main.post { out += "[输出流已关闭]\n" }
                                    }
                                    scope.launch(Dispatchers.IO) {
                                        runCatching {
                                            r.errorStream.bufferedReader().forEachLine { l -> main.post { out += l + "\n" } }
                                        }
                                    }
                                    scope.launch(Dispatchers.IO) {
                                        val code = runCatching { r.waitFor() }.getOrDefault(-1)
                                        main.post { out += "[进程已结束，退出码 $code]\n" }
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
