package com.mizan.overlay

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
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
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val running = AtomicBoolean(false)
    private val refCounter = AtomicInteger(1)
    private var ws: WebSocket? = null
    private var reconnectDelayMs = 2_000L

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
        mainHandler.removeCallbacksAndMessages(null)
        ws?.close(1000, "Service stopped")
        ws = null
    }

    private fun connect() {
        if (!running.get()) return
        val wsBase = BuildConfig.SUPABASE_URL
            .trimEnd('/')
            .replace("https://", "wss://")
            .replace("http://", "ws://")
        val url = "$wsBase/realtime/v1/websocket?apikey=${BuildConfig.SUPABASE_ANON_KEY}&vsn=1.0.0"

        onStatusChange("Connecting…")
        val req = Request.Builder().url(url).build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                reconnectDelayMs = 2_000L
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
                mainHandler.post { onStatusChange("Realtime Live") }
                mainHandler.removeCallbacks(heartbeatRunnable)
                mainHandler.postDelayed(heartbeatRunnable, 25_000L)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val root = JSONObject(text)
                    if (root.optString("event") != "postgres_changes") return
                    val data = root.optJSONObject("payload")?.optJSONObject("data") ?: return
                    if (data.optString("type").uppercase() != "INSERT") return
                    val record = data.optJSONObject("record") ?: return
                    val signal = Signal.fromJson(record)
                    mainHandler.post { onSignal(signal) }
                } catch (_: Exception) {
                    // Ignore non-signal frames cleanly.
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scheduleReconnect("Closed ($code)")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scheduleReconnect("Offline")
            }
        })
    }

    private fun scheduleReconnect(label: String) {
        mainHandler.removeCallbacks(heartbeatRunnable)
        if (!running.get()) return
        mainHandler.post { onStatusChange(label) }
        val delay = reconnectDelayMs
        reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(30_000L)
        mainHandler.postDelayed({ connect() }, delay)
    }
}
