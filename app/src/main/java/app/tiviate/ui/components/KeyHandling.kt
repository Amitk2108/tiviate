package app.tiviate.ui.components

import android.view.KeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class KeyAction { None, Short, Long }

/**
 * Turns a key's down/repeat/up events into a single short or long press. Remotes send repeated
 * ACTION_DOWN events while a button is held; the long press fires once the hold passes [thresholdMs].
 */
class LongPressDetector(private val thresholdMs: Long = 500) {
    private var downAt = -1L
    private var longFired = false

    fun onKey(event: KeyEvent): KeyAction = when (event.action) {
        KeyEvent.ACTION_DOWN -> {
            if (event.repeatCount == 0) {
                downAt = event.eventTime
                longFired = false
                KeyAction.None
            } else if (!longFired && downAt >= 0 && event.eventTime - downAt >= thresholdMs) {
                longFired = true
                KeyAction.Long
            } else {
                KeyAction.None
            }
        }
        KeyEvent.ACTION_UP -> {
            val wasDown = downAt >= 0
            downAt = -1L
            if (wasDown && !longFired) KeyAction.Short else KeyAction.None
        }
        else -> KeyAction.None
    }
}

/**
 * Steps while Up/Down is held, faster the longer it is held — the same pace the timeshift panel
 * uses. The remote's own key repeats are ignored (feed only non-repeat ACTION_DOWNs to [start];
 * ACTION_UP stops), because their uneven timing makes long scrolls stutter while a single press
 * must stay one step.
 */
class HoldStepper(private val step: (Int) -> Unit) {
    private var job: Job? = null

    fun start(delta: Int, scope: CoroutineScope) {
        step(delta)
        job?.cancel()
        job = scope.launch {
            delay(450)
            var every = 150L
            while (true) {
                step(delta)
                delay(every)
                every = (every * 3 / 4).coerceAtLeast(55)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
