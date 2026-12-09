package com.qiyu.browser.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qiyu.browser.NovaBrowserApp
import com.qiyu.browser.data.local.UsageStats
import com.qiyu.browser.util.AppStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

data class PRow(val name: String, val cnt: Int, val prompt: Long, val completion: Long, val total: Long)
data class DayPoint(val day: Long, val prompt: Long, val completion: Long)
data class Stats(
    val total: Long, val cnt: Int, val prompt: Long, val completion: Long,
    val perDay: List<DayPoint>, val byProv: List<PRow>, val byModel: List<PRow>, val rows: List<UsageStats>
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageStatsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { (ctx.applicationContext as NovaBrowserApp).database.usageStatsDao() }
    val now = remember { System.currentTimeMillis() }
    val scope = rememberCoroutineScope()
    var timeRange by remember { mutableStateOf(1) }   // 0 今天 / 1 近7 / 2 近30 / 3 全部
    var provider by remember { mutableStateOf<String?>(null) }
    var model by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf(0) }
    var allRows by remember { mutableStateOf<List<UsageStats>>(emptyList()) }
    var nonce by remember { mutableStateOf(0) }

    LaunchedEffect(timeRange, provider, model, nonce) {
        allRows = withContext(Dispatchers.IO) { dao.sinceTs(sinceTsFor(timeRange, now)) }
        page = 0
    }
    val stats = remember(allRows, provider, model) { computeStats(allRows, provider, model) }
    val provOptions = remember(allRows) { allRows.map { it.provider }.distinct() }
    val modelOptions = remember(allRows) { allRows.map { it.model }.distinct() }
    val totalAll = stats.byProv.sumOf { it.total }.coerceAtLeast(1L)
    val allProviders = remember { (ctx.applicationContext as NovaBrowserApp).settingsRepository.providers.value }
    val curCost = HashMap<String, Double>()
    stats.rows.forEach { r ->
        val p = allProviders.find { it.name == r.provider && it.model == r.model }
        val cur = p?.currency ?: "\u0024"
        val hi = p?.let { inHighPeak(hourOf(r.ts), it.highPeakHour, it.lowPeakHour) } ?: false
        val pIn = if (hi && (p?.priceHigh ?: 0.0) > 0.0) p?.priceHigh ?: 0.0 else (p?.price ?: 0.0)
        val pOut = if (hi && (p?.priceOutHigh ?: 0.0) > 0.0) p?.priceOutHigh ?: 0.0 else (p?.priceOut ?: 0.0)
        val pCache = if (hi && (p?.priceCacheHigh ?: 0.0) > 0.0) p?.priceCacheHigh ?: 0.0 else (p?.priceCache ?: 0.0)
        val cached = r.cachedTokens.coerceIn(0, r.promptTokens)
        val c = ((r.promptTokens - cached) * pIn + cached * pCache + r.completionTokens * pOut) / 1e6
        curCost[cur] = (curCost[cur] ?: 0.0) + c
    }
    val costText = if (curCost.isEmpty() || curCost.values.all { it == 0.0 }) "—" else
        curCost.map { (k, v) -> String.format(Locale.US, "%s%.2f", k, v) }.joinToString("  ")

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(AppStrings.t("us_title")) },
            navigationIcon = { IconButton(onBack) { Icon(Icons.Filled.ArrowBack, null) } },
            actions = {
                IconButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { dao.clear() }
                        provider = null; model = null; nonce++
                    }
                }) { Icon(Icons.Filled.Delete, AppStrings.t("us_clear")) }
            }
        )
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TimePill(AppStrings.t("us_today"), timeRange == 0) { timeRange = 0 }
                TimePill(AppStrings.t("us_7d"), timeRange == 1) { timeRange = 1 }
                TimePill(AppStrings.t("us_30d"), timeRange == 2) { timeRange = 2 }
                TimePill(AppStrings.t("us_all"), timeRange == 3) { timeRange = 3 }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DropdownRow(AppStrings.t("us_all_provider"), provOptions, provider, { provider = it }, Modifier.weight(1f))
                DropdownRow(AppStrings.t("us_all_model"), modelOptions, model, { model = it }, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard(AppStrings.t("us_total"), fmt(stats.total), Modifier.weight(1f))
                MetricCard(AppStrings.t("us_requests"), fmtNum(stats.cnt), Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard(AppStrings.t("us_cost"), costText, Modifier.weight(1f))
                MetricCard(AppStrings.t("us_io"), "↑${fmt(stats.prompt)}  ↓${fmt(stats.completion)}", Modifier.weight(1f))
            }
            Spacer(Modifier.height(18.dp))
            Text(AppStrings.t("us_trend"), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(8.dp))
            CardBox(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    TrendChart(stats.perDay)
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LegendDot(AppStrings.t("us_input"), MaterialTheme.colorScheme.primary)
                        LegendDot(AppStrings.t("us_output"), Color(0xFFF5A623))
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(AppStrings.t("us_by_provider"), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(8.dp))
            CardBox(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(4.dp)) {
                    stats.byProv.forEach { StatCard(it, totalAll, true) }
                    if (stats.byProv.isEmpty()) EmptyRow()
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(AppStrings.t("us_by_model"), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(8.dp))
            CardBox(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(4.dp)) {
                    stats.byModel.forEach { StatCard(it, totalAll, false) }
                    if (stats.byModel.isEmpty()) EmptyRow()
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(AppStrings.t("us_calls"), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(8.dp))
            CallLog(stats.rows, page) { page = it.coerceAtLeast(0) }
            Spacer(Modifier.height(28.dp))
        }
    }
}

private fun fmtNum(n: Int): String = java.text.NumberFormat.getIntegerInstance().format(n.toLong())

private fun hourOf(ts: Long): Int = Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.HOUR_OF_DAY)

