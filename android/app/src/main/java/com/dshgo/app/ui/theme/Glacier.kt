package com.dshgo.app.ui.theme

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dshgo.app.ui.FnhIcons
import kotlin.math.roundToInt
import kotlin.random.Random

/** 冰川珠贝·极光背景：深蓝极光渐变 + 冷光晕 + 同心光环 + 细星（深色）。 */
@Composable
fun GlacierBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = GlacierTheme.colors
    val stars = remember(c.dark) {
        if (!c.dark) emptyList() else {
            val rnd = Random(20260412)
            List(34) {
                StarSpec(
                    x = rnd.nextFloat(),
                    y = rnd.nextFloat(),
                    radius = 0.55f + rnd.nextFloat() * 1.25f,
                    alpha = 0.25f + rnd.nextFloat() * 0.6f,
                )
            }
        }
    }
    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(c.bgTop, c.bgMid, c.bgBottom),
                    start = Offset(0f, 0f),
                    end = Offset(w * 0.35f, h),
                ),
            )
            // 极光光晕
            fun glow(cx: Float, cy: Float, r: Float, color: Color) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(color, color.copy(alpha = color.alpha * 0.35f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r,
                    ),
                    radius = r,
                    center = Offset(cx, cy),
                )
            }
            if (c.dark) {
                glow(w * 0.82f, h * 0.16f, w * 0.85f, c.glowA)
                glow(w * 0.12f, h * 0.62f, w * 0.9f, c.glowC)
                glow(w * 0.55f, h * 1.02f, w * 0.85f, c.glowB)
            } else {
                glow(w * 0.94f, h * 0.08f, w * 0.75f, c.glowA.copy(alpha = 0.22f))
                glow(w * 0.06f, h * 0.35f, w * 0.72f, c.glowB.copy(alpha = 0.18f))
                glow(w * 0.58f, h * 1.0f, w * 0.95f, c.glowC.copy(alpha = 0.20f))
            }
            // 同心光环
            val ringStroke = Stroke(width = 1.dp.toPx())
            drawCircle(color = c.ring, radius = w * 0.62f, center = Offset(w * 0.96f, h * 0.10f), style = ringStroke)
            drawCircle(color = c.ring.copy(alpha = c.ring.alpha * 0.75f), radius = w * 0.44f, center = Offset(w * 0.96f, h * 0.10f), style = ringStroke)
            drawCircle(color = c.ring, radius = w * 0.72f, center = Offset(w * 0.08f, h * 0.95f), style = ringStroke)
            drawCircle(color = c.ring.copy(alpha = c.ring.alpha * 0.7f), radius = w * 0.50f, center = Offset(w * 0.08f, h * 0.95f), style = ringStroke)
            // 细星
            for (s in stars) {
                val p = Offset(s.x * w, s.y * h)
                drawCircle(color = c.star.copy(alpha = s.alpha), radius = s.radius.dp.toPx(), center = p)
                if (s.radius > 1.4f) {
                    drawCircle(color = c.star.copy(alpha = s.alpha * 0.22f), radius = s.radius.dp.toPx() * 2.4f, center = p)
                }
            }
        }
        content()
    }
}

private data class StarSpec(val x: Float, val y: Float, val radius: Float, val alpha: Float)

/** 珠母玻璃卡片外观（渐变底 + 1dp 冰晶描边 + 柔和外阴影）。 */
@Composable
fun Modifier.glacierGlass(
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(22.dp),
    active: Boolean = false,
    strong: Boolean = false,
    withShadow: Boolean = true,
): Modifier {
    val c = GlacierTheme.colors
    val fill = if (strong) {
        Brush.linearGradient(listOf(c.glassStrongTop, c.glassStrongBottom))
    } else {
        Brush.linearGradient(listOf(c.glassTop, c.glassBottom))
    }
    val borderBrush = if (active) {
        Brush.linearGradient(listOf(c.accentStart, c.accentEnd))
    } else {
        Brush.linearGradient(listOf(c.glassBorderHi, c.glassBorderLo))
    }
    var base = this
    if (withShadow) {
        base = base.shadow(
            elevation = if (c.dark) 12.dp else 10.dp,
            shape = shape,
            ambientColor = if (c.dark) Color(0xFF020B18) else Color(0xFF3A6B9E),
            spotColor = if (c.dark) Color(0xFF020B18) else Color(0xFF3A6B9E),
        )
    }
    return base
        .clip(shape)
        .background(fill, shape)
        .border(BorderStroke(if (active) 1.5.dp else 1.dp, borderBrush), shape)
}

