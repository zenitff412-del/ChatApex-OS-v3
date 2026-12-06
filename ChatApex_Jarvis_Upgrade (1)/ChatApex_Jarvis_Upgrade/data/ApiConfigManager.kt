package com.chatapex.os.data

import android.content.Context
import android.content.SharedPreferences

class ApiConfigManager(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("chatapex_jarvis_prefs", Context.MODE_PRIVATE)

    var activeProvider: String
        get() = prefs.getString("active_provider", "GROQ") ?: "GROQ"
        set(value) = prefs.edit().putString("active_provider", value).apply()

    var groqApiKey: String
        get() = prefs.getString("groq_api_key", "") ?: ""
        set(value) = prefs.edit().putString("groq_api_key", value.trim()).apply()

    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    var openRouterApiKey: String
        get() = prefs.getString("openrouter_api_key", "") ?: ""
        set(value) = prefs.edit().putString("openrouter_api_key", value.trim()).apply()

    var selectedModel: String
        get() = prefs.getString("selected_model", "llama-3.3-70b-versatile") ?: "llama-3.3-70b-versatile"
        set(value) = prefs.edit().putString("selected_model", value).apply()

    var muteMicBeep: Boolean
        get() = prefs.getBoolean("mute_mic_beep", true)
        set(value) = prefs.edit().putBoolean("mute_mic_beep", value).apply()

    var alwaysActiveBg: Boolean
        get() = prefs.getBoolean("always_active_bg", true)
        set(value) = prefs.edit().putBoolean("always_active_bg", value).apply()

    var voiceSpeed: Float
        get() = prefs.getFloat("voice_speed", 1.18f)
        set(value) = prefs.edit().putFloat("voice_speed", value).apply()

    var useGroqWhisper: Boolean
        get() = prefs.getBoolean("use_groq_whisper", false)
        set(value) = prefs.edit().putBoolean("use_groq_whisper", value).apply()
}
