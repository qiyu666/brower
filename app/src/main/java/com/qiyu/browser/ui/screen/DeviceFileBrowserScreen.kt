package com.qiyu.browser.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import java.io.File
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** targetSdk=28（旧存储）：授予 WRITE_EXTERNAL_STORAGE 即可读 /sdcard。 */
private fun hasStorageAccess(ctx: Context): Boolean {
    return ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
}

/** 跳应用详情页（“权限→存储”所在页）。 */
private fun openStorageSettings(ctx: Context) {
    val pkg = ctx.packageName
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:$pkg"))
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(intent) }
}

/**
 * 设备文件屏（主菜单「设备文件」入口）：顶部“根选择”两张卡——
 *  ① 设备存储：/sdcard（需存储权限，未授权则跳应用详情授权）；
 *  ② 容器文件：app 私有 no_backup/container（无需权限，随时可看各容器实例/下载包）。
 * 点卡进入对应 FileBrowserView；容器目录取 noBackupFilesDir/container。
 */
@Composable
fun DeviceFileBrowserScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var hasStorage by remember { mutableStateOf(hasStorageAccess(context)) }
    var root by remember { mutableStateOf(0) } // 0=选择器 1=设备存储 2=容器文件
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_RESUME) hasStorage = hasStorageAccess(context)
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    val sdcardDir = Environment.getExternalStorageDirectory()
    val containerDir = context.noBackupFilesDir?.let { File(it, "container") }

    when (root) {
        1 -> FileBrowserView(sdcardDir, "设备文件 · 设备存储", onBack = { root = 0 })
        2 -> if (containerDir != null && containerDir.exists()) {
            FileBrowserView(containerDir, "设备文件 · 容器文件", onBack = { root = 0 })
        } else {
            RootChooser(hasStorage, containerExists = false, onStorage = { if (hasStorage) root = 1 else openStorageSettings(context) }, onContainer = { }, onBack = onBack)
        }
        else -> RootChooser(
            hasStorage = hasStorage,
            containerExists = containerDir != null && containerDir.exists(),
            onStorage = { if (hasStorage) root = 1 else openStorageSettings(context) },
            onContainer = { root = 2 },
            onBack = onBack
        )
    }
}

/** 根选择器：设备存储 + 容器文件两张卡。 */
@Composable
private fun RootChooser(
    hasStorage: Boolean,
    containerExists: Boolean,
    onStorage: () -> Unit,
    onContainer: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("返回") }
            Spacer(Modifier.weight(1f))
            Text("设备文件", style = MaterialTheme.typography.titleMedium)
        }
        RootCard(
            icon = "📄", title = "设备存储",
            subtitle = "/sdcard（下载、导出等）",
            badge = if (hasStorage) null else "需授权",
            onClick = onStorage
        )
        RootCard(
            icon = "📦", title = "容器文件",
            subtitle = if (containerExists) "app 私有容器目录（各实例/下载包）" else "暂无容器目录（先到容器页下载）",
            badge = null,
            enabled = containerExists,
            onClick = onContainer
        )
        Text("说明：容器文件在 app 私有目录，无需存储权限即可浏览；设备存储需授权。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
    }
}

@Composable
private fun RootCard(icon: String, title: String, subtitle: String, badge: String?, enabled: Boolean = true, onClick: () -> Unit) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier.fillMaxWidth().then(
            if (enabled) Modifier.clickable(onClick = onClick) else Modifier
        )
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(icon, style = MaterialTheme.typography.headlineMedium)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Row {
                    Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    if (badge != null) {
                        Text("  $badge", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
            if (enabled) Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
        }
    }
}
