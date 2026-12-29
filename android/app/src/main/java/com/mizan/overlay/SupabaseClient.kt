package com.mizan.overlay

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class SupabaseClient(
    private val baseUrl: String = BuildConfig.SUPABASE_URL.trimEnd('/'),
    private val anonKey: String = BuildConfig.SUPABASE_ANON_KEY,
) {
    private val client = HttpClients.shared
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

    fun ackSignal(signalId: Long, ownerToken: String) {
        if (!isConfigured || signalId <= 0) return
        if (ownerToken.isBlank()) throw IllegalStateException("Set your Mizan Owner Token in Device Keys first")
        val body = JSONObject()
            .put("p_signal_id", signalId)
            .put("p_owner_token", ownerToken)
            .toString()
            .toRequestBody(jsonMedia)
        val req = baseRequest("rpc/mizan_ack_signal").post(body).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Ack failed (HTTP ${resp.code})")
        }
    }

    fun logTrade(
        signalId: Long,
        outcome: String,
        ownerToken: String,
        actualEntry: Double?,
        actualExit: Double?,
        pnlUsd: Double?,
        pnlR: Double?,
        notes: String?,
    ) {
        if (!isConfigured || signalId <= 0) return
        if (ownerToken.isBlank()) throw IllegalStateException("Set your Mizan Owner Token in Device Keys first")
        val payload = JSONObject()
            .put("p_signal_id", signalId)
            .put("p_outcome", outcome)
            .put("p_owner_token", ownerToken)
            .put("p_actual_entry", actualEntry ?: JSONObject.NULL)
            .put("p_actual_exit", actualExit ?: JSONObject.NULL)
            .put("p_pnl_usd", pnlUsd ?: JSONObject.NULL)
            .put("p_pnl_r", pnlR ?: JSONObject.NULL)
            .put("p_notes", notes ?: "")
        val req = baseRequest("rpc/mizan_log_trade")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Save failed (HTTP ${resp.code})")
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

    fun updateOverlayConfig(item: TickerItem, ownerToken: String) {
        if (!isConfigured || ownerToken.isBlank()) return
        val payload = JSONObject()
            .put("p_symbol", item.symbol)
            .put("p_label", item.label)
            .put("p_type", item.assetType)
            .put("p_owner_token", ownerToken)
        val req = baseRequest("rpc/mizan_set_overlay_config")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Pin save failed (HTTP ${resp.code})")
        }
    }
}
