package app.tiviate.ui.components

import androidx.compose.foundation.basicMarquee
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.ui.theme.ThemeState

/** Whether the row or card around this has the remote's focus ([FocusSurface] sets it; never while the screen is touched). */
val LocalRowFocused = compositionLocalOf { false }

/**
 * A name on one line: "…" at its end when it is too long, and while its row is focused it scrolls by, so the whole name can
 * be read (reports 493 and 494). A name that fits stays still, as does one given two lines, and all of them with animations off.
 */
@Composable
fun ScrollText(text: String, modifier: Modifier = Modifier, maxLines: Int = 1, style: TextStyle = TextStyle.Default, scroll: Boolean = LocalRowFocused.current) {
    val moves = scroll && maxLines == 1 && ThemeState.animations
    Text(
        text,
        // Three times, not for ever: a TV left on a row has nothing to redraw.
        modifier = if (moves) modifier.basicMarquee(iterations = 3, repeatDelayMillis = 1_500, initialDelayMillis = 1_200, velocity = 45.dp) else modifier,
        maxLines = maxLines, overflow = TextOverflow.Ellipsis, style = style,
    )
}
