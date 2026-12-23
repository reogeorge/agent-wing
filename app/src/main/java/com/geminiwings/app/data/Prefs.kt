package com.geminiwings.app.data

import android.content.Context
import android.content.SharedPreferences

class Prefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString(KEY_API_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_API_KEY, value.trim()).apply()

    var model: String
        get() = prefs.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(value) = prefs.edit().putString(KEY_MODEL, value.trim().ifBlank { DEFAULT_MODEL }).apply()

    var maxSteps: Int
        get() = prefs.getInt(KEY_MAX_STEPS, DEFAULT_MAX_STEPS).coerceIn(5, 50)
        set(value) = prefs.edit().putInt(KEY_MAX_STEPS, value.coerceIn(5, 50)).apply()

    var visionMode: VisionMode
        get() = VisionMode.fromName(prefs.getString(KEY_VISION_MODE, VisionMode.AUTO.name))
        set(value) = prefs.edit().putString(KEY_VISION_MODE, value.name).apply()

    var blockedPackagesRaw: String
        get() = prefs.getString(KEY_BLOCKED_PACKAGES, DEFAULT_BLOCKED_PACKAGES)
            ?: DEFAULT_BLOCKED_PACKAGES
        set(value) = prefs.edit().putString(KEY_BLOCKED_PACKAGES, value.trim()).apply()

    var speakStatus: Boolean
        get() = prefs.getBoolean(KEY_SPEAK_STATUS, true)
        set(value) = prefs.edit().putBoolean(KEY_SPEAK_STATUS, value).apply()

    fun blockedPackageKeywords(): List<String> =
        blockedPackagesRaw
            .split(',', '\n', ';')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

    companion object {
        private const val PREFS_NAME = "gemini_wings_prefs"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_MAX_STEPS = "max_steps"
        private const val KEY_VISION_MODE = "vision_mode"
        private const val KEY_BLOCKED_PACKAGES = "blocked_packages"
        private const val KEY_SPEAK_STATUS = "speak_status"

        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_MAX_STEPS = 20
        const val DEFAULT_BLOCKED_PACKAGES =
            "bitwarden, 1password, keepass, lastpass, authenticator, " +
                "com.google.android.apps.walletnfcrel, com.google.android.apps.nbu.paisa.user, " +
                "com.phonepe.app, net.one97.paytm, com.paypal, com.chase, bank, upi, wallet"
    }
}
