package com.dshgo.app.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * 冰川珠贝（Glacier Pearl）设计令牌。
 *
 * 两套独立的调色，而不是把浅色调暗：
 * - 浅色「冰原晨光」：通透珠母白 + 蓝青强调色，墨蓝文字、浅蓝细描边；
 * - 深色「极地夜空」：低透明海军蓝玻璃 + 发光青蓝，珠白文字。
 *
 * 老的 DshColor.* 常量保留名字（很多地方引用），数值换成新色值；
 * 新的界面请优先使用 [GlacierTheme.colors] / MaterialTheme.colorScheme，才能跟随深浅色。
 */
object DshColor {
    val Accent = Color(0xFF2474E8)
    val AccentSoft = Color(0xFFDCEBFF)
    val Running = Color(0xFF12A97F)
    val RunningSoft = Color(0xFFDDF8EF)
    val Warning = Color(0xFFE08A12)
    val Danger = Color(0xFFE2526C)
    val DangerSoft = Color(0xFFFFE7EB)

    val BgLight = Color(0xFFF4FAFF)
    val SurfaceLight = Color(0xFFFFFFFF)
    val SurfaceMutedLight = Color(0xFFEAF3FD)
    val OutlineLight = Color(0xFFD3E4F4)
    val TextLight = Color(0xFF0A2242)
    val TextDimLight = Color(0xFF4A6788)
    val TextFaintLight = Color(0xFF7C95B1)

    val BgDark = Color(0xFF061630)
    val SurfaceDark = Color(0xFF102A4C)
    val SurfaceMutedDark = Color(0xFF173760)
    val OutlineDark = Color(0xFF2F5580)
    val TextDark = Color(0xFFF2F8FF)
    val TextDimDark = Color(0xFFA7C3E2)
    val TextFaintDark = Color(0xFF748FAE)
}

/** 冰川珠贝语义色板（随深浅色切换）。 */
data class GlacierColors(
    val dark: Boolean,
    // 强调渐变（按钮、选中态、光流）
    val accentStart: Color,
    val accentEnd: Color,
    val accentSolid: Color,
    val accentSoft: Color,
    val onAccent: Color,
    // 语义状态
    val online: Color,
    val warn: Color,
    val danger: Color,
    val dangerSoft: Color,
    val onlineSoft: Color,
    // 文字
    val text: Color,
    val textDim: Color,
    val textFaint: Color,
    // 珠母玻璃
    val glassTop: Color,
    val glassBottom: Color,
    val glassBorderHi: Color,
    val glassBorderLo: Color,
    val glassStrongTop: Color,
    val glassStrongBottom: Color,
    val fieldBg: Color,
    val fieldBorder: Color,
    val trackOff: Color,
    val backScrim: Color,
    // 极光背景
    val bgTop: Color,
    val bgMid: Color,
    val bgBottom: Color,
    val glowA: Color,
    val glowB: Color,
    val glowC: Color,
    val ring: Color,
    val star: Color,
)

private val LightGlacier = GlacierColors(
    dark = false,
    accentStart = Color(0xFF2B78EF),
    accentEnd = Color(0xFF17C7CD),
    accentSolid = Color(0xFF2474E8),
    accentSoft = Color(0xFFDCEBFF),
    onAccent = Color.White,
    online = Color(0xFF0EAD84),
    warn = Color(0xFFD98909),
    danger = Color(0xFFE2526C),
    dangerSoft = Color(0xFFFFE7EB),
    onlineSoft = Color(0xFFDDF8EF),
    text = Color(0xFF0A2242),
    textDim = Color(0xFF4A6788),
    textFaint = Color(0xFF7C95B1),
    glassTop = Color(0xF2FFFFFF),
    glassBottom = Color(0xE0D9EAFF),
    glassBorderHi = Color(0xFFFFFFFF),
    glassBorderLo = Color(0xFFA6C8E8),
    glassStrongTop = Color(0xFFFFFFFF),
    glassStrongBottom = Color(0xE6D0E6FF),
    fieldBg = Color(0xCCFFFFFF),
    fieldBorder = Color(0xFFB2CEE9),
    trackOff = Color(0xFFD7E7F5),
    backScrim = Color(0x661B3355),
    bgTop = Color(0xFFF7FBFF),
    bgMid = Color(0xFFEAF4FF),
    bgBottom = Color(0xFFD1E8FC),
    glowA = Color(0x772B78EF),
    glowB = Color(0x6617C7CD),
    glowC = Color(0x4D8E7CF5),
    ring = Color(0x332B78EF),
    star = Color(0x00000000),
)

