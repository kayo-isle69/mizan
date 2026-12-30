package com.mizan.overlay

import android.content.Context
import org.json.JSONArray

/**
 * Local device secrets, pinned watchlist, and thread-safe cached price triggers
 * (never baked into public CI APKs).
 */
class DevicePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("mizan_device_prefs", Context.MODE_PRIVATE)

    var ownerToken: String
        get() = prefs.getString("owner_token", "")?.trim() ?: ""
        set(value) {
            prefs.edit().putString("owner_token", value.trim()).apply()
        }

    var finnhubApiKey: String
        get() = prefs.getString("finnhub_api_key", "")?.trim() ?: ""
        set(value) {
            prefs.edit().putString("finnhub_api_key", value.trim()).apply()
        }

    var lastSelectedSymbol: String
        get() = prefs.getString("last_selected_symbol", "XAUTUSDT") ?: "XAUTUSDT"
        set(value) {
            prefs.edit().putString("last_selected_symbol", value).apply()
        }

    var pinnedWatchlist: List<TickerItem>
        get() = synchronized(prefsLock) {
            val raw = prefs.getString("pinned_watchlist_json", null)
            if (raw.isNullOrBlank()) return WatchlistDefaults.items
            return try {
                val arr = JSONArray(raw)
                val list = List(arr.length()) { idx -> TickerItem.fromJson(arr.getJSONObject(idx)) }
                if (list.isEmpty()) WatchlistDefaults.items else list
            } catch (_: Exception) {
                WatchlistDefaults.items
            }
        }
        set(value) = synchronized(prefsLock) {
            val arr = JSONArray()
            value.forEach { arr.put(it.toJson()) }
            prefs.edit().putString("pinned_watchlist_json", arr.toString()).apply()
        }

    fun isPinned(symbol: String): Boolean =
        pinnedWatchlist.any { it.symbol.equals(symbol, true) }

    fun togglePinned(item: TickerItem): Boolean = synchronized(prefsLock) {
        val current = pinnedWatchlist.toMutableList()
        val idx = current.indexOfFirst { it.symbol.equals(item.symbol, true) }
        return if (idx >= 0) {
            if (current.size > 1) current.removeAt(idx)
            pinnedWatchlist = current
            false
        } else {
            current.add(0, item)
            pinnedWatchlist = current
            true
        }
    }

    var localTriggers: List<PriceTrigger>
        get() = synchronized(triggerLock) { readTriggersLocked() }
        set(value) = synchronized(triggerLock) { writeTriggersLocked(value) }

    private fun readTriggersLocked(): List<PriceTrigger> {
        val raw = prefs.getString("local_price_triggers_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { idx -> PriceTrigger.fromJson(arr.getJSONObject(idx)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeTriggersLocked(value: List<PriceTrigger>) {
        val arr = JSONArray()
        value.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("local_price_triggers_json", arr.toString()).apply()
    }

    fun upsertLocalTrigger(trigger: PriceTrigger) = synchronized(triggerLock) {
        val list = readTriggersLocked().toMutableList()
        val idx = list.indexOfFirst { it.id == trigger.id }
        if (idx >= 0) list[idx] = trigger else list.add(0, trigger)
        writeTriggersLocked(list)
    }

    fun removeLocalTrigger(triggerId: Long) = synchronized(triggerLock) {
        writeTriggersLocked(readTriggersLocked().filterNot { it.id == triggerId })
    }

    /**
     * Atomically merges freshly fetched remote triggers with any local-only (negative ID)
     * triggers and preserves locally observed TOUCH baselines without clobbering concurrent writes.
     */
    fun mergeRemoteTriggers(remote: List<PriceTrigger>): List<PriceTrigger> = synchronized(triggerLock) {
        val existing = readTriggersLocked()
        val existingById = existing.associateBy { it.id }
        val localOnly = existing.filter { it.id < 0 }
        val mergedRemote = remote.map { r ->
            val prev = existingById[r.id]
            if (r.anchorPrice == null && prev != null && prev.armingGeneration == r.armingGeneration && prev.anchorPrice != null) {
                r.copy(anchorPrice = prev.anchorPrice)
            } else {
                r
            }
        }
        val merged = mergedRemote + localOnly
        writeTriggersLocked(merged)
        merged
    }

    fun hasNotifiedReceipt(triggerId: Long, generation: Int): Boolean = synchronized(triggerLock) {
        val key = "$triggerId:$generation"
        val set = prefs.getStringSet("notified_trigger_receipts", emptySet()) ?: emptySet()
        set.contains(key)
    }

    fun markNotifiedReceipt(triggerId: Long, generation: Int) = synchronized(triggerLock) {
        val key = "$triggerId:$generation"
        val cur = (prefs.getStringSet("notified_trigger_receipts", emptySet()) ?: emptySet()).toMutableSet()
        cur.add(key)
        // Bound stored receipts to most recent 500 entries
        val trimmed = if (cur.size > 500) cur.toList().takeLast(500).toSet() else cur
        prefs.edit().putStringSet("notified_trigger_receipts", trimmed).apply()
    }

    companion object {
        private val prefsLock = Any()
        private val triggerLock = Any()
    }
}
