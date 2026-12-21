package com.dshgo.app.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dshgo.app.ui.theme.GlacierTheme
import com.dshgo.app.ui.theme.glacierGlass

/**
 * 设置页的排查入口。
 *
 * 原来散在设置页的「小组件 / 崩溃记录」卡、通知区的会话事件流诊断、隧道页的分享按钮
 * 和启动时的崩溃弹窗，全部收进 [LogDiagnosticsActivity] 这一个页面。
 */
@Composable
fun DiagnosticsSection() {
    val ctx = LocalContext.current
    val c = GlacierTheme.colors

    SettingsGroupTitle("排查")
    Spacer(Modifier.height(8.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable {
                runCatching { ctx.startActivity(Intent(ctx, LogDiagnosticsActivity::class.java)) }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .glacierGlass(shape = RoundedCornerShape(20.dp), strong = true)
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
                    "日志与诊断",
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                )
                Spacer(Modifier.size(2.dp))
                Text(
                    "运行状态、事件日志、崩溃与退出记录、排查说明",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = c.textDim,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "进入",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = c.accentSolid,
            )
        }
    }
}