/** 该小时是否处于「高峰」：高高峰起时 hi 与空闲起时 lo（均 0-23）切分 24h；hi<lo 为 [hi,lo)，否则跨午夜 [hi,24)+[0,lo)。 */
private fun inHighPeak(h: Int, hi: Int, lo: Int): Boolean {
    if (hi !in 0..23 || lo !in 0..23 || hi == lo) return false
    return if (hi < lo) h in hi until lo else (h >= hi || h < lo)
}

private fun sinceTsFor(range: Int, now: Long): Long = when (range) {
    0 -> {
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        c.timeInMillis
    }
    1 -> now - TimeUnit.DAYS.toMillis(7)
    2 -> now - TimeUnit.DAYS.toMillis(30)
    else -> 0L
}

private fun fmt(n: Long): String = when {
    n >= 1_000_000_000L -> String.format(Locale.US, "%.1fB", n / 1e9)
    n >= 1_000_000L -> String.format(Locale.US, "%.1fM", n / 1e6)
    n >= 1_000L -> String.format(Locale.US, "%.1fk", n / 1e3)
    else -> n.toString()
}

private fun computeStats(rows: List<UsageStats>, provider: String?, model: String?): Stats {
    val f = rows.filter { (provider == null || it.provider == provider) && (model == null || it.model == model) }
    fun grp(key: (UsageStats) -> String): List<PRow> =
        f.groupBy(key).map { (k, v) ->
            PRow(k, v.size, v.sumOf { it.promptTokens.toLong() }, v.sumOf { it.completionTokens.toLong() }, v.sumOf { it.totalTokens.toLong() })
        }.sortedByDescending { it.total }
    return Stats(
        total = f.sumOf { it.totalTokens.toLong() },
        cnt = f.size,
        prompt = f.sumOf { it.promptTokens.toLong() },
        completion = f.sumOf { it.completionTokens.toLong() },
        perDay = f.groupBy { (it.ts / 86_400_000L) * 86_400_000L }
            .map { (d, v) -> DayPoint(d, v.sumOf { it.promptTokens.toLong() }, v.sumOf { it.completionTokens.toLong() }) }
            .sortedBy { it.day },
        byProv = grp { it.provider },
        byModel = grp { it.model },
        rows = f
    )
}

@Composable
private fun TimePill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .background(
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(20.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
            .padding(14.dp)
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        Spacer(Modifier.height(6.dp))
        Text(value, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun CardBox(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp)), content = { content() })
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(10.dp).background(color, RoundedCornerShape(4.dp)))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun EmptyRow() {
    Text(AppStrings.t("us_no_data"), Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
}

@Composable
private fun DropdownRow(allLabel: String, options: List<String>, selected: String?, onSelect: (String?) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Column(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
                .clickable { open = !open }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(selected ?: allLabel, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Icon(
                if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
        if (open) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
                    .padding(vertical = 4.dp)
            ) {
                DropdownOption(allLabel, selected == null) { onSelect(null); open = false }
                options.forEach { opt -> DropdownOption(opt, selected == opt) { onSelect(opt); open = false } }
            }
        }
    }
}

@Composable
private fun DropdownOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        if (selected) Text("✓", color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun StatCard(row: PRow, totalAll: Long, green: Boolean) {
    val color = if (green) Color(0xFF4CAF50) else MaterialTheme.colorScheme.primary
    val frac = (row.total.toFloat() / totalAll).coerceIn(0f, 1f)
    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(row.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text("↑ ${fmt(row.prompt)}  ↓ ${fmt(row.completion)}", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f))
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (green) AppStrings.t("us_reqs").replace("{n}", fmtNum(row.cnt))
                else AppStrings.t("us_calls_n").replace("{n}", fmtNum(row.cnt)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(5.dp).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(3.dp))) {
            Box(Modifier.fillMaxWidth(frac).height(5.dp).background(color, RoundedCornerShape(3.dp)))
        }
    }
}

