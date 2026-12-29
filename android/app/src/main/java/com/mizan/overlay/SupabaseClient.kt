package com.mizan.overlay

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class SupabaseClient(
    private val baseUrl: String = BuildConfig.SUPABASE_URL.trimEnd('/'),
    private val anonKey: String = BuildConfig.SUPABASE_ANON_KEY,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && anonKey.isNotBlank()

    private fun baseRequest(path: String): Request.Builder =
        Request.Builder()
            .url("$baseUrl/rest/v1/$path")
            .header("apikey", anonKey)
            .header("Authorization", "Bearer $anonKey")
            .header("Content-Type", "application/json")

    fun fetchRecentSignals(limit: Int = 100): List<Signal> {
        if (!isConfigured) return emptyList()
        val req = baseRequest("mizan_signals?order=created_at.desc&limit=$limit").get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
            val arr = JSONArray(resp.body?.string() ?: "[]")
            return List(arr.length()) { idx -> Signal.fromJson(arr.getJSONObject(idx)) }
        }
    }

    fun ackSignal(signalId: Long) {
        if (!isConfigured || signalId <= 0) return
        val body = JSONObject().put("p_signal_id", signalId).toString().toRequestBody(jsonMedia)
        val req = baseRequest("rpc/mizan_ack_signal").post(body).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("ack failed: HTTP ${resp.code}")
        }
    }

    fun logTrade(
        signalId: Long,
        outcome: String,
        actualEntry: Double?,
        actualExit: Double?,
        pnlUsd: Double?,
        pnlR: Double?,
        notes: String?,
    ) {
        if (!isConfigured || signalId <= 0) return
        val payload = JSONObject()
            .put("p_signal_id", signalId)
            .put("p_outcome", outcome)
            .put("p_actual_entry", actualEntry ?: JSONObject.NULL)
            .put("p_actual_exit", actualExit ?: JSONObject.NULL)
            .put("p_pnl_usd", pnlUsd ?: JSONObject.NULL)
            .put("p_pnl_r", pnlR ?: JSONObject.NULL)
            .put("p_notes", notes ?: "")
        val req = baseRequest("rpc/mizan_log_trade")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("logTrade failed: HTTP ${resp.code}")
        }
    }

    fun fetchOverlayConfig(): TickerItem? {
        if (!isConfigured) return null
        val req = baseRequest("mizan_overlay_config?id=eq.1&limit=1").get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val arr = JSONArray(resp.body?.string() ?: "[]")
            if (arr.length() == 0) return null
            val row = arr.getJSONObject(0)
            return TickerItem(
                symbol = row.optString("pinned_symbol", "XAUTUSDT"),
                label = row.optString("pinned_label", "GOLD"),
                assetType = row.optString("pinned_type", "gold"),
            )
        }
    }

    fun updateOverlayConfig(item: TickerItem) {
        if (!isConfigured) return
        val payload = JSONObject()
            .put("pinned_symbol", item.symbol)
            .put("pinned_label", item.label)
            .put("pinned_type", item.assetType)
        val req = baseRequest("mizan_overlay_config?id=eq.1")
            .patch(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { }
    }
}
