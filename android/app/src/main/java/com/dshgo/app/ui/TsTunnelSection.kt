package com.dshgo.app.ui

import android.content.Intent
import androidx.compose.foundation.background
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
import androidx.compose.runtime.LaunchedEffect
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
import com.dshgo.app.tunnel.TsTunnel
import com.dshgo.app.ui.theme.GlacierSecondaryButton
import com.dshgo.app.ui.theme.GlacierTag
import com.dshgo.app.ui.theme.GlacierTheme
import com.dshgo.app.ui.theme.glacierGlass
import kotlinx.coroutines.delay

/**
 * 设置里的「内嵌 Tailscale」—— **只有状态，没有开关**。
 *
 * 登录、启动/关闭隧道、刷新、看诊断，全部收进一个管理页（[TunnelLoginActivity]）。
 * 以前设置里是「状态 + 四个按钮」、连接页又给一个「登录」，同一件事三套入口，
 * 权限和状态在三个地方各自刷新，还互相不同步。
 *
 * 这里只做一件事：让你一眼看到隧道现在是什么状态，想去动它点「管理」。
 */
@Composable
fun TsTunnelSection() {
    val ctx = LocalContext.current
    val c = GlacierTheme.colors
    // 状态文案统一由 TsTunnel.statusText 给（三分：未启动 / 未连接 / 已连接）
    var address by remember { mutableStateOf(TsTunnel.selfAddress(ctx)) }
    var tunnelled by remember { mutableStateOf(TsTunnel.tunUp()) }
    var loginState by remember { mutableStateOf(TsTunnel.loginState(ctx)) }

    // 从管理页回来时状态可能变了；页面还在合成树里就轻量轮询一下，
    // 不做事件总线 —— 这条状态 2 秒刷一次的开销可以忽略。
    LaunchedEffect(Unit) {
        while (true) {
            address = TsTunnel.selfAddress(ctx)
            tunnelled = TsTunnel.tunUp()
            loginState = TsTunnel.loginState(ctx)
            if (tunnelled) TsTunnel.clearError(ctx)
            delay(2000)
        }
    }

    SettingsGroupTitle("内嵌 Tailscale")
    Spacer(Modifier.height(8.dp))

    val status = TsTunnel.statusText(ctx)
    val tsError = if (tunnelled) "" else TsTunnel.lastError(ctx)
    val loggedOut = loginState == TsTunnel.LoginState.LoggedOut
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .glacierGlass(
                shape = RoundedCornerShape(20.dp),
                active = tunnelled,
                strong = true,
            )
            .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .glacierGlass(shape = CircleShape, strong = false, withShadow = false),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(FnhIcons.Shield),
                        contentDescription = null,
                        tint = if (tunnelled) c.online else c.accentSolid,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            status,
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(6.dp))
                        GlacierTag(
                            text = if (tunnelled) "已连接" else "未连接",
                            tint = if (tunnelled) c.online else c.textDim,
                            fontSize = 9.sp,
                        )
                    }
                    Spacer(Modifier.size(2.dp))
                    Text(
                        "Tailscale 账号：${TsTunnel.loginStateText(loginState)}",
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = if (loggedOut) c.danger else c.textDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                GlacierSecondaryButton(
                    text = "管理",
                    onClick = {
                        runCatching { ctx.startActivity(Intent(ctx, TunnelLoginActivity::class.java)) }
                    },
                    modifier = Modifier.width(72.dp),
                    height = 38.dp,
                )
            }

            // 只有真连上才报地址：显示一个用不了的 100.x 只会误导人
            if (tunnelled && address.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.fieldBg)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "本机地址",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = c.textDim,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            address,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(9.dp))
            Text(
                if (tsError.isNotBlank()) tsError + "（点「管理」处理）"
                else TsTunnel.hint(ctx),
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = if (tsError.isNotBlank()) c.danger else c.textDim,
            )
        }
    }
    Spacer(Modifier.height(22.dp))
}
