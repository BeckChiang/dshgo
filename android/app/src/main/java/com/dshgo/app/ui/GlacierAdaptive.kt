package com.dshgo.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo

/** 当前窗口形态：宽屏 / 横屏 / 展开态 / 半折叠（悬停）。 */
data class GlacierWindowInfo(
    val width: Dp = 0.dp,
    val height: Dp = 0.dp,
    val isWide: Boolean = false,
    val isLandscape: Boolean = false,
    val halfOpenHorizontal: Boolean = false,
    val halfOpenVertical: Boolean = false,
    val foldSeparating: Boolean = false,
)

val LocalGlacierWindow = compositionLocalOf { GlacierWindowInfo() }

/**
 * 在整棵树最外层跟踪 Jetpack WindowManager 的布局信息。
 *
 * - 外屏 / 合盖：普通竖屏，沿用单栏；
 * - 内屏展开：宽 >= 600dp → [GlacierWindowInfo.isWide]，连接页 / 设置面板切成双栏；
 * - 半折叠（Flex Mode）：[GlacierWindowInfo.halfOpenHorizontal]，会话页加铰链避让；
 * - 没有铰链的直板机 / 平板：完全不受影响。
 */
@Composable
fun GlacierAdaptiveRoot(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val layout by produceState<WindowLayoutInfo?>(null, context) {
        try {
            WindowInfoTracker.getOrCreate(context).windowLayoutInfo(context).collect { value = it }
        } catch (_: Throwable) {
            // 折叠屏库在个别 ROM 上可能抛错：退回按窗口宽度判断，绝不影响启动。
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fold = layout?.displayFeatures
            ?.filterIsInstance<FoldingFeature>()
            ?.firstOrNull { it.state == FoldingFeature.State.HALF_OPENED || it.isSeparating }
        val halfOpen = fold?.state == FoldingFeature.State.HALF_OPENED
        val info = GlacierWindowInfo(
            width = maxWidth,
            height = maxHeight,
            isWide = maxWidth >= 600.dp,
            isLandscape = maxWidth > maxHeight,
            halfOpenHorizontal = halfOpen && fold?.orientation == FoldingFeature.Orientation.HORIZONTAL,
            halfOpenVertical = halfOpen && fold?.orientation == FoldingFeature.Orientation.VERTICAL,
            foldSeparating = fold?.isSeparating == true,
        )
        CompositionLocalProvider(LocalGlacierWindow provides info) {
            Box(Modifier.fillMaxSize()) { content() }
        }
    }
}

/** 纯函数：设置面板 / 连接页是否使用展开态双栏。 */
fun useWideLayout(info: GlacierWindowInfo): Boolean =
    info.isWide && info.width >= 600.dp && !info.halfOpenVertical
