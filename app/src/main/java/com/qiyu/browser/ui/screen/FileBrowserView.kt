package com.qiyu.browser.ui.screen

import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 文件大小/秒 无关；字节 → 人类可读。 */
private fun humanBytes(n: Long): String {
    if (n <= 0) return "0 B"
    val u = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = n.toDouble(); var i = 0
    while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
    return if (i == 0) "${n} B" else String.format("%.1f %s", v, u[i])
}

/**
 * 内置文件浏览器：浏览目录树 + 删除 + 复制到 App 下载目录（容器 / 设备通用）。
 * [root] 为可浏览的最小根（“上级”不会越过它）。
 */
@Composable
fun FileBrowserView(root: File, title: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cur by remember { mutableStateOf(root) }
    var sel by remember { mutableStateOf<File?>(null) }
    var toastMsg by remember { mutableStateOf("") }
    var ver by remember { mutableIntStateOf(0) }

    val entries: List<File> = remember(cur, ver) {
        cur.listFiles()?.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            ?: emptyList()
    }

    fun copyToDownloads(f: File) {
        scope.launch {
            val target = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.getExternalFilesDir(null), "imported")
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    target.mkdirs()
                    val dst = File(target, f.name)
                    if (f.isDirectory) {
                        f.walkBottomUp().filter { it.isFile }.toList().forEach { it.copyTo(File(target, f.name + "/" + it.relativeTo(f).path), overwrite = true) }
                    } else f.copyTo(dst, overwrite = true)
                }.isSuccess
            }
            toastMsg = if (ok) "已复制到 " + target.absolutePath else "复制失败"
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(cur.absolutePath, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            if (cur.absolutePath != root.absolutePath) {
                item {
                    Row(Modifier.fillMaxWidth().clickable { cur.parentFile?.let { cur = it } }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.ArrowUpward, null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.size(8.dp))
                        Text("上级目录", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            items(entries) { f ->
                val isDir = f.isDirectory
                Row(
                    Modifier.fillMaxWidth().clickable { if (isDir) cur = f else sel = f }.padding(vertical = 8.dp, horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(if (isDir) Icons.Default.Folder else Icons.Default.Description, null,
                        modifier = Modifier.size(20.dp),
                        tint = if (isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    Spacer(Modifier.size(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!isDir) Text(humanBytes(f.length()), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                    }
                    if (isDir) Icon(Icons.Default.ChevronRight, null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f))
                }
            }
            if (entries.isEmpty()) item {
                Text("(空目录)", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f))
            }
        }
    }

    // 文件/目录操作：删除 + 复制到 App 下载目录
    val selF = sel
    if (selF != null) {
        AlertDialog(
            onDismissRequest = { sel = null },
            title = { Text(selF.name) },
            text = { Text(if (selF.isDirectory) "目录" else humanBytes(selF.length())) },
            confirmButton = {
                TextButton(onClick = {
                    sel = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            if (selF.isDirectory) runCatching { selF.deleteRecursively() }.isSuccess else selF.delete()
                        }
                        ver++
                        toastMsg = if (ok) "已删除" else "删除失败（可能被占用或未删净）"
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                Column {
                    TextButton(onClick = { copyToDownloads(selF) }) { Text("复制到 App 下载目录") }
                    TextButton(onClick = { sel = null }) { Text("取消") }
                }
            }
        )
    }

    if (toastMsg.isNotEmpty()) {
        LaunchedEffect(toastMsg) {
            Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
            toastMsg = ""
        }
    }
}
