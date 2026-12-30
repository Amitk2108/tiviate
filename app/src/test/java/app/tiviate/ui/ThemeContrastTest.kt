package app.tiviate.ui

import app.tiviate.data.AccentColor
import app.tiviate.data.BackgroundTheme
import app.tiviate.ui.theme.TEXT_ARGB
import app.tiviate.ui.theme.TEXT_SECONDARY_ARGB
import app.tiviate.ui.theme.paletteOf
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * Every text colour stays readable on every background choice and accent colour (owner, 30 Dec: "in every colour the
 * text should be properly visible"). WCAG contrast: 4.5 is the minimum for normal text; the main text gets 7 on plain
 * surfaces, as a TV is read from across the room.
 */
class ThemeContrastTest {
    private fun channel(argb: Long, shift: Int) = ((argb shr shift) and 0xFF) / 255.0
    private fun alpha(argb: Long) = ((argb shr 24) and 0xFF) / 255.0

    /** [top] painted over [bottom] (opaque), as the screen shows it. */
    private fun over(top: Long, bottom: Long, extraAlpha: Double = 1.0): Long {
        val a = alpha(top) * extraAlpha
        fun mix(shift: Int) = ((channel(top, shift) * a + channel(bottom, shift) * (1 - a)) * 255).toLong().coerceIn(0, 255)
        return (0xFFL shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    private fun luminance(argb: Long): Double {
        fun lin(c: Double) = if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * lin(channel(argb, 16)) + 0.7152 * lin(channel(argb, 8)) + 0.0722 * lin(channel(argb, 0))
    }

    private fun contrast(a: Long, b: Long): Double {
        val (hi, lo) = luminance(a).let { la -> luminance(b).let { lb -> if (la > lb) la to lb else lb to la } }
        return (hi + 0.05) / (lo + 0.05)
    }

    private val failures = mutableListOf<String>()

    private fun check(what: String, fg: Long, bg: Long, min: Double) {
        val c = contrast(fg, bg)
        if (c < min) failures += "%s: %.2f < %.1f".format(what, c, min)
    }

    @Test
    fun everyTextIsReadableOnEveryThemeAndAccent() {
        for (theme in BackgroundTheme.entries) {
            val p = paletteOf(theme)
            val background = p.background or (0xFFL shl 24)
            val surface = over(p.surface, background)
            val raised = over(p.raised, background)
            val plain = buildList {
                add("background" to background); add("surface" to surface); add("raised" to raised)
                p.top?.let { add("gradient top" to it) }; p.bottom?.let { add("gradient bottom" to it) }
            }
            for ((name, bg) in plain) {
                check("$theme text on $name", TEXT_ARGB, bg, 7.0)
                check("$theme secondary text on $name", TEXT_SECONDARY_ARGB, bg, 4.5)
            }
            for (accent in AccentColor.entries) {
                val a = accent.argb
                // Focused rows (accent 22 % over raised) and the selected item (12 % over surface) carry the main text.
                check("$theme/$accent text on focused", TEXT_ARGB, over(a, raised, 0.22), 4.5)
                check("$theme/$accent text on selected", TEXT_ARGB, over(a, surface, 0.12), 4.5)
                // Values in pills: accent text on a faint accent tint.
                check("$theme/$accent accent text in a pill", a, over(a, surface, 0.16), 4.5)
                check("$theme/$accent accent text on surface", a, surface, 4.5)
                // Picked chips: the theme's background colour as text on the accent.
                check("$theme/$accent dark text on accent", background, a, 4.5)
            }
        }
        assertTrue("Hard to read:\n" + failures.joinToString("\n"), failures.isEmpty())
    }
}
