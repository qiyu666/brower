package com.qiyu.browser.ui.screen

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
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

    var downloading by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0) }
    var active by remember { mutableStateOf<ContainerEngine.DistroInfo?>(null) }
    var pty by remember { mutableStateOf<PtyTerminal?>(null) }
    var ssh by remember { mutableStateOf<SshContainer?>(null) }
    var sshOut by remember { mutableStateOf("") }
    var sshBusy by remember { mutableStateOf(false) }
    var cmd by remember { mutableStateOf("") }
    var seq by remember { mutableIntStateOf(0) }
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
            ssh != null -> {
                val s = ssh!!
                SshTerminalPanel(s, sshOut, onSend = { s.send(it) }, onClose = { s.close(); ssh = null })
            }
            active != null && pty != null -> {
            val p = pty!!
            Column(Modifier.fillMaxWidth()) {
                key(seq) {
                    AndroidView(
                        factory = { p.view(it) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(Color(0xFF000000)),
                        update = { _ -> }
                    )
                }
                // 额外按键（喂给 PTY）：退格/Tab/Esc/Ctrl-C/方向键
                Row(
                    Modifier.fillMaxWidth().background(Color(0xFF101014)).padding(horizontal = 6.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    TermKey("⌫") { p.send("\u007f") }
                    TermKey("Tab") { p.send("\t") }
                    TermKey("Esc") { p.send("\u001b") }
                    TermKey("^C") { p.send("\u0003") }
                    TermKey("↑") { p.send("\u001b[A") }
                    TermKey("↓") { p.send("\u001b[B") }
                    TermKey("←") { p.send("\u001b[D") }
                    TermKey("→") { p.send("\u001b[C") }
                }
                // 输入行：回车把命令喂进终端（真 tty，apt 能问 [Y/n]、nano 能全屏）
                Row(
                    Modifier.fillMaxWidth().background(Color(0xFF101014)).padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextField(
                        cmd,
                        { cmd = it },
                        modifier = Modifier.weight(1f).background(Color.Transparent),
                        singleLine = true,
                        placeholder = { Text("输入命令，回车执行", color = Color(0xFF555555), fontFamily = FontFamily.Monospace) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { p.send(cmd + "\n"); cmd = "" }),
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
                            active = d
                            cmd = ""
                            seq++
                            pty = PtyTerminal(context, d)
                        },
                        onSsh = {
                            active = d
                            sshOut = "[连接中：装 openssh-server（首次）+ 启 sshd + 连 127.0.0.1:2222...\n]"
                            sshBusy = true
                            val s = SshContainer(context, engine)
                            s.onOutput = { txt -> main.post { sshOut = (sshOut + txt).takeLast(200_000) } }
                            s.onResult = { msg -> main.post { sshBusy = false; sshOut = (sshOut + msg + "\n").takeLast(200_000) } }
                            ssh = s
                            s.connect(d.id)
                        },
                        onClear = {
                            engine.deleteContainer(d.id)
                            tick++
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
}

@Composable
private fun ContainerRow(
    title: String,
    sizeNote: String,
    ready: Boolean,
    isDl: Boolean,
    progress: Int,
    onDownload: () -> Unit,
    onEnter: () -> Unit,
    onSsh: () -> Unit,
    onClear: () -> Unit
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
                    Row {
                        TextButton(onClick = onEnter) { Text(AppStrings.t("container_enter")) }
                        TextButton(onClick = onSsh) { Text("SSH") }
                        TextButton(onClick = onClear) { Text(AppStrings.t("container_clear")) }
                    }
                }
                else -> {
                    TextButton(onClick = onDownload) { Text(AppStrings.t("container_download")) }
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

/** SSH 终端面板（root+pty 会话）：输出 + 输入行 + 额外按键 + 断开。 */
@Composable
private fun SshTerminalPanel(
    ssh: SshContainer,
    output: String,
    onSend: (String) -> Unit,
    onClose: () -> Unit
) {
    val sc = remember { ScrollState(0) }
    var inText by remember { mutableStateOf("") }
    LaunchedEffect(output) { sc.scrollTo(sc.maxValue) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF000000))) {
            Column(Modifier.fillMaxSize().verticalScroll(sc).padding(6.dp)) {
                Text(output, color = Color(0xFFE0E0E0), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        }
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF101014)).padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            TermKey("⌫") { onSend("\u007f") }
            TermKey("^C") { onSend("\u0003") }
            TermKey("↑") { onSend("\u001b[A") }
            TermKey("↓") { onSend("\u001b[B") }
            TermKey("断开") { onClose() }
        }
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF101014)).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextField(
                inText,
                { inText = it },
                modifier = Modifier.weight(1f).background(Color.Transparent),
                singleLine = true,
                placeholder = { Text("root@容器，回车执行（apt 能装）", color = Color(0xFF555555), fontFamily = FontFamily.Monospace) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend(inText + "\n"); inText = "" }),
                colors = TextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = Color(0xFF4FC3F7),
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, color = Color.White)
            )
        }
    }
}
