package com.smartcast.mobile.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.smartcast.mobile.discovery.DiscoveredTv
import com.smartcast.mobile.discovery.TvProtocol
import com.smartcast.mobile.dlna.DlnaVideoQuality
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
    val port: Int,
    val protocol: TvProtocol = TvProtocol.CINECAST_PRO,
    val manufacturer: String = "",
    val avTransportControlUrl: String? = null,
    val renderingControlUrl: String? = null,
    val connectionManagerUrl: String? = null
)

fun DiscoveredTv.toSavedTarget(): SavedTvTarget = SavedTvTarget(
    id = id,
    name = name,
    host = host,
    port = port,
    protocol = protocol,
    manufacturer = manufacturer,
    avTransportControlUrl = avTransportControlUrl,
    renderingControlUrl = renderingControlUrl,
    connectionManagerUrl = connectionManagerUrl
)

data class MobilePreferences(
    val lastTv: SavedTvTarget? = null,
    val autoCastLastTv: Boolean = false,
    val dlnaVideoQuality: DlnaVideoQuality = DlnaVideoQuality.AUTO,
    val autoRotatePortraitVideos: Boolean = false,
    val slideshowConfig: SlideshowConfig = SlideshowConfig.fromPreset(MoodPreset.CINEMA)
)

class MobilePreferencesStore(private val context: Context) {

    val preferencesFlow: Flow<MobilePreferences> = context.mobilePrefsDataStore.data.map { prefs ->
        val id = prefs[KEY_LAST_TV_ID]
        val name = prefs[KEY_LAST_TV_NAME]
        val host = prefs[KEY_LAST_TV_HOST]
        val port = prefs[KEY_LAST_TV_PORT] ?: 0
        val protocol = prefs[KEY_LAST_TV_PROTOCOL]?.let { raw ->
            runCatching { TvProtocol.valueOf(raw) }.getOrNull()
        } ?: TvProtocol.CINECAST_PRO
        val lastTv = if (!id.isNullOrBlank() && !name.isNullOrBlank() && !host.isNullOrBlank() && port > 0) {
            SavedTvTarget(
                id = id,
                name = name,
                host = host,
                port = port,
                protocol = protocol,
                manufacturer = prefs[KEY_LAST_TV_MANUFACTURER].orEmpty(),
                avTransportControlUrl = prefs[KEY_LAST_TV_AV_URL],
                renderingControlUrl = prefs[KEY_LAST_TV_RENDERING_URL],
                connectionManagerUrl = prefs[KEY_LAST_TV_CONN_URL]
            )
        } else {
            null
        }
        val config = prefs[KEY_SLIDESHOW_CONFIG_JSON]?.let { raw ->
            runCatching { CastProtocolJson.decodeFromString<SlideshowConfig>(raw) }.getOrNull()
        } ?: SlideshowConfig.fromPreset(MoodPreset.CINEMA)
        val dlnaQuality = prefs[KEY_DLNA_VIDEO_QUALITY]?.let { raw ->
            runCatching { DlnaVideoQuality.valueOf(raw) }.getOrNull()
        } ?: DlnaVideoQuality.AUTO

        MobilePreferences(
            lastTv = lastTv,
            autoCastLastTv = prefs[KEY_AUTO_CAST_LAST_TV] ?: false,
            dlnaVideoQuality = dlnaQuality,
            autoRotatePortraitVideos = prefs[KEY_AUTO_ROTATE_PORTRAIT_VIDEOS] ?: false,
            slideshowConfig = config
        )
    }

    suspend fun saveLastTv(target: SavedTvTarget) {
        context.mobilePrefsDataStore.edit { prefs ->
            prefs[KEY_LAST_TV_ID] = target.id
            prefs[KEY_LAST_TV_NAME] = target.name
            prefs[KEY_LAST_TV_HOST] = target.host
            prefs[KEY_LAST_TV_PORT] = target.port
            prefs[KEY_LAST_TV_PROTOCOL] = target.protocol.name
            prefs[KEY_LAST_TV_MANUFACTURER] = target.manufacturer
            if (target.avTransportControlUrl != null) {
                prefs[KEY_LAST_TV_AV_URL] = target.avTransportControlUrl
            } else {
                prefs.remove(KEY_LAST_TV_AV_URL)
            }
            if (target.renderingControlUrl != null) {
                prefs[KEY_LAST_TV_RENDERING_URL] = target.renderingControlUrl
            } else {
                prefs.remove(KEY_LAST_TV_RENDERING_URL)
            }
            if (target.connectionManagerUrl != null) {
                prefs[KEY_LAST_TV_CONN_URL] = target.connectionManagerUrl
            } else {
                prefs.remove(KEY_LAST_TV_CONN_URL)
            }
        }
    }

    suspend fun setAutoCastLastTv(enabled: Boolean) {
        context.mobilePrefsDataStore.edit { prefs ->
            prefs[KEY_AUTO_CAST_LAST_TV] = enabled
        }
    }

    suspend fun setDlnaVideoQuality(quality: DlnaVideoQuality) {
        context.mobilePrefsDataStore.edit { prefs ->
            prefs[KEY_DLNA_VIDEO_QUALITY] = quality.name
        }
    }

    suspend fun setAutoRotatePortraitVideos(enabled: Boolean) {
        context.mobilePrefsDataStore.edit { prefs ->
            prefs[KEY_AUTO_ROTATE_PORTRAIT_VIDEOS] = enabled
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
        val KEY_LAST_TV_PROTOCOL = stringPreferencesKey("last_tv_protocol")
        val KEY_LAST_TV_MANUFACTURER = stringPreferencesKey("last_tv_manufacturer")
        val KEY_LAST_TV_AV_URL = stringPreferencesKey("last_tv_av_url")
        val KEY_LAST_TV_RENDERING_URL = stringPreferencesKey("last_tv_rendering_url")
        val KEY_LAST_TV_CONN_URL = stringPreferencesKey("last_tv_conn_url")
        val KEY_AUTO_CAST_LAST_TV = booleanPreferencesKey("auto_cast_last_tv")
        val KEY_DLNA_VIDEO_QUALITY = stringPreferencesKey("dlna_video_quality")
        val KEY_AUTO_ROTATE_PORTRAIT_VIDEOS = booleanPreferencesKey("auto_rotate_portrait_videos")
        val KEY_SLIDESHOW_CONFIG_JSON = stringPreferencesKey("slideshow_config_json")
    }
}
