package com.dshgo.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.Tunnel
import com.dshgo.app.Prefs
import com.dshgo.app.data.CrashCenter
import com.dshgo.app.data.EventLog
import com.dshgo.app.tunnel.TsTunnel
import com.dshgo.app.ui.theme.GlacierBackground
import com.dshgo.app.ui.theme.GlacierIconButton
import com.dshgo.app.ui.theme.GlacierPrimaryButton
import com.dshgo.app.ui.theme.GlacierSecondaryButton
import com.dshgo.app.ui.theme.GlacierTag
import com.dshgo.app.ui.theme.GlacierTheme
import com.dshgo.app.ui.theme.DshTheme
import com.dshgo.app.ui.theme.glacierGlass
import kotlinx.coroutines.delay

/**
 * 独立的 Tailscale 页面。
 *
 * 以前它挤在设置页里，导致「登录态 / 隧道开关 / 连接地址」三件事混在一起：
 * 连接页会因为你切地址而重连，隧道页只关心引擎，互不影响。这个页面只做三件事：
 * 显示引擎状态、发起登录、开/关隧道。
 */
class TunnelLoginActivity : ComponentActivity() {

    private val consent = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        // 无论同意与否都回写一条事件，便于事后判断「崩在授权前还是授权后」
        EventLog.event(this, "vpn.consent", "result=${result.resultCode}")
        if (result.resultCode == RESULT_OK) {
            if (TsTunnel.otherVpnActive(this)) {
                EventLog.event(this, "tunnel.start", "blocked-other-vpn")
                Toast.makeText(
                    this,
                    "检测到其它 VPN（如 Clash）正在运行，请先停用它再启用隧道",
                    Toast.LENGTH_LONG,
                ).show()
                return@registerForActivityResult
            }
            val started = TsTunnel.start(this)
            Toast.makeText(
                this,
                if (started) "隧道已启动" else "隧道未启动：请先关闭其它 VPN（内嵌隧道使用系统 VPN 通道）",
                if (started) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
            ).show()
        } else {
            Toast.makeText(this, "没有授予 VPN 权限", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EventLog.event(this, "ui.tunnel", "open")
        setContent {
            // ★ 必须用 App 自己的主题（DshTheme 内部提供冰川/DSH 两套色板）。
            val dark = when (Prefs(this).themeMode()) {
                Prefs.THEME_LIGHT -> false
                Prefs.THEME_DARK -> true
                else -> isSystemInDarkTheme()
            }
            DshTheme(dark = dark) {
                TunnelScreen(
                    onStart = { startTunnel() },
                    onStop = { TsTunnel.stop(this); EventLog.event(this, "tunnel.stop", "user") },
                    onLogin = { openLogin() },
                    onLogout = { logout() },
                    onDiagnostics = { shareDiagnostics() },
                )
            }
        }
    }

    private fun startTunnel() {
        EventLog.event(this, "tunnel.start", "user")
        if (TsTunnel.otherVpnActive(this)) {
            EventLog.event(this, "tunnel.start", "blocked-other-vpn")
            Toast.makeText(
                this,
                "检测到其它 VPN（如 Clash）正在运行，请先停用它再启用隧道",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        // ★ 关键：先要授权再启动服务。没授权直接 startService，
        // 引擎起来后 establish 会返回 null，部分 ROM 上表现为闪退。
        val prepare = TsTunnel.needsConsent(this)
        if (prepare != null) {
            EventLog.event(this, "vpn.consent", "required")
            consent.launch(prepare)
            return
        }
        val started = TsTunnel.start(this)
        Toast.makeText(
            this,
            if (started) "隧道启动中…" else "隧道未启动：请先关闭其它 VPN，或在诊断页查看原因",
            if (started) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
        ).show()
    }

    private fun openLogin() {
        val url = TsTunnel.startLogin(this)
        EventLog.event(this, "tunnel.login", if (url.isBlank()) "no-url" else "url")
        if (url.isBlank()) {
            Toast.makeText(this, "登录地址还没准备好，稍后再试", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private fun logout() {
        runCatching { Tunnel.get(this).logout() }
        TsTunnel.stop(this)
        EventLog.event(this, "tunnel.logout", "user")
    }

    private fun shareDiagnostics() {
        val text = CrashCenter.bundle(this)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Fnh Go 诊断")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(send, "分享诊断日志")) }
    }
}

@Composable
private fun TunnelScreen(
    onStart: () -> Unit,
    onStop: () -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onDiagnostics: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = GlacierTheme.colors
    var state by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var loginUrl by remember { mutableStateOf("") }
    // 隧道是否真的存在。和引擎状态分开：两者会各自死掉（见 TsTunnel.tunUp）
    var tunUp by remember { mutableStateOf(false) }
    var otherVpn by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var loginState by remember { mutableStateOf(TsTunnel.loginState(ctx)) }

    LaunchedEffect(Unit) {
        while (true) {
            state = runCatching { Tunnel.get(ctx).backendState() }.getOrDefault("")
            address = TsTunnel.selfAddress(ctx)
            loginUrl = TsTunnel.loginUrl(ctx)
            // 用户已经点过「启用」但隧道不在 → 顺手让它自愈一次
            if (TsTunnel.wantsTunnel(ctx) && !TsTunnel.tunUp()) {
                runCatching { TsTunnel.ensureTunnel(ctx) }
            }
            tunUp = TsTunnel.tunUp()
            otherVpn = TsTunnel.otherVpnActive(ctx)
            statusText = TsTunnel.statusText(ctx)
            loginState = TsTunnel.loginState(ctx)
            delay(1200)
        }
    }
    DisposableEffect(Unit) { onDispose { } }

    val up = tunUp
    GlacierBackground(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(2.dp))
            // 自带返回：这个页面是从设置里点进来的二级页，没有自己的导航栏，
            // 系统返回手势在折叠屏上不总是好使。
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
                        "TAILSCALE TUNNEL",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.5.sp,
                        color = c.accentSolid,
                    )
                    Spacer(Modifier.size(2.dp))
                    Text(
                        "隧道管理",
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
                        painter = painterResource(FnhIcons.Shield),
                        contentDescription = null,
                        tint = c.accentSolid,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            Text(
                "隧道只把本应用放进去，手机其它 App 不走它。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = c.textDim,
            )

            // 主状态卡：引擎与隧道分开呈现，两者会各自死掉
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .glacierGlass(
                        shape = RoundedCornerShape(24.dp),
                        active = up,
                        strong = true,
                    )
                    .padding(18.dp),
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Brush.linearGradient(listOf(c.accentStart, c.accentEnd))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(FnhIcons.Shield),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "TUNNEL STATUS",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.4.sp,
                                color = if (up) c.online else c.accentSolid,
                            )
                            Spacer(Modifier.size(3.dp))
                            Text(
                                if (up) "隧道已建立"
                                else if (otherVpn) "其它 VPN 正在接管"
                                else "隧道未建立",
                                fontSize = 20.sp,
                                lineHeight = 26.sp,
                                fontWeight = FontWeight.Bold,
                                color = c.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        GlacierTag(
                            text = if (up) "已连接" else if (otherVpn) "冲突" else "未连接",
                            tint = if (up) c.online else if (otherVpn) c.danger else c.textDim,
                            fontSize = 10.sp,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(c.fieldBorder.copy(alpha = 0.55f)),
                    )
                    Spacer(Modifier.height(14.dp))
                    TunnelInfoRow("引擎状态", state.ifBlank { "未知" }, monospace = true)
                    Spacer(Modifier.height(9.dp))
                    TunnelInfoRow(
                        "登录状态",
                        TsTunnel.loginStateText(loginState),
                        color = if (loginState == TsTunnel.LoginState.LoggedOut) c.danger else c.text,
                    )
                    Spacer(Modifier.height(9.dp))
                    // ★ 两件事必须分开显示：后端 Running 不代表 TUN 还在
                    TunnelInfoRow(
                        "隧道状态",
                        if (up) "已建立" else "未建立",
                        color = if (up) c.online else c.text,
                    )
                    Spacer(Modifier.height(9.dp))
                    TunnelInfoRow(
                        "本机地址",
                        address.ifBlank { "尚未分配" },
                        color = if (address.isBlank()) c.textDim else c.text,
                        monospace = true,
                    )
                    if (!up) {
                        Spacer(Modifier.height(12.dp))
                        TunnelNotice(
                            text = statusText,
                            tint = if (otherVpn) c.danger else c.textDim,
                            icon = if (otherVpn) FnhIcons.Warning else FnhIcons.Info,
                        )
                    }
                    val tsError = TsTunnel.lastError(ctx)
                    if (!up && tsError.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        TunnelNotice(text = tsError, tint = c.danger, icon = FnhIcons.Warning)
                    }
                    if (loginUrl.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(c.fieldBg)
                                .border(1.dp, c.fieldBorder.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                                .padding(12.dp),
                        ) {
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(FnhIcons.Key),
                                        contentDescription = null,
                                        tint = c.accentSolid,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "待登录链接",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = c.accentSolid,
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    loginUrl,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                    color = c.text,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // 按当前状态决定哪个按钮可用：已经 Running 还点「启用」只会在原地转圈，
            // 没起来时点「停用」也一样。能不能点看的是**隧道**，不是后端：
            // 后端 Running 但 TUN 没了的时候，「启用隧道」恰恰是用户唯一该点的按钮。
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                GlacierPrimaryButton(
                    text = if (up) "隧道已启用" else "启用隧道",
                    onClick = onStart,
                    enabled = !up,
                    icon = painterResource(FnhIcons.Play),
                    modifier = Modifier.weight(1f),
                    height = 48.dp,
                    fontSize = 14.sp,
                )
                GlacierSecondaryButton(
                    text = "停用",
                    onClick = onStop,
                    enabled = up || state.isNotBlank(),
                    icon = painterResource(FnhIcons.Stop),
                    modifier = Modifier.weight(1f),
                    height = 48.dp,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                GlacierPrimaryButton(
                    text = "登录 Tailscale",
                    onClick = onLogin,
                    icon = painterResource(FnhIcons.User),
                    modifier = Modifier.weight(1f),
                    height = 48.dp,
                    fontSize = 14.sp,
                )
                GlacierSecondaryButton(
                    text = "退出登录",
                    onClick = onLogout,
                    icon = painterResource(FnhIcons.SignOut),
                    tint = c.danger,
                    modifier = Modifier.weight(1f),
                    height = 48.dp,
                )
            }
            GlacierSecondaryButton(
                text = "分享诊断日志",
                onClick = onDiagnostics,
                icon = painterResource(FnhIcons.Share),
                modifier = Modifier.fillMaxWidth(),
                height = 46.dp,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.fieldBg)
                    .border(1.dp, c.fieldBorder.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(FnhIcons.Info),
                    contentDescription = null,
                    tint = c.textDim,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "登录状态存在应用私有目录，升级不会清；卸载才会清。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = c.textDim,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun TunnelInfoRow(
    label: String,
    value: String,
    color: Color? = null,
    monospace: Boolean = false,
) {
    val c = GlacierTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 12.sp,
            color = c.textDim,
            modifier = Modifier.width(74.dp),
        )
        Text(
            value,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            color = color ?: c.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TunnelNotice(
    text: String,
    tint: Color,
    icon: Int,
) {
    val c = GlacierTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.fieldBg)
            .border(1.dp, c.fieldBorder.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(14.dp),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text,
            fontSize = 11.5.sp,
            lineHeight = 16.5.sp,
            color = tint,
            modifier = Modifier.weight(1f),
        )
    }
}
