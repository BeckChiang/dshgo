package com.dshgo.app.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dshgo.app.Prefs
import com.dshgo.app.data.CrashCenter
import com.dshgo.app.data.EventLog
import com.dshgo.app.notify.SessionWatcher
import com.dshgo.app.notify.WidgetRefresher
import com.dshgo.app.tunnel.TsTunnel
import com.dshgo.app.ui.theme.DshTheme
import com.dshgo.app.ui.theme.GlacierBackground
import com.dshgo.app.ui.theme.GlacierIconButton
import com.dshgo.app.ui.theme.GlacierPrimaryButton
import com.dshgo.app.ui.theme.GlacierSecondaryButton
import com.dshgo.app.ui.theme.GlacierTheme
import com.dshgo.app.ui.theme.glacierGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 统一的「日志与诊断」页。
 *
 * 以前日志/诊断散在四处：设置的「诊断」分组（小组件、崩溃卡）、通知区的「会话事件流」诊断、
 * 隧道页的「分享诊断日志」、启动时的崩溃弹窗；底层还另存了一份没人看的数值诊断 jsonl。
 * 现在全部收进这一个页面：运行状态、统一事件日志、崩溃与退出记录、排查说明，
 * 导出 / 清空也只有一个入口。所有记录都有上限，超出自动滚动清理最旧的。
 */
class LogDiagnosticsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EventLog.event(this, "ui.logs", "open")
        setContent {
            val dark = when (Prefs(this).themeMode()) {
                Prefs.THEME_LIGHT -> false
                Prefs.THEME_DARK -> true
                else -> isSystemInDarkTheme()
            }
            DshTheme(dark = dark) {
                LogDiagnosticsScreen()
            }
        }
    }
}

private data class ExitRow(val file: File, val time: String, val reason: String, val kb: Long)

private data class DiagSnapshot(
    val logText: String,
    val logLines: Int,
    val javaCrash: String?,
    val exits: List<ExitRow>,
    val tunnel: String,
    val tunnelHint: String,
    val widget: String,
    val stream: String,
)

private fun loadDiag(ctx: android.content.Context): DiagSnapshot {
    val log = EventLog.tail(ctx, 200)
    val files = CrashCenter.recent(ctx, 10)
    val exits = files.map { f ->
        val text = runCatching { f.readText() }.getOrDefault("")
        val lines = text.lineSequence()
        ExitRow(
            file = f,
            time = lines.firstOrNull { it.startsWith("时间: ") }?.removePrefix("时间: ").orEmpty(),
            reason = lines.firstOrNull { it.startsWith("原因: ") }?.removePrefix("原因: ").orEmpty(),
            kb = f.length() / 1024,
        )
    }
    val mode = SessionWatcher.mode.value
    val err = SessionWatcher.lastError.value
    val at = SessionWatcher.lastEventAt.value
    val streamHead = when (mode) {
        SessionWatcher.Mode.Stream -> "实时"
        SessionWatcher.Mode.Poll -> "轮询"
        SessionWatcher.Mode.Down -> "离线"
    }
    val streamExtra = when {
        !err.isNullOrBlank() -> "（上次断开：$err）"
        at > 0 -> "（最近事件：${relativeTime(at)}）"
        else -> "（还没收到过会话事件）"
    }
    return DiagSnapshot(
        logText = log,
        logLines = log.lines().count { it.isNotBlank() },
        javaCrash = com.dshgo.app.CrashLog.read(ctx)?.takeIf { it.isNotBlank() },
        exits = exits,
        tunnel = runCatching { TsTunnel.statusText(ctx) }.getOrDefault("未知"),
        tunnelHint = runCatching { TsTunnel.hint(ctx) }.getOrDefault(""),
        widget = runCatching { WidgetRefresher.statusText(ctx) }.getOrDefault("未知"),
        stream = streamHead + streamExtra,
    )
}

