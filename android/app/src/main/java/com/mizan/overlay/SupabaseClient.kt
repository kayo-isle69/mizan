package com.mizan.overlay

import android.net.Uri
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

    fun fetchActiveSetup(symbol: String): ActiveSetup? {
        if (!isConfigured) return null
        val enc = Uri.encode(symbol.uppercase())
        val req = baseRequest("mizan_active_setups?symbol=eq.$enc&limit=1").get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val arr = JSONArray(resp.body?.string() ?: "[]")
            if (arr.length() == 0) return null
            return ActiveSetup.fromJson(arr.getJSONObject(0))
        }
    }

    fun ackSignal(signalId: Long, ownerToken: String) {
        if (!isConfigured || signalId <= 0) return
        if (ownerToken.isBlank()) throw IllegalStateException("Set your Mizan Owner Token in Settings -> Device Keys first")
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
        if (ownerToken.isBlank()) throw IllegalStateException("Set your Mizan Owner Token in Settings -> Device Keys first")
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

    fun fetchSyncedWatchlist(): List<TickerItem> {
        if (!isConfigured) return emptyList()
        val req = baseRequest("mizan_overlay_config?id=eq.1&select=watchlist&limit=1").get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val arr = JSONArray(resp.body?.string() ?: "[]")
            if (arr.length() == 0) return emptyList()
            val wl = arr.getJSONObject(0).optJSONArray("watchlist") ?: return emptyList()
            val out = mutableListOf<TickerItem>()
            for (i in 0 until wl.length()) {
                wl.optJSONObject(i)?.let { out.add(TickerItem.fromJson(it)) }
            }
            return out
        }
    }

    fun updateWatchlist(items: List<TickerItem>, ownerToken: String) {
        if (!isConfigured || ownerToken.isBlank()) return
        if (items.size > DevicePrefs.MAX_WISHLIST_SIZE) {
            throw IllegalArgumentException("Wishlist exceeds maximum of ${DevicePrefs.MAX_WISHLIST_SIZE} assets")
        }
        val wlArr = JSONArray()
        items.forEach { wlArr.put(it.toJson()) }
        val payload = JSONObject()
            .put("p_watchlist", wlArr)
            .put("p_owner_token", ownerToken)
        val req = baseRequest("rpc/mizan_set_watchlist")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Watchlist sync failed (HTTP ${resp.code})")
        }
    }

    // --- Multi-asset price triggers ---
    fun fetchPriceTriggers(): List<PriceTrigger> {
        if (!isConfigured) return emptyList()
        val active = mutableListOf<PriceTrigger>()
        val pageSize = 1000
        var offset = 0
        var hasMore = true
        while (hasMore) {
            val req = baseRequest(
                "mizan_price_triggers?active=eq.true&order=created_at.desc&limit=$pageSize&offset=$offset",
            ).get().build()
            val count = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                val arr = JSONArray(resp.body?.string() ?: "[]")
                for (i in 0 until arr.length()) {
                    active.add(PriceTrigger.fromJson(arr.getJSONObject(i)))
                }
                arr.length()
            }
            if (count < pageSize) {
                hasMore = false
            } else {
                offset += pageSize
            }
        }
        val history = mutableListOf<PriceTrigger>()
        val histReq = baseRequest(
            "mizan_price_triggers?active=eq.false&order=triggered_at.desc&limit=50",
        ).get().build()
        client.newCall(histReq).execute().use { resp ->
            if (resp.isSuccessful) {
                val arr = JSONArray(resp.body?.string() ?: "[]")
                for (i in 0 until arr.length()) {
                    history.add(PriceTrigger.fromJson(arr.getJSONObject(i)))
                }
            }
        }
        return active + history
    }

    fun createPriceTrigger(
        ownerToken: String,
        symbol: String,
        label: String,
        assetType: String,
        direction: String,
        targetPrice: Double,
        anchorPrice: Double?,
        note: String,
    ): PriceTrigger {
        if (!isConfigured) throw IllegalStateException("Supabase not configured")
        if (ownerToken.isBlank()) throw IllegalStateException("Set Owner Token in Settings to sync triggers")
        val payload = JSONObject()
            .put("p_owner_token", ownerToken)
            .put("p_symbol", symbol.uppercase())
            .put("p_label", label.uppercase())
            .put("p_asset_type", assetType.lowercase())
            .put("p_direction", direction.uppercase())
            .put("p_target_price", targetPrice)
            .put("p_anchor_price", anchorPrice ?: JSONObject.NULL)
            .put("p_note", note.trim())
        val req = baseRequest("rpc/mizan_create_price_trigger")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Create trigger failed (HTTP ${resp.code})")
            return PriceTrigger.fromJson(JSONObject(resp.body?.string() ?: "{}"))
        }
    }

    fun deletePriceTrigger(ownerToken: String, triggerId: Long) {
        if (!isConfigured || triggerId <= 0 || ownerToken.isBlank()) return
        val payload = JSONObject()
            .put("p_owner_token", ownerToken)
            .put("p_trigger_id", triggerId)
        val req = baseRequest("rpc/mizan_delete_price_trigger")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Delete trigger failed (HTTP ${resp.code})")
        }
    }

    fun firePriceTrigger(
        ownerToken: String,
        triggerId: Long,
        triggeredPrice: Double,
        expectedGeneration: Int? = null,
    ): PriceTrigger? {
        if (!isConfigured || triggerId <= 0 || ownerToken.isBlank()) return null
        val payload = JSONObject()
            .put("p_owner_token", ownerToken)
            .put("p_trigger_id", triggerId)
            .put("p_triggered_price", triggeredPrice)
            .put("p_expected_generation", expectedGeneration ?: JSONObject.NULL)
            .put("p_mark_notify_pending", false)
        val req = baseRequest("rpc/mizan_fire_price_trigger")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val raw = resp.body?.string() ?: return null
            val arr = JSONArray(raw)
            return if (arr.length() > 0) PriceTrigger.fromJson(arr.getJSONObject(0)) else null
        }
    }

    fun rearmPriceTrigger(ownerToken: String, triggerId: Long, anchorPrice: Double?): PriceTrigger {
        if (!isConfigured || ownerToken.isBlank()) throw IllegalStateException("Owner Token required")
        val payload = JSONObject()
            .put("p_owner_token", ownerToken)
            .put("p_trigger_id", triggerId)
            .put("p_anchor_price", anchorPrice ?: JSONObject.NULL)
        val req = baseRequest("rpc/mizan_rearm_price_trigger")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Re-arm failed (HTTP ${resp.code})")
            return PriceTrigger.fromJson(JSONObject(resp.body?.string() ?: "{}"))
        }
    }
}
