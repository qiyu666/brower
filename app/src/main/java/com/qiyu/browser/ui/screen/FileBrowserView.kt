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
import androidx.compose.material.icons.filled.Add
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.graphics.Color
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
    var confirmDel by remember { mutableStateOf<File?>(null) }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var renameText by remember { mutableStateOf("") }
    val renameFocus = remember { FocusRequester() }
    var detailTarget by remember { mutableStateOf<File?>(null) }
    var detailInfo by remember { mutableStateOf<FileDetail?>(null) }
    var newMenu by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var createKind by remember { mutableStateOf("file") } // "dir" / "file"
    var createText by remember { mutableStateOf("") }
    val createFocus = remember { FocusRequester() }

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
            TextButton(onClick = { newMenu = true }) { Text("新建") }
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

    // 长按菜单（底部弹层）
    val mf = menuTarget
    if (mf != null) {
        MenuSheet(
            name = mf.name, isDir = mf.isDirectory,
            onCopy = { fileClip = (mf to false); menuTarget = null },
            onCut = { fileClip = (mf to true); menuTarget = null },
            onRename = { renameTarget = mf; renameText = ""; menuTarget = null },
            onDetail = { detailTarget = mf; detailInfo = null; menuTarget = null },
            onDelete = { menuTarget = null; confirmDel = mf },
            onDismiss = { menuTarget = null }
        )
    }

    // 删除确认（文件/文件夹都要确认）
    val cd = confirmDel
    if (cd != null) {
        AlertDialog(
            onDismissRequest = { confirmDel = null },
            title = { Text("删除 ${cd.name}？") },
            text = { Text(if (cd.isDirectory) "将删除该目录及其中全部内容，不可恢复。" else "该文件将被删除，不可恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDel = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            if (cd.isDirectory) runCatching { cd.deleteRecursively() }.isSuccess else cd.delete()
                        }
                        ver++; toastMsg = if (ok) "已删除" else "删除失败（可能被占用或未删净）"
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDel = null }) { Text("取消") } }
        )
    }

    // 新建（底部弹层 + 输入框）
    if (newMenu) {
        NewSheet(
            onDir = { newMenu = false; createKind = "dir"; createText = ""; creating = true },
            onFile = { newMenu = false; createKind = "file"; createText = ""; creating = true },
            onDismiss = { newMenu = false }
        )
    }
    if (creating) {
        val kind = createKind; val baseDir = cur
        CreateDialog(
            title = if (kind == "dir") "新建文件夹" else "新建文件",
            hint = if (kind == "dir") "新建文件夹" else "新建文件",
            text = createText, onText = { createText = it }, focus = createFocus,
            onCancel = { creating = false },
            onConfirm = {
                val nm = createText.trim(); creating = false
                if (nm.isNotEmpty()) {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            val p = File(baseDir, nm)
                            runCatching { if (kind == "dir") p.mkdirs() else p.createNewFile() }.isSuccess
                        }
                        ver++; toastMsg = if (ok) "已创建：$nm" else "创建失败（同名已存在或无权限）"
                    }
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
                    placeholder = { Text(rf.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)) },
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

    // 详细内容（底部弹层；目录显示 修改时间+子项，文件在 IO 线程算哈希）
    val df = detailTarget
    if (df != null) {
        if (df.isFile) LaunchedEffect(df) {
            detailInfo = withContext(Dispatchers.IO) { runCatching { computeDetail(df) }.getOrNull() }
        }
        DetailSheet(df, df.isDirectory, detailInfo, onDismiss = { detailTarget = null })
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

private fun fmtDate(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(millis))

/** 底部弹层操作行（图标 + 标签）。 */
@Composable
private fun ActionRow(icon: String, label: String, tint: Color?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(icon, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.size(14.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = tint ?: MaterialTheme.colorScheme.onSurface)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MenuSheet(name: String, isDir: Boolean, onCopy: () -> Unit, onCut: () -> Unit, onRename: () -> Unit, onDetail: () -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState()
    LaunchedEffect(state) { state.expand() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text(if (isDir) "目录" else "文件", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            ActionRow("📋", "复制", null) { onCopy() }
            ActionRow("✂️", "剪切", null) { onCut() }
            ActionRow("✏️", "重命名", null) { onRename() }
            ActionRow("ℹ️", "详细内容", null) { onDetail() }
            ActionRow("🗑️", "删除", MaterialTheme.colorScheme.error) { onDelete() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailSheet(file: File, isDir: Boolean, detail: FileDetail?, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState()
    LaunchedEffect(state) { state.expand() }
    val childCount = remember(file) { if (isDir) runCatching { file.listFiles()?.size ?: 0 }.getOrDefault(0) else 0 }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("详细内容", style = MaterialTheme.typography.titleMedium)
            Text(file.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            if (isDir) {
                DetailRow("类型", "目录")
                DetailRow("修改时间", fmtDate(file.lastModified()))
                DetailRow("子项", "$childCount 项")
            } else {
                val d = detail
                if (d == null) {
                    Text("计算中…", style = MaterialTheme.typography.bodyMedium)
                } else {
                    DetailRow("大小", humanBytes(d.size))
                    DetailRow("修改时间", fmtDate(d.mtime))
                    HashLine("MD5", d.md5)
                    HashLine("SHA-1", d.sha1)
                    HashLine("SHA-256", d.sha256)
                    HashLine("CRC-32", d.crc32)
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
        Spacer(Modifier.size(10.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewSheet(onDir: () -> Unit, onFile: () -> Unit, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState()
    LaunchedEffect(state) { state.expand() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text("新建", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            ActionRow("📁", "新建文件夹", null) { onDir() }
            ActionRow("📄", "新建文件", null) { onFile() }
        }
    }
}

@Composable
private fun CreateDialog(title: String, hint: String, text: String, onText: (String) -> Unit, focus: FocusRequester, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = {
            TextField(value = text, onValueChange = onText, singleLine = true,
                placeholder = { Text(hint, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("确定") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消") } }
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}