@Composable
private fun LogDiagnosticsScreen() {
    val ctx = LocalContext.current
    val c = GlacierTheme.colors
    var snapshot by remember { mutableStateOf<DiagSnapshot?>(null) }
    var tick by remember { mutableStateOf(0) }
    var showMoreLog by remember { mutableStateOf(false) }
    var showCrash by remember { mutableStateOf(false) }
    var expandedExit by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            snapshot = withContext(Dispatchers.IO) { runCatching { loadDiag(ctx) }.getOrNull() }
            delay(2000)
        }
    }
    LaunchedEffect(tick) {
        // 清空后立即重读一次，不等下一个轮询周期。
        if (tick > 0) snapshot = withContext(Dispatchers.IO) { runCatching { loadDiag(ctx) }.getOrNull() }
    }

    GlacierBackground(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlacierIconButton(
                    painter = painterResource(FnhIcons.Back),
                    contentDescription = "返回",
                    onClick = { (ctx as? android.app.Activity)?.finish() },
                    size = 40.dp,
                    iconSize = 19.dp,
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "LOGS & DIAGNOSTICS",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.5.sp,
                        color = c.accentSolid,
                    )
                    Spacer(Modifier.size(2.dp))
                    Text(
                        "日志与诊断",
                        fontSize = 23.sp,
                        lineHeight = 29.sp,
                        fontWeight = FontWeight.Bold,
                        color = c.text,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(c.accentSoft)
                        .border(1.dp, c.glassBorderHi, RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(FnhIcons.Pulse),
                        contentDescription = null,
                        tint = c.accentSolid,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            Text(
                "排查问题需要的运行状态、日志和崩溃记录都在这里；只保存在本机，不会自动上传。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = c.textDim,
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                GlacierPrimaryButton(
                    text = "分享日志",
                    onClick = {
                        val text = CrashCenter.bundle(ctx)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Fnh Go 日志与诊断")
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        runCatching { ctx.startActivity(Intent.createChooser(send, "分享日志")) }
                    },
                    icon = painterResource(FnhIcons.Share),
                    modifier = Modifier.weight(1f),
                    height = 46.dp,
                    fontSize = 14.sp,
                )
                GlacierSecondaryButton(
                    text = if (confirmClear) "再点一次确认清空" else "清空日志",
                    onClick = {
                        if (confirmClear) {
                            CrashCenter.clearAll(ctx)
                            confirmClear = false
                            tick++
                            Toast.makeText(ctx, "已清空本机日志", Toast.LENGTH_SHORT).show()
                        } else {
                            confirmClear = true
                        }
                    },
                    icon = painterResource(FnhIcons.Delete),
                    tint = c.danger,
                    modifier = Modifier.weight(1f),
                    height = 46.dp,
                )
            }

            val snap = snapshot
            LogCard(title = "运行状态", icon = FnhIcons.Pulse) {
                if (snap == null) {
                    Text("读取中…", fontSize = 12.sp, color = c.textDim)
                } else {
                    LogInfoRow("隧道", snap.tunnel, emerald = snap.tunnel.contains("已连接"))
                    Spacer(Modifier.height(8.dp))
                    LogInfoRow("小组件", snap.widget)
                    Spacer(Modifier.height(8.dp))
                    LogInfoRow("会话事件流", snap.stream)
                }
            }

            LogCard(title = "统一事件日志", icon = FnhIcons.File) {
                val lines = snap?.logText?.lines()?.filter { it.isNotBlank() } ?: emptyList()
                val shown = if (showMoreLog) lines else lines.takeLast(80)
                Text(
                    "共 ${snap?.logLines ?: 0} 条 · 自动保留最近约 200 条（≤64KB），超出清理最旧的",
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    color = c.textDim,
                )
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.fieldBg)
                        .border(1.dp, c.fieldBorder.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                ) {
                    if (shown.isEmpty()) {
                        Text("暂无日志", fontSize = 11.5.sp, color = c.textDim)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            shown.forEach { line ->
                                Text(
                                    line,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.5.sp,
                                    lineHeight = 14.sp,
                                    color = c.text,
                                )
                            }
                        }
                    }
                }
                if (lines.size > 80) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (showMoreLog) "收起 · 仅显示最近 80 条"
                        else "仅显示最近 80 条（共 ${lines.size} 条），点此展开",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.accentSolid,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showMoreLog = !showMoreLog }
                            .padding(vertical = 4.dp),
                    )
                }
            }

            LogCard(title = "崩溃与退出记录", icon = FnhIcons.Warning) {
                if (snap == null) {
                    Text("读取中…", fontSize = 12.sp, color = c.textDim)
                } else {
                    val crash = snap.javaCrash
                    if (crash == null) {
                        Text("上次 Java 崩溃：无", fontSize = 12.sp, color = c.textDim)
                    } else {
                        Text("上次 Java 崩溃", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                        Spacer(Modifier.height(4.dp))
                        MonoBox(if (showCrash) crash.take(8000) else crash.lineSequence().take(4).joinToString("\n"))
                        Text(
                            if (showCrash) "收起" else "展开完整栈",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.accentSolid,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showCrash = !showCrash }
                                .padding(vertical = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "进程退出记录（最近 ${snap.exits.size} 条，最多保留 10 条）",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.text,
                    )
                    Spacer(Modifier.height(4.dp))
                    if (snap.exits.isEmpty()) {
                        Text("暂无记录（Android 11 及以上才有系统退出记录）", fontSize = 11.sp, color = c.textDim)
                    } else {
                        snap.exits.forEach { row ->
                            val open = expandedExit == row.file.name
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { expandedExit = if (open) null else row.file.name }
                                    .padding(vertical = 6.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            row.time.ifBlank { row.file.name },
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = c.text,
                                        )
                                        Text(
                                            row.reason.ifBlank { "原因未知" } + " · ${row.kb}KB",
                                            fontSize = 10.5.sp,
                                            color = c.textDim,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        if (open) "收起" else "查看",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = c.accentSolid,
                                    )
                                }
                                if (open) {
                                    Spacer(Modifier.height(6.dp))
                                    val full = remember(row.file.name, open) { CrashCenter.read(ctx, row.file) }
                                    MonoBox(full.take(8000))
                                    Text(
                                        "页面只展示前 8000 字，完整内容包含在「分享日志」里",
                                        fontSize = 10.sp,
                                        color = c.textDim,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            LogCard(title = "排查说明", icon = FnhIcons.Help) {
                if (snap == null) {
                    Text("读取中…", fontSize = 12.sp, color = c.textDim)
                } else {
                    NoteBlock("隧道", snap.tunnelHint.ifBlank { "暂无说明" })
                    NoteBlock("登录状态", "登录状态存在应用私有目录，升级不会清；卸载才会清。")
                    NoteBlock(
                        "会话事件流",
                        "用于通知、小组件和未读角标：能连上推送流时实时更新；连不上改为低频轮询；都不可用时显示离线。具体断开原因与最近事件时间见上方「运行状态」，过程细节看「统一事件日志」。",
                    )
                    NoteBlock(
                        "日志保留",
                        "事件日志最多约 200 条且不超过 64KB；进程退出记录最多 10 条（每条 tombstone 最多 48KB）；Java 崩溃记录 1 份（最多 64KB）。超出后自动清理最旧的，不会无限增大。",
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun LogCard(
    title: String,
    icon: Int,
    content: @Composable () -> Unit,
) {
    val c = GlacierTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .glacierGlass(shape = RoundedCornerShape(22.dp), active = false, strong = true)
            .padding(16.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(icon),
                    contentDescription = null,
                    tint = c.accentSolid,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                )
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun LogInfoRow(label: String, value: String, emerald: Boolean = false) {
    val c = GlacierTheme.colors
    Row(verticalAlignment = Alignment.Top) {
        Text(
            label,
            fontSize = 12.sp,
            color = c.textDim,
            modifier = Modifier.width(86.dp),
        )
        Text(
            value,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            color = if (emerald) c.online else c.text,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun MonoBox(text: String) {
    val c = GlacierTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(c.fieldBg)
            .border(1.dp, c.fieldBorder.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(
            text,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.5.sp,
            lineHeight = 14.sp,
            color = if (text.isBlank()) c.textDim else c.text,
        )
    }
}

@Composable
private fun NoteBlock(title: String, body: String) {
    val c = GlacierTheme.colors
    Column(modifier = Modifier.padding(bottom = 10.dp)) {
        Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = c.text)
        Spacer(Modifier.height(3.dp))
        Text(body, fontSize = 11.5.sp, lineHeight = 17.sp, color = c.textDim)
    }
}
