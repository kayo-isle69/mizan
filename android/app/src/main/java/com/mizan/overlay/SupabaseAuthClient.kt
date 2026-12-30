package com.mizan.overlay

import android.net.Uri
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class AuthSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSec: Long,
    val userId: String,
    val email: String,
)

sealed class SignUpOutcome {
    data class SignedIn(val session: AuthSession) : SignUpOutcome()
    data class NeedsEmailConfirmation(val email: String) : SignUpOutcome()
}

data class CloudProfile(
    val wishlist: List<TickerItem>,
    val ownerToken: String,
    val finnhubApiKey: String,
    val updatedAt: String = "",
)

/**
 * Lightweight Supabase GoTrue Auth + authenticated mizan_user_profiles client over OkHttp3.
 * Avoids heavy SDK dependencies while keeping private per-user RLS (auth.uid() = user_id).
 */
class SupabaseAuthClient(
    private val baseUrl: String = BuildConfig.SUPABASE_URL.trimEnd('/'),
    private val anonKey: String = BuildConfig.SUPABASE_ANON_KEY,
) {
    private val client = HttpClients.shared
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && anonKey.isNotBlank()

    private fun parseError(raw: String?, code: Int): String {
        if (!raw.isNullOrBlank()) {
            try {
                val obj = JSONObject(raw)
                val msg = obj.optString("error_description")
                    .ifBlank { obj.optString("msg") }
                    .ifBlank { obj.optString("message") }
                    .ifBlank { obj.optString("error") }
                if (msg.isNotBlank()) return msg
            } catch (_: Exception) {
            }
        }
        return "Auth request failed (HTTP $code)"
    }

    private fun parseSession(obj: JSONObject, fallbackEmail: String = ""): AuthSession? {
        val access = obj.optString("access_token", "").trim()
        val refresh = obj.optString("refresh_token", "").trim()
        if (access.isBlank() || refresh.isBlank()) return null
        val userObj = obj.optJSONObject("user")
        val uid = userObj?.optString("id", "")?.trim().orEmpty()
        if (uid.isBlank()) return null
        val email = userObj?.optString("email", "")?.trim().orEmpty().ifBlank { fallbackEmail }
        val expiresAt = obj.optLong("expires_at", 0L).let { exp ->
            if (exp > 0L) exp else (System.currentTimeMillis() / 1000L) + obj.optLong("expires_in", 3600L)
        }
        return AuthSession(
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochSec = expiresAt,
            userId = uid,
            email = email,
        )
    }

    fun signUp(email: String, password: String): SignUpOutcome {
        if (!isConfigured) throw IllegalStateException("Supabase is not configured in this build")
        val cleanEmail = email.trim()
        val body = JSONObject()
            .put("email", cleanEmail)
            .put("password", password)
            .toString()
            .toRequestBody(jsonMedia)
        val req = Request.Builder()
            .url("$baseUrl/auth/v1/signup")
            .header("apikey", anonKey)
            .header("Authorization", "Bearer $anonKey")
            .header("Content-Type", "application/json")
            .post(body)
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string()
            if (!resp.isSuccessful) throw RuntimeException(parseError(raw, resp.code))
            val obj = JSONObject(raw ?: "{}")
            val session = parseSession(obj, cleanEmail)
            return if (session != null) {
                SignUpOutcome.SignedIn(session)
            } else {
                SignUpOutcome.NeedsEmailConfirmation(cleanEmail)
            }
        }
    }

    fun signIn(email: String, password: String): AuthSession {
        if (!isConfigured) throw IllegalStateException("Supabase is not configured in this build")
        val cleanEmail = email.trim()
        val body = JSONObject()
            .put("email", cleanEmail)
            .put("password", password)
            .toString()
            .toRequestBody(jsonMedia)
        val req = Request.Builder()
            .url("$baseUrl/auth/v1/token?grant_type=password")
            .header("apikey", anonKey)
            .header("Authorization", "Bearer $anonKey")
            .header("Content-Type", "application/json")
            .post(body)
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string()
            if (!resp.isSuccessful) throw RuntimeException(parseError(raw, resp.code))
            val obj = JSONObject(raw ?: "{}")
            return parseSession(obj, cleanEmail)
                ?: throw RuntimeException("Sign-in succeeded but no session token was returned")
        }
    }

    fun refreshSession(refreshToken: String, fallbackEmail: String = ""): AuthSession {
        if (!isConfigured) throw IllegalStateException("Supabase is not configured")
        val body = JSONObject()
            .put("refresh_token", refreshToken)
            .toString()
            .toRequestBody(jsonMedia)
        val req = Request.Builder()
            .url("$baseUrl/auth/v1/token?grant_type=refresh_token")
            .header("apikey", anonKey)
            .header("Authorization", "Bearer $anonKey")
            .header("Content-Type", "application/json")
            .post(body)
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string()
            if (!resp.isSuccessful) throw RuntimeException(parseError(raw, resp.code))
            val obj = JSONObject(raw ?: "{}")
            return parseSession(obj, fallbackEmail)
                ?: throw RuntimeException("Session refresh returned no token")
        }
    }

    fun signOut(accessToken: String) {
        if (!isConfigured || accessToken.isBlank()) return
        val req = Request.Builder()
            .url("$baseUrl/auth/v1/logout")
            .header("apikey", anonKey)
            .header("Authorization", "Bearer $accessToken")
            .post("{}".toRequestBody(jsonMedia))
            .build()
        try {
            client.newCall(req).execute().use { _ -> }
        } catch (_: Exception) {
        }
    }

    /**
     * Returns a valid non-expired session with its authGeneration, refreshing and persisting
     * rotated tokens ONLY if the account generation did not change while the refresh was in flight.
     */
    fun ensureFreshSessionWithGeneration(prefs: DevicePrefs): Pair<AuthSession, Long>? {
        val (current, gen) = prefs.loadAuthSessionWithGeneration() ?: return null
        val nowSec = System.currentTimeMillis() / 1000L
        if (current.expiresAtEpochSec > nowSec + 60L) return current to gen
        val refreshed = refreshSession(current.refreshToken, current.email)
        val saved = prefs.saveRefreshedSessionIfCurrent(refreshed, gen)
        return if (saved) refreshed to gen else null
    }

    fun ensureFreshSession(prefs: DevicePrefs): AuthSession? =
        ensureFreshSessionWithGeneration(prefs)?.first

    fun fetchProfile(session: AuthSession): CloudProfile? {
        if (!isConfigured) return null
        val encUid = Uri.encode(session.userId)
        val req = Request.Builder()
            .url("$baseUrl/rest/v1/mizan_user_profiles?user_id=eq.$encUid&limit=1")
            .header("apikey", anonKey)
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("Content-Type", "application/json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string()
            if (!resp.isSuccessful) throw RuntimeException(parseError(raw, resp.code))
            val arr = JSONArray(raw ?: "[]")
            if (arr.length() == 0) return null
            val row = arr.getJSONObject(0)
            val wlArr = row.optJSONArray("wishlist") ?: JSONArray()
            val wishlist = mutableListOf<TickerItem>()
            for (i in 0 until wlArr.length()) {
                wlArr.optJSONObject(i)?.let { wishlist.add(TickerItem.fromJson(it)) }
            }
            return CloudProfile(
                wishlist = wishlist,
                ownerToken = row.optString("owner_token", "").trim(),
                finnhubApiKey = row.optString("finnhub_api_key", "").trim(),
                updatedAt = row.optString("updated_at", ""),
            )
        }
    }

    fun upsertProfile(session: AuthSession, profile: CloudProfile) {
        if (!isConfigured) throw IllegalStateException("Supabase is not configured")
        val wlArr = JSONArray()
        profile.wishlist.forEach { wlArr.put(it.toJson()) }
        val payload = JSONObject()
            .put("user_id", session.userId)
            .put("wishlist", wlArr)
            .put("owner_token", profile.ownerToken.trim())
            .put("finnhub_api_key", profile.finnhubApiKey.trim())
            .put("updated_at", java.time.Instant.now().toString())
        val req = Request.Builder()
            .url("$baseUrl/rest/v1/mizan_user_profiles?on_conflict=user_id")
            .header("apikey", anonKey)
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("Content-Type", "application/json")
            .header("Prefer", "resolution=merge-duplicates,return=minimal")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException(parseError(resp.body?.string(), resp.code))
            }
        }
    }
}
