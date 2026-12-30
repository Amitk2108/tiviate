package app.tiviate.ui.theme

import app.tiviate.data.BackgroundTheme

/**
 * One background choice's colours as ARGB numbers: plain data, so a JVM test can check that every text colour stays
 * readable on every theme (ThemeContrastTest). [top]/[bottom]/[light]: the soft gradient and its light, or null for a
 * plain colour. Cool, low-saturation colours only: TVs make colours look stronger (Fire TV's design guide).
 */
data class Palette(
    val background: Long,
    val surface: Long,
    val raised: Long,
    val outline: Long,
    val top: Long? = null,
    val bottom: Long? = null,
    val light: Long? = null,
    val secondLight: Long? = null,
)

/** The main text: off-white, as pure white glows on TVs. */
const val TEXT_ARGB = 0xFFEAF2FF

/** Times, descriptions, past shows. */
const val TEXT_SECONDARY_ARGB = 0xFFA9BBD6

fun paletteOf(theme: BackgroundTheme): Palette = when (theme) {
    // The redesign's navy (default).
    BackgroundTheme.DARK -> Palette(0xFF050C1A, 0xFF0C1A30, 0xFF13243F, 0xFF1F3858, top = 0xFF0A1B3A, bottom = 0xFF040A16, light = 0x382D6BFF, secondLight = 0x1216D9E3)
    // The look before the redesign.
    BackgroundTheme.CLASSIC -> Palette(0xFF05080F, 0xFF0B1220, 0xFF121C30, 0xFF1E2A44)
    // True black, for OLED TVs.
    BackgroundTheme.BLACK -> Palette(0xFF000000, 0xFF0B0B0B, 0xFF171717, 0xFF282828)
    BackgroundTheme.BLACK_GREY -> Palette(0xFF000000, 0xFF1C1C1E, 0xFF2A2A2D, 0xFF3C3C40)
    BackgroundTheme.GREY -> Palette(0xFF16181B, 0xFF202327, 0xFF2B2F34, 0xFF3A3F45)
    BackgroundTheme.BLUE_GREY -> Palette(0xFF0F1720, 0xFF18232E, 0xFF223140, 0xFF2E3F50)
    // Deep indigo.
    BackgroundTheme.MIDNIGHT -> Palette(0xFF0D0C22, 0xFF19182F, 0xFF25243D, 0xFF37356E, top = 0xFF17153A, bottom = 0xFF08081A, light = 0x306C5BFF, secondLight = 0x10B06CFF)
    // Frosted cards: mostly opaque (a dialog over busy rows stays readable), a light edge, a blue–purple backdrop.
    BackgroundTheme.GLASS -> Palette(0xFF0A0F2C, 0xD91B2452, 0xE0263166, 0x52A9C4FF, top = 0xFF1A2766, bottom = 0xFF080C24, light = 0x404F7BFF, secondLight = 0x2E8A5CFF)
}

private val palettes = BackgroundTheme.entries.map(::paletteOf)

/** The palette for [theme], made once. */
fun palette(theme: BackgroundTheme): Palette = palettes[theme.ordinal]
