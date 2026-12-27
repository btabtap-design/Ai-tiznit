package com.metaai.localchat

import org.json.JSONArray
import org.json.JSONObject

data class ChatMessage(
    val role: String, // "user" | "assistant" | "error"
    val text: String,
    val raw: String = ""
)

data class AppSettings(
    val mode: String = "metaai", // "metaai" | "ig"
    val aiName: String = "مساعدي الخاص",
    val systemPrompt: String = "أنت مساعد ذكي ودود ومباشر. أجب بالعربية بوضوح وباختصار مفيد.",
    val includeSystem: Boolean = true,
    val includeHistory: Boolean = false,
    val proxy: String = "",
    val docId: String = "",
    val metaEndpoint: String = "/api/graphql",
    val requestFormat: String = "form", // "form" | "json"
    val igHost: String = "ig", // "ig" | "www"
    val variablesTemplate: String = "{\n  \"prompt\": \"{{PROMPT}}\"\n}",
    val extraHeaders: String = "{}",
    val responsePath: String = "",
    val darkMode: Boolean = true
)

class ConfigRepository(private val store: SecureStore) {

    companion object {
        private const val K_SETTINGS = "settings_json"
        private const val K_HISTORY = "chat_history_json"
        private const val K_DARK = "dark_mode"

        private const val S_FRL = "frl_access_token"
        private const val S_ABRA = "abra_access_token"
        private const val S_ACCOUNT_ID = "meta_account_id"
        private const val S_ECTO1 = "ecto1_token"
        private const val S_META_COOKIES = "meta_cookies_json"
        private const val S_IG_SESSION = "ig_sessionid"
        private const val S_IG_CSRF = "ig_csrf"

        const val DEFAULT_VARS_TEMPLATE = "{\n  \"prompt\": \"{{PROMPT}}\"\n}"
    }

    fun isDarkMode(): Boolean = store.getBoolean(K_DARK, true)

    fun setDarkMode(dark: Boolean) = store.putBoolean(K_DARK, dark)

    fun loadSettings(): AppSettings {
        val raw = store.getPlain(K_SETTINGS, "")
        val dark = isDarkMode()
        if (raw.isBlank()) {
            return AppSettings(darkMode = dark)
        }
        return try {
            val obj = JSONObject(raw)
            AppSettings(
                mode = obj.optString("mode", "metaai").ifBlank { "metaai" },
                aiName = obj.optString("aiName", "مساعدي الخاص").ifBlank { "مساعدي الخاص" },
                systemPrompt = obj.optString(
                    "systemPrompt",
                    "أنت مساعد ذكي ودود ومباشر. أجب بالعربية بوضوح وباختصار مفيد."
                ),
                includeSystem = obj.optBoolean("includeSystem", true),
                includeHistory = obj.optBoolean("includeHistory", false),
                proxy = if (obj.isNull("proxy")) "" else obj.optString("proxy", ""),
                docId = if (obj.isNull("docId")) "" else obj.optString("docId", ""),
                metaEndpoint = obj.optString("metaEndpoint", "/api/graphql").ifBlank { "/api/graphql" },
                requestFormat = obj.optString("requestFormat", "form").ifBlank { "form" },
                igHost = obj.optString("igHost", "ig").ifBlank { "ig" },
                variablesTemplate = obj.optString("variablesTemplate", DEFAULT_VARS_TEMPLATE)
                    .ifBlank { DEFAULT_VARS_TEMPLATE },
                extraHeaders = obj.optString("extraHeaders", "{}").ifBlank { "{}" },
                responsePath = if (obj.isNull("responsePath")) "" else obj.optString("responsePath", ""),
                darkMode = dark
            )
        } catch (_: Exception) {
            AppSettings(darkMode = dark)
        }
    }

    fun saveSettings(s: AppSettings) {
        val obj = JSONObject().apply {
            put("mode", s.mode)
            put("aiName", s.aiName)
            put("systemPrompt", s.systemPrompt)
            put("includeSystem", s.includeSystem)
            put("includeHistory", s.includeHistory)
            put("proxy", s.proxy)
            put("docId", s.docId)
            put("metaEndpoint", s.metaEndpoint)
            put("requestFormat", s.requestFormat)
            put("igHost", s.igHost)
            put("variablesTemplate", s.variablesTemplate)
            put("extraHeaders", s.extraHeaders)
            put("responsePath", s.responsePath)
        }
        store.putPlain(K_SETTINGS, obj.toString())
        store.putBoolean(K_DARK, s.darkMode)
    }

    fun loadHistory(): MutableList<ChatMessage> {
        val list = mutableListOf<ChatMessage>()
        val raw = store.getPlain(K_HISTORY, "")
        if (raw.isBlank()) return list
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    ChatMessage(
                        role = obj.optString("role", "assistant"),
                        text = obj.optString("text", ""),
                        raw = obj.optString("raw", "")
                    )
                )
            }
        } catch (_: Exception) {
            return mutableListOf()
        }
        return list
    }

    fun saveHistory(messages: List<ChatMessage>) {
        val trimmed = if (messages.size > 100) messages.takeLast(100) else messages
        val arr = JSONArray()
        for (m in trimmed) {
            arr.put(JSONObject().apply {
                put("role", m.role)
                put("text", m.text)
                put("raw", m.raw)
            })
        }
        store.putPlain(K_HISTORY, arr.toString())
    }

    // Secrets
    var frlToken: String
        get() = store.getSecret(S_FRL)
        set(value) = store.putSecret(S_FRL, value)

    var abraToken: String
        get() = store.getSecret(S_ABRA)
        set(value) = store.putSecret(S_ABRA, value)

    var metaAccountId: String
        get() = store.getPlain(S_ACCOUNT_ID, "")
        set(value) = store.putPlain(S_ACCOUNT_ID, value)

    var ecto1Token: String
        get() = store.getSecret(S_ECTO1)
        set(value) = store.putSecret(S_ECTO1, value)

    var igSessionId: String
        get() = store.getSecret(S_IG_SESSION)
        set(value) = store.putSecret(S_IG_SESSION, value)

    var igCsrf: String
        get() = store.getSecret(S_IG_CSRF)
        set(value) = store.putSecret(S_IG_CSRF, value)

    fun loadMetaCookies(): MutableMap<String, String> {
        val map = mutableMapOf<String, String>()
        val raw = store.getSecret(S_META_COOKIES)
        if (raw.isBlank()) return map
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k, "")
            }
        } catch (_: Exception) {
            // ignore corrupted data
        }
        return map
    }

    fun saveMetaCookies(cookies: Map<String, String>) {
        val obj = JSONObject()
        for ((k, v) in cookies) {
            if (v.isNotEmpty()) obj.put(k, v)
        }
        store.putSecret(S_META_COOKIES, obj.toString())
    }

    fun hasEctoSess(): Boolean = loadMetaCookies().containsKey("ecto_1_sess")

    fun clearMetaSession() {
        store.removeSecret(S_FRL)
        store.removeSecret(S_ABRA)
        store.removeSecret(S_ECTO1)
        store.removeSecret(S_META_COOKIES)
        store.putPlain(S_ACCOUNT_ID, "")
    }

    fun clearIgSecrets() {
        store.removeSecret(S_IG_SESSION)
        store.removeSecret(S_IG_CSRF)
    }
}
