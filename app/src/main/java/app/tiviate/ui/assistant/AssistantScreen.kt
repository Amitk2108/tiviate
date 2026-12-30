package app.tiviate.ui.assistant

import androidx.compose.foundation.border
import app.tiviate.ui.theme.backdrop
import app.tiviate.ui.theme.AppTextStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tiviate.data.ai.AiService
import app.tiviate.data.ai.Assistant
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.launch

/**
 * "Ask Tiviate": a conversation with the AI assistant ([Assistant]). The viewer types, speaks (where the device has
 * speech recognition) or picks a suggestion; each answer can carry Undo (a setting it changed), Open it (a setting it
 * explained) and Report. Asking goes on on the app's scope, so leaving the screen doesn't lose the answer.
 */
@Composable
fun AssistantScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val tv = LocalFormFactor.current == FormFactor.TV
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val assistant = graph.assistant
    val turns by assistant.turns.collectAsStateWithLifecycle()
    val working by assistant.working.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    val handedOver = remember { AssistantDraft.take() }
    var asking by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var phone by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    val list = rememberLazyListState()
    val ready = settings.aiService != AiService.OFF && (!settings.aiService.needsKey || !settings.aiKey.isNullOrBlank())

    LaunchedEffect(Unit) { focusSoon(field) }
    LaunchedEffect(turns.size, asking) { val last = turns.size + (if (asking != null) 1 else 0); if (last > 0) list.animateScrollToItem(last) }
    LaunchedEffect(note) { if (note != null) { kotlinx.coroutines.delay(3_000); note = null } }

    fun go(screen: Screen) {
        if (nav.current != Screen.Assistant) return // the viewer went elsewhere meanwhile
        if (screen == Screen.Player) nav.replaceAll(Screen.Player) else nav.push(screen)
    }

    fun send(question: String) {
        val q = question.trim()
        if (q.isEmpty() || asking != null) return
        text = ""
        asking = q
        graph.appScope.launch {
            val turn = assistant.ask(q, onScreen = "Ask Tiviate", device = if (tv) "a TV" else "a phone or tablet")
            asking = null
            turn.effects.filterIsInstance<Assistant.Effect.Go>().lastOrNull()?.let { go(it.screen) }
            // Picture-in-picture: the channel fullscreen, then the activity shrinks it.
            if (Assistant.Effect.Pip in turn.effects && nav.current == Screen.Assistant) {
                nav.replaceAll(Screen.Player)
                kotlinx.coroutines.delay(400)
                (context as? app.tiviate.MainActivity)?.enterPip()
            }
        }
    }

    // A question handed over from Search is asked at once (or waits in the box until the assistant is set up).
    LaunchedEffect(Unit) { if (handedOver.isNotBlank()) { if (ready) send(handedOver) else text = handedOver } }

    val speech = remember {
        android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    }
    val canSpeak = remember { context.packageManager.resolveActivity(speech, 0) != null }
    val listen = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { send(it) }
    }

    Column(
        Modifier.fillMaxSize().backdrop().padding(horizontal = if (tv) Tokens.SafeMargin * 2 else 16.dp).testTag("assistant_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(top = if (tv) 28.dp else 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            app.tiviate.ui.components.ScreenTitle(
                Icons.Rounded.AutoAwesome, t("Ask Tiviate"), Modifier.weight(1f),
                hint = if (ready) settings.aiService.label + "  ·  " + (settings.aiModel ?: settings.aiService.defaultModel ?: t("Choose one")) else null,
            )
            // TVs: questions typed or spoken on the phone (Fire TV keeps its microphone for Alexa).
            if (tv && ready) ActionButton(if (phone) t("Hide") else t("Type on your phone"), { phone = !phone }, tag = "assistant_phone")
            if (turns.isNotEmpty() && asking == null) ActionButton(t("New conversation"), { assistant.newConversation() }, tag = "assistant_new")
        }
        if (!ready) {
            SetUp { app.tiviate.ui.settings.settingsOpenSection("AI assistant"); nav.push(Screen.Settings) }
            return@Column
        }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        LazyColumn(
            Modifier.weight(1f).fillMaxHeight(), state = list,
            // The padding inside the scroll, so focus rings at its edges aren't cut off.
            contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (turns.isEmpty() && asking == null) item { Suggestions(tv, ::send) }
            items(turns) { turn ->
                TurnView(
                    turn,
                    onUndo = { c -> graph.appScope.launch { assistant.undo(c) } },
                    onUndoOther = { u -> graph.appScope.launch { assistant.undo(u) } },
                    onOpen = { s -> app.tiviate.ui.settings.settingsOpenSection(s.section, s.id); nav.push(Screen.Settings) },
                    onSettings = { app.tiviate.ui.settings.settingsOpenSection("AI assistant"); nav.push(Screen.Settings) },
                    onPickModel = { app.tiviate.ui.settings.settingsPickModel(); nav.push(Screen.Settings) },
                    onProblemReport = {
                        graph.appScope.launch {
                            note = runCatching {
                                val n = app.tiviate.data.Reports.send(context, graph.http, "report", "[Ask Tiviate] playback problem\nQ: ${turn.question}\nA: ${turn.answer}")
                                tf("Sent, report number %d. Mention it when you write about the problem.", n)
                            }.getOrElse { e -> tf("Couldn't send the report: %s", e.message.orEmpty()) }
                        }
                    },
                    onReport = {
                        graph.appScope.launch {
                            note = runCatching {
                                val n = app.tiviate.data.Reports.send(
                                    context, graph.http, "report",
                                    "[Ask Tiviate] ${settings.aiService.name} ${settings.aiModel ?: settings.aiService.defaultModel}\nQ: ${turn.question}\nA: ${turn.answer.ifEmpty { turn.error?.detail.orEmpty() }}",
                                )
                                tf("Sent, report number %d. Mention it when you write about the problem.", n)
                            }.getOrElse { e -> tf("Couldn't send the report: %s", e.message.orEmpty()) }
                        }
                    },
                )
            }
            asking?.let { q ->
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Question(q)
                        Text(working ?: t("Thinking…"), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = 15.sp), modifier = Modifier.testTag("assistant_working"))
                    }
                }
            }
        }
        if (phone) {
            app.tiviate.ui.components.PhonePanel(
                app.tiviate.data.PhoneLink.Form.ASK, onReceive = {}, modifier = Modifier.width(420.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                onAsk = { fields ->
                    when (fields["action"]) {
                        "ask" -> {
                            val q = fields["q"].orEmpty().take(1_000)
                            asking = q
                            val turn = assistant.ask(q, onScreen = "the phone, while the TV shows Ask Tiviate", device = "a TV, asked from a phone")
                            asking = null
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                turn.effects.filterIsInstance<Assistant.Effect.Go>().lastOrNull()?.let { go(it.screen) }
                            }
                            org.json.JSONObject().put("answer", turn.error?.let { app.tiviate.ui.settings.aiProblem(it) } ?: turn.answer.ifEmpty { t("Done.") }).toString()
                        }
                        else -> """{"ok":true}"""
                    }
                },
            )
        }
        }
        note?.let { Text(it, style = AppTextStyle(color = Tokens.Cyan, fontSize = 14.sp)) }
        Row(Modifier.fillMaxWidth().padding(bottom = if (tv) 24.dp else 12.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // In a box of its own: on touch screens the field fills its parent's width, which pushed Ask off the row.
            Box(Modifier.weight(1f)) {
                TvTextField(
                    t("Ask Tiviate"), text, { text = it }, Modifier.focusRequester(field), tag = "assistant_field",
                    hint = t("Play the news, what films are on tonight, make the subtitles bigger…"),
                    keyboardType = KeyboardType.Text, imeAction = ImeAction.Search, onSearch = { send(text) }, clearable = true,
                )
            }
            if (canSpeak) {
                FocusSurface(
                    onClick = { runCatching { listen.launch(speech) } },
                    modifier = Modifier.size(46.dp).testTag("assistant_mic"), shape = CircleShape, container = Tokens.Surface, edge = Tokens.TileEdge,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Mic, contentDescription = t("Voice search"), tint = Tokens.Text) }
                }
            }
            ActionButton(t("Ask"), { send(text) }, primary = true, tag = "assistant_send")
        }
    }
}

