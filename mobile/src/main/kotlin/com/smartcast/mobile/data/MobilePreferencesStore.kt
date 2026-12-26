package com.smartcast.mobile.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.smartcast.protocol.MoodPreset
import com.smartcast.protocol.ProtocolConstants.CastProtocolJson
import com.smartcast.protocol.SlideshowConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString

private val Context.mobilePrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "smartcast_mobile_prefs"
)

data class SavedTvTarget(
    val id: String,
    val name: String,
    val host: String,
    val port: Int
)

data class MobilePreferences(
    val lastTv: SavedTvTarget? = null,
    val autoCastLastTv: Boolean = false,
    val slideshowConfig: SlideshowConfig = SlideshowConfig.fromPreset(MoodPreset.CINEMA)
)

class MobilePreferencesStore(private val context: Context) {

    val preferencesFlow: Flow<MobilePreferences> = context.mobilePrefsDataStore.data.map { prefs ->
        val id = prefs[KEY_LAST_TV_ID]
        val name = prefs[KEY_LAST_TV_NAME]
        val host = prefs[KEY_LAST_TV_HOST]
        val port = prefs[KEY_LAST_TV_PORT] ?: 0
        val lastTv = if (!id.isNullOrBlank() && !name.isNullOrBlank() && !host.isNullOrBlank() && port > 0) {
            SavedTvTarget(id = id, name = name, host = host, port = port)
        } else {
            null
        }
        val config = prefs[KEY_SLIDESHOW_CONFIG_JSON]?.let { raw ->
            runCatching { CastProtocolJson.decodeFromString<SlideshowConfig>(raw) }.getOrNull()
        } ?: SlideshowConfig.fromPreset(MoodPreset.CINEMA)

        MobilePreferences(
            lastTv = lastTv,
            autoCastLastTv = prefs[KEY_AUTO_CAST_LAST_TV] ?: false,
            slideshowConfig = config
        )
    }

    suspend fun saveLastTv(target: SavedTvTarget) {
        context.mobilePrefsDataStore.edit { prefs ->
            prefs[KEY_LAST_TV_ID] = target.id
            prefs[KEY_LAST_TV_NAME] = target.name
            prefs[KEY_LAST_TV_HOST] = target.host
            prefs[KEY_LAST_TV_PORT] = target.port
        }
    }

    suspend fun setAutoCastLastTv(enabled: Boolean) {
        context.mobilePrefsDataStore.edit { prefs ->
            prefs[KEY_AUTO_CAST_LAST_TV] = enabled
        }
    }

    suspend fun saveSlideshowConfig(config: SlideshowConfig) {
        val raw = CastProtocolJson.encodeToString(config)
        context.mobilePrefsDataStore.edit { prefs ->
            prefs[KEY_SLIDESHOW_CONFIG_JSON] = raw
        }
    }

    private companion object {
        val KEY_LAST_TV_ID = stringPreferencesKey("last_tv_id")
        val KEY_LAST_TV_NAME = stringPreferencesKey("last_tv_name")
        val KEY_LAST_TV_HOST = stringPreferencesKey("last_tv_host")
        val KEY_LAST_TV_PORT = intPreferencesKey("last_tv_port")
        val KEY_AUTO_CAST_LAST_TV = booleanPreferencesKey("auto_cast_last_tv")
        val KEY_SLIDESHOW_CONFIG_JSON = stringPreferencesKey("slideshow_config_json")
    }
}
