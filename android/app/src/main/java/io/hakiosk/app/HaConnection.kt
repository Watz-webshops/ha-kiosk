package io.hakiosk.app

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/** Keeps the websocket to Home Assistant open, reconnecting with backoff. */
class HaConnection(
    private val context: android.content.Context,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val onConnected: () -> Unit,
    private val onCommand: suspend (Protocol.Incoming.Command) -> Unit,
) {
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()

    private var socket: WebSocket? = null
    private var authed = false
    private var stopped = false
    private var backoffMs = 2_000L
    private var reconnectJob: Job? = null
    private var failures = 0

    fun start() {
        stopped = false
        connect()
    }

    fun stop() {
        stopped = true
        reconnectJob?.cancel()
        socket?.close(1000, null)
        socket = null
    }

    fun send(text: String): Boolean = authed && socket?.send(text) == true

    private fun connect() {
        if (stopped || !prefs.paired) return
        Bus.connection.value = "Verbinden…"
        val req = Request.Builder().url(Protocol.wsUrl(prefs.haUrl)).build()
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(Protocol.auth(prefs.deviceId, prefs.token))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                when (val msg = Protocol.parse(text)) {
                    Protocol.Incoming.AuthOk -> {
                        authed = true
                        backoffMs = 2_000L
                        failures = 0
                        Bus.connection.value = "Verbonden"
                        scope.launch { onConnected() }
                    }
                    Protocol.Incoming.AuthInvalid -> {
                        // Token revoked (device removed in HA): stop until re-paired.
                        Bus.connection.value = "Koppeling ongeldig: koppel opnieuw"
                        stopped = true
                    }
                    is Protocol.Incoming.Command -> scope.launch { onCommand(msg) }
                    Protocol.Incoming.Unknown -> Unit
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(webSocket)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "websocket failure: ${t.message}")
                failures++
                // Name not found (homeassistant.local), or HA moved to another IP: look for it on the network.
                if (t is java.net.UnknownHostException || failures >= 3) {
                    scope.launch {
                        if (HaDiscovery.recover(context, prefs)) {
                            backoffMs = 2_000L
                            Bus.ui.tryEmit(UiCommand.SettingsChanged(dashboardChanged = true))
                        }
                    }
                }
                lost(webSocket)
            }
        })
    }

    private fun lost(ws: WebSocket) {
        if (ws !== socket) return
        authed = false
        socket = null
        if (stopped) return
        Bus.connection.value = "Geen verbinding, opnieuw over ${backoffMs / 1000}s"
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
            connect()
        }
    }

    companion object { private const val TAG = "HaConnection" }
}
