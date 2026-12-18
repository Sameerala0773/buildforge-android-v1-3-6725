package com.buildforge.app.core

import android.content.Context
import com.buildforge.app.model.DeviceFlowState
import com.buildforge.app.model.WebAuthState

object AppPrefs {
    private const val PREFS = "buildforge_prefs"
    private const val WEBAUTH = "buildforge_webauth"
    private const val CACHE = "buildforge_cache"

    private const val KEY_LANG = "lang"
    private const val KEY_FILTER = "projects_filter"
    private const val KEY_NOTIF_ASKED = "notif_perm_asked"
    private const val KEY_CLIENT_ID = "oauth_client_id"
    private const val KEY_USERNAME = "github_username"

    private const val KEY_DF_DEVICE_CODE = "df_device_code"
    private const val KEY_DF_USER_CODE = "df_user_code"
    private const val KEY_DF_VERIFICATION_URI = "df_verification_uri"
    private const val KEY_DF_INTERVAL = "df_interval"
    private const val KEY_DF_EXPIRES_AT = "df_expires_at"

    private const val KEY_WA_STATE = "state"
    private const val KEY_WA_VERIFIER = "verifier"

    fun saveClientId(context: Context, clientId: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CLIENT_ID, clientId.trim()).apply()
    }

    fun getClientId(context: Context): String {
        return context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CLIENT_ID, "") ?: ""
    }

    fun saveUsername(context: Context, username: String?) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_USERNAME, username).apply()
    }

    fun getUsername(context: Context): String? {
        return context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_USERNAME, null)
    }

    fun getLang(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.getString(KEY_LANG, "ar") == "en") "en" else "ar"
    }

    fun saveLang(context: Context, lang: String) {
        val normalized = if (lang == "en") "en" else "ar"
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LANG, normalized).apply()
    }

    fun getProjectsFilter(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.getString(KEY_FILTER, "app_only") == "all") "all" else "app_only"
    }

    fun saveProjectsFilter(context: Context, mode: String) {
        val normalized = if (mode == "all") "all" else "app_only"
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_FILTER, normalized).apply()
    }

    fun wasNotifPermissionAsked(context: Context): Boolean {
        return context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_NOTIF_ASKED, false)
    }

    fun markNotifPermissionAsked(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_NOTIF_ASKED, true).apply()
    }

    fun saveDeviceFlow(context: Context, state: DeviceFlowState) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_DF_DEVICE_CODE, state.deviceCode)
            .putString(KEY_DF_USER_CODE, state.userCode)
            .putString(KEY_DF_VERIFICATION_URI, state.verificationUri)
            .putInt(KEY_DF_INTERVAL, state.intervalSeconds)
            .putLong(KEY_DF_EXPIRES_AT, state.expiresAtMs)
            .apply()
    }

    fun getDeviceFlow(context: Context): DeviceFlowState? {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val deviceCode = p.getString(KEY_DF_DEVICE_CODE, null) ?: return null
        val userCode = p.getString(KEY_DF_USER_CODE, null) ?: return null
        val expiresAt = p.getLong(KEY_DF_EXPIRES_AT, 0L)
        if (deviceCode.isEmpty() || userCode.isEmpty() || expiresAt <= 0L) return null
        return DeviceFlowState(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUri = p.getString(KEY_DF_VERIFICATION_URI, "https://github.com/login/device")
                ?: "https://github.com/login/device",
            intervalSeconds = p.getInt(KEY_DF_INTERVAL, 5),
            expiresAtMs = expiresAt
        )
    }

    fun clearDeviceFlow(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_DF_DEVICE_CODE)
            .remove(KEY_DF_USER_CODE)
            .remove(KEY_DF_VERIFICATION_URI)
            .remove(KEY_DF_INTERVAL)
            .remove(KEY_DF_EXPIRES_AT)
            .apply()
    }

    fun saveWebAuth(context: Context, state: WebAuthState) {
        context.applicationContext.getSharedPreferences(WEBAUTH, Context.MODE_PRIVATE).edit()
            .putString(KEY_WA_STATE, state.state)
            .putString(KEY_WA_VERIFIER, state.verifier)
            .apply()
    }

    fun getWebAuth(context: Context): WebAuthState? {
        val p = context.applicationContext.getSharedPreferences(WEBAUTH, Context.MODE_PRIVATE)
        val state = p.getString(KEY_WA_STATE, null) ?: return null
        val verifier = p.getString(KEY_WA_VERIFIER, null) ?: return null
        if (state.isEmpty() || verifier.isEmpty()) return null
        return WebAuthState(state, verifier)
    }

    fun clearWebAuth(context: Context) {
        context.applicationContext.getSharedPreferences(WEBAUTH, Context.MODE_PRIVATE)
            .edit().clear().apply()
    }

    fun cachePut(context: Context, key: String, value: String) {
        context.applicationContext.getSharedPreferences(CACHE, Context.MODE_PRIVATE)
            .edit().putString(key, value).apply()
    }

    fun cacheGet(context: Context, key: String): String? {
        return context.applicationContext.getSharedPreferences(CACHE, Context.MODE_PRIVATE)
            .getString(key, null)
    }

    fun cacheClear(context: Context) {
        context.applicationContext.getSharedPreferences(CACHE, Context.MODE_PRIVATE)
            .edit().clear().apply()
    }
}
