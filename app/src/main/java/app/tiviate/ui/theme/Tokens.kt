package app.tiviate.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tiviate.data.AppSettings
import app.tiviate.data.BackgroundTheme
import app.tiviate.data.ClockSize
import app.tiviate.data.LogoStyle

/**
 * Appearance chosen in Settings → Appearance. Compose state, so anything reading [Tokens] redraws
 * when the viewer changes a colour, transparency or style — no restart needed.
 */
object ThemeState {
    var accent by mutableStateOf(Color(0xFF16D9E3))
    var background by mutableStateOf(BackgroundTheme.DARK)
    /** 0 (solid) … 60 % see-through panels. */
    var transparency by mutableStateOf(0)
    var animations by mutableStateOf(true)
    var logoStyle by mutableStateOf(LogoStyle.ROUNDED)
    var twoLineNames by mutableStateOf(false)
    var twoLineTitles by mutableStateOf(false)
    var clockSize by mutableStateOf(ClockSize.MEDIUM)
    var clockShowDate by mutableStateOf(false)
    var showStreamBadges by mutableStateOf(true)
    var solidInfoBar by mutableStateOf(false)
    var infoBarTransparency by mutableStateOf(0)
    var loadingSpinner by mutableStateOf(true)
    var guideLogosFirst by mutableStateOf(false)
    var bigLogos by mutableStateOf(false)

    fun apply(s: AppSettings) {
        loadingSpinner = s.loadingSpinner
        guideLogosFirst = s.guideLogosFirst
        bigLogos = s.bigLogos
        accent = Color(s.accent.argb)
        background = s.backgroundTheme
        transparency = s.panelTransparency.coerceIn(0, 60)
        animations = s.animations
        logoStyle = s.logoStyle
        twoLineNames = s.twoLineNames
        twoLineTitles = s.twoLineTitles
        clockSize = s.clockSize
        clockShowDate = s.clockShowDate
        showStreamBadges = s.showStreamBadges
        solidInfoBar = s.solidInfoBar
        infoBarTransparency = s.infoBarTransparency.coerceIn(0, 60)
    }
}

/** Tiviate's own visual language, derived from the app logo (deep navy, blue → cyan). */
object Tokens {
    val Background: Color get() = when (ThemeState.background) {
        BackgroundTheme.DARK -> Color(0xFF050C1A)
        BackgroundTheme.CLASSIC -> Color(0xFF05080F)
        BackgroundTheme.BLACK -> Color(0xFF000000)
        BackgroundTheme.GREY -> Color(0xFF16181B)
        BackgroundTheme.BLUE_GREY -> Color(0xFF0F1720)
    }
    val Surface: Color get() = when (ThemeState.background) {
        BackgroundTheme.DARK -> Color(0xFF0C1A30)
        BackgroundTheme.CLASSIC -> Color(0xFF0B1220)
        BackgroundTheme.BLACK -> Color(0xFF0B0B0B)
        BackgroundTheme.GREY -> Color(0xFF202327)
        BackgroundTheme.BLUE_GREY -> Color(0xFF18232E)
    }
    val Raised: Color get() = when (ThemeState.background) {
        BackgroundTheme.DARK -> Color(0xFF13243F)
        BackgroundTheme.CLASSIC -> Color(0xFF121C30)
        BackgroundTheme.BLACK -> Color(0xFF171717)
        BackgroundTheme.GREY -> Color(0xFF2B2F34)
        BackgroundTheme.BLUE_GREY -> Color(0xFF223140)
    }
    val Outline: Color get() = when (ThemeState.background) {
        BackgroundTheme.DARK -> Color(0xFF1F3858)
        BackgroundTheme.CLASSIC -> Color(0xFF1E2A44)
        BackgroundTheme.BLACK -> Color(0xFF282828)
        BackgroundTheme.GREY -> Color(0xFF3A3F45)
        BackgroundTheme.BLUE_GREY -> Color(0xFF2E3F50)
    }
    val Text = Color(0xFFEAF2FF)
    // Brighter than the first 0xFF8DA2C0: times, descriptions and past shows were hard to read from the sofa (Reddit, 17 Dec).
    val TextSecondary = Color(0xFFA9BBD6)
    val Blue = Color(0xFF2D6BFF)

