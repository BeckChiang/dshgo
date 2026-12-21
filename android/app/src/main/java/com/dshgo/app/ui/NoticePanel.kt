package com.dshgo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dshgo.app.notify.SessionWatcher
import com.dshgo.app.ui.theme.GlacierPrimaryButton
import com.dshgo.app.ui.theme.GlacierTag
import com.dshgo.app.ui.theme.GlacierTheme
import com.dshgo.app.ui.theme.glacierGlass
import java.util.concurrent.TimeUnit

/**
 * 通知悬浮窗。
 *
 * 从状态条的铃铛拉下来，锚在右上角。点某一条就直接跳到那个会话 ——
 * 跳转靠写 DSH 自己的 `localStorage['dsh.sessions.current']` 再 reload
 * （它的前端没有 URL 路由，这是唯一可靠的深链方式）。
 */
@Composable
fun NoticePanel(
    notices: List<SessionWatcher.Notice>,
    notifyEnabled: Boolean,
    onEnableNotify: () -> Unit,
    onOpen: (SessionWatcher.Notice) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = GlacierTheme.colors
    // 通知列表只保留最近一小时：更早的完成记录对「现在要处理什么」没有帮助。
    // 受限于重组时机，这个时间窗口在面板重新打开时会重新计算。
    val recent = remember(notices) {
        val cutoff = System.currentTimeMillis() - 3_600_000L
        notices.filter { it.at >= cutoff }
    }
    Column(
        modifier = modifier
            .width(330.dp)
            .glacierGlass(shape = RoundedCornerShape(24.dp), strong = true)
            .padding(vertical = 6.dp),
    ) {
        // 开关关着时先给入口 —— 否则用户会以为功能坏了
        if (!notifyEnabled) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .glacierGlass(shape = RoundedCornerShape(18.dp), strong = false, withShadow = false)
                    .padding(14.dp),
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(c.accentSoft),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(FnhIcons.Bell),
                                contentDescription = null,
                                tint = c.accentSolid,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "通知已关闭",
                                fontSize = 14.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.Bold,
                                color = c.text,
                            )
                            Spacer(Modifier.size(2.dp))
                            Text(
                                "开启后，会话回答完成会推送通知（后台也能收到）",
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                color = c.textDim,
                            )
                        }
                    }
                    Spacer(Modifier.size(10.dp))
                    GlacierPrimaryButton(
                        text = "开启通知",
                        onClick = onEnableNotify,
                        modifier = Modifier.width(132.dp),
                        height = 38.dp,
                        fontSize = 13.sp,
                    )
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "NOTIFICATIONS",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                    color = c.accentSolid,
                )
                Spacer(Modifier.size(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "通知",
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall.copy(
                            fontSize = 17.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = c.text,
                    )
                    if (recent.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        GlacierTag(text = "${recent.size} 条", tint = c.accentSolid, fontSize = 9.sp)
                    }
                }
            }
            if (recent.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onClear)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = painterResource(FnhIcons.Delete),
                            contentDescription = null,
                            tint = c.textDim,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "清空",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.textDim,
                        )
                    }
                }
            }
        }

        if (recent.isEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .glacierGlass(shape = CircleShape, strong = false, withShadow = false),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(FnhIcons.Bell),
                        contentDescription = null,
                        tint = c.accentSolid.copy(alpha = 0.86f),
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.size(10.dp))
                Text(
                    "最近一小时没有通知",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                )
                Spacer(Modifier.size(3.dp))
                Text(
                    "会话回答完成时会出现在这里",
                    fontSize = 11.5.sp,
                    color = c.textDim,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.heightIn(max = 380.dp),
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                items(recent, key = { it.id }) { n ->
                    NoticeRow(n, onOpen)
                }
            }
        }
    }
}

@Composable
private fun NoticeRow(notice: SessionWatcher.Notice, onOpen: (SessionWatcher.Notice) -> Unit) {
    val c = GlacierTheme.colors
    val isError = notice.kind == SessionWatcher.Kind.Error
    val dotColor = if (isError) c.danger else c.online
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glacierGlass(shape = RoundedCornerShape(16.dp), strong = false, withShadow = false)
            .clip(RoundedCornerShape(16.dp))
            .clickable { onOpen(notice) }
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 3.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(dotColor.copy(alpha = if (c.dark) 0.20f else 0.13f)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                notice.title,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = c.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.size(3.dp))
            Text(
                buildString {
                    append(if (isError) "出错了" else "回答完成")
                    append(" · ")
                    append(relativeTime(notice.at))
                },
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isError) c.danger else c.textDim,
            )
            notice.detail?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.size(4.dp))
                Text(
                    it,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = c.textDim,
                    maxLines = if (isError) 2 else 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 「刚刚 / 5 分钟前 / 今天 14:20 / 昨天 09:10 / 9月12日」 */
fun relativeTime(epochMs: Long, now: Long = System.currentTimeMillis()): String {
    if (epochMs <= 0) return ""
    val diff = now - epochMs
    if (diff < 60_000) return "刚刚"
    if (diff < 3_600_000) return "${TimeUnit.MILLISECONDS.toMinutes(diff)} 分钟前"

    val cal = java.util.Calendar.getInstance().apply { timeInMillis = now }
    val dayStart = (cal.clone() as java.util.Calendar).apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis
    val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(epochMs))

    return when {
        epochMs >= dayStart -> "今天 $hm"
        epochMs >= dayStart - 86_400_000L -> "昨天 $hm"
        diff < 7 * 86_400_000L -> "${diff / 86_400_000L} 天前"
        else -> java.text.SimpleDateFormat("M月d日", java.util.Locale.getDefault())
            .format(java.util.Date(epochMs))
    }
}
