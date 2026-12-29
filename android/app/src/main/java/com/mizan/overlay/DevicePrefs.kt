package com.mizan.overlay

import android.content.Context

/**
 * Local-only device secrets (never baked into public CI APKs).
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
}
