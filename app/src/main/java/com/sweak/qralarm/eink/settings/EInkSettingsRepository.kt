package com.sweak.qralarm.eink.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.sweak.qralarm.eink.beacon.BeaconConfig
import com.sweak.qralarm.eink.chain.ChainProgress
import com.sweak.qralarm.eink.codesheet.CodeSheet
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Settings of the e-ink fork, kept in the app's existing device-protected DataStore so they are
 * readable during Direct Boot, like the alarms themselves.
 */
@Singleton
class EInkSettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>
) {
    private val json = Json { ignoreUnknownKeys = true }

    val codeSheet: Flow<CodeSheet?> = dataStore.data.map { preferences ->
        preferences[CODE_SHEET]?.let {
            try {
                json.decodeFromString(CodeSheet.serializer(), it)
            } catch (_: Exception) {
                null
            }
        }
    }

    suspend fun setCodeSheet(sheet: CodeSheet) {
        dataStore.edit { preferences ->
            preferences[CODE_SHEET] = json.encodeToString(CodeSheet.serializer(), sheet)
            preferences.remove(RECENT_CELLS)
        }
    }

    /** Whether this device scans QR codes with a camera. Null until the user has answered. */
    val hasCameraAnswer: Flow<Boolean?> = dataStore.data.map { it[HAS_CAMERA] }

    suspend fun setHasCamera(hasCamera: Boolean) {
        dataStore.edit { it[HAS_CAMERA] = hasCamera }
    }

    suspend fun getRecentCells(): List<String> =
        dataStore.data.first()[RECENT_CELLS]
            ?.split(',')
            ?.filter { it.isNotBlank() }
            ?: emptyList()

    suspend fun setRecentCells(cells: List<String>) {
        dataStore.edit { preferences -> preferences[RECENT_CELLS] = cells.joinToString(",") }
    }

    val beaconConfig: Flow<BeaconConfig?> = dataStore.data.map { preferences ->
        preferences[BEACON_CONFIG]?.let {
            try {
                json.decodeFromString(BeaconConfig.serializer(), it)
            } catch (_: Exception) {
                null
            }
        }
    }

    suspend fun setBeaconConfig(config: BeaconConfig?) {
        dataStore.edit { preferences ->
            if (config == null) preferences.remove(BEACON_CONFIG)
            else preferences[BEACON_CONFIG] = json.encodeToString(BeaconConfig.serializer(), config)
        }
    }

    val isBeaconDisarmEnabled: Flow<Boolean> =
        dataStore.data.map { it[BEACON_DISARM_ENABLED] ?: true }

    suspend fun setBeaconDisarmEnabled(enabled: Boolean) {
        dataStore.edit { it[BEACON_DISARM_ENABLED] = enabled }
    }

    val isHeadphoneDisarmEnabled: Flow<Boolean> =
        dataStore.data.map { it[HEADPHONE_DISARM_ENABLED] ?: false }

    suspend fun setHeadphoneDisarmEnabled(enabled: Boolean) {
        dataStore.edit { it[HEADPHONE_DISARM_ENABLED] = enabled }
    }

    val isGuardServiceEnabled: Flow<Boolean> =
        dataStore.data.map { it[GUARD_SERVICE_ENABLED] ?: true }

    suspend fun setGuardServiceEnabled(enabled: Boolean) {
        dataStore.edit { it[GUARD_SERVICE_ENABLED] = enabled }
    }

    val isShizukuAutoApplyEnabled: Flow<Boolean> =
        dataStore.data.map { it[SHIZUKU_AUTO_APPLY] ?: true }

    suspend fun setShizukuAutoApplyEnabled(enabled: Boolean) {
        dataStore.edit { it[SHIZUKU_AUTO_APPLY] = enabled }
    }

    // ---- Alarms chain progress (alarm id -> how far its chain has got) ----

    private fun decodeChainProgress(text: String?): Map<Long, ChainProgress> = try {
        if (text.isNullOrBlank()) emptyMap()
        else json.decodeFromString(chainProgressSerializer, text)
    } catch (_: Exception) {
        emptyMap()
    }

    suspend fun getChainProgress(alarmId: Long): ChainProgress? =
        decodeChainProgress(dataStore.data.first()[CHAIN_PROGRESS])[alarmId]

    suspend fun setChainProgress(alarmId: Long, progress: ChainProgress?) {
        dataStore.edit { preferences ->
            val all = decodeChainProgress(preferences[CHAIN_PROGRESS]).toMutableMap()
            if (progress == null) all.remove(alarmId) else all[alarmId] = progress
            preferences[CHAIN_PROGRESS] = json.encodeToString(chainProgressSerializer, all)
        }
    }

    private val chainProgressSerializer =
        MapSerializer(Long.serializer(), ChainProgress.serializer())

    companion object {
        private val CHAIN_PROGRESS = stringPreferencesKey("einkChainProgress")
        private val CODE_SHEET = stringPreferencesKey("einkCodeSheet")
        private val HAS_CAMERA = booleanPreferencesKey("einkHasCamera")
        private val RECENT_CELLS = stringPreferencesKey("einkRecentCells")
        private val BEACON_CONFIG = stringPreferencesKey("einkBeaconConfig")
        private val BEACON_DISARM_ENABLED = booleanPreferencesKey("einkBeaconDisarmEnabled")
        private val HEADPHONE_DISARM_ENABLED = booleanPreferencesKey("einkHeadphoneDisarmEnabled")
        private val GUARD_SERVICE_ENABLED = booleanPreferencesKey("einkGuardServiceEnabled")
        private val SHIZUKU_AUTO_APPLY = booleanPreferencesKey("einkShizukuAutoApply")
    }
}
