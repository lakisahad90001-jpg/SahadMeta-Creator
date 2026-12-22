package com.sahad.metacreator

import android.content.Context

object ApiConfigStore {
    const val DEFAULT_BASE_URL = "https://tempmailapi.io.vn/public_api.php"
    const val DEFAULT_API_KEY = "tm_01a61035e3dc9611297b0137899cc10aeb33e45b253327de"

    private var initialized = false
    private lateinit var appCtx: Context

    var baseUrl: String = DEFAULT_BASE_URL
    var apiKey: String = DEFAULT_API_KEY
    var customCreateUrl: String = ""
    var customListUrl: String = ""
    var customReadUrl: String = ""
    var useBackupFallback: Boolean = true

    @Synchronized
    fun init(ctx: Context) {
        if (initialized) return
        appCtx = ctx.applicationContext
        initialized = true
        val p = appCtx.getSharedPreferences("email_api_prefs", Context.MODE_PRIVATE)
        baseUrl = p.getString("base_url", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_BASE_URL
        apiKey = p.getString("api_key", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_API_KEY
        customCreateUrl = p.getString("custom_create", "") ?: ""
        customListUrl = p.getString("custom_list", "") ?: ""
        customReadUrl = p.getString("custom_read", "") ?: ""
        useBackupFallback = p.getBoolean("use_backup", true)
    }

    @Synchronized
    fun save(
        base: String,
        key: String,
        cCreate: String,
        cList: String,
        cRead: String,
        backup: Boolean
    ) {
        baseUrl = base.trim().ifBlank { DEFAULT_BASE_URL }
        apiKey = key.trim().ifBlank { DEFAULT_API_KEY }
        customCreateUrl = cCreate.trim()
        customListUrl = cList.trim()
        customReadUrl = cRead.trim()
        useBackupFallback = backup
        if (!initialized) return
        appCtx.getSharedPreferences("email_api_prefs", Context.MODE_PRIVATE).edit()
            .putString("base_url", baseUrl)
            .putString("api_key", apiKey)
            .putString("custom_create", customCreateUrl)
            .putString("custom_list", customListUrl)
            .putString("custom_read", customReadUrl)
            .putBoolean("use_backup", useBackupFallback)
            .apply()
    }

    @Synchronized
    fun resetDefaults() {
        save(DEFAULT_BASE_URL, DEFAULT_API_KEY, "", "", "", true)
    }
}
