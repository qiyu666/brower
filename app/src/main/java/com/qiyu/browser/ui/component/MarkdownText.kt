package com.qiyu.browser.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

data class MdSeg(val isCode: Boolean, val content: String)

fun splitCodeBlocks(text: String): List<MdSeg> {
    val out = ArrayList<MdSeg>()
    var inCode = false
    var buf = StringBuilder()
    for (line in text.split("\n")) {
        val t = line.trimStart()
        if (t.startsWith("```")) {
            if (!inCode) { if (buf.isNotEmpty()) { out.add(MdSeg(false, buf.toString())); buf = StringBuilder() }; inCode = true }
            else { out.add(MdSeg(true, buf.toString().trimEnd('\n'))); buf = StringBuilder(); inCode = false }
        } else { buf.append(line).append('\n') }
    }
    if (inCode) out.add(MdSeg(true, buf.toString().trimEnd('\n')))
    else if (buf.isNotEmpty()) out.add(MdSeg(false, buf.toString()))
    return out
}

fun cleanInline(s: String): String = s.lines().joinToString("\n") { ln ->
    var x = Regex("^\\s*#{1,6}\\s+").replace(ln, "")
    x = Regex("^\\s*[-*+]\\s+").replace(x, "• ")
    x.replace("**", "").replace("__", "").replace("`", "")
}

@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    val segs = splitCodeBlocks(text)
    Column(modifier) {
        segs.forEach { seg ->
            if (seg.isCode) {
                val c = seg.content.trim()
                if (c.isNotEmpty()) {
                    CodeBlock(c)
                    Spacer(Modifier.height(4.dp))
                }
            } else {
                val t = cleanInline(seg.content).trim()
                if (t.isNotEmpty()) {
                    Text(t, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 1.dp))
                }
            }
        }
    }
}

/** 代码块：等宽字体 + 圆角底 + 右下角「复制」按钮（点击拷进剪贴板，短暂显示「已复制」）。 */
@Composable
private fun CodeBlock(code: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                code,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                modifier = Modifier
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (copied) "✓ 已复制" else "复制",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(start = 4.dp, top = 2.dp)
                    .clickable {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    }
            )
        }
    }
}