@Composable
fun GlacierCard(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(22.dp),
    active: Boolean = false,
    strong: Boolean = false,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val base = modifier.glacierGlass(shape = shape, active = active, strong = strong)
    Column(
        modifier = base
            .then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier)
            .padding(contentPadding),
        content = content,
    )
}

/** 蓝→青渐变的珠光主操作按钮。 */
@Composable
fun GlacierPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: Painter? = null,
    iconVector: ImageVector? = null,
    height: Dp = 50.dp,
    fontSize: TextUnit = 15.sp,
) {
    val c = GlacierTheme.colors
    val view = LocalView.current
    val shape = RoundedCornerShape(18.dp)
    val brush = Brush.linearGradient(
        colors = if (enabled) listOf(c.accentStart, c.accentEnd) else listOf(
            c.accentStart.copy(alpha = 0.45f),
            c.accentEnd.copy(alpha = 0.45f),
        ),
    )
    Box(
        modifier = modifier
            .height(height)
            .shadow(
                elevation = if (enabled) 10.dp else 0.dp,
                shape = shape,
                ambientColor = c.accentStart,
                spotColor = c.accentEnd,
            )
            .clip(shape)
            .background(brush, shape)
            .clickable(enabled = enabled && !loading) {
                performGlacierHaptic(view)
                onClick()
            }
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.2.dp,
                    color = c.onAccent,
                )
                Spacer(Modifier.width(9.dp))
            } else if (icon != null) {
                Icon(icon, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
            } else if (iconVector != null) {
                Icon(iconVector, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text,
                color = c.onAccent,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = fontSize,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 次操作：珠母玻璃底 + 冰晶描边。 */
@Composable
fun GlacierSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: Painter? = null,
    height: Dp = 48.dp,
    tint: Color? = null,
) {
    val c = GlacierTheme.colors
    val view = LocalView.current
    val shape = RoundedCornerShape(18.dp)
    val textColor = tint ?: c.text
    Box(
        modifier = modifier
            .height(height)
            .alpha(if (enabled) 1f else 0.5f)
            .glacierGlass(shape = shape, strong = true, withShadow = false)
            .clickable(enabled = enabled) {
                performGlacierHaptic(view)
                onClick()
            }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = textColor, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, color = textColor, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** 圆形珠母玻璃图标按钮。 */
@Composable
fun GlacierIconButton(
    painter: Painter,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    iconSize: Dp = 19.dp,
    tint: Color? = null,
    background: Boolean = true,
    enabled: Boolean = true,
) {
    val c = GlacierTheme.colors
    val view = LocalView.current
    val shape = CircleShape
    Box(
        modifier = modifier
            .size(size)
            .alpha(if (enabled) 1f else 0.45f)
            .then(
                if (background) Modifier.glacierGlass(shape = shape, withShadow = false)
                else Modifier.clip(shape),
            )
            .clip(shape)
            .clickable(enabled = enabled) {
                performGlacierHaptic(view)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painter,
            contentDescription = contentDescription,
            tint = tint ?: c.text.copy(alpha = 0.82f),
            modifier = Modifier.size(iconSize),
        )
    }
}

/** 风格统一的文本输入框（冰蓝底、珠母描边、16dp 圆角）。 */
@Composable
fun GlacierTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    label: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    singleLine: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    enabled: Boolean = true,
    monospace: Boolean = false,
) {
    val c = GlacierTheme.colors
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        singleLine = singleLine,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = RoundedCornerShape(16.dp),
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            color = c.text,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
        ),
        label = label?.let { { Text(it) } },
        placeholder = placeholder?.let { { Text(it, color = c.textFaint, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = c.text,
            unfocusedTextColor = c.text,
            disabledTextColor = c.textDim,
            focusedContainerColor = c.fieldBg,
            unfocusedContainerColor = c.fieldBg,
            disabledContainerColor = c.fieldBg.copy(alpha = 0.55f),
            cursorColor = c.accentSolid,
            focusedBorderColor = c.accentSolid,
            unfocusedBorderColor = c.fieldBorder,
            disabledBorderColor = c.fieldBorder.copy(alpha = 0.5f),
            focusedLabelColor = c.accentSolid,
            unfocusedLabelColor = c.textDim,
            focusedPlaceholderColor = c.textFaint,
            unfocusedPlaceholderColor = c.textFaint,
            focusedLeadingIconColor = c.textDim,
            unfocusedLeadingIconColor = c.textDim,
            focusedTrailingIconColor = c.accentSolid,
            unfocusedTrailingIconColor = c.textDim,
        ),
    )
}

/** 渐变轨道 + 珠光大圆钮的开关。 */
@Composable
fun GlacierSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val c = GlacierTheme.colors
    val shape = CircleShape
    val track = if (checked) {
        Brush.horizontalGradient(listOf(c.accentStart, c.accentEnd))
    } else {
        SolidColor(c.trackOff)
    }
    Box(
        modifier = modifier
            .size(50.dp, 30.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(track, shape)
            .then(if (!checked) Modifier.border(1.dp, c.fieldBorder, shape) else Modifier)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .shadow(2.dp, CircleShape)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xFFFFFFFF),
                            if (c.dark) Color(0xFFD9F1FF) else Color(0xFFE3F2FF),
                        ),
                    ),
                ),
        )
    }
}

