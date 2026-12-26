package com.smartcast.tv.data

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.tvPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "smartcast_tv_prefs"
)

data class TvPreferences(
    val deviceId: String,
    val tvName: String,
    val cacheCapMbOverride: Int = 0, // 0 = Auto min(1200 MB, 40% free)
    val overscanSafeEnabled: Boolean = true,
    val ambientAudioEnabled: Boolean = false
)

class TvPreferencesStore(private val context: Context) {

    private val defaultName: String = buildDefaultTvName()

    val preferencesFlow: Flow<TvPreferences> = context.tvPrefsDataStore.data.map { prefs ->
        TvPreferences(
            deviceId = prefs[KEY_DEVICE_ID] ?: "",
            tvName = prefs[KEY_TV_NAME]?.takeIf { it.isNotBlank() } ?: defaultName,
            cacheCapMbOverride = prefs[KEY_CACHE_CAP_MB] ?: 0,
            overscanSafeEnabled = prefs[KEY_OVERSCAN_SAFE] ?: true,
            ambientAudioEnabled = prefs[KEY_AMBIENT_AUDIO] ?: false
        )
    }

    suspend fun ensureDeviceId(): String {
        var resolved = ""
        context.tvPrefsDataStore.edit { prefs ->
            val existing = prefs[KEY_DEVICE_ID]
            if (existing.isNullOrBlank()) {
                val generated = UUID.randomUUID().toString().replace("-", "").take(8)
                prefs[KEY_DEVICE_ID] = generated
                resolved = generated
            } else {
                resolved = existing
            }
        }
        return resolved
    }

    suspend fun setTvName(name: String) {
        val sanitized = name.trim().take(36).ifEmpty { defaultName }
        context.tvPrefsDataStore.edit { prefs ->
            prefs[KEY_TV_NAME] = sanitized
        }
    }

    suspend fun setCacheCapMbOverride(capMb: Int) {
        val clamped = if (capMb <= 0) 0 else capMb.coerceIn(256, 1200)
        context.tvPrefsDataStore.edit { prefs ->
            prefs[KEY_CACHE_CAP_MB] = clamped
        }
    }

    suspend fun setOverscanSafeEnabled(enabled: Boolean) {
        context.tvPrefsDataStore.edit { prefs ->
            prefs[KEY_OVERSCAN_SAFE] = enabled
        }
    }

    suspend fun setAmbientAudioEnabled(enabled: Boolean) {
        context.tvPrefsDataStore.edit { prefs ->
            prefs[KEY_AMBIENT_AUDIO] = enabled
        }
    }

    private fun buildDefaultTvName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return when {
            model.startsWith("AFT", ignoreCase = true) -> "Fire TV ($model)"
            model.isNotEmpty() -> model.take(24)
            else -> "Living Room TV"
        }
    }

    private companion object {
        val KEY_DEVICE_ID = stringPreferencesKey("device_id")
        val KEY_TV_NAME = stringPreferencesKey("tv_name")
        val KEY_CACHE_CAP_MB = intPreferencesKey("cache_cap_mb_override")
        val KEY_OVERSCAN_SAFE = booleanPreferencesKey("overscan_safe_enabled")
        val KEY_AMBIENT_AUDIO = booleanPreferencesKey("ambient_audio_enabled")
    }
}
