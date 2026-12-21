package com.dshgo.app.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.dshgo.app.tunnel.TsTunnel
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.graphics.Color
import com.dshgo.app.ui.theme.softAccent
import com.dshgo.app.data.displayName
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberCoroutineScope
import com.dshgo.app.data.ConnectionProbe
import com.dshgo.app.data.AutoRoute
import com.dshgo.app.data.EventLog
import com.dshgo.app.data.NetScan
import com.dshgo.app.data.PhysicalNet
import com.dshgo.app.data.ConnectionStore
import com.dshgo.app.data.WidgetDevice
import com.dshgo.app.notify.WidgetRefresher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.dshgo.app.data.Connection
import com.dshgo.app.data.KIND_LAN
import com.dshgo.app.data.KIND_TUNNEL
import com.dshgo.app.data.channelRole
import com.dshgo.app.data.inferChannelKind
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dshgo.app.Prefs
import com.dshgo.app.data.UpdateCheck
import com.dshgo.app.R
import com.dshgo.app.ui.theme.DshColor
import com.dshgo.app.ui.theme.GlacierBackground
import com.dshgo.app.ui.theme.GlacierCard
import com.dshgo.app.ui.theme.GlacierPrimaryButton
import com.dshgo.app.ui.theme.GlacierSecondaryButton
import com.dshgo.app.ui.theme.GlacierIconButton
import com.dshgo.app.ui.theme.GlacierTextField
import com.dshgo.app.ui.theme.GlacierSwitch
import com.dshgo.app.ui.theme.GlacierSlider
import com.dshgo.app.ui.theme.GlacierTag
import com.dshgo.app.ui.theme.GlacierStatusStrip
import com.dshgo.app.ui.theme.performGlacierHaptic
import com.dshgo.app.ui.theme.GlacierTheme
import com.dshgo.app.ui.theme.glacierGlass
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.shadow
import kotlin.math.roundToInt


/** 三个面：连接配置 / 握手等待 / DSH 界面本身（没有首页）。 */
/** Locked = 宿主开了访问闸门，App 还没解锁。 */
enum class Screen { Connecting, Setup, Dsh, Locked, Connections }

/**
 * 顶部原生状态条的内容高度（不含状态栏）。
 * 必须与 GlacierStatusStrip 的实际占位一致：上下内边距 4dp + 6dp + 胶囊行高 46dp = 56dp。
 * 之前写成 44dp 会让 WebView 少让 12dp，状态胶囊压住 DSH 页面顶部。
 */
val StripHeight = 56.dp

// ---------------------------------------------------------------------------
// 连接配置
// ---------------------------------------------------------------------------

