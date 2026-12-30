package app.tiviate.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.TextUnit
import app.tiviate.data.AppFont

/** The font for Settings → Appearance → Font, or null for the device's own. */
fun fontFamilyOf(font: AppFont): FontFamily? = when (font) {
    AppFont.SYSTEM -> null
    // Built into every Android device: narrower letters, so longer programme names fit the guide's tiles.
    AppFont.CONDENSED -> FontFamily(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL))
}

/**
 * Compose's TextStyle with the font picked in Settings unless the text names its own. The screens build their styles
 * with this, so the choice reaches every text at once; read while composing, a change shows straight away.
 */
fun AppTextStyle(
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fontStyle: FontStyle? = null,
    fontSynthesis: FontSynthesis? = null,
    fontFamily: FontFamily? = null,
    fontFeatureSettings: String? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    baselineShift: BaselineShift? = null,
    textGeometricTransform: TextGeometricTransform? = null,
    localeList: LocaleList? = null,
    background: Color = Color.Unspecified,
    textDecoration: TextDecoration? = null,
    shadow: Shadow? = null,
    drawStyle: DrawStyle? = null,
    textAlign: TextAlign = TextAlign.Unspecified,
    textDirection: TextDirection = TextDirection.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
    textIndent: TextIndent? = null,
    platformStyle: PlatformTextStyle? = null,
    lineHeightStyle: LineHeightStyle? = null,
    lineBreak: LineBreak = LineBreak.Unspecified,
    hyphens: Hyphens = Hyphens.Unspecified,
    textMotion: TextMotion? = null,
): androidx.compose.ui.text.TextStyle = androidx.compose.ui.text.TextStyle(
    color = color, fontSize = fontSize, fontWeight = fontWeight, fontStyle = fontStyle, fontSynthesis = fontSynthesis,
    fontFamily = fontFamily ?: ThemeState.fontFamily, fontFeatureSettings = fontFeatureSettings, letterSpacing = letterSpacing,
    baselineShift = baselineShift, textGeometricTransform = textGeometricTransform, localeList = localeList, background = background,
    textDecoration = textDecoration, shadow = shadow, drawStyle = drawStyle, textAlign = textAlign, textDirection = textDirection,
    lineHeight = lineHeight, textIndent = textIndent, platformStyle = platformStyle, lineHeightStyle = lineHeightStyle,
    lineBreak = lineBreak, hyphens = hyphens, textMotion = textMotion,
)