/** Text Search hands over when the viewer moves from Search to the assistant. */
object AssistantDraft {
    @Volatile private var draft: String = ""
    fun set(text: String) { draft = text }
    fun take(): String = draft.also { draft = "" }
}

@Composable
private fun SetUp(onSetUp: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Tokens.Surface, RoundedCornerShape(24.dp)).border(1.dp, Tokens.TileEdge, RoundedCornerShape(24.dp)).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(t("Talk to Tiviate in your own words"), style = AppTextStyle(color = Tokens.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold))
        Text(
            t("Ask Tiviate in your own words: play a channel, find what's on, record, change a setting, or ask how something works and why a channel won't play. It uses your own AI key, so each question costs a little on that AI account."),
            style = AppTextStyle(color = Tokens.TextSecondary, fontSize = 15.sp, lineHeight = 21.sp),
        )
        ActionButton(t("Set up the AI assistant"), onSetUp, primary = true, tag = "assistant_setup")
    }
}

@Composable
private fun Suggestions(tv: Boolean, onPick: (String) -> Unit) {
    val ideas = listOf(
        t("What's on now?") to Icons.Rounded.Schedule,
        t("Play the news") to Icons.Rounded.LiveTv,
        t("What films are on tonight?") to Icons.Rounded.Movie,
        t("Make the subtitles bigger") to Icons.Rounded.Subtitles,
        t("How do I hide a group?") to Icons.Rounded.VisibilityOff,
        t("Why isn't this channel playing?") to Icons.Rounded.Build,
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(t("Try:"), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = 15.sp))
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ideas.forEachIndexed { i, (idea, icon) -> ActionButton(idea, { onPick(idea) }, tag = "assistant_idea_$i", icon = icon) }
        }
    }
}

