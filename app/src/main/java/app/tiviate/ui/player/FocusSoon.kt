package app.tiviate.ui.player

import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.delay

/** Requests focus once the target is attached (it may take a frame after composition). */
suspend fun focusSoon(requester: FocusRequester) {
    // A panel that slides in can take a few frames longer on slow TV boxes: keep trying for about a second (PR #22).
    repeat(60) {
        if (runCatching { requester.requestFocus() }.isSuccess) return
        delay(16)
    }
}
