package app.tiviate.ui.theme

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope

/** The screens' backdrop: the theme's soft gradient with its lights (Dark, Midnight, Glass), or its plain colour. */
fun DrawScope.drawBackdrop() {
    val p = palette(ThemeState.background)
    if (p.top == null || p.bottom == null) {
        drawRect(Tokens.Background)
        return
    }
    // A gentle gradient: strong steps between colours show banding on TV panels (Android TV's colour guide).
    drawRect(Brush.verticalGradient(listOf(Color(p.top), Color(p.bottom))))
    p.light?.let {
        drawRect(Brush.radialGradient(listOf(Color(it), Color.Transparent), center = Offset(size.width * 0.86f, size.height * 0.02f), radius = size.maxDimension * 0.55f))
    }
    p.secondLight?.let {
        drawRect(Brush.radialGradient(listOf(Color(it), Color.Transparent), center = Offset(size.width * 0.1f, size.height * 1.0f), radius = size.maxDimension * 0.45f))
    }
}

/** [drawBackdrop] behind this layout. */
fun Modifier.backdrop(): Modifier = drawBehind { drawBackdrop() }