private val DarkGlacier = GlacierColors(
    dark = true,
    accentStart = Color(0xFF6AD7FF),
    accentEnd = Color(0xFF4BE4D4),
    accentSolid = Color(0xFF52D8F2),
    accentSoft = Color(0xFF173A63),
    onAccent = Color(0xFF04243E),
    online = Color(0xFF39E0B0),
    warn = Color(0xFFFFC163),
    danger = Color(0xFFFF7D94),
    dangerSoft = Color(0x33FF7D94),
    onlineSoft = Color(0x2639E0B0),
    text = Color(0xFFF2F8FF),
    textDim = Color(0xFFA7C3E2),
    textFaint = Color(0xFF748FAE),
    glassTop = Color(0xC2204377),
    glassBottom = Color(0xA610274B),
    glassBorderHi = Color(0xD17CCBFF),
    glassBorderLo = Color(0x5535658F),
    glassStrongTop = Color(0xD6244D80),
    glassStrongBottom = Color(0xB8122B50),
    fieldBg = Color(0x99153056),
    fieldBorder = Color(0x804A7FB5),
    trackOff = Color(0xFF203F66),
    backScrim = Color(0x99081428),
    bgTop = Color(0xFF0D2B58),
    bgMid = Color(0xFF071C38),
    bgBottom = Color(0xFF030E1F),
    glowA = Color(0x994A62C8),
    glowB = Color(0x803B7FF0),
    glowC = Color(0x6655E0D0),
    ring = Color(0x429BD8FF),
    star = Color(0x99DDF3FF),
)

val LocalGlacierColors = staticCompositionLocalOf { LightGlacier }

/** 界面代码统一从这里取主题色：[GlacierTheme.colors]。 */
object GlacierTheme {
    val colors: GlacierColors
        @Composable get() = LocalGlacierColors.current
}

private val LightScheme = lightColorScheme(
    primary = LightGlacier.accentSolid,
    onPrimary = Color.White,
    primaryContainer = LightGlacier.accentSoft,
    onPrimaryContainer = Color(0xFF0A3A78),
    secondary = Color(0xFF0FAEBE),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5F8F7),
    onSecondaryContainer = Color(0xFF06454E),
    tertiary = Color(0xFF7C6DF2),
    onTertiary = Color.White,
    background = LightGlacier.bgMid,
    onBackground = LightGlacier.text,
    surface = Color(0xFFFFFFFF),
    onSurface = LightGlacier.text,
    surfaceVariant = Color(0xFFEAF3FD),
    onSurfaceVariant = LightGlacier.textDim,
    outline = LightGlacier.fieldBorder,
    outlineVariant = Color(0xFFDCEBFA),
    error = LightGlacier.danger,
    onError = Color.White,
    errorContainer = LightGlacier.dangerSoft,
    onErrorContainer = Color(0xFF7A1B30),
    scrim = LightGlacier.backScrim,
)

private val DarkScheme = darkColorScheme(
    primary = DarkGlacier.accentSolid,
    onPrimary = DarkGlacier.onAccent,
    primaryContainer = DarkGlacier.accentSoft,
    onPrimaryContainer = Color(0xFFD9F5FF),
    secondary = Color(0xFF4BE4D4),
    onSecondary = Color(0xFF04313A),
    secondaryContainer = Color(0xFF123F4E),
    onSecondaryContainer = Color(0xFFB8F5F0),
    tertiary = Color(0xFFA99BFF),
    onTertiary = Color(0xFF1B1450),
    background = DarkGlacier.bgMid,
    onBackground = DarkGlacier.text,
    surface = Color(0xFF102A4C),
    onSurface = DarkGlacier.text,
    surfaceVariant = Color(0xFF173760),
    onSurfaceVariant = DarkGlacier.textDim,
    outline = Color(0xFF4A7FB5),
    outlineVariant = Color(0xFF2A4D74),
    error = DarkGlacier.danger,
    onError = Color(0xFF3D0A17),
    errorContainer = Color(0xFF4D1B2A),
    onErrorContainer = Color(0xFFFFD9E0),
    scrim = DarkGlacier.backScrim,
)

val AppTypography = Typography().let { base ->
    base.copy(
        displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.1).sp),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-0.2).sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 23.sp, letterSpacing = 0.sp),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 20.sp),
        bodyLarge = TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.Medium,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            letterSpacing = 0.sp,
        ),
        bodyMedium = TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.Normal,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        ),
        bodySmall = TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.Normal,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
        ),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
        labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp),
        labelSmall = base.labelSmall.copy(fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.2.sp),
    )
}

@Composable
fun DshTheme(
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (dark) DarkGlacier else LightGlacier
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }
    }
    CompositionLocalProvider(LocalGlacierColors provides colors) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = AppTypography,
            content = content,
        )
    }
}

/** 旧的语义对象：保留名字，颜色改为取自 MaterialTheme，自动跟随深浅色。 */
object DshSemantic {
    val running: Color @Composable get() = GlacierTheme.colors.online
    val runningSoft: Color @Composable get() = GlacierTheme.colors.onlineSoft
    val accent: Color @Composable get() = GlacierTheme.colors.accentSolid
}

@Composable
fun softAccent(alpha: Float = 0.14f): Color {
    val c = GlacierTheme.colors
    return if (c.dark) c.accentSolid.copy(alpha = alpha * 0.9f) else c.accentSolid.copy(alpha = alpha)
}

@Composable
fun iceStroke(alpha: Float = 0.6f): Color = GlacierTheme.colors.glassBorderHi.copy(alpha = alpha)
