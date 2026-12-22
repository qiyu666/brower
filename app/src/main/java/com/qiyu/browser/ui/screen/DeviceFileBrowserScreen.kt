package com.qiyu.browser.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** 是否已可浏览 /sdcard：API 30+ 需“访问所有文件”(MANAGE_EXTERNAL_STORAGE)，否则需 WRITE_EXTERNAL_STORAGE。 */
private fun hasStorageAccess(ctx: Context): Boolean {
    if (Build.VERSION.SDK_INT >= 30) {
        if (Environment.isExternalStorageManager()) return true
    }
    return ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        == android.content.pm.PackageManager.PERMISSION_GRANTED
}

/** 跳系统设置授权页：API 30+ → “访问所有文件”页；老系统 → 应用详情页（手动开存储权限）。 */
private fun openStorageSettings(ctx: Context) {
    val pkg = ctx.packageName
    val intent = if (Build.VERSION.SDK_INT >= 30) {
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).setData(Uri.parse("package:$pkg"))
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:$pkg"))
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(intent) }
}

/**
 * 设备文件浏览屏（主菜单「设备文件」入口）。
 * 无权限时显示“去授权”（跳系统设置）；有权限则浏览 /sdcard。从设置页返回时自动刷新权限状态。
 */
@Composable
fun DeviceFileBrowserScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var hasAccess by remember { mutableStateOf(hasStorageAccess(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_RESUME) hasAccess = hasStorageAccess(context)
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    if (hasAccess) {
        FileBrowserView(Environment.getExternalStorageDirectory(), "设备文件", onBack = onBack)
    } else {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("需要存储权限才能浏览设备文件", style = MaterialTheme.typography.bodyLarge)
            Text(
                "点「去授权」到系统设置开启权限（Android 11+ 为“允许访问所有文件”），返回后自动识别",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = { openStorageSettings(context) }) { Text("去授权") }
            TextButton(onClick = onBack) { Text("返回") }
        }
    }
}