@Composable
fun SetupScreen(
    initialUrl: String,
    /** 上次填过的 Tailscale 地址；「更改」进来时用它预填第二条，而不是把生效地址塞进局域网框。 */
    initialTail: String = "",
    /** 从设备列表点「+」新增设备：两栏都留空，不回填任何已保存地址（预填干扰新设备录入）。 */
    fresh: Boolean = false,
    error: String?,
    connecting: Boolean,
    onConnect: (String) -> Unit,
    /** 点「扫码」的回调；返回扫到的内容（App 侧负责解析与填回）。 */
    onScan: () -> Unit,
    modifier: Modifier = Modifier,
    /** 非空时在左上角显示返回箭头 —— 从会话里点「更改地址」进来才给退路。 */
    onCancel: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    // 两条地址分开存：家里用局域网那句，出门用 Tailscale 那句，回来不用重填。
    val prefs = remember {
        context.getSharedPreferences("dshgo_connect", Context.MODE_PRIVATE)
    }

    // ★ 按角色预填，而不是把「当前生效的那条」塞进第一个框。
    //
    // 以前不管生效的是哪条，都直接进 initialUrl —— 用的是 Tailscale（100.x）时，
    // 第二个框「局域网地址」里显示的就是 100.75.57.100，
    // 用户看到的是「局域网地址错了」，其实错在这里。
    val startIsTail = !fresh && initialUrl.isNotEmpty() && runCatching {
        java.net.URI(initialUrl).host.orEmpty().startsWith("100.")
    }.getOrDefault(false)
    var text by remember {
        mutableStateOf(
            when {
                fresh -> ""
                startIsTail -> prefs.getString(PREF_LAN, "") ?: ""
                else -> initialUrl
            },
        )
    }
    var tailText by remember {
        mutableStateOf(
            when {
                fresh -> ""
                startIsTail -> initialUrl
                initialTail.isNotBlank() -> initialTail
                else -> prefs.getString(PREF_TAIL, "") ?: ""
            },
        )
    }
    // 默认关闭：添加新设备时尤其必须是关的（fresh 不继承上一次或旧版本留下的开关），
    // 只有用户在本页主动打开并通过外网地址验证后才启用自动选路。
    var autoRoute by remember {
        mutableStateOf(if (fresh) false else prefs.getBoolean(PREF_AUTO, false))
    }

    // 外网地址的连通性结论。自动选路必须建立在「这条地址真的能用」之上 ——
    // 否则出门在外会选到一条根本连不上的路，用户只看到「连不上」。
    val scope = rememberCoroutineScope()
    var tailOk by remember { mutableStateOf(false) }
    var tailChecking by remember { mutableStateOf(false) }
    var tailMsg by remember { mutableStateOf("") }

    fun verifyTail(then: (Boolean) -> Unit) {
        if (tailChecking) return
        val raw = tailText.trim()
        if (raw.isEmpty()) {
            tailOk = false
            tailChecking = false
            tailMsg = ""
            then(false)
            return
        }
        tailChecking = true
        tailMsg = "正在确认外网地址…"
        scope.launch {
            val st = runCatching { ConnectionProbe.probe(Prefs.normalize(raw)) }
                .getOrNull()
            tailChecking = false
            val ok = st?.reachable == true
            tailOk = ok
            tailMsg = when {
                st == null -> "外网地址连不上：探测失败"
                ok && st.locked -> "外网地址可用 · 需要密码登录 · ${st.ms} ms"
                ok -> "外网地址可用 · ${st.ms} ms"
                else -> "外网地址连不上：${st.error.ifBlank { "检查手机流量下能否访问" }}"
            }
            if (!ok) {
                // 连不上就不许开着自动选路 —— 否则出门必踩空
                autoRoute = false
                prefs.edit().putBoolean(PREF_AUTO, false).apply()
            }
            then(ok)
        }
    }

    GlacierBackground(modifier) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .systemBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (onCancel != null) {
                GlacierIconButton(
                    painter = painterResource(FnhIcons.Back),
                    contentDescription = "返回",
                    onClick = onCancel,
                    modifier = Modifier.align(Alignment.Start),
                    size = 38.dp,
                    iconSize = 18.dp,
                )
                Spacer(Modifier.height(2.dp))
            } else {
                Spacer(Modifier.height(12.dp))
            }
            BrandMark(size = 78)
            Spacer(Modifier.height(12.dp))
            Text(
                "Fnh Go",
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold),
                color = GlacierTheme.colors.text,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "直连你自己的电脑，随时随地继续会话",
                style = MaterialTheme.typography.bodySmall,
                color = GlacierTheme.colors.textDim,
            )

            Spacer(Modifier.height(24.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .glacierGlass(shape = RoundedCornerShape(24.dp), strong = true),
            ) {
                Column(Modifier.padding(20.dp)) {
                    Text(
                        "连接你的电脑",
                        style = MaterialTheme.typography.titleMedium,
                        color = GlacierTheme.colors.text,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "在电脑上打开 DSH 的「设置 → 局域网访问」，把地址填进来，或扫那一页的二维码。",
                        style = MaterialTheme.typography.bodySmall,
                        color = GlacierTheme.colors.textDim,
                    )

                    Spacer(Modifier.height(18.dp))

                    GlacierTextField(
                        value = text,
                        onValueChange = {
                            text = it
                            prefs.edit().putString(PREF_LAN, it.trim()).apply()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = "局域网地址",
                        placeholder = "http://192.168.1.100:3081",
                        leadingIcon = {
                            Icon(
                                painterResource(FnhIcons.Device),
                                contentDescription = null,
                                tint = GlacierTheme.colors.textFaint,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Next,
                        ),
                        trailingIcon = {
                            TextButton(onClick = {
                                val clip = clipboard.getText()?.text
                                if (!clip.isNullOrBlank()) {
                                    val normalized = Prefs.normalize(clip)
                                    text = normalized
                                    prefs.edit().putString(PREF_LAN, normalized).apply()
                                }
                            }) {
                                Text(
                                    "粘贴",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                    )

                    Spacer(Modifier.height(10.dp))

                    // 第二条地址专供外网：Tailscale 给的是 100.x.x.x，和在家的局域网 IP 是两套。
                    // 两个都填上，出门/回家不用回来改设置。
                    GlacierTextField(
                        value = tailText,
                        onValueChange = {
                            tailText = it
                            tailOk = false
                            tailMsg = ""
                            prefs.edit().putString(PREF_TAIL, it.trim()).apply()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = "Tailscale 地址（可选）",
                        placeholder = "http://100.x.x.x:3081",
                        leadingIcon = {
                            Icon(
                                painterResource(FnhIcons.Wifi),
                                contentDescription = null,
                                tint = GlacierTheme.colors.textFaint,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon = if (tailOk) {
                            {
                                Icon(
                                    painterResource(FnhIcons.Check),
                                    contentDescription = "已验证",
                                    tint = GlacierTheme.colors.online,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else null,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = {
                            if (connecting || tailChecking) return@KeyboardActions
                            val pick = if (autoRoute) autoPickUrl(context, text, tailText) else text
                            if (pick.isNotBlank()) {
                                if (autoRoute) {
                                    verifyTail { ok ->
                                        val chosen = if (ok) autoPickUrl(context, text, tailText) else text.trim()
                                        if (chosen.isNotBlank()) onConnect(chosen) else tailMsg = "至少填一条地址"
                                    }
                                } else onConnect(pick)
                            }
                        }),
                    )

                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glacierGlass(shape = RoundedCornerShape(16.dp), withShadow = false)
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(softAccent(0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(FnhIcons.Swap),
                                contentDescription = null,
                                tint = GlacierTheme.colors.accentSolid,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "自动选路",
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp),
                                color = GlacierTheme.colors.text,
                            )
                            Text(
                                // ★ 以前写的是「Wi-Fi 走局域网」，等于说别的 Wi-Fi 也走局域网。
                                //   实际只有**同一个** Wi-Fi 才走局域网，换到别的 Wi-Fi 一样要出网。
                                if (tailText.isBlank()) "填了可用的外网地址才会自动切换"
                                else "只有同一个 Wi-Fi 走局域网，其它都走外网",
                                style = MaterialTheme.typography.labelSmall,
                                color = GlacierTheme.colors.textDim,
                                lineHeight = 15.sp,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        GlacierSwitch(
                            checked = autoRoute,
                            enabled = !tailChecking,
                            onCheckedChange = { want ->
                                if (!want) {
                                    autoRoute = false
                                    prefs.edit().putBoolean(PREF_AUTO, false).apply()
                                } else {
                                    // 打开之前先验证外网地址；验不过就不开，并说明原因
                                    verifyTail { ok ->
                                        if (ok) {
                                            autoRoute = true
                                            prefs.edit().putBoolean(PREF_AUTO, true).apply()
                                        } else if (tailText.isBlank()) {
                                            tailMsg = "先填外网地址，才能自动选路"
                                        }
                                    }
                                }
                            },
                        )
                    }

                    Spacer(Modifier.height(6.dp))

                    // Tailscale 这里**只显示状态**，登录/开关隧道都去同一个管理页 ——
                    // 以前连接页给「登录」、设置里又给四个按钮，等于两套入口。
                    var tsRefresh by remember { mutableStateOf(0) }
                    val lifecycleOwner = LocalLifecycleOwner.current
                    DisposableEffect(lifecycleOwner) {
                        val observer = LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_RESUME) tsRefresh++
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                    }
                    val tsState = remember(tsRefresh) {
                        TsTunnel.statusText(context) + " · " + TsTunnel.loginStateText(context)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Tailscale",
                                style = MaterialTheme.typography.bodyMedium,
                                color = GlacierTheme.colors.text,
                            )
                            Text(
                                tsState,
                                style = MaterialTheme.typography.labelSmall,
                                color = GlacierTheme.colors.textDim,
                            )
                        }
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    android.content.Intent(context, TunnelLoginActivity::class.java),
                                )
                            }
                        }) {
                            Text("管理", style = MaterialTheme.typography.labelLarge, color = GlacierTheme.colors.accentSolid)
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        "只有和电脑连同一个 Wi-Fi 才走局域网地址；换到别的 Wi-Fi 或移动网络" +
                            "都走外网地址（100.x.x.x）。",
                        style = MaterialTheme.typography.labelSmall,
                        color = GlacierTheme.colors.textDim,
                    )

                    if (tailMsg.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            tailMsg,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (tailOk) DshColor.Running else DshColor.Danger,
                        )
                    }

                    Spacer(Modifier.height(14.dp))

                    // 扫码填地址：比手敲 IP 快，也比「先在电脑上复制再粘贴」少一步 ——
                    // 电脑上「设置 → 局域网访问」那一页就摆着二维码。
                    GlacierSecondaryButton(
                        text = "扫描二维码",
                        onClick = onScan,
                        modifier = Modifier.fillMaxWidth(),
                        icon = painterResource(FnhIcons.Qr),
                    )

                    if (error != null) {
                        Spacer(Modifier.height(14.dp))
                        ErrorNote(error)
                    }

                    Spacer(Modifier.height(18.dp))

                    GlacierPrimaryButton(
                        text = "连接",
                        onClick = {
                            if (connecting || tailChecking) return@GlacierPrimaryButton
                            verifyTail { ok ->
                                val lan = text.trim()
                                // 新设备页默认关闭自动选路；真正连上时把这一选择落盘，
                                // 避免上一次安装留下的 auto_route=true 在后台继续生效。
                                if (fresh) prefs.edit().putBoolean(PREF_AUTO, autoRoute).apply()
                                // 外网验过且允许自动选路才可能选到外网；否则老老实实用局域网那条
                                val pick = when {
                                    !ok -> lan
                                    autoRoute -> autoPickUrl(context, lan, tailText)
                                    else -> lan
                                }
                                if (pick.isNotBlank()) {
                                    onConnect(pick)
                                } else {
                                    tailMsg = "至少填一条地址"
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !connecting && !tailChecking,
                        loading = connecting,
                        icon = painterResource(FnhIcons.Swap),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(
                "设备与电脑直连，不经过任何中转服务器",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
    }
}

@Composable
private fun ErrorNote(message: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(DshColor.Danger.copy(alpha = 0.12f))
            .border(1.dp, DshColor.Danger.copy(alpha = 0.32f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            painterResource(FnhIcons.Warning),
            contentDescription = null,
            tint = DshColor.Danger,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.size(9.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** 品牌标记：深空蓝渐变圆角底 + 银白/青蓝 F，和启动图标是同一枚。 */
@Composable
private fun BrandMark(size: Int = 62) {
    // 整枚徽标（底 + 圆角 + 渐变）都在 ic_brand_f 矢量里，这里不再套外框；
    // tint 用 Color.Unspecified —— 不能让主题色把渐变盖成单色块。
    Icon(
        painter = painterResource(R.drawable.ic_brand_glacier),
        contentDescription = null,
        tint = androidx.compose.ui.graphics.Color.Unspecified,
        modifier = Modifier.size(size.dp),
    )
}

private fun Color8(v: Int) = androidx.compose.ui.graphics.Color(0xFF000000.toInt() or v)

// ---------------------------------------------------------------------------
// 会话加载遮罩
// ---------------------------------------------------------------------------


// ---------------------------------------------------------------------------
// 设置
// ---------------------------------------------------------------------------

/**
 * 设置面板里的分组标题。
 *
 * 面板里已经有连接、界面、安全、通知、关于五类东西，全都长得一样、
 * 靠 20dp 的间距分开 —— 扫一眼看不出层次。给每一类一个标题，
 * 比再加几个分割线有用。
 */
@Composable
internal fun SettingsGroupTitle(text: String) {
    val gc = GlacierTheme.colors
    Row(
        modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(11.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Brush.verticalGradient(listOf(gc.accentStart, gc.accentEnd))),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp,
            ),
            color = gc.accentSolid,
        )
    }
}

/**
 * 设置页统一的珠母玻璃卡片：20dp 圆角、珠光描边与内高光，与「内嵌 Tailscale」同源。
 */
@Composable
private fun SettingsCard(
    modifier: Modifier = Modifier,
    active: Boolean = false,
    padding: PaddingValues = PaddingValues(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        modifier
            .fillMaxWidth()
            .glacierGlass(shape = RoundedCornerShape(20.dp), active = active, strong = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(padding), content = content)
    }
}

@Composable
private fun SettingsBadge(icon: Int, tint: Color? = null) {
    val c = GlacierTheme.colors
    Box(
        modifier = Modifier
            .size(38.dp)
            .glacierGlass(shape = CircleShape, strong = false, withShadow = false),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = tint ?: c.accentSolid,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
private fun SettingsDivider() {
    val c = GlacierTheme.colors
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
            .height(1.dp)
            .background(
                Brush.horizontalGradient(
                    listOf(Color.Transparent, c.fieldBorder.copy(alpha = 0.65f), Color.Transparent),
                ),
            ),
    )
}

@Composable
private fun SettingsHeaderRow(
    icon: Int,
    title: String,
    subtitle: String,
    tag: String? = null,
    tagTint: Color? = null,
    iconTint: Color? = null,
    subtitleColor: Color? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = GlacierTheme.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SettingsBadge(icon, iconTint)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (tag != null) {
                    Spacer(Modifier.width(6.dp))
                    GlacierTag(text = tag, tint = tagTint ?: c.accentSolid, fontSize = 9.sp)
                }
            }
            if (subtitle.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = subtitleColor ?: c.textDim,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

/**
 * 小组件看哪台电脑。
 *
 * 为什么放在设置里而不是小组件上：RemoteViews 里没法放列表，多选一项就得
 * 开一个 Activity；而「这块图标看谁的会话」本来就是一次性决定，放设置里
 * 点两下定下来更省事。选完立刻强制刷一次，小组件会马上换数据。
 */
@Composable
private fun WidgetDeviceSection() {
    val context = LocalContext.current
    val c = GlacierTheme.colors
    val connections = remember { ConnectionStore.all(context) }
    var picked by remember { mutableStateOf(Prefs(context).widgetDeviceId()) }
    val resolved = WidgetDevice.url(context)

    SettingsGroupTitle("小组件")
    Spacer(Modifier.height(8.dp))
    SettingsCard {
        SettingsHeaderRow(
            icon = FnhIcons.Message,
            title = "会话小组件显示哪台电脑",
            subtitle = "现在用的是 ${if (resolved.isBlank()) "（还没配地址）" else resolved.removePrefix("http://").removePrefix("https://")}",
        )
        Spacer(Modifier.height(4.dp))

        WidgetDeviceChoice(
            label = "跟随当前连接",
            selected = picked.isBlank(),
            onClick = {
                picked = ""
                Prefs(context).setWidgetDeviceId("")
                WidgetRefresher.refresh(context, force = true)
            },
        )
        // ★ 按「同一台电脑」归并：局域网与外网是两条通道，不是两台设备。
        //   以前直接遍历连接列表，于是同一台电脑会出现两次，用户选了其中一条
        //   另一条就点不上（实测反馈）。
        val groups = connections.groupBy {
            if (it.deviceId.isNotBlank()) "d:${it.deviceId}" else "c:${it.id}"
        }
        groups.forEach { (key, rows) ->
            val head = rows.first()
            val pickedKey = connections.firstOrNull { it.id == picked }?.let {
                if (it.deviceId.isNotBlank()) "d:${it.deviceId}" else "c:${it.id}"
            }
            WidgetDeviceChoice(
                label = if (rows.size > 1) "${head.displayName()} · ${rows.size} 条通道" else head.displayName(),
                selected = picked.isNotBlank() && pickedKey == key,
                onClick = {
                    picked = head.id
                    Prefs(context).setWidgetDeviceId(head.id)
                    WidgetRefresher.refresh(context, force = true)
                },
            )
        }
        if (connections.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                "还没有添加过电脑，先在列表里连一台。",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = c.textDim,
            )
        }
    }
}

@Composable
private fun WidgetDeviceChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = GlacierTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.background(Brush.horizontalGradient(listOf(c.accentStart, c.accentEnd)))
                } else {
                    Modifier
                        .background(c.fieldBg.copy(alpha = if (c.dark) 0.7f else 0.85f))
                        .border(1.dp, c.fieldBorder.copy(alpha = 0.5f), shape)
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) c.onAccent else c.text,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Spacer(Modifier.width(6.dp))
            Icon(
                painter = painterResource(FnhIcons.Check),
                contentDescription = "已选择",
                tint = c.onAccent,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    url: String,
    layout: String,
    awake: Boolean,
    notifyEnabled: Boolean,
    onToggleNotify: () -> Unit,
    /** 非 null 时说明通知现在有毛病（没授权 / 渠道被静音），直接显示给用户。 */
    notifyProblem: String?,
    /** 事件流是否连着；通知全靠它。 */
    streamLive: Boolean,
    /** 当前靠什么获知会话状态："stream" / "poll" / "down"。 */
    streamMode: String,
    /** 最近一次断开的原因（null = 没出过错）。 */
    streamError: String?,
    /** 最近收到会话事件的时间，0 = 一条都没收到过。 */
    lastEventAt: Long,
    onTestNotify: () -> Unit,
    onNotifySettings: () -> Unit,
    /** 本机版本号（BuildConfig.VERSION_NAME）。 */
    currentVersion: String,
    /** 电脑端插件版本（插件自己的 semver，和 App 版本无关）；null = 还没探到。 */
    pluginVersion: String?,
    /** 远端最新版本号；null = 还不知道。 */
    updateLatest: String?,
    /** 远端是否比本机新。 */
    updateNewer: Boolean,
    /** 正在手动检查。 */
    updateChecking: Boolean,
    /** 最近一次检查更新失败（网络/解析错误）。 */
    updateCheckFailed: Boolean,
    /** 本次结果建议的下载地址（镜像优先）。 */
    updateApkUrl: String,
    onCheckUpdate: () -> Unit,
    onDownload: (String) -> Unit,
    /** 把主屏小组件钉到桌面。 */
    onPinWidget: () -> Unit,
    /** 解锁方式（AppLock.Mode 的 id）。 */
    lockMode: String,
    /** 这台设备实际能用什么（给说明文字用）。 */
    lockDeviceMethod: String,
    onLockMode: (String) -> Unit,
    /** 打开连接管理。 */
    onOpenConnections: () -> Unit,
    /** 已有几条连接（入口上显示数量）。 */
    connectionCount: Int,
    /** 应用内下载/安装：idle / downloading / ready / failed。 */
    updatePhase: String,
    updateBytes: Long,
    updateTotal: Long,
    updateError: String?,
    /** 开始应用内下载并安装。 */
    onInstall: () -> Unit,
    /** 取消正在进行的应用内下载。 */
    onCancelUpdate: () -> Unit,
    scale: Float,
    onScale: (Float) -> Unit,
    onLayout: (String) -> Unit,
    onToggleAwake: () -> Unit,
    onClearSession: () -> Unit,
    onChangeUrl: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = GlacierTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        containerColor = if (c.dark) Color(0xFF0F2542) else Color(0xFFF5FAFF),
        scrimColor = c.backScrim,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 2.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(c.textFaint.copy(alpha = 0.55f)),
            )
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                // 必须能滚：内容比一屏高时，ModalBottomSheet 会把超出的部分直接
                // 裁掉，用户既看不到也滑不到（诊断块就这么够不着过）。
                .verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, bottom = 30.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(R.drawable.ic_brand_glacier),
                    contentDescription = null,
                    tint = Color.Unspecified,
                    modifier = Modifier
                        .size(34.dp)
                        .shadow(6.dp, RoundedCornerShape(10.dp)),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "设置",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 25.sp),
                    color = c.text,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "Fnh Go · 冰川珠贝",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = c.textDim,
                )
            }
            Spacer(Modifier.height(20.dp))

            // ── 连接 ─────────────────────────────────────────────────────────
            SettingsGroupTitle("连接")
            Spacer(Modifier.height(8.dp))

            // 入口地址：与内嵌 Tailscale 卡片同构（圆玻璃图标 + 值框 + 同样式按钮）。
            SettingsCard(padding = PaddingValues(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsBadge(FnhIcons.Key)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "入口地址",
                                fontSize = 14.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.text,
                            )
                            if (url.isNotBlank()) {
                                Spacer(Modifier.width(6.dp))
                                GlacierTag(text = channelLabel(url), tint = c.accentSolid, fontSize = 9.sp)
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (url.isBlank()) "未设置入口地址" else "当前正在使用的连接入口",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = c.textDim,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    GlacierSecondaryButton(
                        text = "更改",
                        onClick = onChangeUrl,
                        modifier = Modifier.width(68.dp),
                        height = 38.dp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.fieldBg)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(
                        url.ifEmpty { "未设置" },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (url.isBlank()) c.textDim else c.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 连接管理入口：同一套圆角、图标、标签与右侧按钮。
            SettingsCard(padding = PaddingValues(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)) {
                SettingsHeaderRow(
                    icon = FnhIcons.Swap,
                    title = "连接管理",
                    subtitle = "切换当前设备，管理已保存的通道",
                    tag = if (connectionCount > 0) "$connectionCount 个" else null,
                    trailing = {
                        GlacierSecondaryButton(
                            text = "管理",
                            onClick = onOpenConnections,
                            modifier = Modifier.width(68.dp),
                            height = 38.dp,
                        )
                    },
                )
            }

            Spacer(Modifier.height(20.dp))

            // ── 界面 ─────────────────────────────────────────────────────────
            SettingsGroupTitle("界面")
            Spacer(Modifier.height(8.dp))

            SettingsCard(padding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
                SettingsHeaderRow(
                    icon = FnhIcons.Fullscreen,
                    title = "会话内界面布局",
                    subtitle = "选择 DSH 会话页的显示密度，其他页面不受影响",
                )
                Spacer(Modifier.height(10.dp))
                SegmentedControl(
                    options = listOf(
                        Prefs.LAYOUT_AUTO to "自动",
                        Prefs.LAYOUT_MOBILE to "手机",
                        Prefs.LAYOUT_DESKTOP to "宽屏",
                    ),
                    selected = layout,
                    onSelect = onLayout,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    when (layout) {
                        Prefs.LAYOUT_MOBILE -> "始终用抽屉布局，单手操作最顺。"
                        Prefs.LAYOUT_DESKTOP -> "始终用电脑布局，平板横屏信息密度最高。"
                        else -> "窄屏用抽屉布局，≥1024px 用电脑布局，手机和平板各就各位。"
                    },
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = c.textDim,
                )

                SettingsDivider()

                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsBadge(FnhIcons.TextSize)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "界面缩放",
                                fontSize = 14.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.text,
                                modifier = Modifier.weight(1f),
                            )
                            GlacierTag(
                                text = "${(scale * 100).roundToInt()}%",
                                tint = c.accentSolid,
                                fontSize = 11.sp,
                            )
                            if (scale != Prefs.SCALE_DEFAULT) {
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(9.dp))
                                        .clickable { onScale(Prefs.SCALE_DEFAULT) }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        "重置",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = c.accentSolid,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "等比缩放整个 DSH 界面（文字、按钮、间距一起变），拖动即时生效。",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = c.textDim,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                GlacierSlider(
                    value = scale,
                    onValueChange = onScale,
                    valueRange = Prefs.SCALE_MIN..Prefs.SCALE_MAX,
                    steps = 16,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text("小", fontSize = 10.5.sp, color = c.textFaint)
                    Spacer(Modifier.weight(1f))
                    Text("大", fontSize = 10.5.sp, color = c.textFaint)
                }

                SettingsDivider()

                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsBadge(FnhIcons.Eye)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "屏幕常亮",
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.text,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "看 agent 跑长任务时不让屏幕熄灭",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = c.textDim,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    GlacierSwitch(checked = awake, onCheckedChange = { onToggleAwake() })
                }
            }

            Spacer(Modifier.height(20.dp))

            // ── 通知 ─────────────────────────────────────────────────────────
            SettingsGroupTitle("通知")
            Spacer(Modifier.height(8.dp))

            SettingsCard(padding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsBadge(FnhIcons.Bell, tint = if (notifyEnabled) c.accentSolid else c.textDim)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "会话完成通知",
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.text,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "某个会话回答完成后推送通知；开启后会有一条常驻通知保活",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = c.textDim,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    GlacierSwitch(checked = notifyEnabled, onCheckedChange = { onToggleNotify() })
                }

                // 开着却收不到，是最让人困惑的状态：给一条能自己验证的路，
                // 以及一个直接跳到系统通知设置的入口 —— 渠道的重要性归系统管，
                // 代码改不动用户已经选过的设置。
                if (notifyEnabled) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlacierSecondaryButton(
                            text = "发条测试通知",
                            onClick = onTestNotify,
                            modifier = Modifier.weight(1f),
                            height = 38.dp,
                        )
                        GlacierSecondaryButton(
                            text = "系统设置",
                            onClick = onNotifySettings,
                            modifier = Modifier.weight(1f),
                            height = 38.dp,
                        )
                    }
                    notifyProblem?.let { problem ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            problem,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = c.danger,
                        )
                    }

                    SettingsDivider()

                    // 事件流诊断。通知是从这条流里来的，它断了就什么都收不到 ——
                    // 而以前断了只把状态点变灰，原因哪儿都看不到。
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            streamLive -> c.online
                                            streamError != null -> c.danger
                                            else -> c.textFaint
                                        },
                                    ),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                when (streamMode) {
                                    "stream" -> "事件流已连接"
                                    "poll" -> "轮询模式（上游不支持事件流）"
                                    else -> "事件流未连接"
                                },
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.text,
                                modifier = Modifier.weight(1f),
                            )
                            if (streamLive || streamMode == "poll") {
                                GlacierTag(
                                    text = if (streamMode == "poll") "轮询" else "实时",
                                    tint = if (streamLive && streamMode == "stream") c.online else c.accentSolid,
                                    fontSize = 9.sp,
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        val detail = when {
                            streamMode == "poll" ->
                                "这台电脑上的 DSH 没有 WebSocket 事件流（0.1.2 之前没有），" +
                                    "已自动改用轮询，通知延迟最多几秒。"
                            streamError != null -> "上次断开：$streamError"
                            streamLive && lastEventAt > 0 -> "最近一条会话事件：${relativeTime(lastEventAt)}"
                            streamLive -> "已连接，还没收到过会话事件"
                            else -> "正在重连…"
                        }
                        Text(
                            detail,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = if (streamError != null) c.danger else c.textDim,
                        )

                        // 让用户能把完整诊断贴出来。截图会把长错误压成一行看不清，
                        // 而这条信息正是定位问题唯一需要的东西。
                        Spacer(Modifier.height(8.dp))
                        GlacierSecondaryButton(
                            text = if (copied) "已复制，粘贴给我即可" else "复制诊断信息",
                            onClick = {
                                clipboard.setText(
                                    AnnotatedString(
                                        "dshgo 诊断\n" +
                                            "入口地址：$url\n" +
                                            "事件流：" + when (streamMode) {
                                                "stream" -> "已连接（实时）"
                                                "poll" -> "轮询模式"
                                                else -> "未连接"
                                            } + "\n" +
                                            "断开原因：" + (streamError ?: "（无）") + "\n" +
                                            "最近事件：" + (if (lastEventAt > 0) relativeTime(lastEventAt) else "从未收到"),
                                    ),
                                )
                                copied = true
                            },
                            icon = painterResource(if (copied) FnhIcons.Check else FnhIcons.Copy),
                            height = 36.dp,
                            tint = if (copied) c.online else c.text,
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            WidgetDeviceSection()

            Spacer(Modifier.height(20.dp))

            TsTunnelSection()

            Spacer(Modifier.height(2.dp))

            // ── 安全 ─────────────────────────────────────────────────────────
            SettingsGroupTitle("安全")
            Spacer(Modifier.height(8.dp))

            // 解锁方式
            //
            // 放在这里而不是塞进通知那块：它和"怎么进这个 App"有关，
            // 和通知无关。设备实际支持什么写在下面 —— 用户选了"仅指纹/人脸"
            // 但这台设备只有人脸时，得让他看得见为什么弹的是人脸。
            SettingsCard {
                SettingsHeaderRow(
                    icon = FnhIcons.Lock,
                    title = "解锁方式",
                    subtitle = "打开 App 时怎么验证身份。访问密码始终是根凭据 —— 生物识别只是本机的一道门。",
                )
                Spacer(Modifier.height(10.dp))
                SegmentedControl(
                    options = listOf(
                        "auto" to "自动",
                        "biometric" to "指纹/人脸",
                        "credential" to "设备密码",
                        "none" to "每次输密码",
                    ),
                    selected = lockMode,
                    onSelect = onLockMode,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    buildString {
                        append(
                            when (lockMode) {
                                "biometric" -> "只用指纹或人脸，不给设备密码回退。"
                                "credential" -> "只用设备的 PIN / 图案 / 密码。"
                                "none" -> "本机不存密码，每次打开都手输 —— 最严的一档。"
                                else -> "指纹或人脸优先，没有就用设备密码。"
                            },
                        )
                        if (lockMode != "none") {
                            append("　这台设备可用：")
                            append(lockDeviceMethod.ifEmpty { "无" })
                            if (lockDeviceMethod == "无") {
                                // 文案要跟着选项走 —— 选了「设备密码」却说"配好指纹或人脸"，
                                // 用户会以为选错了
                                append(
                                    if (lockMode == "credential") "（先去系统设置里设一个 PIN 或图案）"
                                    else "（配好指纹或人脸后再来）",
                                )
                            }
                        }
                    },
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = c.textDim,
                )
            }

            Spacer(Modifier.height(20.dp))

            DiagnosticsSection()

            Spacer(Modifier.height(12.dp))

            // ── 更新与版本 ───────────────────────────────────────────────────
            SettingsGroupTitle("更新与版本")
            Spacer(Modifier.height(8.dp))

            val updateTag = when {
                updateChecking -> "检查中"
                updateNewer && updateLatest != null -> "有新版本"
                updateCheckFailed -> "检查失败"
                !updateChecking && updateLatest != null && !updateNewer -> "已是最新"
                else -> null
            }
            val updateTagTint = when {
                updateChecking -> c.accentSolid
                updateNewer && updateLatest != null -> c.warn
                updateCheckFailed -> c.danger
                !updateChecking && updateLatest != null && !updateNewer -> c.online
                else -> c.accentSolid
            }
            val updateSubtitle = when {
                updateChecking -> "正在检查新版本…"
                updateCheckFailed -> "检查失败，请检查网络 · 当前 $currentVersion"
                else -> "当前 $currentVersion"
            }

            SettingsCard(padding = PaddingValues(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsBadge(FnhIcons.Download)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "版本",
                                fontSize = 14.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.text,
                            )
                            if (updateTag != null) {
                                Spacer(Modifier.width(6.dp))
                                GlacierTag(text = updateTag, tint = updateTagTint, fontSize = 9.sp)
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            updateSubtitle,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = if (updateCheckFailed && !updateChecking) c.danger else c.textDim,
                        )
                        Spacer(Modifier.height(1.dp))
                        // 插件与 App 各自编号，这里直接把插件读到的那份写出来，
                        // 免得「到底装的是哪个插件版本」要靠猜。
                        Text(
                            "电脑端插件 ${pluginVersion?.ifBlank { null } ?: "未探到"}",
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                            color = c.textFaint,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    GlacierSecondaryButton(
                        text = if (updateChecking) "检查中" else "检查更新",
                        onClick = onCheckUpdate,
                        modifier = Modifier.width(92.dp),
                        height = 38.dp,
                        enabled = !updateChecking,
                    )
                }

                // 有新版本才占地方 —— 没查到（网络不通）时什么都不说，
                // 检查更新失败不该打扰用户。
                if (updateNewer && updateLatest != null) {
                    Spacer(Modifier.height(12.dp))
                    val insetShape = RoundedCornerShape(14.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(insetShape)
                            .background(c.fieldBg.copy(alpha = if (c.dark) 0.75f else 0.9f))
                            .border(1.dp, c.accentSolid.copy(alpha = 0.25f), insetShape)
                            .padding(12.dp),
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (updatePhase == "ready") "已下载，等待安装" else "发现新版本",
                                        fontSize = 12.5.sp,
                                        lineHeight = 17.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = c.text,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        "最新版本 $updateLatest",
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        color = c.textDim,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                GlacierSecondaryButton(
                                    text = when (updatePhase) {
                                        "downloading" -> "下载中"
                                        "ready" -> "去安装"
                                        "failed" -> "重试"
                                        else -> "下载并安装"
                                    },
                                    onClick = onInstall,
                                    enabled = updatePhase != "downloading",
                                    modifier = Modifier.width(108.dp),
                                    height = 36.dp,
                                    tint = if (updatePhase == "downloading") c.textDim else c.accentSolid,
                                )
                            }

                            // 进度条。总长未知时（服务端没给 Content-Length）用不确定态 ——
                            // 硬凑一个百分比反而是在骗人。
                            if (updatePhase == "downloading") {
                                Spacer(Modifier.height(10.dp))
                                val pct = if (updateTotal > 0) {
                                    ((updateBytes * 100) / updateTotal).toInt().coerceIn(0, 100)
                                } else {
                                    null
                                }
                                val barModifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                if (pct == null) {
                                    LinearProgressIndicator(
                                        modifier = barModifier,
                                        color = c.accentStart,
                                        trackColor = c.trackOff,
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        progress = { pct / 100f },
                                        modifier = barModifier,
                                        color = c.accentStart,
                                        trackColor = c.trackOff,
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        buildString {
                                            append(fmtSize(updateBytes))
                                            if (updateTotal > 0) append(" / ").append(fmtSize(updateTotal))
                                            if (pct != null) append("　").append(pct).append("%")
                                        },
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        color = c.textDim,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    GlacierSecondaryButton(
                                        text = "取消下载",
                                        onClick = onCancelUpdate,
                                        modifier = Modifier.width(92.dp),
                                        height = 34.dp,
                                        tint = c.danger,
                                    )
                                }
                            }

                            updateError?.let { err ->
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "下载失败：$err",
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = c.danger,
                                )
                            }

                            // 应用内下载只是方便，不是唯一的路 —— 装不上时还得能手工兜底
                            Spacer(Modifier.height(10.dp))
                            GlacierSecondaryButton(
                                text = "改用浏览器下载",
                                onClick = { onDownload(updateApkUrl) },
                                modifier = Modifier.fillMaxWidth(),
                                height = 36.dp,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (!updateChecking && updateLatest != null && !updateNewer) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(c.online),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            // 显示本机真实版本号。以前用 $updateLatest，而它是从宿主
                            // `/__dshgo__/info` 的 latestVersion 拿的 —— 宿主没重启就一直是
                            // 旧的 4.4.3，和 BuildConfig 对不上。
                            "已是最新版本（$currentVersion）",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = c.online,
                        )
                    }
                    // 查得到版本、但你知道有更新的情况确实会存在：镜像有索引延迟，
                    // GitHub 国内又可能不通。所以给一条永远可用的手工路，
                    // 而不是让用户对着"已是最新"干瞪眼。
                    Spacer(Modifier.height(8.dp))
                    GlacierSecondaryButton(
                        text = "手动下载最新版",
                        onClick = { onDownload(updateApkUrl) },
                        modifier = Modifier.fillMaxWidth(),
                        height = 38.dp,
                    )
                    Spacer(Modifier.height(8.dp))
                }

                if (updateChecking || updateLatest == null) {
                    // 一路都没查到 —— 那就别装"已是最新"，直接给手工入口
                    GlacierSecondaryButton(
                        text = "直接打开下载页",
                        onClick = { onDownload(updateApkUrl) },
                        modifier = Modifier.fillMaxWidth(),
                        height = 38.dp,
                    )
                    Spacer(Modifier.height(8.dp))
                }

                GlacierSecondaryButton(
                    text = "把小组件放到桌面",
                    onClick = onPinWidget,
                    modifier = Modifier.fillMaxWidth(),
                    height = 38.dp,
                )
                Spacer(Modifier.height(8.dp))
                // 兜底：查不到版本（GitHub API 在国内经常连不上）或下载装不上时，
                // 至少还有一条「拿浏览器去 GitHub 自己看」的路。
                GlacierSecondaryButton(
                    text = "在浏览器打开 GitHub 更新页",
                    onClick = { onDownload(UpdateCheck.RELEASES_PAGE) },
                    modifier = Modifier.fillMaxWidth(),
                    height = 38.dp,
                    tint = c.accentSolid,
                )
            }

            Spacer(Modifier.height(24.dp))

            // 破坏性操作放最后：以前它夹在「通知」和「小组件」中间，
            // 手滑点到的代价太高，也说不清属于哪一类。
            ResetSection(onClearSession = onClearSession)

            Spacer(Modifier.height(12.dp))
            Text(
                "Fnh Go · 直连你自己的电脑 · 界面为 DSH 原生",
                style = MaterialTheme.typography.labelSmall,
                color = c.textFaint,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SegmentedControl(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val c = GlacierTheme.colors
    val groupShape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(groupShape)
            .background(c.fieldBg)
            .border(1.dp, c.fieldBorder.copy(alpha = 0.55f), groupShape)
            .padding(4.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.chunked(2).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    row.forEach { (value, label) ->
                        val active = value == selected
                        val shape = RoundedCornerShape(10.dp)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .then(if (active) Modifier.shadow(4.dp, shape, clip = false) else Modifier)
                                .clip(shape)
                                .then(
                                    if (active) {
                                        Modifier.background(Brush.horizontalGradient(listOf(c.accentStart, c.accentEnd)))
                                    } else {
                                        Modifier
                                    },
                                )
                                .clickable { onSelect(value) }
                                .padding(vertical = 9.dp, horizontal = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (active) {
                                    Icon(
                                        painter = painterResource(FnhIcons.Check),
                                        contentDescription = null,
                                        tint = c.onAccent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text(
                                    label,
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (active) c.onAccent else c.textDim,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (row.size < 2) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}


// ---------------------------------------------------------------------------
// 平板右栏：尚未选择会话时的占位
// ---------------------------------------------------------------------------


// ---------------------------------------------------------------------------
// 崩溃报告
// ---------------------------------------------------------------------------

/**
 * 上次运行的崩溃栈。
 *
 * 不做自动上报（没有服务器），就地把栈显示出来、一键复制——手机端崩溃往往
 * 只在特定 ROM/系统版本上出现，能把现场带出来就省掉一整轮来回。
 */
@Composable
fun CrashDialog(report: String, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "上次运行崩溃了",
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column {
                Text(
                    "把下面的内容发给我就能定位。也可以直接复制。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = if (GlacierTheme.colors.dark) Color(0xFF16304F) else Color(0xFFFFFFFF),
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp),
                    ) {
                        SelectionContainer {
                            Text(
                                report,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(report))
                onDismiss()
            }) { Text("复制并关闭") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

// ---------------------------------------------------------------------------
// 连接中
// ---------------------------------------------------------------------------

@Composable
fun ConnectingScreen(host: String, modifier: Modifier = Modifier) {
    GlacierBackground(modifier.fillMaxSize()) {
    Box(
        modifier = modifier
            .fillMaxSize()
            ,
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            BrandMark(size = 72)
            Spacer(Modifier.height(18.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                strokeWidth = 2.5.dp,
                color = GlacierTheme.colors.accentSolid,
            )
            Spacer(Modifier.height(18.dp))
            Text(
                "正在连接",
                style = MaterialTheme.typography.titleMedium,
                color = GlacierTheme.colors.text,
            )
            if (host.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    host,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = GlacierTheme.colors.textDim,
                )
            }
        }
    }
    }
}

// ---------------------------------------------------------------------------
// DSH 界面加载中 / 出错
// ---------------------------------------------------------------------------

@Composable
fun DshLoadingOverlay(
    host: String,
    error: String?,
    onReload: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlacierBackground(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (error == null) {
                CircularProgressIndicator(
                    modifier = Modifier.size(34.dp),
                    strokeWidth = 3.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(18.dp))
                Text(
                    "正在载入 DSH 界面…",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                if (host.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        host,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Icon(
                    painterResource(FnhIcons.Warning),
                    contentDescription = null,
                    tint = DshColor.Danger,
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    "打不开 DSH 界面",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = GlacierTheme.colors.textDim,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onReload, shape = RoundedCornerShape(14.dp)) {
                        Text("重新加载")
                    }
                    TextButton(onClick = onSettings) { Text("设置") }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 顶部状态条
// ---------------------------------------------------------------------------

/**
 * DSH 界面顶部的原生状态条（44dp）。
 *
 * 这个 app 没有首页 —— 会话列表在 DSH 自己的侧栏里。所以这条是**唯一**的原生入口，
 * 必须常驻：左边显示连的是哪台机器，右边是「重新加载」和「设置」。
 *
 * 只占 44dp，且和 DSH 自己的顶栏同色，视觉上是一条连续的顶栏而不是两层。
 */
@Composable
fun DshStatusStrip(
    host: String,
    /** 当前这条链路的性质：「局域网」/「Tailscale」——换网时一眼能看出换过去没有。 */
    channel: String = "",
    live: Boolean,
    unseen: Int,
    onNotice: () -> Unit,
    onReload: () -> Unit,
    onSettings: () -> Unit,
    /** 回首页（连接列表）。 */
    onHome: () -> Unit,
    /** 语音输入：说话 → 写进 DSH 的输入框。 */
    onVoice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlacierStatusStrip(
        host = host,
        channel = channel,
        live = live,
        unseen = unseen,
        onNotice = onNotice,
        onReload = onReload,
        onSettings = onSettings,
        onHome = onHome,
        onVoice = onVoice,
        modifier = modifier,
    )
}
/**
 * 主文档加载失败时的界面。
 *
 * 为什么自己做而不用 WebView 的原生错误页：那一页只有一句
 * `net::ERR_CONNECTION_REFUSED`，对用户毫无指导意义 —— 他不知道该去开 dsh web、
 * 还是该改地址、还是该检查是不是同一个网络。
 *
 * 这里做两件事：**把错误翻成人话**，以及**给出下一步动作**。
 */
@Composable
fun PageErrorOverlay(
    host: String,
    url: String,
    detail: String,
    onRetry: () -> Unit,
    onEditUrl: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 26.dp, vertical = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(24.dp))

            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(DshColor.DangerSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(FnhIcons.Warning),
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = DshColor.Danger,
                )
            }

            Spacer(Modifier.height(18.dp))

            Text(
                "连不上 $host",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Spacer(Modifier.height(10.dp))

            Text(
                explainLoadFailure(detail),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(24.dp))

            // 逐条排查。顺序按「最常见的先查」排 —— 电脑上 dsh web 停了是最常见的原因。
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = if (GlacierTheme.colors.dark) Color(0xFF16304F) else Color(0xFFFFFFFF),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "按顺序查一遍",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(10.dp))
                    listOf(
                        "电脑上的 dsh web 还在运行吗？关掉那个终端窗口它就停了。",
                        "dshgo 插件装了吗、装完重启过 dsh web 吗？",
                        "手机和电脑在同一个 WiFi（或同一个 Tailscale 网络）吗？",
                        "地址对吗？电脑上「设置 → 局域网访问」里能一键复制。",
                    ).forEachIndexed { i, line ->
                        Row(Modifier.padding(vertical = 4.dp)) {
                            Text(
                                "${i + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(18.dp),
                            )
                            Text(
                                line,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            Button(
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("重试", style = MaterialTheme.typography.labelLarge)
            }

            Spacer(Modifier.height(10.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onEditUrl,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("改地址", style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = onSettings,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("设置", style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(Modifier.height(18.dp))

            // 原始错误留在最后：普通用户用不上，但排查时是唯一线索
            Text(
                "$url\n$detail",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 把 WebView 的错误码翻成人话。 */
/** 字节数写成人看的量级。 */
private fun fmtSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

private fun explainLoadFailure(detail: String): String = when {
    detail.contains("CONNECTION_REFUSED", ignoreCase = true) ->
        "电脑拒绝了这个连接 —— 最常见的原因是 dsh web 没在运行，或者 dshgo 插件没装上（装完要重启 dsh web）。"
    detail.contains("TIMED_OUT", ignoreCase = true) ||
        detail.contains("ADDRESS_UNREACHABLE", ignoreCase = true) ||
        detail.contains("HOST_LOOKUP", ignoreCase = true) ->
        "连不上这台电脑 —— 手机和它不在同一个网络，或者地址填错了。"
    detail.contains("NAME_NOT_RESOLVED", ignoreCase = true) ->
        "这个地址解析不了 —— 地址可能写错了，请对照电脑上显示的那一串。"
    detail.contains("CLEARTEXT", ignoreCase = true) ->
        "系统拦截了明文 HTTP 请求。这不该发生，麻烦反馈一下。"
    detail.startsWith("HTTP 4") ->
        "服务器返回了 $detail —— 多半是登录凭据失效了，点「重试」会重新握手。"
    detail.startsWith("HTTP 5") ->
        "服务器返回了 $detail —— 转发层或 dsh web 那边出了状况。"
    else -> "页面没能加载。"
}

/**
 * 访问闸门界面。
 *
 * 宿主（插件）在转发端口上加了一道密码闸门：浏览器看到密码页，App 看到 401。
 * 这是 App 那一侧的界面 —— 先过生物识别（或设备密码），再去宿主那边换解锁凭据。
 *
 * 设计上刻意**不做成"App 自己的锁"**：真正的安全边界在宿主那边，
 * 这一屏只是把"交密码"这一步做得舒服一点。所以即使有人绕过这一屏，
 * 他面对的仍然是宿主的闸门 —— 这也正是为什么两类客户端要的是同一个密码。
 */
@Composable
fun LockScreen(
    host: String,
    stage: String,
    error: String?,
    /** 这台设备支持什么（AppLock.describe）；没有生物识别时为空。 */
    deviceMethod: String,
    /** 是否已经存过密码 —— 决定了"下次能不能直接用人脸/指纹"。 */
    hasStoredPassword: Boolean,
    onUnlock: (String) -> Unit,
    onRetryBiometric: () -> Unit,
    onUsePassword: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var input by remember { mutableStateOf("") }

    val gc = GlacierTheme.colors
    GlacierBackground(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .systemBarsPadding()
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // 珠母光环 + 渐变锁徽章
            Box(
                modifier = Modifier
                    .size(118.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (gc.dark) 0.06f else 0.38f)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(104.dp)
                        .clip(CircleShape)
                        .border(1.dp, gc.glassBorderHi.copy(alpha = 0.8f), CircleShape),
                )
                Box(
                    modifier = Modifier
                        .size(82.dp)
                        .shadow(12.dp, CircleShape, ambientColor = gc.accentStart, spotColor = gc.accentEnd)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(gc.accentStart, gc.accentEnd))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(FnhIcons.Lock),
                        contentDescription = null,
                        modifier = Modifier.size(38.dp),
                        tint = gc.onAccent,
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            Text(
                "需要解锁",
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold),
                color = gc.text,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                host,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = gc.textDim,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "$host 暴露在网络上，已开启访问验证。\n验证身份后，继续上次的会话。",
                style = MaterialTheme.typography.bodySmall,
                color = gc.textDim,
                textAlign = TextAlign.Center,
                lineHeight = 19.sp,
            )

            Spacer(Modifier.height(26.dp))

            if (stage == "busy") {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    "正在验证…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (stage == "prompt") {
                // 生物识别由系统弹窗承载，这里只放一个重新拉起的入口
                GlacierPrimaryButton(
                    text = "用指纹或面部解锁",
                    onClick = onRetryBiometric,
                    modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp),
                    icon = painterResource(FnhIcons.Lock),
                )
                Spacer(Modifier.height(10.dp))
                GlacierSecondaryButton(
                    text = "改用访问密码",
                    onClick = onUsePassword,
                    modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp),
                    icon = painterResource(FnhIcons.Key),
                    height = 46.dp,
                )
            } else {
                // ★ 把「为什么这次要输密码」说清楚。
                //
                // 密码是根凭据，生物识别只是本地的一道门 —— 所以第一次必须先输一次，
                // 之后才能用人脸/指纹。不解释的话，用户配好了人脸解锁却发现还是密码框，
                // 会直接认为"生物识别没生效"。
                if (deviceMethod != "无" && !hasStoredPassword) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = softAccent(0.14f),
                    ) {
                        Text(
                            "这台设备支持$deviceMethod。先输一次密码，之后就能直接用$deviceMethod 解锁，不用再输。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }

                GlacierTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp),
                    label = "访问密码",
                    leadingIcon = {
                        Icon(
                            painterResource(FnhIcons.Key),
                            contentDescription = null,
                            tint = gc.textFaint,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = {
                        if (input.isNotBlank()) onUnlock(input)
                    }),
                )
                Spacer(Modifier.height(14.dp))
                GlacierPrimaryButton(
                    text = "解锁",
                    onClick = { if (input.isNotBlank()) onUnlock(input) },
                    modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp),
                    enabled = input.isNotBlank(),
                    icon = painterResource(FnhIcons.Lock),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "访问密码始终是根凭据，生物识别只是本机的一道门。\n这个密码是在电脑上的 DSH「设置 → 局域网访问」里设的。",
                    style = MaterialTheme.typography.labelSmall,
                    color = gc.textDim,
                    textAlign = TextAlign.Center,
                    lineHeight = 17.sp,
                )
            }

            error?.let {
                Spacer(Modifier.height(12.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = DshColor.Danger,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(Modifier.height(20.dp))
            TextButton(onClick = onOpenSettings) {
                Text("设置", style = MaterialTheme.typography.labelMedium, color = gc.accentSolid)
            }
        }
    }
}

/**
 * 顶部的系统 inset —— **只在窗口真的贴着屏幕顶时才留**。
 *
 * ## 为什么不能直接用 statusBarsPadding()
 *
 * 分屏（以及部分自由窗口场景）时，系统已经把窗口放在状态栏下面了，
 * 但 Compose 仍然报一个非零的状态栏 inset —— 照补就是白留一条。
 * 实测：分屏下面板上方多出约 29dp 的空白，正好是状态栏的高度。
 *
 * ## 判据是窗口在屏幕上的位置
 *
 * 补 inset 的目的是「别让内容钻到状态栏图标底下」。窗口顶端已经在状态栏
 * 下沿之下时，这个目的已经由系统达成了，再补一次纯属浪费。
 * 全屏 edge-to-edge 时窗口从 y=0 开始，这个条件不成立，照常补。
 */
@Composable
private fun rememberTopInset(): androidx.compose.ui.unit.Dp {
    val view = androidx.compose.ui.platform.LocalView.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    // getTop 是 @Composable 的，只能在合成函数体里读 —— 不能塞进 DisposableEffect
    val rawTop = WindowInsets.statusBars.getTop(density)
    var pad by remember { mutableStateOf(0.dp) }

    DisposableEffect(view, rawTop) {
        val loc = IntArray(2)
        fun apply() {
            view.getLocationOnScreen(loc)
            // 窗口顶端已经在状态栏下沿之下 → 系统已经躲开了，不用再补
            pad = if (loc[1] >= rawTop) 0.dp else with(density) { rawTop.toDp() }
        }
        apply()
        val listener = android.view.View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> apply() }
        view.addOnLayoutChangeListener(listener)
        onDispose { view.removeOnLayoutChangeListener(listener) }
    }
    return pad
}

/**
 * 首页：选择要连接的电脑。
 *
 * ## 为什么连接列表是首页，而不是藏在设置里
 *
 * 一个人可能有好几台跑 DSH 的机器，也可能同一个 DSH 在不同网络下地址不同
 * （家里局域网、出门 Tailscale）。藏在设置里意味着每次换机器都要翻三层菜单。
 * 摆在首页就是一屏之遥，而且每个状态一眼可见。
 *
 * ## 状态能给什么、不能给什么
 *
 * 探针打插件自己的两个端点（`/info` 和 `/auth/status`），**都不需要先解锁** ——
 * 所以从没登录过的 DSH 也能显示在线、延迟、版本、要不要密码。
 *
 * **「这台机器里有几个会话在跑」拿不到** —— 那要先登录它，而列表里的连接你
 * 未必都存过密码。所以不显示，而不是放一个永远空着的「0 个会话」。
 */
@Composable
private fun ConnectionsScreenLegacy(
    connections: List<Connection>,
    statuses: Map<String, ConnectionProbe.Status>,
    activeId: String?,
    probing: Boolean,
    probingUrls: Set<String>,
    onSwitch: (Connection) -> Unit,
    onProbeAll: () -> Unit,
    onProbeDevice: (List<Connection>) -> Unit,
    onEdit: (Connection) -> Unit,
    onDelete: (Connection) -> Unit,
    onAdd: () -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 点齿轮管理的是**整台设备**（它可能有两三条地址），不是单条连接
    var editingRows by remember { mutableStateOf<List<Connection>?>(null) }
    val topPad = rememberTopInset()

    // ★ 背景铺满整屏、内边距只作用于内容。
    //
    // 以前把 inset 写在 Surface 的 modifier 上，等于把自己整体往下挪 ——
    // 状态栏那一条露出来的是**后面**的东西（黑底或上一屏），
    // 于是「通知栏透明、和内容重合」。
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = topPad)
                .navigationBarsPadding(),
        ) {

            // ── 品牌头 ────────────────────────────────────────────────
            Row(
                Modifier
                    .fillMaxWidth()
                    // top 只留 4dp：上面已经有 statusBarsPadding() 给的系统 inset，
                    // 再叠一层自己的内边距就是白留一条。
                    .padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_brand_glacier),
                    contentDescription = null,
                    // 品牌标记自带新图标的渐变蓝底与银白/青蓝 F，交给主题着色会变成单色块
                    tint = androidx.compose.ui.graphics.Color.Unspecified,
                    modifier = Modifier.size(26.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Fnh Go",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        if (probing) "正在检查各台电脑…" else "选择要连接的电脑",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // 设备页也给设置入口：以前要先随便进一台设备才能改设置，
                // 换机器/换密码的时候就得多点好几层。
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(36.dp)) {
                    Icon(
                        painterResource(FnhIcons.Settings),
                        contentDescription = "设置",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Spacer(Modifier.width(2.dp))
                Surface(
                    onClick = onAdd,
                    shape = CircleShape,
                    color = softAccent(0.16f),
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(FnhIcons.Add),
                            contentDescription = "添加设备",
                            tint = DshColor.Accent,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(Modifier.height(8.dp))

                if (connections.isEmpty()) {
                    EmptyConnections()
                } else {
                    // ★ 一台电脑一张卡。
                    //
                    // 同一个 DSH 常常有两条地址（家里局域网、出门 Tailscale）。
                    // 以前它们就是两张卡，看起来像两台机器，还各探各的。
                    // 插件现在报 deviceId，这里按它归并；探不到 id 的老插件退回按地址各算一张。
                    groupDevices(connections, statuses).forEach { group ->
                        DeviceCard(
                            group = group,
                            statuses = statuses,
                            activeId = activeId,
                            probing = probing,
                            onEnter = { onSwitch(it) },
                            onEdit = { editingRows = it },
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }

                Spacer(Modifier.height(4.dp))

                // 刷新做成一整条，比右上角一个小图标好按得多
                TextButton(
                    onClick = onProbeAll,
                    enabled = !probing,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (probing) "检查中…" else "刷新状态",
                        style = MaterialTheme.typography.labelMedium,
                        color = DshColor.Accent,
                    )
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "状态是探测出来的：插件在不在监听、版本多少、要不要密码。" +
                        "「几个会话在跑」只对当前连着的那条有效 —— 其他连接没登录过，探不到。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    editingRows?.let { rows ->
        val context = LocalContext.current
        DeviceDialog(
            rows = rows,
            statuses = statuses,
            activeId = activeId,
            onDismiss = { editingRows = null },
            onSave = { updated ->
                val stale = rows.map { it.url }.toSet() - updated.map { it.url }.toSet()
                updated.forEach { onEdit(it) }
                if (stale.isNotEmpty()) {
                    ConnectionStore.forgetUrls(
                        context,
                        stale,
                        updated.map { it.id }.toSet(),
                    )
                }
                // 改过地址就地重探：否则列表还挂着旧地址那次探测的文案
                // （「可以连接 · 需要密码登录」写在刚改成 192.168.x 的条目上）。
                onProbeAll()
                editingRows = null
            },
            onUseLan = { conn ->
                onEdit(conn)
                onSwitch(conn)
                editingRows = null
            },
            onDeleteAll = {
                rows.forEach { onDelete(it) }
                editingRows = null
            },
        )
    }
}

/** 一条连接都没存过时的引导。 */
@Composable
private fun EmptyConnections() {
    Surface(
        Modifier.fillMaxWidth().padding(top = 40.dp),
        shape = RoundedCornerShape(18.dp),
        color = if (GlacierTheme.colors.dark) Color(0xFF16304F) else Color(0xFFFFFFFF),
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(
                "还没有连接",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "地址在电脑上的 DSH「设置 → 局域网访问」里 —— 也可以扫那一页的二维码，" +
                    "不用手敲 IP。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 20.sp,
            )
        }
    }
}

/** 一台电脑：可能有多条通道（家里局域网 / 出门 Tailscale）。 */
private data class DeviceGroup(
    val key: String,
    val name: String,
    /** 该设备的各条地址，局域网排前面。 */
    val rows: List<Connection>,
)

/**
 * 把「地址」归并成「设备」。
 *
 * 判据是插件自报的 `deviceId`（主机名+用户名+平台派生，稳定）。探不到就退回一条地址一张卡 ——
 * 老版本插件没有这个字段，不能因为升级 App 就把人家的连接拆没了。
 */
private fun groupDevices(
    connections: List<Connection>,
    statuses: Map<String, ConnectionProbe.Status>,
): List<DeviceGroup> {
    val buckets = LinkedHashMap<String, MutableList<Connection>>()
    for (c in connections) {
        // ★ 先看这次探测，再退回存储里的 deviceId。
        //   出门在外时局域网那条探不到，靠存下来的 id 才能和 Tailscale 那条并成一台。
        val byId = statuses[c.url]?.deviceId?.takeIf { it.isNotBlank() }
            ?: c.deviceId.takeIf { it.isNotBlank() }
        val key = if (byId != null) "d:$byId" else "u:${c.url}"
        buckets.getOrPut(key) { mutableListOf() }.add(c)
    }
    return buckets.map { (key, rows) ->
        val name = rows.firstNotNullOfOrNull { statuses[it.url]?.deviceName?.takeIf(String::isNotBlank) }
            ?: rows.first().displayName().substringBefore(" ·")
        DeviceGroup(key, name, rows.sortedBy { channelRank(it) })
    }
}

/** 局域网先、Tailscale 后：同 Wi-Fi 下先看到的应该是能直连的那条。 */
private fun channelRank(conn: Connection): Int = if (conn.channelRole() == KIND_TUNNEL) 1 else 0

/** 通道名称：优先用户保存的角色；老数据/未知地址再按地址推断。 */
private fun Connection.roleLabel(): String = when (channelRole()) {
    KIND_TUNNEL -> "Tailscale"
    KIND_LAN -> "局域网"
    else -> channelLabel(url)
}

private fun channelLabel(url: String): String {
    val host = runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("")
    return when {
        host.startsWith("100.") -> "Tailscale"
        host.startsWith("192.168.") || host.startsWith("10.") -> "局域网"
        host.matches(Regex("172\\.(1[6-9]|2\\d|3[01])\\..*")) -> "局域网"
        else -> "其它"
    }
}

/**
 * 设备卡上到底显示哪条通道。
 *
 * 判断顺序：当前网络下能用的那条 → 上次用的那条 → 顺序第一条。
 * 「能用」= 探测没过 Offline（能连、要密码、转发层没就绪都算能用，
 * 因为这些都能靠重连/输密码解决，只有 TCP 不通才是真的没网）。
 */
/** 列表里该显示的那条通道，以及它现在是不是「断联」。 */
private data class RowPick(val conn: Connection, val dead: Boolean)

private fun visibleRow(
    rows: List<Connection>,
    statuses: Map<String, ConnectionProbe.Status>,
    activeId: String?,
    onWifi: Boolean,
): RowPick {
    fun usable(c: Connection) = statuses[c.url]?.let { it.level != ConnectionProbe.Level.Offline } ?: false
    val lan = rows.firstOrNull { it.channelRole() == KIND_LAN }
    val tail = rows.firstOrNull { it.channelRole() == KIND_TUNNEL }
    val usableRows = listOfNotNull(lan, tail).filter(::usable)
    // 规则（用户定的）：两条都不可用 → 不露地址，只写「断联」；
    // 一条可用 → 只显示它；两条都可用 → 优先局域网（同一个 Wi-Fi 下最快）。
    val pick = when {
        usableRows.size == 1 -> usableRows.first()
        usableRows.size > 1 -> if (onWifi) (lan ?: tail ?: usableRows.first())
        else (tail ?: lan ?: usableRows.first())
        else -> rows.firstOrNull { it.id == activeId } ?: lan ?: tail ?: rows.first()
    }
    return RowPick(pick, dead = !usable(pick))
}

/** 状态一句话 —— 列表里的每条通道共用这一份，不再各写一遍。 */private fun statusLine(status: ConnectionProbe.Status?, probing: Boolean): String = when {
    probing -> "检查中…"
    status == null -> "未检查"
    else -> when (status.level) {
        // TCP 都没通
        ConnectionProbe.Level.Offline -> status.error.ifEmpty { "无法连接" }
        // 通了但被闸门挡住：可以连，只是要输访问密码
        ConnectionProbe.Level.Locked -> "可以连接 · 需要密码登录"
        // 插件在应答，但它背后的 dsh web 没起来：该去电脑上开 DSH，不是重装 dshgo
        ConnectionProbe.Level.NoUpstream -> "电脑上的 dsh web 没在运行"
        // 应答来自 DSH 本体，转发层没就绪（插件刚重启时会短暂出现）
        ConnectionProbe.Level.NoProxy -> "转发层还没就绪 —— 电脑上的 dshgo 没在监听"
        ConnectionProbe.Level.Online -> buildString {
            append(status.ms).append(" ms")
            if (status.version.isNotEmpty()) append(" · v").append(status.version)
            if (status.needsPassword) append(" · 需要解锁")
            if (status.updateAvailable) append(" · 插件有新版")
        }
    }
}

private fun statusColor(status: ConnectionProbe.Status?): androidx.compose.ui.graphics.Color =
    when (status?.level) {
        ConnectionProbe.Level.Offline -> DshColor.Danger
        ConnectionProbe.Level.Locked,
        ConnectionProbe.Level.NoUpstream,
        ConnectionProbe.Level.NoProxy,
        -> DshColor.Warning
        ConnectionProbe.Level.Online -> DshColor.Running
        null -> DshColor.TextFaintLight
    }

@Composable
private fun DeviceCard(
    group: DeviceGroup,
    statuses: Map<String, ConnectionProbe.Status>,
    activeId: String?,
    probing: Boolean,
    onEnter: (Connection) -> Unit,
    onEdit: (List<Connection>) -> Unit,
) {
    val anyActive = group.rows.any { it.id == activeId }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = if (anyActive) softAccent(0.10f) else MaterialTheme.colorScheme.surfaceVariant,
        border = androidx.compose.foundation.BorderStroke(
            width = if (anyActive) 1.5.dp else 1.dp,
            color = if (anyActive) DshColor.Accent.copy(alpha = 0.55f)
            else DshColor.OutlineDark.copy(alpha = 0.35f),
        ),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 6.dp, top = 13.dp, bottom = 6.dp)) {

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(FnhIcons.Device),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    group.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (group.rows.size > 1) {
                    Text(
                        "${group.rows.size} 条通道",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(onClick = { onEdit(group.rows) }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        painterResource(FnhIcons.Settings),
                        contentDescription = "编辑",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // ★ 只显示「现在这个网络下该走的那条」：两条都列出来用户没法判断点哪个。
            //   都不可用时显示一行「断联」，点它仍然按上次成功的那条重试。
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val onWifi = androidx.compose.runtime.remember(ctx) { com.dshgo.app.data.AutoRoute.onWifi(ctx) }
            val pick = visibleRow(group.rows, statuses, activeId, onWifi)
            val visible = pick.conn
            ChannelRow(
                conn = visible,
                status = statuses[visible.url],
                active = visible.id == activeId,
                probing = probing && statuses[visible.url] == null,
                dead = pick.dead,
                onClick = { onEnter(visible) },
            )
            Spacer(Modifier.height(6.dp))
        }
    }
}

/** 一条通道：标签 + 地址 + 状态；点一下就走这条。 */
@Composable
private fun ChannelRow(
    conn: Connection,
    status: ConnectionProbe.Status?,
    active: Boolean,
    probing: Boolean,
    dead: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(start = 2.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor(status)),
            )
            Spacer(Modifier.width(9.dp))
            // 通道标签：一眼分清走的是哪条网
            Surface(
                shape = RoundedCornerShape(5.dp),
                color = if (channelLabel(conn.url) == "Tailscale") softAccent(0.18f)
                else MaterialTheme.colorScheme.surface,
            ) {
                Text(
                    channelLabel(conn.url),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                    color = if (channelLabel(conn.url) == "Tailscale") DshColor.Accent
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                // 断联时连地址都不摆出来：摆出来只会让人以为「点这个能通」。
                if (!dead) Text(
                    conn.url.removePrefix("http://"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (dead) "无法连接" else statusLine(status, probing),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    color = if (dead) DshColor.Danger else statusColor(status),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (active) {
                Spacer(Modifier.width(6.dp))
                Surface(shape = RoundedCornerShape(6.dp), color = DshColor.Accent) {
                    Text(
                        "当前",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

/** 改名 / 改地址 / 删除。 */
@Composable
private fun DeviceDialog(
    rows: List<Connection>,
    statuses: Map<String, ConnectionProbe.Status>,
    activeId: String?,
    onDismiss: () -> Unit,
    onSave: (List<Connection>) -> Unit,
    onDeleteAll: () -> Unit,
    /** 探测确认能连后的「立刻用这条地址」：保存 + 切换，不必再点保存。 */
    onUseLan: (Connection) -> Unit,
) {
    val first = rows.firstOrNull() ?: return
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(first.name) }
    // 「获取电脑端局域网地址」：用户要能确认「我们到底有没有去问过电脑」。
    // 以前地址只在后台 reconcile 时静默更新，出问题时完全看不出是没问、还是问到了没用上。
    val scope = rememberCoroutineScope()
    var lanBusy by remember { mutableStateOf(false) }
    var lanFetched by remember { mutableStateOf<String?>(null) }
    var lanOk by remember { mutableStateOf(false) }
    var lanNote by remember { mutableStateOf("") }
    // 每条通道的地址都可改：换路由器、换端口不用删了重加。
    val urls = remember(rows) {
        mutableStateMapOf<String, String>().apply { rows.forEach { put(it.id, it.url) } }
    }
    // 「再加一条地址」：在本地先把空行加上（id 用 new- 占位，保存时才真正落库）。
    // 以前这个对话框只能改现有行，于是「一台电脑只有一条通道」时用户无路可走。
    var extras by remember { mutableStateOf(emptyList<Connection>()) }
    val allRows = rows + extras
    val roles = allRows.map { it.channelRole() }
    val hasLan = KIND_LAN in roles
    val hasTunnel = KIND_TUNNEL in roles
    val slotsFull = allRows.size >= 2
    var confirmDelete by remember { mutableStateOf(false) }

    val c = GlacierTheme.colors
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.9f)
                .glacierGlass(shape = RoundedCornerShape(28.dp), strong = true),
        ) {
            Column(Modifier.fillMaxSize()) {
                // 固定头部：设备标识与关闭按钮不随表单滚动
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 12.dp, top = 18.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Brush.linearGradient(listOf(c.accentStart, c.accentEnd))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(FnhIcons.Edit),
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "编辑设备",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.4.sp,
                            color = c.accentSolid,
                        )
                        Spacer(Modifier.size(2.dp))
                        Text(
                            first.displayName(),
                            style = MaterialTheme.typography.titleLarge,
                            color = c.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.size(2.dp))
                        Text(
                            "${allRows.size} 条通道 · 最多 2 个地址",
                            fontSize = 11.5.sp,
                            color = c.textDim,
                        )
                    }
                    GlacierIconButton(
                        painter = painterResource(FnhIcons.Close),
                        contentDescription = "关闭",
                        onClick = onDismiss,
                        size = 38.dp,
                        iconSize = 18.dp,
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp),
                ) {
                    allRows.forEach { row ->
                        val st = statuses[row.url]
                        val current = row.id == activeId
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .glacierGlass(
                                    shape = RoundedCornerShape(20.dp),
                                    active = current,
                                    strong = current,
                                )
                                .padding(14.dp),
                        ) {
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    val roleLabel = row.roleLabel()
                                    Text(
                                        roleLabel,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (row.channelRole() == KIND_TUNNEL) c.accentSolid else c.text,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    if (current) {
                                        GlacierTag("当前使用", tint = c.accentSolid, fontSize = 9.sp)
                                    }
                                    Spacer(Modifier.weight(1f))
                                    if (st != null && !row.id.startsWith("new-")) {
                                        Text(
                                            "${st.ms} ms",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = c.textDim,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                GlacierTextField(
                                    value = urls[row.id] ?: row.url,
                                    onValueChange = { urls[row.id] = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = when (row.channelRole()) {
                                        KIND_LAN -> "局域网地址"
                                        KIND_TUNNEL -> "隧道地址（Tailscale）"
                                        else -> "地址"
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                    monospace = true,
                                )
                                Spacer(Modifier.height(9.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(statusColor(st)),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        statusLine(st, false),
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = statusColor(st),
                                    )
                                }
                                val extra = buildString {
                                    if (!st?.version.isNullOrBlank()) append("插件 ${st?.version}")
                                    if (st?.needsPassword == true) {
                                        if (isNotEmpty()) append(" · ")
                                        append("需要密码")
                                    }
                                    if (st?.upstreamReachable == false) {
                                        if (isNotEmpty()) append(" · ")
                                        append("dsh web 没起来")
                                    }
                                }
                                if (extra.isNotEmpty()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        extra,
                                        fontSize = 10.5.sp,
                                        color = c.textDim,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }

                    // 每台设备最多两个槽位：一个局域网地址、一个隧道地址。
                    // 缺哪个就只提供哪个入口；两个都配好后不再显示添加入口。
                    if (slotsFull) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = painterResource(FnhIcons.Info),
                                contentDescription = null,
                                tint = c.textDim,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "已达到 2 个地址上限（局域网 + 隧道）",
                                fontSize = 11.5.sp,
                                color = c.textDim,
                            )
                        }
                    } else {
                        if (!hasLan) {
                            DeviceAddAddressButton(
                                text = "添加局域网地址",
                                onClick = {
                                    val fresh = Connection(
                                        id = "new-" + System.nanoTime(),
                                        name = "",
                                        url = "",
                                        deviceId = first.deviceId,
                                        kind = KIND_LAN,
                                    )
                                    extras = extras + fresh
                                    urls[fresh.id] = ""
                                },
                            )
                        }
                        if (!hasTunnel) {
                            if (!hasLan) Spacer(Modifier.height(8.dp))
                            DeviceAddAddressButton(
                                text = "添加隧道地址",
                                onClick = {
                                    val fresh = Connection(
                                        id = "new-" + System.nanoTime(),
                                        name = "",
                                        url = "",
                                        deviceId = first.deviceId,
                                        kind = KIND_TUNNEL,
                                    )
                                    extras = extras + fresh
                                    urls[fresh.id] = ""
                                },
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    GlacierSecondaryButton(
                        text = if (lanBusy) "正在获取…" else "获取电脑端局域网地址",
                        icon = painterResource(FnhIcons.Wifi),
                        onClick = {
                            val app = ctx.applicationContext
                            lanBusy = true
                            lanOk = false
                            lanFetched = null
                            lanNote = "正在询问电脑端地址…"
                            scope.launch {
                                try {
                                    val cm = android.webkit.CookieManager.getInstance()
                                    val cookieOf: (String) -> String? = { u ->
                                        runCatching { cm.getCookie(u) }.getOrNull()
                                    }
                                    val lanNet = PhysicalNet.lanNetwork(app)
                                    var knownSt: ConnectionProbe.Status? = null
                                    var lan: String? = null
                                    var source = ""
                                    // ① 有已知通道通着：先直接问它（最快，也支持跨网段/外网）。
                                    val probeUrl = rows.firstOrNull {
                                        statuses[it.url]?.level != ConnectionProbe.Level.Offline
                                    }?.url
                                    if (probeUrl != null) {
                                        val st0 = runCatching {
                                            ConnectionProbe.probe(probeUrl, cookieOf(probeUrl), lanNet)
                                        }.getOrNull()
                                        knownSt = st0
                                        if (st0 != null && st0.lanUrls.isNotEmpty()) {
                                            lan = st0.lanUrls.firstOrNull()
                                            source = "已知通道"
                                        }
                                    }
                                    // ② 已知通道问不到 / 没上报 / 旧地址全失效：在同一局域网里主动要地址
                                    //    —— UDP 广播 + 同网段 TCP 扫描，电脑端 discovery 监听会直接应答当前 LAN 地址。
                                    if (lan == null && lanNet != null) {
                                        lanNote = "已知地址没问到，正在局域网里主动寻找电脑（UDP 广播 + 同网段扫描）…"
                                        EventLog.event(app, "discover", "device dialog ask lan address")
                                        val found = withContext(Dispatchers.IO) { NetScan.discover(app, 6000L) }
                                        val hit = found.firstOrNull { it.usable } ?: found.firstOrNull()
                                        if (hit != null) {
                                            val cand = hit.lanUrls.firstOrNull()
                                                ?: hit.sourceUrl.takeIf { AutoRoute.isLanUrl(it) }
                                            if (cand != null) {
                                                lan = cand
                                                source = "局域网发现·${hit.via.uppercase()}"
                                            }
                                        }
                                    }
                                    lanFetched = lan
                                    if (lan != null) {
                                        // 拿到就当场试一次（绑物理网卡，绕开 VPN）。
                                        lanNote = "已问到 $lan（$source），正在测试连通性…"
                                        val probe = runCatching {
                                            ConnectionProbe.probe(lan, cookieOf(lan), PhysicalNet.lanNetwork(app))
                                        }.getOrNull()
                                        val level = probe?.level
                                        val ok = level == ConnectionProbe.Level.Online || level == ConnectionProbe.Level.Locked
                                        lanOk = ok
                                        val tag = if (source.isNotEmpty()) "（来源：$source）" else ""
                                        lanNote = when (level) {
                                            ConnectionProbe.Level.Online ->
                                                "电脑当前局域网地址：$lan$tag（可连接）"
                                            ConnectionProbe.Level.Locked ->
                                                "电脑当前局域网地址：$lan$tag（可连接，需要登录解锁）"
                                            ConnectionProbe.Level.NoUpstream ->
                                                "电脑当前局域网地址：$lan$tag（但电脑端 dsh web 没起来）"
                                            ConnectionProbe.Level.NoProxy ->
                                                "电脑当前局域网地址：$lan$tag（电脑端代理未就绪）"
                                            else -> "电脑当前局域网地址：$lan$tag（暂时连不上，可稍后重试）"
                                        }
                                        if (ok) {
                                            // 同一台电脑的解锁凭据通用：搬到新地址的 cookie jar，点「填入」后不用重新登录。
                                            runCatching {
                                                val srcUrl = rows.map { it.url }.firstOrNull { u ->
                                                    cm.getCookie(u).orEmpty().split(';')
                                                        .any { it.trim().startsWith("dshgo-unlock=") }
                                                }
                                                if (srcUrl != null) {
                                                    val hit = cm.getCookie(srcUrl).orEmpty().split(';')
                                                        .map { it.trim() }
                                                        .firstOrNull { it.startsWith("dshgo-unlock=") }
                                                    if (hit != null) {
                                                        cm.setCookie(lan, "$hit; path=/; max-age=${30 * 24 * 60 * 60}")
                                                        cm.flush()
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        lanNote = when {
                                            knownSt == null && lanNet == null ->
                                                "问不到：已知地址都连不上，且当前不在局域网（未连 Wi-Fi/以太网），无法主动询问电脑"
                                            knownSt == null ->
                                                "没问到：已知地址都连不上，局域网内也没发现正在运行的 Fnh Go 电脑端（请确认手机与电脑在同一 Wi-Fi、电脑端已启动、路由器未开 AP 隔离）"
                                            knownSt.locked ->
                                                "电脑回了「需要解锁」，拿不到地址列表；局域网内也没发现电脑端应答"
                                            knownSt.lanUrls.isEmpty() ->
                                                "电脑在线，但没上报局域网地址；局域网内也没发现电脑端应答"
                                            else -> "电脑在线，但没有可用的局域网地址"
                                        }
                                    }
                                } catch (t: Throwable) {
                                    lanNote = "获取失败：${t.message ?: "未知错误"}"
                                } finally {
                                    lanBusy = false
                                }
                            }
                        },
                        enabled = !lanBusy,
                        modifier = Modifier.fillMaxWidth(),
                        height = 46.dp,
                    )
                    if (lanNote.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.Top) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(if (lanOk) c.onlineSoft else c.accentSoft),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(if (lanOk) FnhIcons.Check else FnhIcons.Info),
                                    contentDescription = null,
                                    tint = if (lanOk) c.online else c.accentSolid,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                lanNote,
                                fontSize = 11.5.sp,
                                lineHeight = 16.5.sp,
                                color = if (lanOk) c.online else c.textDim,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    val lanRow = allRows.firstOrNull { it.channelRole() == KIND_LAN }
                    if (lanFetched != null && lanRow != null && urls[lanRow.id] != lanFetched) {
                        Spacer(Modifier.height(8.dp))
                        GlacierSecondaryButton(
                            text = "用这个地址替换列表里的局域网地址",
                            icon = painterResource(FnhIcons.Check),
                            tint = c.accentSolid,
                            onClick = { urls[lanRow.id] = lanFetched!! },
                            modifier = Modifier.fillMaxWidth(),
                            height = 42.dp,
                        )
                    }
                    if (lanFetched != null && lanRow == null && !slotsFull) {
                        Spacer(Modifier.height(8.dp))
                        GlacierSecondaryButton(
                            text = "用这个地址添加一条局域网入口",
                            icon = painterResource(FnhIcons.Add),
                            tint = c.accentSolid,
                            onClick = {
                                val fresh = Connection(
                                    id = "new-" + System.nanoTime(),
                                    name = "",
                                    url = lanFetched!!,
                                    deviceId = first.deviceId,
                                    kind = KIND_LAN,
                                )
                                extras = extras + fresh
                                urls[fresh.id] = lanFetched!!
                            },
                            modifier = Modifier.fillMaxWidth(),
                            height = 42.dp,
                        )
                    }

                    Spacer(Modifier.height(14.dp))
                    Text(
                        "设备名称",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.textDim,
                        modifier = Modifier.padding(start = 2.dp),
                    )
                    Spacer(Modifier.height(4.dp))
                    GlacierTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = "设备名（可留空）",
                        placeholder = "例如：书房的台式机",
                        singleLine = true,
                    )

                    if (confirmDelete) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(c.dangerSoft)
                                .border(1.dp, c.danger.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = painterResource(FnhIcons.Warning),
                                contentDescription = null,
                                tint = c.danger,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                "再点一次「删除设备」确认：这台电脑的 ${rows.size} 条地址会一起删掉。",
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                color = c.danger,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }

                // 固定底栏：删除（两段确认）与保存
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 两段式确认：一次点在折叠屏上很容易误触
                    GlacierSecondaryButton(
                        text = if (confirmDelete) "确认删除" else "删除设备",
                        icon = painterResource(if (confirmDelete) FnhIcons.Warning else FnhIcons.Delete),
                        tint = c.danger,
                        onClick = { if (confirmDelete) onDeleteAll() else confirmDelete = true },
                        modifier = Modifier.weight(1f),
                        height = 48.dp,
                    )
                    Spacer(Modifier.width(10.dp))
                    GlacierPrimaryButton(
                        text = "保存",
                        onClick = {
                            onSave(
                                allRows.map { row ->
                                    val url = Prefs.normalize(urls[row.id] ?: row.url)
                                    if (row.id.startsWith("new-")) {
                                        // 新增行：id 留给存储层生成，带上这台电脑的身份
                                        Connection(
                                            id = "",
                                            name = name.trim(),
                                            url = url,
                                            deviceId = first.deviceId,
                                            kind = row.kind.ifBlank { inferChannelKind(url) },
                                        )
                                    } else {
                                        row.copy(
                                            name = name.trim(),
                                            url = url,
                                            // 用户显式指定的角色保持不变；旧数据按改后的地址重新归类。
                                            kind = row.kind.ifBlank {
                                                inferChannelKind(url).ifBlank { row.channelRole() }
                                            },
                                        )
                                    }
                                },
                            )
                        },
                        enabled = allRows.all { !urls[it.id].isNullOrBlank() },
                        modifier = Modifier.width(148.dp),
                        height = 48.dp,
                        fontSize = 15.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceAddAddressButton(text: String, onClick: () -> Unit) {
    val c = GlacierTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.fieldBg)
            .border(1.dp, c.fieldBorder, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(FnhIcons.Add),
                contentDescription = null,
                tint = c.accentSolid,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = c.accentSolid,
            )
        }
    }
}

// ---------------- 连接页：两条地址 + 自动选路 ----------------

private const val PREF_LAN = "lan_url"
private const val PREF_TAIL = "tail_url"
private const val PREF_AUTO = "auto_route"

/** 自动选路：Wi-Fi 优先局域网地址，移动网络优先 Tailscale 地址；空的那条自然退到另一条。 */
private fun autoPickUrl(context: Context, lan: String, tail: String): String {
    val l = Prefs.normalize(lan)
    val t = Prefs.normalize(tail)
    return when {
        t.isBlank() -> l
        l.isBlank() -> t
        AutoRoute.onWifi(context) -> l
        else -> t
    }
}

/**
 * 重置类操作：唯一会「把已有登录/缓存清掉」的地方。
 *
 * 为什么单独成组：这些按钮一旦误触代价很高，混在通知、主题、小组件中间
 * 会让人以为它也是普通开关。放最后一组、用危险色、二次确认，三件事一起做。
 */
@Composable
private fun ResetSection(onClearSession: () -> Unit) {
    val c = GlacierTheme.colors
    SettingsGroupTitle("重置")
    Spacer(Modifier.height(8.dp))
    var confirming by remember { mutableStateOf(false) }
    if (confirming) {
        SettingsCard {
            SettingsHeaderRow(
                icon = FnhIcons.Warning,
                iconTint = c.danger,
                title = "确认清除登录与缓存？",
                subtitle = "清除后会退回连接页，需要重新握手。",
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlacierSecondaryButton(
                    text = "取消",
                    onClick = { confirming = false },
                    modifier = Modifier.weight(1f),
                    height = 38.dp,
                )
                GlacierSecondaryButton(
                    text = "确认清除",
                    onClick = {
                        confirming = false
                        onClearSession()
                    },
                    modifier = Modifier.weight(1f),
                    height = 38.dp,
                    tint = c.danger,
                )
            }
        }
    } else {
        val shape = RoundedCornerShape(20.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .glacierGlass(shape = shape, strong = true, withShadow = false)
                .clickable { confirming = true }
                .padding(start = 16.dp, end = 14.dp, top = 13.dp, bottom = 13.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingsBadge(FnhIcons.Delete, tint = c.danger)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "清除登录与缓存",
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.danger,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "退出当前会话并回到连接页重新握手",
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = c.textDim,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 冰川珠贝 · 连接首页（窄屏单栏 / 展开态双栏）
// ---------------------------------------------------------------------------

private const val CONNECTIONS_HELP =
    "状态是探测出来的：插件在不在监听、版本多少、要不要密码。「几个会话在跑」只对当前连着的那条有效 —— 其他连接没登录过，探不到。"

@Composable
private fun glacierStatusColor(status: ConnectionProbe.Status?): Color {
    val gc = GlacierTheme.colors
    return when (status?.level) {
        ConnectionProbe.Level.Offline -> gc.danger
        ConnectionProbe.Level.Locked,
        ConnectionProbe.Level.NoUpstream,
        ConnectionProbe.Level.NoProxy,
        -> gc.warn
        ConnectionProbe.Level.Online -> gc.online
        null -> gc.textFaint
    }
}

@Composable
private fun GlacierInfoNote(text: String, modifier: Modifier = Modifier) {
    val gc = GlacierTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .glacierGlass(shape = RoundedCornerShape(18.dp), withShadow = false)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(softAccent(0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(FnhIcons.Info),
                contentDescription = null,
                tint = gc.accentSolid,
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 16.5.sp),
            color = gc.textDim,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun GlacierChannelRow(
    conn: Connection,
    status: ConnectionProbe.Status?,
    active: Boolean,
    probing: Boolean,
    dead: Boolean,
    onClick: () -> Unit,
) {
    val gc = GlacierTheme.colors
    val view = LocalView.current
    val shape = RoundedCornerShape(16.dp)
    val host = conn.url.removePrefix("http://").removeSuffix("/")
    val channel = conn.roleLabel()
    val fg = if (probing) gc.accentSolid else if (dead) gc.danger else glacierStatusColor(status)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glacierGlass(shape = shape, active = active, strong = active, withShadow = false)
            .clip(shape)
            .clickable {
                performGlacierHaptic(view)
                onClick()
            }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(30.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(
                    if (active) Brush.verticalGradient(listOf(gc.accentStart, gc.accentEnd))
                    else androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Transparent),
                ),
        )
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .size(13.dp)
                .clip(CircleShape)
                .background(fg.copy(alpha = 0.20f)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(fg),
            )
        }
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlacierTag(
                    text = channel,
                    tint = if (conn.channelRole() == KIND_TUNNEL) gc.accentSolid else gc.textDim,
                    fontSize = 9.5.sp,
                )
                if (!dead) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        host,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = gc.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(3.dp))
            Text(
                if (probing) statusLine(status, true) else if (dead) "无法连接" else statusLine(status, false),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (active) {
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(Brush.horizontalGradient(listOf(gc.accentStart, gc.accentEnd)))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    "当前",
                    color = gc.onAccent,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun GlacierDeviceCard(
    group: DeviceGroup,
    statuses: Map<String, ConnectionProbe.Status>,
    activeId: String?,
    probing: Boolean,
    onEnter: (Connection) -> Unit,
    onEdit: (List<Connection>) -> Unit,
    onRefresh: () -> Unit,
) {
    val gc = GlacierTheme.colors
    val anyActive = group.rows.any { it.id == activeId }
    // 设备卡展示这台电脑的全部入口（最多两条：局域网 + 隧道）。
    // 切网只改变哪条在当前网络可用，绝不把用户设置的隧道行藏掉。
    val orderedRows = group.rows.sortedBy { channelRank(it) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glacierGlass(shape = RoundedCornerShape(22.dp), active = anyActive, strong = anyActive)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (anyActive) softAccent(0.20f) else if (gc.dark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.55f))
                    .border(1.dp, gc.glassBorderHi.copy(alpha = 0.65f), RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(FnhIcons.Device),
                    contentDescription = null,
                    tint = if (anyActive) gc.accentSolid else gc.text.copy(alpha = 0.76f),
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    group.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                    color = gc.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (group.rows.size > 1) {
                    Spacer(Modifier.width(7.dp))
                    GlacierTag("${group.rows.size} 条通道", tint = gc.textDim, fontSize = 9.sp)
                }
            }
            GlacierIconButton(
                painter = painterResource(FnhIcons.Refresh),
                contentDescription = "刷新${group.name}",
                onClick = onRefresh,
                size = 32.dp,
                iconSize = 15.dp,
                tint = if (probing) gc.textDim else gc.accentSolid,
                background = false,
                enabled = !probing,
            )
            GlacierIconButton(
                painter = painterResource(FnhIcons.Edit),
                contentDescription = "编辑",
                onClick = { onEdit(group.rows) },
                size = 32.dp,
                iconSize = 16.dp,
                background = false,
            )
        }
        Spacer(Modifier.height(8.dp))
        orderedRows.forEachIndexed { index, conn ->
            if (index > 0) Spacer(Modifier.height(8.dp))
            val st = statuses[conn.url]
            GlacierChannelRow(
                conn = conn,
                status = st,
                active = conn.id == activeId,
                probing = probing,
                dead = st != null && st.level == ConnectionProbe.Level.Offline,
                onClick = { onEnter(conn) },
            )
        }
    }
}

@Composable
private fun GlacierDeviceSummaryCard(
    group: DeviceGroup,
    statuses: Map<String, ConnectionProbe.Status>,
    activeId: String?,
    probing: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onRefresh: () -> Unit,
) {
    val gc = GlacierTheme.colors
    val view = LocalView.current
    val ctx = LocalContext.current
    val onWifi = AutoRoute.onWifi(ctx)
    val pick = visibleRow(group.rows, statuses, activeId, onWifi)
    val st = statuses[pick.conn.url]
    val dead = pick.dead && st != null
    val chip = when {
        probing -> "检查中…"
        dead -> "无法连接"
        st == null -> "未检查"
        else -> when (st.level) {
            ConnectionProbe.Level.Online -> "${st.ms} ms"
            ConnectionProbe.Level.Locked -> "需解锁"
            ConnectionProbe.Level.NoUpstream, ConnectionProbe.Level.NoProxy -> "未就绪"
            ConnectionProbe.Level.Offline -> "无法连接"
        }
    }
    val meta = listOf(pick.conn.roleLabel(), "${group.rows.size} 条通道", chip).joinToString(" · ")
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glacierGlass(shape = shape, active = selected, strong = selected, withShadow = false)
            .clip(shape)
            .clickable {
                performGlacierHaptic(view)
                onSelect()
            }
            .padding(start = 11.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (selected) softAccent(0.20f) else if (gc.dark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.55f))
                .border(1.dp, gc.glassBorderHi.copy(alpha = 0.65f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(FnhIcons.Device),
                contentDescription = null,
                tint = if (selected) gc.accentSolid else gc.text.copy(alpha = 0.76f),
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                group.name,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.5.sp, fontWeight = FontWeight.Bold),
                color = gc.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                meta,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                color = if (probing) gc.accentSolid else if (dead) gc.danger else gc.textDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        GlacierIconButton(
            painter = painterResource(FnhIcons.Refresh),
            contentDescription = "刷新${group.name}",
            onClick = onRefresh,
            size = 30.dp,
            iconSize = 15.dp,
            tint = if (probing) gc.textDim else gc.accentSolid,
            background = false,
            enabled = !probing,
        )
        GlacierIconButton(
            painter = painterResource(FnhIcons.Edit),
            contentDescription = "编辑",
            onClick = onEdit,
            size = 30.dp,
            iconSize = 15.dp,
            background = false,
        )
    }
}

private fun wideChannelRows(
    rows: List<Connection>,
    statuses: Map<String, ConnectionProbe.Status>,
): List<RowPick> {
    // 与窄屏一致：所有已设置的入口都列出，断联的只标红状态，不隐藏。
    return rows.sortedBy { channelRank(it) }.map { c ->
        val st = statuses[c.url]
        RowPick(c, dead = st != null && st.level == ConnectionProbe.Level.Offline)
    }
}

@Composable
fun ConnectionsScreen(
    connections: List<Connection>,
    statuses: Map<String, ConnectionProbe.Status>,
    activeId: String?,
    probing: Boolean,
    probingUrls: Set<String>,
    onSwitch: (Connection) -> Unit,
    onProbeAll: () -> Unit,
    onProbeDevice: (List<Connection>) -> Unit,
    onEdit: (Connection) -> Unit,
    onDelete: (Connection) -> Unit,
    onAdd: () -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val gc = GlacierTheme.colors
    val ctx = LocalContext.current
    val autoRouteOn = AutoRoute.isAutoRouteEnabled(ctx)
    val topPad = rememberTopInset()
    val window = LocalGlacierWindow.current
    val wide = useWideLayout(window)
    var editingRows by remember { mutableStateOf<List<Connection>?>(null) }
    var wideSelectedKey by remember { mutableStateOf<String?>(null) }
    val groups = groupDevices(connections, statuses)
    val checkingGroups = groups.filter { g -> g.rows.any { it.url in probingUrls } }
    val subtitle = when {
        probing -> "正在检查各台电脑…"
        checkingGroups.isNotEmpty() -> "正在检查 ${checkingGroups.joinToString("、") { it.name }}…"
        else -> "选择要连接的电脑"
    }

    GlacierBackground(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = topPad)
                .navigationBarsPadding(),
        ) {
            // ── 品牌头 ──────────────────────────────────────────────
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 14.dp, top = 6.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_brand_glacier),
                    contentDescription = null,
                    tint = Color.Unspecified,
                    modifier = Modifier
                        .size(44.dp)
                        .shadow(8.dp, RoundedCornerShape(13.dp)),
                )
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Fnh Go",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                        color = gc.text,
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = gc.textDim,
                    )
                }
                GlacierIconButton(
                    painter = painterResource(FnhIcons.Settings),
                    contentDescription = "设置",
                    onClick = onOpenSettings,
                    size = 38.dp,
                    iconSize = 19.dp,
                )
                Spacer(Modifier.width(9.dp))
                GlacierIconButton(
                    painter = painterResource(FnhIcons.Add),
                    contentDescription = "添加设备",
                    onClick = onAdd,
                    size = 38.dp,
                    iconSize = 20.dp,
                    tint = gc.accentSolid,
                )
            }

            if (wide) {
                // ── 展开态：左选电脑，右看通道 ──────────────────────
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .width(238.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("我的电脑", style = MaterialTheme.typography.labelSmall, color = gc.textDim, modifier = Modifier.weight(1f))
                            if (groups.isNotEmpty()) GlacierTag("${groups.size} 台", tint = gc.textDim, fontSize = 9.sp)
                        }
                        Spacer(Modifier.height(4.dp))
                        groups.forEach { group ->
                            val deviceChecking = probing || group.rows.any { it.url in probingUrls }
                            GlacierDeviceSummaryCard(
                                group = group,
                                statuses = statuses,
                                activeId = activeId,
                                probing = deviceChecking,
                                selected = (groups.firstOrNull { it.key == wideSelectedKey }
                                    ?: groups.firstOrNull { it.rows.any { r -> r.id == activeId } }
                                    ?: groups.firstOrNull())?.key == group.key,
                                onSelect = { wideSelectedKey = group.key },
                                onEdit = { editingRows = group.rows },
                                onRefresh = { onProbeDevice(group.rows) },
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                    val selected = groups.firstOrNull { it.key == wideSelectedKey }
                        ?: groups.firstOrNull { it.rows.any { r -> r.id == activeId } }
                        ?: groups.firstOrNull()
                    val selectedChecking = probing || selected?.rows?.any { it.url in probingUrls } == true
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        if (selected == null) {
                            Spacer(Modifier.height(24.dp))
                            EmptyConnections()
                        } else {
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            selected.name,
                                            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
                                            color = gc.text,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        GlacierTag("${selected.rows.size} 条通道", tint = gc.textDim, fontSize = 9.sp)
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    val activeRow = selected.rows.firstOrNull { it.id == activeId }
                                    Text(
                                        if (activeRow != null) "当前走${activeRow.roleLabel()}，自动选路" + if (autoRouteOn) "已开启" else "已关闭"
                                        else "选择下面的通道连接这台电脑",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                        color = gc.textDim,
                                    )
                                }
                                GlacierIconButton(
                                    painter = painterResource(FnhIcons.Edit),
                                    contentDescription = "编辑",
                                    onClick = { editingRows = selected.rows },
                                    size = 34.dp,
                                    iconSize = 17.dp,
                                    background = false,
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            wideChannelRows(selected.rows, statuses).forEach { pick ->
                                val st = statuses[pick.conn.url]
                                GlacierChannelRow(
                                    conn = pick.conn,
                                    status = st,
                                    active = pick.conn.id == activeId,
                                    probing = selectedChecking,
                                    dead = pick.dead && st != null,
                                    onClick = { onSwitch(pick.conn) },
                                )
                                Spacer(Modifier.height(9.dp))
                            }
                            Spacer(Modifier.height(2.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                GlacierSecondaryButton(
                                    text = if (selectedChecking) "检查中…" else "刷新当前设备",
                                    onClick = { onProbeDevice(selected.rows) },
                                    enabled = !selectedChecking,
                                    modifier = Modifier.weight(1f),
                                    icon = painterResource(FnhIcons.Refresh),
                                    height = 44.dp,
                                    tint = if (selectedChecking) gc.textDim else gc.accentSolid,
                                )
                                GlacierSecondaryButton(
                                    text = if (probing) "正在检查全部…" else "刷新全部设备",
                                    onClick = onProbeAll,
                                    enabled = !probing,
                                    modifier = Modifier.weight(1f),
                                    icon = painterResource(FnhIcons.Refresh),
                                    height = 44.dp,
                                    tint = if (probing) gc.textDim else gc.text,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            GlacierInfoNote(CONNECTIONS_HELP)
                            Spacer(Modifier.height(22.dp))
                        }
                    }
                }
            } else {
                // ── 窄屏 / 外屏：单栏 ────────────────────────────────
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                ) {
                    Spacer(Modifier.height(6.dp))
                    if (connections.isEmpty()) {
                        EmptyConnections()
                    } else {
                        groups.forEach { group ->
                            val deviceChecking = probing || group.rows.any { it.url in probingUrls }
                            GlacierDeviceCard(
                                group = group,
                                statuses = statuses,
                                activeId = activeId,
                                probing = deviceChecking,
                                onEnter = { onSwitch(it) },
                                onEdit = { editingRows = it },
                                onRefresh = { onProbeDevice(group.rows) },
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    GlacierSecondaryButton(
                        text = if (probing) "正在检查全部设备…" else "刷新全部设备",
                        onClick = onProbeAll,
                        enabled = !probing,
                        modifier = Modifier.fillMaxWidth(),
                        icon = painterResource(FnhIcons.Refresh),
                        height = 44.dp,
                        tint = if (probing) gc.textDim else gc.accentSolid,
                    )
                    Spacer(Modifier.height(10.dp))
                    GlacierInfoNote(CONNECTIONS_HELP)
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }

    editingRows?.let { rows ->
        DeviceDialog(
            rows = rows,
            statuses = statuses,
            activeId = activeId,
            onDismiss = { editingRows = null },
            onSave = { updated ->
                val stale = rows.map { it.url }.toSet() - updated.map { it.url }.toSet()
                updated.forEach { onEdit(it) }
                if (stale.isNotEmpty()) {
                    ConnectionStore.forgetUrls(ctx, stale, updated.map { it.id }.toSet())
                }
                onProbeAll()
                editingRows = null
            },
            onUseLan = { conn ->
                onEdit(conn)
                onSwitch(conn)
                editingRows = null
            },
            onDeleteAll = {
                rows.forEach { onDelete(it) }
                editingRows = null
            },
        )
    }
}
