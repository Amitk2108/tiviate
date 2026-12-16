package app.tiviate.ui.player

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.delay

/**
 * Focuses the target now if it is on screen and can take the focus; true when it did. Compose 1.11 only logs
 * "FocusRequester is not initialized" for a target not laid out yet (no exception), so a retry that waits for an
 * exception stops at its first try. Only for a plain focusable target: a group that hands the focus on (onEnter) may
 * answer false although a child took it.
 */
fun FocusRequester.tryFocus(): Boolean = runCatching { requestFocus(FocusDirection.Enter) }.getOrDefault(false)

/** Requests focus once the target is attached (it may take a frame after composition). */
suspend fun focusSoon(requester: FocusRequester) {
    // A panel that slides in can take a few frames longer on slow TV boxes: keep trying for about a second (PR #22).
    repeat(60) {
        if (runCatching { requester.requestFocus() }.isSuccess) return
        delay(16)
    }
}
