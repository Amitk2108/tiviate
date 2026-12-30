package app.tiviate.ui.components

import app.tiviate.ui.theme.AppTextStyle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.data.update.WhatsNew
import app.tiviate.ui.organise.DialogFrame
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens

/** After an update: what this version brings, in a few lines. OK (or Back) closes it; it can be turned off for good. */
@Composable
fun WhatsNewDialog(version: String, items: List<WhatsNew.Item>, onClose: () -> Unit, onTurnOff: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }
    BackHandler(onBack = onClose)
    DialogFrame(tf("What's new in Tiviate %s", version), "whats_new", width = 720, onDismiss = onClose) {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items.forEach { item ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(t(item.title), style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Bold))
                    if (item.text.isNotEmpty()) Text(t(item.text), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton(t("OK"), onClose, Modifier.focusRequester(first), primary = true, tag = "whats_new_ok")
            ActionButton(t("Don't show this after updates"), onTurnOff, tag = "whats_new_off")
        }
    }
}
