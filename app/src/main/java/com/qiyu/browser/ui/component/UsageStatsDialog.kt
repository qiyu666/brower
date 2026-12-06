package com.qiyu.browser.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.qiyu.browser.NovaBrowserApp
import com.qiyu.browser.data.local.AggRow
import com.qiyu.browser.util.AppStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** AI 使用统计弹窗：总次数/token + 按供应商 + 按模型。 */
@Composable
fun UsageStatsDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var count by remember { mutableStateOf(0) }
    var total by remember { mutableStateOf(0L) }
    var prompt by remember { mutableStateOf(0L) }
    var completion by remember { mutableStateOf(0L) }
    var byProv by remember { mutableStateOf<List<AggRow>>(emptyList()) }
    var byModel by remember { mutableStateOf<List<AggRow>>(emptyList()) }
    LaunchedEffect(Unit) {
        val dao = (ctx.applicationContext as NovaBrowserApp).database.usageStatsDao()
        withContext(Dispatchers.IO) {
            count = dao.totalCount()
            total = dao.totalTokens()
            prompt = dao.totalPrompt()
            completion = dao.totalCompletion()
            byProv = dao.byProvider()
            byModel = dao.byModel()
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(AppStrings.t("ai_stats_title")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    AppStrings.t("ai_stats_total")
                        .replace("{n}", count.toString())
                        .replace("{t}", total.toString())
                        .replace("{p}", prompt.toString())
                        .replace("{c}", completion.toString())
                )
                if (byProv.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(AppStrings.t("ai_stats_by_provider"), style = MaterialTheme.typography.labelLarge)
                    byProv.forEach { Text("• ${it.grp}  ${it.cnt}×  ${it.tokens} tok") }
                }
                if (byModel.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(AppStrings.t("ai_stats_by_model"), style = MaterialTheme.typography.labelLarge)
                    byModel.forEach { Text("• ${it.grp}  ${it.cnt}×  ${it.tokens} tok") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(AppStrings.t("close")) } }
    )
}
