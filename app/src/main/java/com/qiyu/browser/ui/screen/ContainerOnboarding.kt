package com.qiyu.browser.ui.screen

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.qiyu.browser.util.AppStrings
import com.qiyu.browser.util.ContainerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 容器功能首次启动引导：三步 —— 选择镜像源（系统）、更新（下载/刷新镜像）、设置 SSH 登录密码。
 * onDone 在完成或跳过时回调（由调用方记住“已引导”）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContainerOnboarding(onDone: () -> Unit) {
    val context = LocalContext.current
    val engine = remember { ContainerEngine(context) }
    val scope = rememberCoroutineScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    val prefs = remember { context.getSharedPreferences("nova_settings", Context.MODE_PRIVATE) }

    var step by remember { mutableIntStateOf(0) }
    var distro by remember { mutableStateOf<ContainerEngine.DistroInfo?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var downloading by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }

    val ready = remember(distro, tick) { distro?.let { engine.isReady(it.id) } ?: false }

    fun startDownload() {
        val d = distro ?: return
        downloading = true
        progress = 0
        msg = null
        scope.launch {
            val ok = engine.downloadAndExtract(d) { p -> main.post { progress = p } }
            downloading = false
            if (ok) tick++ else msg = "!" + AppStrings.t("ob_fail")
        }
    }

    fun applyPw() {
        val d = distro ?: return
        when {
            pw.isEmpty() -> { msg = AppStrings.t("ob_pw_empty"); return }
            pw.length < 4 -> { msg = AppStrings.t("ob_pw_short"); return }
            pw != pw2 -> { msg = AppStrings.t("ob_pw_mismatch"); return }
        }
        busy = true
        msg = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) { engine.applySshPassword(d.id, pw) }
            busy = false
            if (ok) {
                prefs.edit().putString("container_ssh_password_" + d.id, pw).apply()
                onDone()
            } else {
                msg = "!" + AppStrings.t("ob_fail")
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopAppBar(
            title = { Text(AppStrings.t("ob_title")) },
            navigationIcon = {
                IconButton(onClick = onDone) {
                    Icon(Icons.Default.ArrowBack, AppStrings.t("ob_skip"))
                }
            },
            actions = {
                if (step == 0) TextButton(onClick = onDone) { Text(AppStrings.t("ob_skip")) }
            }
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Text(
                AppStrings.t("ob_step_n").replace("{n}", (step + 1).toString()),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
            Spacer(Modifier.height(8.dp))

            when (step) {
                0 -> {
                    Section(AppStrings.t("ob_step1"))
                    Hint(AppStrings.t("ob_step1_hint"))
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        engine.distros.forEach { d ->
                            val sel = distro == d
                            Card(
                                onClick = { distro = d },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = if (sel) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                                else CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(AppStrings.t(d.labelKey), style = MaterialTheme.typography.titleMedium)
                                        Text(AppStrings.t(d.sizeKey), style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                                    }
                                    if (sel) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.onPrimary)
                                }
                            }
                        }
                    }
                }

                1 -> {
                    val d = distro
                    Section(AppStrings.t("ob_step2"))
                    Hint(AppStrings.t("ob_step2_hint"))
                    if (d != null) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(AppStrings.t(d.labelKey), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                    if (ready) {
                                        Text(AppStrings.t("ob_ready"), style = MaterialTheme.typography.labelMedium,
                                            color = Color(0xFF3BB273))
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                if (downloading) {
                                    LinearProgressIndicator(progress = { progress / 100f }, Modifier.fillMaxWidth())
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        AppStrings.t("container_downloading").replace("{p}", progress.toString()),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        if (ready) {
                                            TextButton(onClick = { startDownload() }) {
                                                Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                                                Text(AppStrings.t("ob_redownload"))
                                            }
                                        } else {
                                            TextButton(onClick = { startDownload() }) {
                                                Icon(Icons.Default.Cloud, null, Modifier.size(16.dp))
                                                Text(AppStrings.t("ob_download"))
                                            }
                                        }
                                        if (!ready) {
                                            TextButton(onClick = { startDownload() }) { Text(AppStrings.t("ob_redownload")) }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Hint(AppStrings.t("ob_pick_first"))
                    }
                    if (msg != null) Text(msg!!, style = MaterialTheme.typography.labelSmall, color = Color(0xFFE5533B))
                }

                2 -> {
                    Section(AppStrings.t("ob_step3"))
                    Hint(AppStrings.t("ob_step3_hint"))
                    OutlinedTextField(
                        pw, { pw = it },
                        label = { Text(AppStrings.t("ob_pw")) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = OutlinedTextFieldDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        pw2, { pw2 = it },
                        label = { Text(AppStrings.t("ob_pw_confirm")) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = OutlinedTextFieldDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (msg != null) Spacer(Modifier.height(6.dp))
                    if (msg != null) Text(msg!!, style = MaterialTheme.typography.labelSmall, color = Color(0xFFE5533B))
                }
            }

            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (step > 0) {
                    TextButton(onClick = { step--; msg = null }) { Text(AppStrings.t("ob_back")) }
                } else {
                    Spacer(Modifier.size(1.dp))
                }
                when (step) {
                    0 -> TextButton(onClick = { if (distro != null) step++ }, enabled = distro != null) {
                        Text(AppStrings.t("ob_next"))
                    }
                    1 -> TextButton(onClick = { if (ready) step++ }, enabled = ready) {
                        Text(AppStrings.t("ob_next"))
                    }
                    else -> TextButton(onClick = { applyPw() }, enabled = !busy) {
                        Icon(Icons.Default.Key, null, Modifier.size(16.dp))
                        Text(if (busy) AppStrings.t("ob_apply") else AppStrings.t("ob_done"))
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
    Spacer(Modifier.height(12.dp))
}