/** 蓝→青渐变进度轨道 + 珠光圆钮的滑杆（支持 0..steps 离散档位）。 */
@Composable
fun GlacierSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    enabled: Boolean = true,
) {
    val c = GlacierTheme.colors
    var widthPx by remember { mutableIntStateOf(0) }
    val change by rememberUpdatedState(onValueChange)
    fun quantize(x: Float): Float {
        val w = widthPx.coerceAtLeast(1).toFloat()
        val pad = 12f
        val f = ((x - pad) / (w - pad * 2f).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val q = if (steps > 0) {
            val intervals = steps + 1
            (f * intervals).roundToInt().toFloat() / intervals
        } else f
        return valueRange.start + q * (valueRange.endInclusive - valueRange.start)
    }
    Canvas(
        modifier = modifier
            .height(34.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .onSizeChanged { widthPx = it.width }
            .pointerInput(valueRange, steps, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    change(quantize(down.position.x))
                    drag(down.id) { ch ->
                        change(quantize(ch.position.x))
                        ch.consume()
                    }
                }
            },
    ) {
        val pad = 9.dp.toPx()
        val cy = size.height / 2f
        val trackH = 5.dp.toPx()
        val start = pad
        val end = size.width - pad
        drawRoundRect(
            color = c.trackOff,
            topLeft = Offset(start, cy - trackH / 2),
            size = Size((end - start).coerceAtLeast(1f), trackH),
            cornerRadius = CornerRadius(trackH / 2),
        )
        val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
        val frac = ((value - valueRange.start) / span).coerceIn(0f, 1f)
        val thumbX = start + (end - start) * frac
        if (thumbX > start + 1f) {
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(c.accentStart, c.accentEnd),
                    startX = start,
                    endX = end,
                ),
                topLeft = Offset(start, cy - trackH / 2),
                size = Size(thumbX - start, trackH),
                cornerRadius = CornerRadius(trackH / 2),
            )
        }
        val r = 11.dp.toPx()
        drawCircle(color = Color(0x33000000), radius = r + 1.5.dp.toPx(), center = Offset(thumbX, cy + 2.dp.toPx()))
        drawCircle(color = Color(0xFFFFFFFF), radius = r, center = Offset(thumbX, cy))
        drawCircle(color = c.glassBorderLo, radius = r, center = Offset(thumbX, cy), style = Stroke(width = 1.dp.toPx()))
        drawCircle(color = c.accentEnd.copy(alpha = 0.16f), radius = r * 0.62f, center = Offset(thumbX, cy))
    }
}

/** 状态 / 通道小标签（胶囊）。 */
@Composable
fun GlacierTag(
    text: String,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    background: Color? = null,
    fontSize: TextUnit = 10.sp,
) {
    val c = GlacierTheme.colors
    val fg = tint ?: c.textDim
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(background ?: fg.copy(alpha = if (c.dark) 0.18f else 0.12f))
            .defaultMinSize(minHeight = 20.dp)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = fg,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            letterSpacing = 0.2.sp,
        )
    }
}

