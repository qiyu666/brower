package com.qiyu.browser.ui.screen

import android.content.Intent
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32

/** 字节 → 人类可读。 */
private fun humanBytes(n: Long): String {
    if (n <= 0) return "0 B"
    val u = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = n.toDouble(); var i = 0
    while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
    return if (i == 0) "${n} B" else String.format("%.1f %s", v, u[i])
}

/** 按扩展名猜 MIME（系统打开文件用）。 */
private fun guessMime(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "apk" -> "application/vnd.android.package-archive"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "mp4" -> "video/mp4"
        "mp3" -> "audio/mpeg"
        "txt", "log", "md" -> "text/plain"
        "json" -> "application/json"
        "html", "htm" -> "text/html"
        "pdf" -> "application/pdf"
        "zip", "jar" -> "application/zip"
        else -> "application/octet-stream"
    }
}

private data class FileDetail(val size: Long, val mtime: Long, val md5: String, val sha1: String, val sha256: String, val crc32: String)

/** 在 IO 线程算 size/修改时间/md5/sha1/sha256/crc32。 */
private fun computeDetail(f: File): FileDetail {
    val md5 = MessageDigest.getInstance("MD5")
    val sha1 = MessageDigest.getInstance("SHA-1")
    val sha256 = MessageDigest.getInstance("SHA-256")
    val crc = CRC32()
    val size = if (f.exists()) f.length() else 0L
    if (f.exists() && f.isFile) {
        f.inputStream().use { ins ->
            val buf = ByteArray(65536)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                md5.update(buf, 0, n); sha1.update(buf, 0, n); sha256.update(buf, 0, n); crc.update(buf, 0, n)
            }
        }
    }
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    return FileDetail(size, if (f.exists()) f.lastModified() else 0L,
        hex(md5.digest()), hex(sha1.digest()), hex(sha256.digest()), "%08X".format(crc.value))
}

