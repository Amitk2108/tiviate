package app.tiviate.ui.settings

import app.tiviate.ui.theme.AppTextStyle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.tiviate.data.DeviceCode
import app.tiviate.data.PollResult
import app.tiviate.data.Tracker
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.QrImage
import app.tiviate.ui.organise.DialogFrame
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Connecting Trakt or Simkl: the service's code, big, where to enter it, a QR code of that page (with the code in it
 * where the service allows), how long the code still works, and Cancel. Tiviate asks at the service's pace until the
 * viewer agreed, declined or the code ran out; closing the dialog stops asking.
 */
@Composable
internal fun TrackerConnectDialog(tracker: Tracker, onClose: () -> Unit) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    var code by remember { mutableStateOf<DeviceCode?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var left by remember { mutableLongStateOf(0L) }
    var attempt by remember { mutableIntStateOf(0) }
    val cancel = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(cancel) }
    BackHandler(onBack = onClose)
    LaunchedEffect(tracker, attempt) {
        problem = null
        code = null
        val c = try {
            graph.trackers.start(tracker)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = tf("%s gave no code: %s", tracker.label, e.message ?: e.javaClass.simpleName)
            return@LaunchedEffect
        }
        code = c
        var interval = c.intervalSec * 1000L
        while (System.currentTimeMillis() < c.expiresAtMs) {
            delay(interval)
            when (graph.trackers.poll(tracker, c)) {
                PollResult.WAITING -> Unit
                PollResult.SLOW_DOWN -> interval += 5_000 // both services ask for 5 s more
                PollResult.CONNECTED -> {
                    graph.appScope.launch { graph.trackers.pull(force = true) }
                    onClose()
                    return@LaunchedEffect
                }
                PollResult.DENIED -> { problem = t("The sign-in was declined."); code = null; return@LaunchedEffect }
                PollResult.EXPIRED -> break
                PollResult.FAILED -> { problem = tf("%s refused the sign-in. With your own client ID, check it.", tracker.label); code = null; return@LaunchedEffect }
            }
        }
        problem = t("The code ran out. Try again for a new one.")
        code = null
    }
    code?.let { c -> LaunchedEffect(c) { while (true) { left = (c.expiresAtMs - System.currentTimeMillis()).coerceAtLeast(0); delay(1_000) } } }
    DialogFrame(tf("Connect %s", tracker.label), "tracker_connect", width = 720, onDismiss = onClose) {
        val body = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize)
        val c = code
        when {
            problem != null -> Text(problem.orEmpty(), Modifier.testTag("tracker_connect_problem"), style = body)
            c == null -> Text(t("Asking for a code…"), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                QrImage(c.qrUrl, 168.dp, Modifier.testTag("tracker_connect_qr"))
                Column(Modifier.widthIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(tf("On your phone or computer, open %s and enter this code:", c.url), style = body)
                    Text(c.userCode, Modifier.testTag("tracker_connect_code"), style = AppTextStyle(color = Tokens.Cyan, fontSize = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp))
                    Text(
                        tf("Or scan the QR code. The code works for %s more.", "%d:%02d".format(left / 60_000, left / 1_000 % 60)),
                        style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (problem != null) ActionButton(t("Try again"), { attempt++ }, primary = true, tag = "tracker_connect_retry")
            // A phone or tablet can open the page itself; sign in there and come back.
            if (c != null && LocalFormFactor.current != FormFactor.TV) ActionButton(t("Open the page"), {
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(c.qrUrl))) }
            }, primary = true, tag = "tracker_connect_open")
            ActionButton(t("Cancel"), onClose, Modifier.focusRequester(cancel), tag = "tracker_connect_cancel")
        }
    }
}
