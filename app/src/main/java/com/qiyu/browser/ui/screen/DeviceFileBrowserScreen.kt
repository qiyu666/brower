package com.qiyu.browser.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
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

/** 是否已可浏览 /sdcard：targetSdk=28（旧存储），授予 WRITE_EXTERNAL_STORAGE 即可读写 /sdcard（Android 10/11/13 均适用）。 */
private fun hasStorageAccess(ctx: Context): Boolean {
    return ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
}

/** 跳应用详情页（“权限→存储”所在页）；本应用 targetSdk=28，授“存储”即可浏览 /sdcard，不需“访问所有文件”。 */
private fun openStorageSettings(ctx: Context) {
    val pkg = ctx.packageName
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:$pkg"))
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
                "点「去授权」到应用详情页开“存储”权限，返回后自动识别",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = { openStorageSettings(context) }) { Text("去授权") }
            TextButton(onClick = onBack) { Text("返回") }
        }
    }
}