/**
 * 内置文件浏览器：浏览目录树 + 点文件用系统打开 + 长按菜单（复制/剪切/重命名/详细内容/删除）+ 粘贴。
 * [root] 为可浏览的最小根（“上级”不会越过它）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileBrowserView(root: File, title: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cur by remember { mutableStateOf(root) }
    var ver by remember { mutableIntStateOf(0) }
    var toastMsg by remember { mutableStateOf("") }

    // 长按菜单 + 复制/剪切待粘贴 + 重命名 + 详细内容
    var menuTarget by remember { mutableStateOf<File?>(null) }
    var fileClip by remember { mutableStateOf<Pair<File, Boolean>?>(null) } // (文件, 是否剪切)
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var renameText by remember { mutableStateOf("") }
    val renameFocus = remember { FocusRequester() }
    var detailTarget by remember { mutableStateOf<File?>(null) }
    var detailInfo by remember { mutableStateOf<FileDetail?>(null) }

    val entries: List<File> = remember(cur, ver) {
        cur.listFiles()?.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            ?: emptyList()
    }

    fun openFile(f: File) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)
                    val i = Intent(Intent.ACTION_VIEW, uri).setType(guessMime(f.name))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(i)
                }.isSuccess
            }
            toastMsg = if (ok) "" else "无法打开（${f.name}）：可能不在可共享范围或无应用"
        }
    }

    fun paste() {
        val clip = fileClip ?: return
        val src = clip.first; val isCut = clip.second
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                var dst = File(cur, src.name)
                if (dst.exists()) {
                    val base = src.name.substringBeforeLast('.')
                    val ext = src.name.substringAfterLast('.', "")
                    val suffix = if (ext.isEmpty() || ext == src.name) "" else "." + ext
                    var n = 1
                    while (dst.exists()) { dst = File(cur, "$base($n)$suffix"); n++ }
                }
                val okCopy = if (src.isDirectory) runCatching { src.copyRecursively(dst, overwrite = false) }.isSuccess
                    else runCatching { src.copyTo(dst, overwrite = false) }.isSuccess
                if (!okCopy) return@withContext false
                if (isCut) { if (src.isDirectory) runCatching { src.deleteRecursively() } else src.delete() }
                true
            }
            fileClip = null
            ver++
            toastMsg = if (res) "已" + (if (isCut) "移动" else "复制") + "到 " + cur.name else "粘贴失败（目标可能已存在或无权限）"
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
            if (fileClip != null) TextButton(onClick = { paste() }) { Text("粘贴") }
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
                    Modifier.fillMaxWidth()
                        .combinedClickable(
                            onClick = { if (isDir) cur = f else openFile(f) },
                            onLongClick = { menuTarget = f }
                        )
                        .padding(vertical = 8.dp, horizontal = 6.dp),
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
                Text("(空目录)；点文件=系统打开，长按文件=操作菜单", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f))
            }
        }
    }

    // 长按菜单
    val mf = menuTarget
    if (mf != null) {
        AlertDialog(
            onDismissRequest = { menuTarget = null },
            title = { Text(mf.name) },
            text = { Text(if (mf.isDirectory) "目录" else humanBytes(mf.length()), style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                Column {
                    TextButton(onClick = { fileClip = (mf to false); menuTarget = null }) { Text("复制") }
                    TextButton(onClick = { fileClip = (mf to true); menuTarget = null }) { Text("剪切") }
                    TextButton(onClick = { renameTarget = mf; renameText = mf.name; menuTarget = null }) { Text("重命名") }
                    TextButton(onClick = { detailTarget = mf; detailInfo = null; menuTarget = null }) { Text("详细内容") }
                    TextButton(onClick = {
                        menuTarget = null
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                if (mf.isDirectory) runCatching { mf.deleteRecursively() }.isSuccess else mf.delete()
                            }
                            ver++; toastMsg = if (ok) "已删除" else "删除失败（可能被占用或未删净）"
                        }
                    }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { menuTarget = null }) { Text("取消") }
                }
            }
        )
    }

    // 重命名
    val rf = renameTarget
    if (rf != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名") },
            text = {
                TextField(value = renameText, onValueChange = { renameText = it },
                    singleLine = true, modifier = Modifier.fillMaxWidth().focusRequester(renameFocus),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = renameText.trim()
                    scope.launch {
                        if (name.isNotEmpty()) {
                            val ok = withContext(Dispatchers.IO) { runCatching { rf.renameTo(File(rf.parentFile, name)) }.isSuccess }
                            ver++; toastMsg = if (ok) "已重命名" else "重命名失败"
                        }
                        renameTarget = null
                    }
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("取消") } }
        )
        LaunchedEffect(Unit) { renameFocus.requestFocus() }
    }

    // 详细内容（在 IO 线程算哈希）
    val df = detailTarget
    if (df != null) {
        if (df.isFile) LaunchedEffect(df) {
            detailInfo = withContext(Dispatchers.IO) { runCatching { computeDetail(df) }.getOrNull() }
        }
        AlertDialog(
            onDismissRequest = { detailTarget = null },
            title = { Text("详细内容 · ${df.name}") },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val d = detailInfo
                    if (df.isDirectory) {
                        Text("目录（" + (d?.let { it.size.toString() } ?: "") + "）", style = MaterialTheme.typography.bodyMedium)
                    } else if (d == null) {
                        Text("计算中…", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Text("大小：${humanBytes(d.size)}", style = MaterialTheme.typography.bodyMedium)
                        Text("修改时间：" + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(d.mtime)), style = MaterialTheme.typography.bodyMedium)
                        HashLine("MD5", d.md5)
                        HashLine("SHA-1", d.sha1)
                        HashLine("SHA-256", d.sha256)
                        HashLine("CRC-32", d.crc32)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { detailTarget = null }) { Text("关闭") } }
        )
    }

    if (toastMsg.isNotEmpty()) {
        LaunchedEffect(toastMsg) {
            Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
            toastMsg = ""
        }
    }
}

@Composable
private fun HashLine(label: String, value: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
        Text(value, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
