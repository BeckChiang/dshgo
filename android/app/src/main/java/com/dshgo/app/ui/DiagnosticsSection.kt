package com.dshgo.app.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dshgo.app.data.CrashCenter
import com.dshgo.app.data.EventLog
import com.dshgo.app.notify.WidgetRefresher
import com.dshgo.app.ui.theme.GlacierSecondaryButton
import com.dshgo.app.ui.theme.GlacierTheme
import com.dshgo.app.ui.theme.glacierGlass
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置页的「诊断」分组。
 *
 * 手机端崩溃很难现场抓：这里把三种证据集中到一处 ——
 * Java 崩溃（`CrashLog`）、进程退出原因与 native tombstone（`CrashCenter`）、
 * 事件流水（`EventLog`），一键打包分享。
 */
@Composable
fun DiagnosticsSection() {
    val ctx = LocalContext.current
    val c = GlacierTheme.colors
    var expanded by remember { mutableStateOf(false) }
    var items by remember { mutableStateOf(CrashCenter.recent(ctx, 3)) }

    SettingsGroupTitle("诊断")
    Spacer(Modifier.height(8.dp))
    // 小组件拉不到数据时，用户只看到「未连接」；这里把最近一次的结论直接写出来，
    // 省得每次都要翻事件流水才看得出是哪一步断的。
    val widgetBase = WidgetRefresher.lastOkBase.removePrefix("https://").removePrefix("http://").trimEnd('/')
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .glacierGlass(shape = RoundedCornerShape(20.dp), strong = true)
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(c.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(FnhIcons.Pulse),
                    contentDescription = null,
                    tint = c.accentSolid,
                    modifier = Modifier.size(17.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "小组件",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = c.textDim,
                )
                Spacer(Modifier.size(2.dp))
                Text(
                    WidgetRefresher.statusText(ctx),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                )
                if (widgetBase.isNotBlank()) {
                    Spacer(Modifier.size(2.dp))
                    Text(
                        widgetBase,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = c.textDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .glacierGlass(shape = RoundedCornerShape(20.dp), strong = true)
            .padding(16.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (items.isEmpty()) c.onlineSoft else c.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(if (items.isEmpty()) FnhIcons.Check else FnhIcons.Warning),
                        contentDescription = null,
                        tint = if (items.isEmpty()) c.online else c.accentSolid,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Spacer(Modifier.width(9.dp))
                Text(
                    if (items.isEmpty()) "还没有采集到崩溃记录" else "最近 ${items.size} 次进程退出",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = c.text,
                )
            }
            Spacer(Modifier.height(5.dp))
            Text(
                "包含 native 崩溃（tailscale 引擎）的 tombstone；升级后仍可查看。",
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = c.textDim,
            )

            if (expanded) {
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.fieldBg)
                        .border(1.dp, c.fieldBorder.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                        .padding(12.dp),
                ) {
                    Column {
                        val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
                        for (f in items) {
                            val stamp = f.name.removePrefix("exit-").removeSuffix(".txt").toLongOrNull() ?: 0L
                            Text(
                                "${fmt.format(Date(stamp))}  ${f.name}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp,
                                lineHeight = 15.sp,
                                color = c.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val body = CrashCenter.read(ctx, f)
                            val reason = body.lineSequence().firstOrNull { it.startsWith("原因:") } ?: ""
                            if (reason.isNotBlank()) {
                                Spacer(Modifier.size(2.dp))
                                Text(
                                    reason,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                    color = c.textDim,
                                )
                            }
                            Spacer(Modifier.height(5.dp))
                        }
                        val events = EventLog.tail(ctx, 12)
                        if (events.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "最近事件",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.accentSolid,
                            )
                            Spacer(Modifier.size(4.dp))
                            for (line in events.lines().takeLast(8)) {
                                Text(
                                    line,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.5.sp,
                                    lineHeight = 14.sp,
                                    color = c.textDim,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                GlacierSecondaryButton(
                    text = if (expanded) "收起" else "查看",
                    onClick = { items = CrashCenter.recent(ctx, 3); expanded = !expanded },
                    modifier = Modifier.weight(1f),
                    height = 42.dp,
                )
                GlacierSecondaryButton(
                    text = "分享日志",
                    icon = painterResource(FnhIcons.Share),
                    onClick = {
                        val text = CrashCenter.bundle(ctx)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Fnh Go 诊断")
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        runCatching { ctx.startActivity(Intent.createChooser(send, "分享诊断日志")) }
                    },
                    modifier = Modifier.weight(1f),
                    height = 42.dp,
                )
            }
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable {
                        CrashCenter.capture(ctx)
                        items = CrashCenter.recent(ctx, 3)
                        Toast.makeText(ctx, "已重新采集", Toast.LENGTH_SHORT).show()
                    }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(FnhIcons.Refresh),
                        contentDescription = null,
                        tint = c.accentSolid,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "重新采集退出原因",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.accentSolid,
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}