@Composable
private fun Question(q: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Text(
            q, style = AppTextStyle(color = Tokens.Background, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold),
            modifier = Modifier.widthIn(max = 640.dp).background(Tokens.Cyan, RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)).padding(horizontal = 18.dp, vertical = 11.dp),
        )
    }
}

@Composable
private fun TurnView(
    turn: Assistant.Turn,
    onUndo: (Assistant.Effect.Changed) -> Unit,
    onUndoOther: (Assistant.Effect.Undoable) -> Unit,
    onOpen: (Assistant.Effect.ShowSetting) -> Unit,
    onSettings: () -> Unit,
    onPickModel: () -> Unit,
    onReport: () -> Unit,
    onProblemReport: () -> Unit,
) {
    var problemSent by remember(turn) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("assistant_turn")) {
        Question(turn.question)
        val error = turn.error
        val card = RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)
        Row(
            Modifier.widthIn(max = 820.dp).fillMaxWidth().background(Tokens.Surface, card).border(1.dp, if (error != null) Tokens.Danger.copy(alpha = 0.5f) else Tokens.TileEdge, card).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = if (error != null) Tokens.Danger else Tokens.Cyan, modifier = Modifier.padding(top = 3.dp).size(20.dp))
            Text(
                if (error != null) app.tiviate.ui.settings.aiProblem(error) else turn.answer.ifEmpty { t("Done.") },
                style = AppTextStyle(color = if (error != null) Tokens.Danger else Tokens.Text, fontSize = 17.sp, lineHeight = 24.sp),
                modifier = Modifier.weight(1f).testTag("assistant_answer"),
            )
        }
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            turn.effects.forEach { e ->
                when (e) {
                    is Assistant.Effect.Changed -> ActionButton(
                        if (e.undone) tf("Undone: %s", t(e.label)) else tf("Undo: %s", t(e.label)),
                        { if (!e.undone) onUndo(e) }, tag = "assistant_undo",
                    )
                    is Assistant.Effect.ShowSetting -> ActionButton(tf("Open: %s", t(e.label)), { onOpen(e) }, tag = "assistant_open")
                    is Assistant.Effect.Undoable -> ActionButton(
                        if (e.undone) tf("Undone: %s", e.label) else tf("Undo: %s", e.label),
                        { if (!e.undone) onUndoOther(e) }, tag = "assistant_undo_other",
                    )
                    // A playback problem: the developer gets Tiviate's log (the same report as Settings → About sends).
                    Assistant.Effect.OfferReport -> if (turn.effects.none { it is Assistant.Effect.ReportSent }) {
                        ActionButton(
                            if (problemSent) t("Sending…") else t("Send a report to the developer"),
                            { if (!problemSent) { problemSent = true; onProblemReport() } }, primary = true, tag = "assistant_problem_report",
                        )
                    }
                    is Assistant.Effect.ReportSent -> Text(
                        tf("Sent, report number %d. Mention it when you write about the problem.", e.number),
                        style = AppTextStyle(color = Tokens.Cyan, fontSize = 15.sp), modifier = Modifier.testTag("assistant_report_sent"),
                    )
                    else -> Unit
                }
            }
            if (error?.kind == app.tiviate.data.ai.AiException.Kind.MODEL) {
                ActionButton(t("Choose another model"), onPickModel, primary = true, tag = "assistant_pick_model")
            } else if (error?.kind == app.tiviate.data.ai.AiException.Kind.KEY || error?.kind == app.tiviate.data.ai.AiException.Kind.CREDIT) {
                ActionButton(t("AI assistant settings"), onSettings, tag = "assistant_fix")
            }
            // Google Play asks AI answers to be reportable; it also tells the developer what went wrong (a playback
            // problem has its own report button above, with the same log).
            if (Assistant.Effect.OfferReport !in turn.effects) ActionButton(t("Report this answer"), onReport, tag = "assistant_report")
        }
        Spacer(Modifier.size(2.dp))
    }
}