@Composable
private fun TrendChart(points: List<DayPoint>) {
    val primary = MaterialTheme.colorScheme.primary
    val output = Color(0xFFF5A623)
    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    Canvas(Modifier.fillMaxWidth().height(150.dp)) {
        val w = size.width; val h = size.height
        val padL = 8f; val padR = 8f; val padT = 10f; val padB = 10f
        val plotW = w - padL - padR; val plotH = h - padT - padB
        if (points.size >= 2 && plotW > 0 && plotH > 0) {
            val maxV = points.maxOf { it.prompt + it.completion }.coerceAtLeast(1L)
            fun x(i: Int) = padL + if (points.size == 1) plotW / 2f else i * (plotW / (points.size - 1))
            fun y(v: Long) = padT + plotH - (v.toFloat() / maxV) * plotH
            // 水平网格
            for (i in 0..4) {
                val gy = padT + plotH - i * (plotH / 4f)
                drawLine(grid, Offset(padL, gy), Offset(padL + plotW, gy), 1f)
            }
            // 输入面积（蓝填充）
            val fillPath = Path().apply {
                moveTo(x(0).toFloat(), y(points[0].prompt))
                for (i in 0 until points.size) lineTo(x(i).toFloat(), y(points[i].prompt))
                lineTo(x(points.size - 1).toFloat(), padT + plotH)
                lineTo(x(0).toFloat(), padT + plotH)
                close()
            }
            drawPath(fillPath, primary.copy(alpha = 0.35f))
            val linePath = Path().apply {
                moveTo(x(0).toFloat(), y(points[0].prompt))
                for (i in 0 until points.size) lineTo(x(i).toFloat(), y(points[i].prompt))
            }
            drawPath(linePath, primary, style = Stroke(2.5f))
            // 输出线（橙）
            val outPath = Path().apply {
                moveTo(x(0).toFloat(), y(points[0].completion))
                for (i in 0 until points.size) lineTo(x(i).toFloat(), y(points[i].completion))
            }
            drawPath(outPath, output, style = Stroke(2f))
        } else {
            drawLine(grid, Offset(0f, h / 2f), Offset(w.toFloat(), h / 2f), 1f)
        }
    }
}

@Composable
private fun CallLog(rows: List<UsageStats>, page: Int, onPage: (Int) -> Unit) {
    val pageSize = 10
    val totalPages = ((rows.size + pageSize - 1) / pageSize).coerceAtLeast(1)
    val p = page.coerceIn(0, totalPages - 1)
    val fmtTime = remember { java.text.SimpleDateFormat("yyyy/M/d HH:mm", Locale.getDefault()) }
    val pageRows = if (rows.isEmpty()) emptyList() else rows.subList(p * pageSize, minOf(rows.size, (p + 1) * pageSize))
    CardBox(Modifier.fillMaxWidth()) {
        Column {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha = 0.4f)).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(AppStrings.t("us_time"), Modifier.weight(0.4f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                Text(AppStrings.t("us_provider"), Modifier.weight(0.3f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                Text(AppStrings.t("us_model"), Modifier.weight(0.3f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
            }
            pageRows.forEach { r ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(fmtTime.format(java.util.Date(r.ts)), Modifier.weight(0.4f), style = MaterialTheme.typography.bodyMedium)
                    Text(r.provider, Modifier.weight(0.3f), style = MaterialTheme.typography.bodyMedium)
                    Text(r.model, Modifier.weight(0.3f), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (rows.isEmpty()) EmptyRow()
            if (totalPages > 1) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (p == 0) AppStrings.t("us_prev") else AppStrings.t("us_prev"),
                        Modifier.weight(1f).clickable { if (p > 0) onPage(p - 1) }.padding(horizontal = 12.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (p > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                    )
                    Text(AppStrings.t("us_page").replace("{a}", (p + 1).toString()).replace("{b}", totalPages.toString()),
                        Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        AppStrings.t("us_next"),
                        Modifier.weight(1f).clickable { if (p < totalPages - 1) onPage(p + 1) }.padding(horizontal = 12.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (p < totalPages - 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                    )
                }
            }
        }
    }
}
