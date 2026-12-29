package app.tiviate.ui.theme

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import app.tiviate.data.BackgroundTheme

/** The screens' backdrop (new look): a deep blue gradient with a soft light top right; the Black and Blue-grey themes stay plain. */
fun DrawScope.drawBackdrop() {
    if (ThemeState.background != BackgroundTheme.DARK) {
        drawRect(Tokens.Background)
        return
    }
    drawRect(Brush.verticalGradient(listOf(Tokens.ScreenTop, Tokens.ScreenBottom)))
    drawRect(
        Brush.radialGradient(
            listOf(Tokens.Blue.copy(alpha = 0.22f), Color.Transparent),
            center = Offset(size.width * 0.86f, size.height * 0.02f), radius = size.maxDimension * 0.55f,
        ),
    )
    drawRect(
        Brush.radialGradient(
            listOf(Tokens.Cyan.copy(alpha = 0.07f), Color.Transparent),
            center = Offset(size.width * 0.1f, size.height * 1.0f), radius = size.maxDimension * 0.45f,
        ),
    )
}

/** [drawBackdrop] behind this layout. */
fun Modifier.backdrop(): Modifier = drawBehind { drawBackdrop() }
