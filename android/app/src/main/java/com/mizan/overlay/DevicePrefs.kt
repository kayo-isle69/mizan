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
        set(value) = synchronized(prefsLock) {
            prefs.edit().putString("owner_token", value.trim()).apply()
        }

    var finnhubApiKey: String
        get() = prefs.getString("finnhub_api_key", "")?.trim() ?: ""
        set(value) = synchronized(prefsLock) {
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
            if (current.size > 1) {
                current.removeAt(idx)
                pinnedWatchlist = current
                bumpLocalProfileRevisionLocked()
            }
            false
        } else {
            if (current.size >= MAX_WISHLIST_SIZE) return false
            current.add(0, item)
            pinnedWatchlist = current
            bumpLocalProfileRevisionLocked()
            true
        }
    }

    fun addToWishlist(item: TickerItem): Boolean = synchronized(prefsLock) {
        val current = pinnedWatchlist.toMutableList()
        if (current.any { it.symbol.equals(item.symbol, true) }) return false
        if (current.size >= MAX_WISHLIST_SIZE) return false
        current.add(0, item)
        pinnedWatchlist = current
        bumpLocalProfileRevisionLocked()
        true
    }

    fun removeFromWishlist(symbol: String): Boolean = synchronized(prefsLock) {
        val current = pinnedWatchlist.toMutableList()
        if (current.size <= 1) return false
        val removed = current.removeAll { it.symbol.equals(symbol, true) }
        if (removed) {
            pinnedWatchlist = current
            bumpLocalProfileRevisionLocked()
        }
        removed
    }

    fun replaceWishlist(items: List<TickerItem>, markLocalDirty: Boolean = false) = synchronized(prefsLock) {
        if (items.isNotEmpty()) {
            pinnedWatchlist = items.take(MAX_WISHLIST_SIZE)
            if (markLocalDirty) bumpLocalProfileRevisionLocked()
        }
    }

    fun resetDefaultWishlist() = synchronized(prefsLock) {
        pinnedWatchlist = WatchlistDefaults.items
        bumpLocalProfileRevisionLocked()
    }

    fun saveDeviceKeys(newOwnerToken: String, newFinnhubKey: String) = synchronized(prefsLock) {
        prefs.edit()
            .putString("owner_token", newOwnerToken.trim())
            .putString("finnhub_api_key", newFinnhubKey.trim())
            .apply()
        bumpLocalProfileRevisionLocked()
    }

    val localProfileRevision: Long
        get() = synchronized(prefsLock) { prefs.getLong("local_profile_rev", 0L) }

    val syncedProfileRevision: Long
        get() = synchronized(prefsLock) { prefs.getLong("synced_profile_rev", 0L) }

    val hasPendingCloudUpload: Boolean
        get() = synchronized(prefsLock) {
            prefs.getLong("local_profile_rev", 0L) > prefs.getLong("synced_profile_rev", 0L)
        }

    private fun bumpLocalProfileRevisionLocked(): Long {
        val next = prefs.getLong("local_profile_rev", 0L) + 1L
        prefs.edit().putLong("local_profile_rev", next).apply()
        return next
    }

    fun markProfileSynced(revision: Long, syncedAtLabel: String) = synchronized(prefsLock) {
        val prev = prefs.getLong("synced_profile_rev", 0L)
        val updated = maxOf(prev, revision)
        prefs.edit()
            .putLong("synced_profile_rev", updated)
            .putString("last_cloud_sync_at", syncedAtLabel)
            .apply()
    }

    /**
     * Atomically applies a fetched cloud profile ONLY if both authGeneration and localProfileRevision
     * still match what was captured before the network pull (preventing cross-account or stale-pull clobber).
     */
    fun applyRemoteProfileIfCurrent(
        remote: CloudProfile,
        expectedAuthGen: Long,
        expectedLocalRev: Long,
        syncedAtLabel: String,
    ): Boolean = synchronized(prefsLock) {
        if (prefs.getLong("auth_generation", 0L) != expectedAuthGen) return false
        if (prefs.getLong("local_profile_rev", 0L) != expectedLocalRev) return false
        val editor = prefs.edit()
        if (remote.wishlist.isNotEmpty()) {
            val arr = JSONArray()
            remote.wishlist.take(MAX_WISHLIST_SIZE).forEach { arr.put(it.toJson()) }
            editor.putString("pinned_watchlist_json", arr.toString())
        }
        if (remote.ownerToken.isNotBlank()) {
            editor.putString("owner_token", remote.ownerToken.trim())
        }
        if (remote.finnhubApiKey.isNotBlank()) {
            editor.putString("finnhub_api_key", remote.finnhubApiKey.trim())
        }
        editor.putLong("synced_profile_rev", expectedLocalRev)
        editor.putString("last_cloud_sync_at", syncedAtLabel)
        editor.apply()
        true
    }

    // --- Supabase Account Auth Session (synced wishlist & device keys) ---
    val isSignedIn: Boolean
        get() = loadAuthSession() != null

    val authEmail: String
        get() = prefs.getString("auth_email", "")?.trim() ?: ""

    val authGeneration: Long
        get() = synchronized(prefsLock) { prefs.getLong("auth_generation", 0L) }

    var lastCloudSyncAt: String
        get() = prefs.getString("last_cloud_sync_at", "") ?: ""
        set(value) = synchronized(prefsLock) {
            prefs.edit().putString("last_cloud_sync_at", value).apply()
        }

    fun saveAuthSession(session: AuthSession): Long = synchronized(prefsLock) {
        val nextGen = prefs.getLong("auth_generation", 0L) + 1L
        prefs.edit()
            .putString("auth_access_token", session.accessToken)
            .putString("auth_refresh_token", session.refreshToken)
            .putLong("auth_expires_at", session.expiresAtEpochSec)
            .putString("auth_user_id", session.userId)
            .putString("auth_email", session.email)
            .putLong("auth_generation", nextGen)
            .apply()
        nextGen
    }

    /** Atomically loads current session together with its authGeneration token. */
    fun loadAuthSessionWithGeneration(): Pair<AuthSession, Long>? = synchronized(prefsLock) {
        val session = loadAuthSessionLocked() ?: return null
        session to prefs.getLong("auth_generation", 0L)
    }

    /** Persists a refreshed token ONLY if the authGeneration has not changed during the network call. */
    fun saveRefreshedSessionIfCurrent(session: AuthSession, expectedGeneration: Long): Boolean =
        synchronized(prefsLock) {
            if (prefs.getLong("auth_generation", 0L) != expectedGeneration) return false
            prefs.edit()
                .putString("auth_access_token", session.accessToken)
                .putString("auth_refresh_token", session.refreshToken)
                .putLong("auth_expires_at", session.expiresAtEpochSec)
                .putString("auth_user_id", session.userId)
                .putString("auth_email", session.email)
                .apply()
            true
        }

    fun loadAuthSession(): AuthSession? = synchronized(prefsLock) { loadAuthSessionLocked() }

    private fun loadAuthSessionLocked(): AuthSession? {
        val access = prefs.getString("auth_access_token", "")?.trim().orEmpty()
        val refresh = prefs.getString("auth_refresh_token", "")?.trim().orEmpty()
        val uid = prefs.getString("auth_user_id", "")?.trim().orEmpty()
        if (access.isBlank() || refresh.isBlank() || uid.isBlank()) return null
        return AuthSession(
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochSec = prefs.getLong("auth_expires_at", 0L),
            userId = uid,
            email = prefs.getString("auth_email", "")?.trim().orEmpty(),
        )
    }

    fun clearAuthSession() = synchronized(prefsLock) {
        val nextGen = prefs.getLong("auth_generation", 0L) + 1L
        prefs.edit()
            .remove("auth_access_token")
            .remove("auth_refresh_token")
            .remove("auth_expires_at")
            .remove("auth_user_id")
            .remove("auth_email")
            .remove("last_cloud_sync_at")
            .putLong("auth_generation", nextGen)
            .apply()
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
        const val MAX_WISHLIST_SIZE = 100
        private val prefsLock = Any()
        private val triggerLock = Any()
    }
}