    /** The accent colour (named Cyan for its default). */
    val Cyan: Color get() = ThemeState.accent
    val Danger = Color(0xFFFF5A6E)
    /** The playing ("live") channel: its own colour, different from the focus. */
    val Live = Color(0xFF3DDC84)
    /** The playing channel's outline: a light green, so the yellow selection stands out over it. */
    val LiveSoft = Color(0xFF9BEFC0).copy(alpha = 0.6f)
    /** The channel the viewer is moving through with Up/Down in the guide (new look: the accent, with its glow ring). */
    val Selector: Color get() = if (ThemeState.background == BackgroundTheme.CLASSIC) Color(0xFFFFD23F) else Cyan

    /** Panel backgrounds over video; "UI transparency" makes them more see-through. */
    // Neutral black (not the navy background) so panels over the video never tint the picture blue.
    val Scrim: Color get() = Color.Black.copy(alpha = 0.86f * (1f - ThemeState.transparency / 100f))
    /** Behind the info bar's words: its own transparency (discussion #183), not the panels'. */
    val InfoScrim: Color get() = Color.Black.copy(alpha = 0.86f * (1f - ThemeState.infoBarTransparency / 100f))
    val ScrimSoft: Color get() = Color.Black.copy(alpha = 0.58f * (1f - ThemeState.transparency / 100f))

    val BrandGradient: Brush get() = Brush.horizontalGradient(listOf(Blue, Cyan))

    /** TVs draw Tiviate at 960 × 540 dp (2× on a 1080p panel), so margins stay small: 24 dp = 48 px. */
    val SafeMargin = 24.dp
    val Radius = 14.dp
    val Shape = RoundedCornerShape(Radius)
    val SmallShape = RoundedCornerShape(10.dp)
    /** Settings rows and other list rows (Expressive look: rounder than cards' content). */
    val RowShape = RoundedCornerShape(18.dp)
    val PillShape = RoundedCornerShape(50)

    /** Focused rows and cards: a glow of the accent over the raised surface (white text stays readable). */
    val Focused: Color get() = Cyan.copy(alpha = 0.22f).compositeOver(Raised)
    /** The selected (current) item when not focused: a faint accent tint. */
    val Selected: Color get() = Cyan.copy(alpha = 0.12f).compositeOver(Surface)

    val LogoShape: Shape get() = when (ThemeState.logoStyle) {
        LogoStyle.ROUNDED -> SmallShape
        LogoStyle.SQUARE -> RectangleShape
        LogoStyle.CIRCLE -> CircleShape
    }

    /** Focused items grow slightly; "Animations" off keeps them still. */
    val FocusScale: Float get() = if (ThemeState.animations) 1.03f else 1f
    val FocusBorder = 2.dp
    /** The soft ring around a focused item (new look): drawn as a wide translucent outline, not a shadow (cheap on TVs). */
    val FocusRing = 5.dp
    val FocusRingColor: Color get() = Cyan.copy(alpha = 0.28f)
    /** The thin edge round cards and guide tiles (new look). */
    val TileEdge: Color get() = Outline.copy(alpha = 0.6f)

    /** The new look's backdrop: deep blue, lighter at the top, with a soft light top right. Plain colours for Black / Blue-grey. */
    val ScreenTop = Color(0xFF0A1B3A)
    val ScreenBottom = Color(0xFF040A16)

    /** All UI motion stays short and simple so TV GPUs never drop frames. */
    const val MotionMs = 140
    fun <T> motion(): FiniteAnimationSpec<T> = if (ThemeState.animations) tween(durationMillis = MotionMs, easing = FastOutSlowInEasing) else snap()

    val TitleSize = 24.sp
    val HeadingSize = 18.sp
    val BodySize = 15.sp
    val CaptionSize = 12.sp
}
