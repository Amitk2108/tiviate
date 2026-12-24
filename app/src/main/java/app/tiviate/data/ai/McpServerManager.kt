package app.tiviate.data.ai

import android.content.Context
import app.tiviate.AppGraph
import app.tiviate.data.AppSettings
import app.tiviate.data.EventLog
import app.tiviate.data.PhoneLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Live status of the local MCP / Skill (REST) server, shown in Settings → AI assistant. */
data class McpState(
    val running: Boolean = false,
    val port: Int = 0,
    val address: String? = null,
    val skillAddress: String? = null,
    val restAddress: String? = null,
    val error: String? = null,
)

/**
 * Owns the app's optional local [McpServer] lifecycle: starts it ONLY while Tiviate is in the foreground and MCP or
 * Skill/REST API is switched on with a valid fixed code (6+ digits) on Wi-Fi/Ethernet, restarts it when the port
 * changes, and stops it immediately when the app leaves the foreground, both toggles are turned off, or the fixed
 * code is cleared.
 */
class McpServerManager(
    private val graph: AppGraph,
    private val context: Context,
) {
    private val lock = Any()
    private val tools by lazy { McpTools(graph, context) }
    private var server: McpServer? = null
    private var requestedPort: Int = 0
    @Volatile private var currentCode: String? = null
    @Volatile private var allowMcp: Boolean = false
    @Volatile private var allowRest: Boolean = false

    private val _state = MutableStateFlow(McpState())
    val state: StateFlow<McpState> = _state

    fun sync(settings: AppSettings, foreground: Boolean = true) {
        synchronized(lock) {
            val prevCode = currentCode
            val code = settings.phoneFixedCode?.takeIf { it.length >= PhoneLink.MIN_FIXED_CODE }
            if (code != prevCode) {
                PhoneLink.sharedFixedCodeLockout.reset()
            }
            currentCode = code
            allowMcp = settings.mcpEnabled
            allowRest = settings.skillServerEnabled
            val wantRunning = foreground && (settings.mcpEnabled || settings.skillServerEnabled) && code != null
            if (!wantRunning) {
                stopLocked()
                return
            }
            val bindAddr = McpServer.localBindAddress()
            if (bindAddr == null) {
                stopLocked()
                return
            }
            val wantedPort = settings.mcpPort.coerceIn(McpServer.MIN_PORT, McpServer.MAX_PORT)
            val current = server
            if (current != null && current.isRunning && requestedPort == wantedPort) {
                publishState(current)
                return
            }
            stopLocked()
            val next = McpServer(
                codeProvider = { currentCode },
                tools = { tools.tools },
                callTool = { name, args -> tools.call(name, args) },
                resources = { tools.resources },
                readResource = { uri -> tools.readResource(uri) },
                mcpEnabled = { allowMcp },
                restEnabled = { allowRest },
            )
            val range = wantedPort..(wantedPort + 10).coerceAtMost(McpServer.MAX_PORT)
            if (next.start(range, bindAddress = bindAddr)) {
                server = next
                requestedPort = wantedPort
                publishState(next)
                EventLog.note("MCP", "listening on ${bindAddr.hostAddress}:${next.port}")
            } else {
                _state.value = McpState(running = false, error = "Port unavailable")
                EventLog.note("MCP", "could not start on port $wantedPort")
            }
        }
    }

    fun stop() = synchronized(lock) { stopLocked() }

    private fun publishState(s: McpServer) {
        _state.value = McpState(
            running = true,
            port = s.port,
            address = if (allowMcp) s.address() else null,
            skillAddress = if (allowRest) s.skillAddress() else null,
            restAddress = if (allowRest) s.restAddress() else null,
        )
    }

    private fun stopLocked() {
        val current = server
        if (current != null) {
            current.stop()
            EventLog.note("MCP", "stopped")
        }
        server = null
        requestedPort = 0
        _state.value = McpState()
    }
}
