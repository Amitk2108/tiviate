package app.tiviate.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import app.tiviate.ui.theme.Tokens
import androidx.compose.ui.focus.onFocusChanged

/**
 * The one focusable building block: a tv-material Surface with Tiviate's focus look
 * (cyan border, slight scale). tv-material animates these on the render thread.
 * The TV Surface only reacts to the remote's OK key, so taps and long-presses are handled here too
 * (phones and tablets); while the screen is being touched, the focus look stays off.
 */
@Composable
fun FocusSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    shape: Shape = Tokens.Shape,
    container: Color = Tokens.Surface,
    focusedContainer: Color = Tokens.Focused,
    scale: Float = Tokens.FocusScale,
    focusBorder: Color = Tokens.Cyan,
    /** A thin edge while not focused (the new look's cards), or none. */
    edge: Color? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    val click by rememberUpdatedState(onClick)
    val longClick by rememberUpdatedState(onLongClick)
    val haptics = LocalHapticFeedback.current
    val ok = remember { OkPress() }
    var focused by remember { androidx.compose.runtime.mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = { if (ok.swallowClick) ok.swallowClick = false else click() },
        // The remote's long press is handled by [OkPress], which never lets the TV Surface see a held OK; passing it
        // here keeps the long-click action for TalkBack and Switch Access.
        onLongClick = onLongClick,
        modifier = modifier
            // The new look's soft ring around the focused item (not on touch screens).
            .then(if (touch) Modifier else Modifier.onFocusChanged { focused = it.isFocused }.focusRing({ focused }, shape, scale))
            .onPreviewKeyEvent { ok.consume(it.nativeKeyEvent, longClick) }.pointerInput(Unit) {
            detectTapGestures(
                onTap = { haptics.performHapticFeedback(HapticFeedbackType.VirtualKey); click() },
                onLongPress = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    longClick?.invoke() ?: click()
                },
            )
        },
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = container,
            focusedContainerColor = if (touch) container else focusedContainer,
            pressedContainerColor = focusedContainer,
            contentColor = Tokens.Text,
            focusedContentColor = Tokens.Text,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = if (app.tiviate.ui.theme.ThemeState.animations && !touch) scale else 1f),
        border = ClickableSurfaceDefaults.border(
            border = edge?.let { Border(BorderStroke(1.dp, it), shape = shape) } ?: Border.None,
            focusedBorder = if (touch) Border.None else Border(BorderStroke(Tokens.FocusBorder, focusBorder), shape = shape),
        ),
        // No glow: it is drawn as a shadow, which is expensive on low-end TV GPUs. Border + scale read clearly.
        glow = ClickableSurfaceDefaults.glow(glow = Glow.None, focusedGlow = Glow.None, pressedGlow = Glow.None),
        interactionSource = interaction,
        // Read in here, so a focus that moves redraws only the names that scroll with it ([ScrollText]).
        content = {
            val focused by interaction.collectIsFocusedAsState()
            CompositionLocalProvider(LocalRowFocused provides (focused && !touch)) { content() }
        },
    )
}

/**
 * One card's view of the remote's OK key. A release only counts on the card that saw the press: a held OK that
 * opened a menu used to "click" the menu's first item (Add to favourites) when it was let go, because the TV
 * Surface clicks on any release. The long press is detected here too: the TV Surface's own long-press flag stayed
 * set when the release went to the menu, and the card's next short press was then lost.
 */
internal class OkPress {
    private var down = false
    private var longFired = false
    /** The release that ends a long press: the TV Surface reports it as a click, which is dropped. */
    var swallowClick = false

    /** True when [e] must not reach the TV Surface. */
    fun consume(e: android.view.KeyEvent, onLong: (() -> Unit)?): Boolean {
        if (e.keyCode != android.view.KeyEvent.KEYCODE_DPAD_CENTER && e.keyCode != android.view.KeyEvent.KEYCODE_ENTER &&
            e.keyCode != android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) return false
        return when (e.action) {
            android.view.KeyEvent.ACTION_DOWN -> when {
                e.repeatCount == 0 -> { down = true; longFired = false; swallowClick = false; false }
                !down -> true // a hold that began on another card
                onLong != null && !longFired -> { longFired = true; onLong(); true }
                else -> true
            }
            android.view.KeyEvent.ACTION_UP -> if (!down) true else { down = false; swallowClick = longFired; false }
            else -> false
        }
    }
}

/**
 * Room for a focused card to grow (scale and ring) past a row's edges: a lazy row clips at its bounds, which cut the
 * first card's side off (Sports, Movies & Series; owner and GitHub #49). Pair with [FocusRoom] as the row's contentPadding
 * so the cards stay where they were.
 */
fun Modifier.roomForFocus(): Modifier = layout { measurable, constraints ->
    val extra = FOCUS_ROOM.roundToPx()
    val wide = if (constraints.hasBoundedWidth) constraints.copy(minWidth = constraints.minWidth + 2 * extra, maxWidth = constraints.maxWidth + 2 * extra) else constraints
    val p = measurable.measure(wide)
    layout((p.width - 2 * extra).coerceAtLeast(0), p.height) { p.place(-extra, 0) }
}

private val FOCUS_ROOM = 14.dp
val FocusRoom = androidx.compose.foundation.layout.PaddingValues(horizontal = FOCUS_ROOM)

/**
 * Up-and-down lists (the owner, 14 and 15 Dec 2026: "cutting" all over the app): room inside the list above the first row
 * and below the last, so a focused row's ring and zoom are never cut flat at the list's edge. Every LazyColumn or
 * grid whose rows take the focus gets it as contentPadding (or adds it to its own).
 */
val ListFocusRoom = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)

/**
 * The new look's focus ring: a wide translucent outline just outside [shape], drawn only while [focused] (a cheap stroke,
 * not a shadow: low-end TV GPUs drop frames on glows). [scale] is the item's focused growth, so the ring stays outside it.
 */
fun Modifier.focusRing(focused: () -> Boolean, shape: Shape, scale: Float = 1f): Modifier = drawBehind {
    if (!focused()) return@drawBehind
    val ring = Tokens.FocusRing.toPx()
    val growX = size.width * (scale - 1f) / 2f
    val growY = size.height * (scale - 1f) / 2f
    val inset = ring / 2f
    val w = size.width + 2 * (growX + inset)
    val h = size.height + 2 * (growY + inset)
    val outline = shape.createOutline(androidx.compose.ui.geometry.Size(w, h), layoutDirection, this)
    translate(-(growX + inset), -(growY + inset)) {
        drawOutline(outline, Tokens.FocusRingColor, style = Stroke(width = ring))
    }
}
