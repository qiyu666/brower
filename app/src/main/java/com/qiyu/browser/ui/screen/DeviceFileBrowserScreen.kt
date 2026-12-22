package com.qiyu.browser.ui.screen

import android.Manifest
import android.content.pm.PackageManager
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * 设备文件浏览屏（主菜单「设备文件」入口）：申请存储权限后浏览 /sdcard。
 * targetSdk=28 为旧存储模式，WRITE_EXTERNAL_STORAGE 授予后即可访问。
 */
@Composable
fun DeviceFileBrowserScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(
        context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    ) }
    val requestPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok }

    if (granted) {
        FileBrowserView(Environment.getExternalStorageDirectory(), "设备文件", onBack = onBack)
    } else {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("需要存储权限才能浏览设备文件", style = MaterialTheme.typography.bodyLarge)
            Text("授权后可浏览 /sdcard（下载、导出等）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
            Spacer(Modifier.height(20.dp))
            Button(onClick = { requestPerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }) { Text("授权") }
            TextButton(onClick = onBack) { Text("返回") }
        }
    }
}

