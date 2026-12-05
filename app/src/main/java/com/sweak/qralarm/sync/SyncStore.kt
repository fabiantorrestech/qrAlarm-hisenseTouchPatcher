package com.sweak.qralarm.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.sweak.qralarm.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Everything sync remembers, as one JSON value in the app's existing DataStore. */
@Serializable
data class SyncState(
    val pairingUri: String? = null,
    val deviceId: String = UUID.randomUUID().toString(),
    /** Server-assigned sequence number of the last event fetched. */
    val lastSeq: Long = 0,
    /** Local alarm id -> shared id of the linked alarm. */
    val links: Map<Long, String> = emptyMap(),
    /** Shared id -> what this device last sent or applied for it. */
    val known: Map<String, KnownConfig> = emptyMap(),
    /** Shared ids the other device has sent us at least once. */
    val remoteKnown: Set<String> = emptySet(),
    /** Ids of recently handled events (dedupe across server + BLE). */
    val recentEventIds: List<String> = emptyList(),
    val lastServerContactAt: Long? = null,
    val lastServerError: String? = null,
    val lastRemoteEventAt: Long? = null,
    /** [codeSheetKey] of the code sheet last sent to or received from the other device. */
    val sharedCodeSheetKey: String? = null,
    /**
     * Shared id -> when this device's last stopped or snoozed ring of it started. Keeps a message
     * about that ring from also stopping its snooze or chain re-ring.
     */
    val lastEndedRingStarts: Map<String, Long> = emptyMap()
) {
    /** The saved pairing, whichever kind of build made it. */
    val storedPairing: SyncPairing? get() = pairingUri?.let { SyncPairing.parse(it) }

    /**
     * The pairing to sync with: null when not paired, and also when the saved pairing is for the
     * other kind of build (test vs release, see [SyncPairing.isTest]), so a debug twin paired
     * before that check existed can't stop the owner's real alarm. The saved code is kept.
     */
    val pairing: SyncPairing? get() = storedPairing?.takeIf { it.isTest == BuildConfig.DEBUG }

    /** A pairing is saved but belongs to the other kind of build, so it is ignored. */
    val isPairingKindMismatch: Boolean get() = storedPairing != null && pairing == null
}

@Serializable
data class KnownConfig(val fingerprint: String, val editedAt: Long)

@Singleton
class SyncStore @Inject constructor(
    private val dataStore: DataStore<Preferences>
) {
    val state: Flow<SyncState> = dataStore.data.map { decode(it[KEY]) }

    suspend fun get(): SyncState = state.first()

    suspend fun update(transform: (SyncState) -> SyncState): SyncState {
        var result = SyncState()
        dataStore.edit { preferences ->
            result = transform(decode(preferences[KEY]))
            preferences[KEY] = storeJson.encodeToString(SyncState.serializer(), result)
        }
        return result
    }

    /** Remembers [eventId]; returns false if it was handled before. */
    suspend fun markHandled(eventId: String): Boolean {
        var isNew = false
        update { state ->
            if (eventId in state.recentEventIds) state
            else {
                isNew = true
                state.copy(recentEventIds = (state.recentEventIds + eventId).takeLast(MAX_RECENT_IDS))
            }
        }
        return isNew
    }

    private fun decode(text: String?): SyncState =
        text?.let {
            runCatching { storeJson.decodeFromString(SyncState.serializer(), it) }.getOrNull()
        } ?: SyncState()

    companion object {
        // Defaults must be written out: deviceId's default is random.
        private val storeJson = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        private val KEY = stringPreferencesKey("syncState")
        private const val MAX_RECENT_IDS = 300
    }
}