/** 极光上的珠光状态胶囊顶栏。 */
@Composable
fun GlacierStatusStrip(
    host: String,
    channel: String,
    live: Boolean,
    unseen: Int,
    onNotice: () -> Unit,
    onReload: () -> Unit,
    onSettings: () -> Unit,
    onHome: () -> Unit,
    onVoice: () -> Unit,
    onCollapse: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = GlacierTheme.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .glacierGlass(shape = RoundedCornerShape(23.dp), strong = true)
                .padding(start = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlacierIconButton(
                painter = painterResource(FnhIcons.Home),
                contentDescription = "返回连接列表",
                onClick = onHome,
                size = 34.dp,
                iconSize = 18.dp,
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 7.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (live) c.online else c.textFaint),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    host.ifEmpty { "DSH" },
                    modifier = Modifier.widthIn(max = if (onCollapse != null) 86.dp else 122.dp),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = c.text.copy(alpha = 0.92f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (channel.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    GlacierTag(
                        text = channel,
                        tint = if (channel == "Tailscale") c.accentSolid else c.textDim,
                        fontSize = 9.sp,
                    )
                }
            }
            Box {
                SmallStripIcon(painterResource(FnhIcons.Bell), "通知", onNotice)
                if (unseen > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 3.dp, end = 1.dp)
                            .defaultMinSize(minWidth = 15.dp, minHeight = 15.dp)
                            .clip(CircleShape)
                            .background(c.danger)
                            .padding(horizontal = 3.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (unseen > 99) "99+" else unseen.toString(),
                            fontSize = 9.sp,
                            lineHeight = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                }
            }
            SmallStripIcon(painterResource(FnhIcons.Mic), "语音输入", onVoice)
            SmallStripIcon(painterResource(FnhIcons.Refresh), "重新加载", onReload)
            SmallStripIcon(painterResource(FnhIcons.Settings), "设置", onSettings)
            if (onCollapse != null) {
                SmallStripIcon(painterResource(FnhIcons.Close), "收起状态栏", onCollapse)
            }
        }
    }
}

@Composable
private fun SmallStripIcon(painter: Painter, description: String, onClick: () -> Unit) {
    val c = GlacierTheme.colors
    val view = LocalView.current
    Box(
        modifier = Modifier
            .size(33.dp)
            .clip(CircleShape)
            .clickable {
                performGlacierHaptic(view)
                onClick()
            }
            // 支持从顶部小把手向下拉出状态条（短按由 clickable 处理，下拉超过阈值触发一次）。
            .pointerInput(onClick) {
                var pulled = 0f
                val threshold = 18.dp.toPx()
                detectVerticalDragGestures(
                    onDragStart = { pulled = 0f },
                    onVerticalDrag = { change, dy ->
                        change.consume()
                        if (dy > 0f) pulled += dy
                        if (pulled >= threshold) {
                            pulled = -Float.MAX_VALUE
                            performGlacierHaptic(view)
                            onClick()
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painter,
            contentDescription = description,
            tint = c.text.copy(alpha = 0.82f),
            modifier = Modifier.size(19.dp),
        )
    }
}

/**
 * 确认性点击的统一触感反馈。
 *
 * Android 11+ 用 CONFIRM（设备支持时是更明确的「确认」震感），旧系统退回 VIRTUAL_KEY。
 * 包在 runCatching 里：个别 ROM 关掉触感反馈或没有振动器时不影响点击本身。
 */
fun performGlacierHaptic(view: View) {
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        } else {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }
}

/**
 * 顶部状态条自动隐藏后留在屏幕顶端的迷你把手，点一下重新展开状态条。
 * 用渐变小横条而不是文字，避免在 DSH 页面上抢视线。
 */
@Composable
fun GlacierStripHandle(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = GlacierTheme.colors
    val view = LocalView.current
    Box(
        modifier = modifier
            .width(74.dp)
            .height(26.dp)
            .clip(RoundedCornerShape(bottomStart = 13.dp, bottomEnd = 13.dp))
            .glacierGlass(shape = RoundedCornerShape(bottomStart = 13.dp, bottomEnd = 13.dp), strong = true, withShadow = false)
            .clickable {
                performGlacierHaptic(view)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(30.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Brush.horizontalGradient(listOf(c.accentStart, c.accentEnd))),
        )
    }
}
