package com.mizan.overlay

import android.os.Handler
import android.os.Looper
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight Supabase Realtime Phoenix WebSocket subscriber for public.mizan_signals INSERTs.
 */
class SupabaseListener(
    private val onSignal: (Signal) -> Unit,
    private val onStatusChange: (String) -> Unit = {},
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = HttpClients.websocket
    private val lock = Any()

    private val running = AtomicBoolean(false)
    private val refCounter = AtomicInteger(1)
    @Volatile
    private var ws: WebSocket? = null
    private var reconnectDelayMs = 2_000L

    private val reconnectRunnable = Runnable { connect() }

    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            if (!running.get()) return
            val hb = JSONObject()
                .put("topic", "phoenix")
                .put("event", "heartbeat")
                .put("payload", JSONObject())
                .put("ref", refCounter.getAndIncrement().toString())
            ws?.send(hb.toString())
            mainHandler.postDelayed(this, 25_000L)
        }
    }

    fun start() {
        if (BuildConfig.SUPABASE_URL.isBlank() || BuildConfig.SUPABASE_ANON_KEY.isBlank()) {
            onStatusChange("Supabase keys missing")
            return
        }
        if (!running.compareAndSet(false, true)) return
        connect()
    }

    fun stop() {
        running.set(false)
        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.removeCallbacks(reconnectRunnable)
        synchronized(lock) {
            ws?.close(1000, "Service stopped")
            ws = null
        }
    }

    private fun connect() {
        if (!running.get()) return
        val wsBase = BuildConfig.SUPABASE_URL
            .trimEnd('/')
            .replace("https://", "wss://")
            .replace("http://", "ws://")
        val url = "$wsBase/realtime/v1/websocket?apikey=${BuildConfig.SUPABASE_ANON_KEY}&vsn=1.0.0"

        mainHandler.post { onStatusChange("Connecting…") }
        val req = Request.Builder().url(url).build()

        synchronized(lock) {
            ws?.cancel()
            ws = client.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (webSocket !== ws) return
                    synchronized(lock) { reconnectDelayMs = 2_000L }
                    val pgChange = JSONObject()
                        .put("event", "INSERT")
                        .put("schema", "public")
                        .put("table", "mizan_signals")
                    val config = JSONObject()
                        .put("broadcast", JSONObject().put("self", false))
                        .put("presence", JSONObject().put("key", ""))
                        .put("postgres_changes", JSONArray().put(pgChange))
                    val joinMsg = JSONObject()
                        .put("topic", "realtime:mizan-signals")
                        .put("event", "phx_join")
                        .put(
                            "payload",
                            JSONObject()
                                .put("config", config)
                                .put("access_token", BuildConfig.SUPABASE_ANON_KEY),
                        )
                        .put("ref", refCounter.getAndIncrement().toString())
                    webSocket.send(joinMsg.toString())
                    mainHandler.removeCallbacks(heartbeatRunnable)
                    mainHandler.postDelayed(heartbeatRunnable, 25_000L)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (webSocket !== ws) return
                    try {
                        val root = JSONObject(text)
                        val event = root.optString("event")
                        when (event) {
                            "phx_reply" -> {
                                val status = root.optJSONObject("payload")?.optString("status")
                                if (root.optString("topic") == "realtime:mizan-signals") {
                                    if (status == "ok") {
                                        mainHandler.post { onStatusChange("Realtime Live") }
                                    } else {
                                        webSocket.close(1011, "Join rejected")
                                        scheduleReconnect(webSocket, "Join error")
                                    }
                                }
                            }
                            "phx_error" -> {
                                webSocket.close(1011, "Channel error")
                                scheduleReconnect(webSocket, "Channel error")
                            }
                            "postgres_changes" -> {
                                val data = root.optJSONObject("payload")?.optJSONObject("data") ?: return
                                if (data.optString("type").uppercase() != "INSERT") return
                                val record = data.optJSONObject("record") ?: return
                                val signal = Signal.fromJson(record)
                                mainHandler.post { onSignal(signal) }
                            }
                        }
                    } catch (_: Exception) {
                        // Ignore non-signal frames cleanly.
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    scheduleReconnect(webSocket, "Closed ($code)")
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    scheduleReconnect(webSocket, "Offline")
                }
            })
        }
    }

    private fun scheduleReconnect(source: WebSocket, label: String) {
        if (source !== ws || !running.get()) return
        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.post { onStatusChange(label) }
        val delay = synchronized(lock) {
            val d = reconnectDelayMs
            reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(30_000L)
            d
        }
        mainHandler.postDelayed(reconnectRunnable, delay)
    }
}
