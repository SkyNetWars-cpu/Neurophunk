package com.example.core

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

private val Context.dataStore by preferencesDataStore(name = "nexus_settings")

@Serializable
enum class ThemeMode { SYSTEM, DARK, LIGHT }

@Serializable
enum class InferenceBackendMode { AUTO, LOCAL_GGUF, EXTERNAL_SERVER }

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val activeProjectId: String = "default_project",
    val activeSessionId: String = "",
    val activeModelId: String = "",
    val activeProfileId: String = "profile_general",
    val backendMode: InferenceBackendMode = InferenceBackendMode.AUTO,
    val compressionThreshold: Float = 0.75f,
    val keepRecentMessages: Int = 6,
    val autoMemorySaver: Boolean = true,
    val maxMemoryUsageRatio: Float = 0.80f,
    val ttsSpeed: Float = 1.0f,
    val externalServerUrl: String = "http://192.168.1.100:8080",
    val externalServerModel: String = "local-model",
    val searchApiEndpoint: String = "",
    val silentResearchMaxPages: Int = 5,
    val silentResearchMaxDepth: Int = 1,
    val silentResearchDelayMs: Long = 1200L,
    val modelRoutingEnabled: Boolean = true,
)

class SettingsStore(private val context: Context) {
    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ACTIVE_PROJECT_ID = stringPreferencesKey("active_project_id")
        val ACTIVE_SESSION_ID = stringPreferencesKey("active_session_id")
        val ACTIVE_MODEL_ID = stringPreferencesKey("active_model_id")
        val ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")
        val BACKEND_MODE = stringPreferencesKey("backend_mode")
        val COMPRESSION_THRESHOLD = floatPreferencesKey("compression_threshold")
        val KEEP_RECENT = intPreferencesKey("keep_recent_messages")
        val AUTO_MEMORY_SAVER = booleanPreferencesKey("auto_memory_saver")
        val TTS_SPEED = floatPreferencesKey("tts_speed")
        val EXTERNAL_SERVER_URL = stringPreferencesKey("external_server_url")
        val EXTERNAL_SERVER_MODEL = stringPreferencesKey("external_server_model")
        val SEARCH_API_ENDPOINT = stringPreferencesKey("search_api_endpoint")
        val SILENT_MAX_PAGES = intPreferencesKey("silent_max_pages")
        val SILENT_MAX_DEPTH = intPreferencesKey("silent_max_depth")
        val MODEL_ROUTING = booleanPreferencesKey("model_routing_enabled")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            themeMode = runCatching {
                ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name)
            }.getOrDefault(ThemeMode.DARK),
            activeProjectId = prefs[Keys.ACTIVE_PROJECT_ID] ?: "default_project",
            activeSessionId = prefs[Keys.ACTIVE_SESSION_ID] ?: "",
            activeModelId = prefs[Keys.ACTIVE_MODEL_ID] ?: "",
            activeProfileId = prefs[Keys.ACTIVE_PROFILE_ID] ?: "profile_general",
            backendMode = runCatching {
                InferenceBackendMode.valueOf(prefs[Keys.BACKEND_MODE] ?: InferenceBackendMode.AUTO.name)
            }.getOrDefault(InferenceBackendMode.AUTO),
            compressionThreshold = (prefs[Keys.COMPRESSION_THRESHOLD] ?: 0.75f).coerceIn(0.45f, 0.92f),
            keepRecentMessages = (prefs[Keys.KEEP_RECENT] ?: 6).coerceIn(2, 20),
            autoMemorySaver = prefs[Keys.AUTO_MEMORY_SAVER] ?: true,
            ttsSpeed = (prefs[Keys.TTS_SPEED] ?: 1.0f).coerceIn(0.5f, 2.0f),
            externalServerUrl = prefs[Keys.EXTERNAL_SERVER_URL] ?: "http://192.168.1.100:8080",
            externalServerModel = prefs[Keys.EXTERNAL_SERVER_MODEL] ?: "local-model",
            searchApiEndpoint = prefs[Keys.SEARCH_API_ENDPOINT] ?: "",
            silentResearchMaxPages = (prefs[Keys.SILENT_MAX_PAGES] ?: 5).coerceIn(1, 25),
            silentResearchMaxDepth = (prefs[Keys.SILENT_MAX_DEPTH] ?: 1).coerceIn(0, 3),
            modelRoutingEnabled = prefs[Keys.MODEL_ROUTING] ?: true,
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setActiveProjectId(id: String) {
        context.dataStore.edit { it[Keys.ACTIVE_PROJECT_ID] = id }
    }

    suspend fun setActiveSessionId(id: String) {
        context.dataStore.edit { it[Keys.ACTIVE_SESSION_ID] = id }
    }

    suspend fun setActiveModelId(id: String) {
        context.dataStore.edit { it[Keys.ACTIVE_MODEL_ID] = id }
    }

    suspend fun setActiveProfileId(id: String) {
        context.dataStore.edit { it[Keys.ACTIVE_PROFILE_ID] = id }
    }

    suspend fun setBackendMode(mode: InferenceBackendMode) {
        context.dataStore.edit { it[Keys.BACKEND_MODE] = mode.name }
    }

    suspend fun setCompressionThreshold(value: Float) {
        context.dataStore.edit { it[Keys.COMPRESSION_THRESHOLD] = value.coerceIn(0.45f, 0.92f) }
    }

    suspend fun setAutoMemorySaver(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_MEMORY_SAVER] = enabled }
    }

    suspend fun setTtsSpeed(speed: Float) {
        context.dataStore.edit { it[Keys.TTS_SPEED] = speed.coerceIn(0.5f, 2.0f) }
    }

    suspend fun setExternalServer(url: String, model: String) {
        context.dataStore.edit {
            it[Keys.EXTERNAL_SERVER_URL] = url.trim().trimEnd('/')
            it[Keys.EXTERNAL_SERVER_MODEL] = model.trim().ifBlank { "local-model" }
        }
    }

    suspend fun setSearchApiEndpoint(endpoint: String) {
        context.dataStore.edit { it[Keys.SEARCH_API_ENDPOINT] = endpoint.trim() }
    }

    suspend fun setSilentResearchLimits(maxPages: Int, maxDepth: Int) {
        context.dataStore.edit {
            it[Keys.SILENT_MAX_PAGES] = maxPages.coerceIn(1, 25)
            it[Keys.SILENT_MAX_DEPTH] = maxDepth.coerceIn(0, 3)
        }
    }

    suspend fun setModelRoutingEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.MODEL_ROUTING] = enabled }
    }
}
