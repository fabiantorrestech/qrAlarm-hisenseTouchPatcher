package com.sweak.qralarm.sync

import android.content.Context
import android.os.Build
import com.sweak.qralarm.BuildConfig
import com.sweak.qralarm.core.domain.alarm.Alarm
import com.sweak.qralarm.core.domain.alarm.AlarmsRepository
import com.sweak.qralarm.core.domain.alarm.DEFAULT_CANCEL_LOCK_DURATION_IN_MINUTES
import com.sweak.qralarm.core.domain.alarm.DEFAULT_GENTLE_WAKE_UP_DURATION_IN_SECONDS
import com.sweak.qralarm.core.domain.alarm.DEFAULT_TEMPORARY_MUTE_DURATION_IN_SECONDS
import com.sweak.qralarm.core.domain.alarm.DeleteAlarm
import com.sweak.qralarm.core.domain.alarm.DisableAlarm
import com.sweak.qralarm.core.domain.alarm.DismissAlarm
import com.sweak.qralarm.core.domain.alarm.SetAlarm
import com.sweak.qralarm.core.domain.alarm.SnoozeAlarm
import com.sweak.qralarm.eink.alarm.EInkAlarmOptions
import com.sweak.qralarm.eink.codesheet.CodeSheet
import com.sweak.qralarm.eink.diag.AlarmEventLog
import com.sweak.qralarm.eink.settings.EInkSettingsRepository
import com.sweak.qralarm.eink.ringing.ExternalRingStop
import com.sweak.qralarm.eink.ringing.OwedRingRearm
import com.sweak.qralarm.eink.ringing.RunningFlagCheck
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.DayOfWeek
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the phone and the Touch Lite in step:
 * - Stopping or snoozing a ring on one stops / snoozes the same ring on the other (server long
 *   poll while ringing, plus a BLE advert for when there is no network).
 * - Linked alarms share their time, days and settings (through the server). How each device
 *   stops an alarm stays on that device (doc/adr/0002). Without a server, alarms set to the same
 *   minute on both devices are linked, and only stop / snooze is shared (doc/adr/0004).
 * - Both devices use the same printed code sheet; it travels encrypted (doc/adr/0003).
 *
 * Safety: a sync message can only stop or snooze a ring that is already happening here, for the
 * same alarm, started within 3 minutes of the remote one. Any failure means the alarm just rings.
 */
@Singleton
class SyncCoordinator @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: SyncStore,
    private val server: SyncServerClient,
    private val ble: SyncBle,
    private val alarmsRepository: AlarmsRepository,
    // Lazy: DismissAlarm's listeners include this class.
    private val dismissAlarm: Lazy<DismissAlarm>,
    private val snoozeAlarm: SnoozeAlarm,
    private val setAlarm: SetAlarm,
    private val disableAlarm: DisableAlarm,
    private val deleteAlarm: DeleteAlarm,
    private val externalRingStop: ExternalRingStop,
    // A running flag only counts while that alarm really rings (stale flags are cleared):
    private val runningFlagCheck: RunningFlagCheck,
    private val einkSettings: EInkSettingsRepository,
    // E-ink fork: the other device's dismissal of a taken-over ring pays its owed re-ring:
    private val owedRingRearm: OwedRingRearm,
    private val clock: Clock
) {
    data class LocalRing(
        val alarmId: Long,
        val syncId: String?,
        val startedAt: Long,
        /** When this device's last stopped or snoozed ring of the same alarm started. */
        val previousStartedAt: Long? = null
    )

    data class Status(
        val isPaired: Boolean = false,
        /** A saved pairing is ignored because a test build made it for a release one, or the reverse. */
        val isPairingKindMismatch: Boolean = false,
        val groupId: String? = null,
        val serverUrl: String? = null,
        val lastServerContactAt: Long? = null,
        val lastServerError: String? = null,
        val lastRemoteEventAt: Long? = null,
        val linkedAlarms: Int = 0
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val applyMutex = Mutex()
    private val configMutex = Mutex()

    private val currentRing = MutableStateFlow<LocalRing?>(null)
    private var ringJob: Job? = null
    private var appJob: Job? = null

    /** Remote stops / snoozes from the last hours, for a local ring that starts a bit later. */
    private val recentRemoteRingEvents = ArrayDeque<SyncEvent>()

    /** Alarms being stopped because of a remote event: don't echo them back. */
    private val applyingRemote = mutableSetOf<Long>()

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    // ---------------------------------------------------------------- lifecycle

    /** Called from Application.onCreate: keeps alarm settings in step while the app is alive. */
    fun onAppStart() {
        appJob?.cancel()
        appJob = scope.launch {
            store.update { it } // persists a stable device id
            launch {
                store.state.collectLatest { state ->
                    _status.value = Status(
                        isPaired = state.pairing != null,
                        isPairingKindMismatch = state.isPairingKindMismatch,
                        groupId = state.pairing?.groupId,
                        serverUrl = state.pairing?.serverUrl,
                        lastServerContactAt = state.lastServerContactAt,
                        lastServerError = state.lastServerError,
                        lastRemoteEventAt = state.lastRemoteEventAt,
                        linkedAlarms = state.links.size
                    )
                }
            }
            launch {
                // A newly generated code sheet goes to the other device:
                einkSettings.codeSheet
                    .map { it?.let(::codeSheetKey) }
                    .distinctUntilChanged()
                    .drop(1)
                    .collectLatest {
                        delay(CONFIG_DEBOUNCE_MILLIS)
                        syncConfigQuietly()
                    }
            }
            alarmsRepository.getAllAlarms().collectLatest {
                delay(CONFIG_DEBOUNCE_MILLIS)
                syncConfigQuietly()
            }
        }
    }

    /** Called every 15 minutes by the health worker, and after pairing. */
    suspend fun periodicSync() {
        syncConfigQuietly()
    }

    // ---------------------------------------------------------------- ringing

    /**
     * Called by AlarmService when [alarm] starts ringing. [resumedRingStartedAt] is when a ring
     * resumed after a process kill first started (eink/ringing/RingResume.kt): the other device's
     * messages carry that start, so the same-ring window must be measured from it.
     */
    fun onRingStarted(alarm: Alarm, isSilentTest: Boolean, resumedRingStartedAt: Long? = null) {
        onRingStopped()
        val startedAt = resumedRingStartedAt ?: clock.millis()
        val job = scope.launch {
            val state = store.get()
            val pairing = state.pairing ?: return@launch
            // A release build's silent test ring (adb switch) must not stop the owner's real alarm
            // on the other device, nor be stopped from it. The debug twin is always silent and
            // syncs only with other test builds (SyncPairing.isTest), so it keeps syncing.
            if (isSilentTest && !BuildConfig.DEBUG) {
                AlarmEventLog.log(context, "SYNC_SKIPPED_SILENT", "id=${alarm.alarmId}")
                return@launch
            }
            val ringSyncId = ringSyncId(pairing, state, alarm)
            val ring = LocalRing(
                alarmId = alarm.alarmId,
                syncId = ringSyncId,
                startedAt = startedAt,
                previousStartedAt = ringSyncId?.let { state.lastEndedRingStarts[it] }
            )
            currentRing.value = ring
            val syncId = ring.syncId ?: return@launch

            // Stopped on the other device just before this one started ringing?
            recentRemoteRingEvents.toList().forEach { tryApplyToRing(it) }

            // Outlives the ring: the watchdog on the server needs to hear about it either way.
            val ringing = newEvent(SyncEvent.Type.RINGING, syncId, ring.startedAt)
            scope.launch { postWithRetries(pairing, ringing) }
            launch { pollWhileRinging(pairing) }
            launch { scanBleWhileRinging(pairing, syncId, ring) }
        }
        ringJob = job
    }

    /**
     * With a server, the id the server sync gave the alarm (none yet means no sync for this ring).
     * Without one, the alarm's time of day, so same-minute alarms match (doc/adr/0004).
     */
    private fun ringSyncId(pairing: SyncPairing, state: SyncState, alarm: Alarm): String? =
        if (pairing.serverUrl == null) {
            SyncProtocol.timeSyncId(alarm.alarmHourOfDay, alarm.alarmMinute)
        } else {
            state.links[alarm.alarmId]
        }

    /** Remembers when [ring] started, so messages about it can't stop its snooze or chain re-ring. */
    private suspend fun rememberEndedRing(ring: LocalRing) {
        val syncId = ring.syncId ?: return
        val now = clock.millis()
        try {
            store.update { state ->
                val starts = (state.lastEndedRingStarts + (syncId to ring.startedAt))
                    .filterValues { now - it <= SyncProtocol.MAX_RING_EVENT_AGE_MILLIS }
                state.copy(lastEndedRingStarts = starts)
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            // Only the window check is left then; never let this block a stop or a message.
        }
    }

    /** Called by AlarmService when the ring stops for any reason. */
    fun onRingStopped() {
        ringJob?.cancel()
        ringJob = null
        currentRing.value = null
    }

    /** From the dismiss listener: this device's ring was properly stopped. */
    fun onLocalDismissed(alarmId: Long, reason: DismissAlarm.Reason) {
        if (alarmId in applyingRemote) return
        if (reason == DismissAlarm.Reason.CodeScannedBeforeAlarmFired) return
        val ring = currentRing.value?.takeIf { it.alarmId == alarmId } ?: return
        publishRingEvent(ring, SyncEvent.Type.DISMISSED, reason = reason.name, snoozedUntil = null)
    }

    /** From the alarm screen: this device's ring was snoozed. */
    fun onLocalSnoozed(alarmId: Long) {
        if (alarmId in applyingRemote) return
        val ring = currentRing.value?.takeIf { it.alarmId == alarmId } ?: return
        scope.launch {
            val until = alarmsRepository.getAlarm(alarmId)?.snoozeConfig?.nextSnoozedAlarmTimeInMillis
            publishRingEvent(ring, SyncEvent.Type.SNOOZED, reason = null, snoozedUntil = until)
        }
    }

    private fun publishRingEvent(
        ring: LocalRing,
        type: SyncEvent.Type,
        reason: String?,
        snoozedUntil: Long?
    ) {
        val syncId = ring.syncId ?: return
        scope.launch {
            // First, so a failure below or the app being frozen can't lose the re-ring's protection:
            rememberEndedRing(ring)
            val pairing = store.get().pairing ?: return@launch
            val event = newEvent(type, syncId, ring.startedAt).copy(
                reason = reason,
                snoozedUntil = snoozedUntil
            )
            store.markHandled(event.id)
            BlePacket.encode(pairing, event)?.let { ble.advertise(it, BLE_ADVERT_MILLIS) }
            postWithRetries(pairing, event)
        }
    }

    /** Wi-Fi may still be waking up next to a ringing alarm: keep trying for a few minutes. */
    private suspend fun postWithRetries(pairing: SyncPairing, event: SyncEvent) {
        if (pairing.serverUrl == null) return // Bluetooth-only pairing: nothing to post to
        repeat(POST_ATTEMPTS) { attempt ->
            if (postQuietly(pairing, event)) return
            delay(if (attempt < 3) 2_000L else 10_000L)
        }
    }

    private suspend fun pollWhileRinging(pairing: SyncPairing) {
        val baseUrl = pairing.serverUrl ?: return
        var failures = 0
        while (currentCoroutineContext().isActive) {
            try {
                val after = store.get().lastSeq
                val response = server.poll(baseUrl, pairing.groupId, after, LONG_POLL_SECONDS)
                onServerContact(null)
                handleServerEvents(pairing, response)
                failures = 0
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                onServerContact(exception)
                failures++
                delay(if (failures < 5) 2_000L else 10_000L)
            }
        }
    }

    private suspend fun scanBleWhileRinging(pairing: SyncPairing, syncId: String, ring: LocalRing) {
        if (!ble.canScan()) return
        val tag = BlePacket.syncTag(syncId)
        // Android pauses an app's scans after 5 starts in 30 s (the beacon scanner's too): back off.
        var retryDelayMillis = BLE_SCAN_FIRST_RETRY_MILLIS
        while (currentCoroutineContext().isActive) {
            try {
                ble.scan().collect { bytes ->
                    retryDelayMillis = BLE_SCAN_FIRST_RETRY_MILLIS // the scan works
                    val packet = BlePacket.decode(pairing, bytes) ?: return@collect
                    if (packet.syncTag != tag) return@collect
                    val startedAt = packet.ringStartedMinute.toLong() * 60_000L
                    val event = SyncEvent(
                        id = "ble-${packet.type}-${packet.syncTag}-${packet.ringStartedMinute}",
                        deviceId = "ble",
                        type = packet.type,
                        syncId = syncId,
                        ringStartedAt = startedAt + 30_000L, // middle of the minute
                        sentAt = clock.millis()
                    )
                    tryApplyToRing(event)
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                delay(retryDelayMillis)
                retryDelayMillis = (retryDelayMillis * 2).coerceAtMost(BLE_SCAN_MAX_RETRY_MILLIS)
            }
        }
    }

    /** Stops or snoozes the local ring if [event] is about the very same ring. */
    private suspend fun tryApplyToRing(event: SyncEvent) {
        val ring = currentRing.value ?: return
        if (!SyncProtocol.appliesToLocalRing(event, ring.syncId, ring.startedAt, ring.previousStartedAt)) return

        withContext(NonCancellable) {
            applyMutex.withLock {
                val alarm = alarmsRepository.getAlarm(ring.alarmId)
                if (alarm?.isAlarmRunning != true || currentRing.value != ring) return@withLock
                applyingRemote += ring.alarmId
                try {
                    when (event.type) {
                        SyncEvent.Type.DISMISSED -> {
                            val reason = if (event.reason == DismissAlarm.Reason.EmergencyTaskCompleted.name) {
                                DismissAlarm.Reason.EmergencyTaskCompleted
                            } else {
                                DismissAlarm.Reason.CodeScanned
                            }
                            dismissAlarm.get()(alarmId = ring.alarmId, reason = reason)
                        }

                        SyncEvent.Type.SNOOZED -> {
                            val result = snoozeAlarm(
                                alarmId = ring.alarmId,
                                isReschedulingCurrentOrMissedSnooze = false
                            )
                            // No snoozes left here: keep ringing rather than guess.
                            if (result is SnoozeAlarm.Result.NotAvailable) return@withLock
                        }

                        else -> return@withLock
                    }
                    currentRing.value = null
                    externalRingStop(ring.alarmId)
                    rememberEndedRing(ring)
                } finally {
                    applyingRemote -= ring.alarmId
                }
            }
        }
    }

    // ---------------------------------------------------------------- server events

    private suspend fun handleServerEvents(pairing: SyncPairing, response: SyncServerClient.PollResponse) {
        val myId = store.get().deviceId
        for (stored in response.events) {
            val event = SyncProtocol.open(pairing, stored.env, clock.millis())
            if (event != null && event.deviceId != myId && store.markHandled(event.id)) {
                store.update { it.copy(lastRemoteEventAt = clock.millis()) }
                handleRemote(event)
            }
        }
        if (response.last > 0) store.update { it.copy(lastSeq = maxOf(it.lastSeq, response.last)) }
    }

    /**
     * E-ink fork: a ring taken over here by another alarm is owed a re-ring (OwedRingRearm). If
     * the other device dismissed that very ring (same rules as for the ringing one: same alarm,
     * started within the same-ring window), its requirement was met there: no re-ring here.
     * Snoozes are left alone (the re-ring is like a snooze anyway).
     */
    private suspend fun tryApplyToOwedRings(event: SyncEvent) {
        if (event.type != SyncEvent.Type.DISMISSED) return
        val owed = owedRingRearm.owedEntries()
        if (owed.isEmpty()) return
        val state = store.get()
        val pairing = state.pairing ?: return
        for (entry in owed) {
            // A release build's silent test ring never synced (onRingStarted), so it can't be stopped from there:
            if (entry.isSilent && !BuildConfig.DEBUG) continue
            if (entry.ringStartedAtMillis <= 0L) continue
            val alarm = alarmsRepository.getAlarm(entry.alarmId) ?: continue
            val syncId = ringSyncId(pairing, state, alarm) ?: continue
            if (SyncProtocol.appliesToLocalRing(
                    event, syncId, entry.ringStartedAtMillis, state.lastEndedRingStarts[syncId]
                )
            ) {
                owedRingRearm.dropRemoteDismissed(entry)
            }
        }
    }

    private suspend fun handleRemote(event: SyncEvent) {
        when (event.type) {
            SyncEvent.Type.DISMISSED, SyncEvent.Type.SNOOZED -> {
                recentRemoteRingEvents.addLast(event)
                while (recentRemoteRingEvents.size > 20) recentRemoteRingEvents.removeFirst()
                tryApplyToRing(event)
                tryApplyToOwedRings(event)
            }
            SyncEvent.Type.UPSERT -> applyUpsert(event)
            SyncEvent.Type.DELETE -> applyDelete(event)
            SyncEvent.Type.CODE_SHEET -> applyCodeSheet(event)
            SyncEvent.Type.RINGING, SyncEvent.Type.SCHEDULE -> Unit
        }
    }

    /** Fetches everything the server has for us, without waiting. */
    private suspend fun fetchOnce(pairing: SyncPairing) {
        val baseUrl = pairing.serverUrl ?: return
        repeat(MAX_FETCH_PAGES) {
            val after = store.get().lastSeq
            val response = server.poll(baseUrl, pairing.groupId, after, waitSeconds = 0)
            onServerContact(null)
            handleServerEvents(pairing, response)
            if (response.events.isEmpty() || response.last <= after) return
        }
    }

    // ---------------------------------------------------------------- alarm settings

    private suspend fun syncConfigQuietly() {
        try {
            configMutex.withLock {
                val pairing = store.get().pairing ?: return
                if (pairing.serverUrl == null) return
                fetchOnce(pairing)
                publishConfig(pairing)
                publishCodeSheet(pairing)
            }
            // Keeps the server's missed-alarm watchdog current after every change:
            sendSchedule()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            onServerContact(exception)
        }
    }

    private suspend fun publishConfig(pairing: SyncPairing) {
        val alarms = alarmsRepository.getAllAlarms().first()
        val now = clock.millis()

        // Give every alarm a shared id first, so ids stay stable even if posting fails:
        val state = store.update { current ->
            val links = current.links.toMutableMap()
            alarms.forEach { alarm -> links.getOrPut(alarm.alarmId) { UUID.randomUUID().toString() } }
            current.copy(links = links)
        }

        for (alarm in alarms) {
            val syncId = state.links[alarm.alarmId] ?: continue
            val config = alarm.toSyncedConfig()
            val fingerprint = config.fingerprint()
            if (state.known[syncId]?.fingerprint == fingerprint) continue

            val event = newEvent(SyncEvent.Type.UPSERT, syncId, null)
                .copy(config = config, editedAt = now)
            server.post(pairing.serverUrl!!, SyncProtocol.seal(pairing, event))
            store.update {
                it.copy(known = it.known + (syncId to KnownConfig(fingerprint, now)))
            }
        }

        val existingIds = alarms.map { it.alarmId }.toSet()
        for ((alarmId, syncId) in state.links) {
            if (alarmId in existingIds) continue
            val event = newEvent(SyncEvent.Type.DELETE, syncId, null).copy(editedAt = now)
            server.post(pairing.serverUrl!!, SyncProtocol.seal(pairing, event))
            store.update { it.copy(links = it.links - alarmId, known = it.known - syncId) }
        }
        onServerContact(null)
    }

    private suspend fun applyUpsert(event: SyncEvent) {
        val syncId = event.syncId ?: return
        val config = event.config ?: return
        val editedAt = event.editedAt ?: event.sentAt
        val state = store.get()
        val alarms = alarmsRepository.getAllAlarms().first()
        val local = alarms.map { ConfigMerge.LocalLinkedAlarm(it.alarmId, state.links[it.alarmId], it.toSyncedConfig()) }

        val decision = ConfigMerge.decideUpsert(
            syncId = syncId,
            config = config,
            editedAt = editedAt,
            localAlarms = local,
            remoteKnownSyncIds = state.remoteKnown,
            lastEditedAt = state.known[syncId]?.editedAt
        )

        val alarmId: Long = when (decision) {
            is ConfigMerge.Decision.Ignore -> {
                store.update { it.copy(remoteKnown = it.remoteKnown + syncId) }
                return
            }
            is ConfigMerge.Decision.Update -> decision.alarmId
            is ConfigMerge.Decision.Relink -> decision.alarmId
            is ConfigMerge.Decision.Create ->
                alarmsRepository.addOrEditAlarm(newAlarm(config))
        }

        if (decision !is ConfigMerge.Decision.Create) {
            val alarm = alarmsRepository.getAlarm(alarmId) ?: return
            alarmsRepository.addOrEditAlarm(alarm.withSyncedConfig(config))
        }

        // Record before scheduling, so the local change isn't sent straight back:
        store.update {
            it.copy(
                links = it.links.filterValues { id -> id != syncId } + (alarmId to syncId),
                known = it.known + (syncId to KnownConfig(config.fingerprint(), editedAt)),
                remoteKnown = it.remoteKnown + syncId
            )
        }
        reschedule(alarmId)
    }

    private suspend fun applyDelete(event: SyncEvent) {
        val syncId = event.syncId ?: return
        val state = store.get()
        val editedAt = event.editedAt ?: event.sentAt
        if ((state.known[syncId]?.editedAt ?: 0L) >= editedAt) return
        val alarmId = state.links.entries.firstOrNull { it.value == syncId }?.key
        if (alarmId != null) {
            val alarm = alarmsRepository.getAlarm(alarmId)
            // Never delete an alarm while it rings; it'll be removed on the next settings sync.
            if (alarm != null && runningFlagCheck.isReallyRunning(alarm, by = "sync_delete")) return
            if (alarm != null) deleteAlarm(alarmId)
        }
        store.update {
            it.copy(
                links = if (alarmId != null) it.links - alarmId else it.links,
                known = it.known - syncId,
                remoteKnown = it.remoteKnown + syncId
            )
        }
    }

    // ---------------------------------------------------------------- code sheet

    /** Sends this device's code sheet unless the other device already has it. */
    private suspend fun publishCodeSheet(pairing: SyncPairing) {
        val sheet = einkSettings.codeSheet.first() ?: return
        val key = codeSheetKey(sheet)
        if (store.get().sharedCodeSheetKey == key) return
        val plaintext = SyncProtocol.json.encodeToString(CodeSheet.serializer(), sheet).toByteArray()
        val event = newEvent(SyncEvent.Type.CODE_SHEET, null, null)
            .copy(sealedCodeSheet = CodeSheetCipher.seal(pairing, plaintext))
        server.post(pairing.serverUrl!!, SyncProtocol.seal(pairing, event))
        store.update { it.copy(sharedCodeSheetKey = key) }
    }

    /** Keeps whichever sheet is newer, so regenerating on either device replaces it on both. */
    private suspend fun applyCodeSheet(event: SyncEvent) {
        val pairing = store.get().pairing ?: return
        val sealed = event.sealedCodeSheet ?: return
        val plaintext = CodeSheetCipher.open(pairing, sealed) ?: return
        val remote = runCatching {
            SyncProtocol.json.decodeFromString(CodeSheet.serializer(), plaintext.decodeToString())
        }.getOrNull() ?: return
        val local = einkSettings.codeSheet.first()
        if (local != null && codeSheetKey(local) == codeSheetKey(remote)) {
            store.update { it.copy(sharedCodeSheetKey = codeSheetKey(remote)) }
            return
        }
        if (local != null && local.createdAtMillis >= remote.createdAtMillis) return
        // Record first, so the sheet isn't sent straight back:
        store.update { it.copy(sharedCodeSheetKey = codeSheetKey(remote)) }
        einkSettings.setCodeSheet(remote)
    }

    private fun codeSheetKey(sheet: CodeSheet): String = "${sheet.shortId}@${sheet.createdAtMillis}"

    private suspend fun reschedule(alarmId: Long) {
        val alarm = alarmsRepository.getAlarm(alarmId) ?: return
        // A ringing or snoozed alarm keeps its current schedule; the new settings apply from its
        // next occurrence.
        if (runningFlagCheck.isReallyRunning(alarm, by = "sync_reschedule") ||
            alarm.snoozeConfig.isAlarmSnoozed
        ) return
        if (alarm.isAlarmEnabled) {
            setAlarm(alarmId = alarmId, isReschedulingMissedAlarm = false)
        } else {
            disableAlarm(alarmId = alarmId)
        }
    }

    private suspend fun sendSchedule() {
        try {
            val state = store.get()
            val pairing = state.pairing ?: return
            if (pairing.serverUrl == null) return
            val schedule = alarmsRepository.getAllAlarms().first().mapNotNull { alarm ->
                val syncId = state.links[alarm.alarmId] ?: return@mapNotNull null
                val at = when {
                    alarm.snoozeConfig.isAlarmSnoozed -> alarm.snoozeConfig.nextSnoozedAlarmTimeInMillis
                    alarm.isAlarmEnabled -> alarm.nextAlarmTimeInMillis
                    else -> null
                } ?: return@mapNotNull null
                ScheduledRing(syncId, at)
            }
            postQuietly(pairing, newEvent(SyncEvent.Type.SCHEDULE, null, null).copy(schedule = schedule))
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- pairing

    enum class JoinResult(val message: String) {
        Joined("Paired."),
        NotAPairingCode("That isn't a QRAlarm pairing code."),
        TestCodeInRelease("That pairing code is from a test build; this app can't join it."),
        ReleaseCodeInTest("This test build can only join a pairing code made by a test build.")
    }

    suspend fun createPairing(serverUrl: String?): SyncPairing {
        val pairing = SyncPairing.create(serverUrl, isTest = BuildConfig.DEBUG)
        savePairing(pairing)
        return pairing
    }

    /** Debug and release builds never join each other's pairings (see [SyncPairing.isTest]). */
    suspend fun join(text: String): JoinResult {
        val pairing = SyncPairing.parse(text) ?: return JoinResult.NotAPairingCode
        if (pairing.isTest != BuildConfig.DEBUG) {
            return if (pairing.isTest) JoinResult.TestCodeInRelease else JoinResult.ReleaseCodeInTest
        }
        savePairing(pairing)
        return JoinResult.Joined
    }

    suspend fun setServerUrl(serverUrl: String?) {
        val pairing = store.get().pairing ?: return
        val url = serverUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        store.update { it.copy(pairingUri = pairing.copy(serverUrl = url).toUri(), lastServerError = null) }
        scope.launch { periodicSync() }
    }

    suspend fun unpair() {
        ble.stopAdvertising()
        store.update {
            SyncState(deviceId = it.deviceId)
        }
    }

    suspend fun currentPairing(): SyncPairing? = store.get().pairing

    /** Checks the server answers; returns null on success or the error text. */
    suspend fun testServer(): String? {
        val pairing = store.get().pairing ?: return "Not paired"
        val url = pairing.serverUrl ?: return "No server set"
        return try {
            server.poll(url, pairing.groupId, Long.MAX_VALUE / 2, waitSeconds = 0)
            onServerContact(null)
            null
        } catch (exception: Exception) {
            onServerContact(exception)
            exception.message ?: exception.javaClass.simpleName
        }
    }

    private suspend fun savePairing(pairing: SyncPairing) {
        store.update {
            // A new group starts clean: links and history belong to the old one.
            SyncState(deviceId = it.deviceId, pairingUri = pairing.toUri())
        }
        scope.launch { periodicSync() }
    }

    // ---------------------------------------------------------------- helpers

    private suspend fun postQuietly(pairing: SyncPairing, event: SyncEvent): Boolean {
        val url = pairing.serverUrl ?: return false
        return try {
            server.post(url, SyncProtocol.seal(pairing, event))
            onServerContact(null)
            true
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            onServerContact(exception)
            false
        }
    }

    private suspend fun onServerContact(error: Exception?) {
        val now = clock.millis()
        store.update {
            if (error == null) it.copy(lastServerContactAt = now, lastServerError = null)
            else it.copy(lastServerError = error.message ?: error.javaClass.simpleName)
        }
    }

    private suspend fun newEvent(type: SyncEvent.Type, syncId: String?, ringStartedAt: Long?): SyncEvent =
        SyncEvent(
            id = UUID.randomUUID().toString(),
            deviceId = store.get().deviceId,
            deviceName = deviceName,
            type = type,
            syncId = syncId,
            ringStartedAt = ringStartedAt,
            sentAt = clock.millis()
        )

    private fun newAlarm(config: SyncedAlarmConfig): Alarm = Alarm(
        alarmId = 0,
        alarmHourOfDay = config.hour,
        alarmMinute = config.minute,
        isAlarmEnabled = config.enabled,
        isAlarmRunning = false,
        repeatingMode = Alarm.RepeatingMode.Once,
        nextAlarmTimeInMillis = clock.millis(),
        snoozeConfig = Alarm.SnoozeConfig(
            snoozeMode = Alarm.SnoozeMode(config.snoozes, config.snoozeMinutes),
            numberOfSnoozesLeft = config.snoozes,
            isAlarmSnoozed = false,
            nextSnoozedAlarmTimeInMillis = null
        ),
        ringtone = Alarm.Ringtone.GENTLE_GUITAR,
        customRingtoneUriString = null,
        alarmVolumeMode = Alarm.AlarmVolumeMode.System,
        areVibrationsEnabled = true,
        // How to stop it is this device's choice (doc/adr/0002): start strict.
        isUsingCode = true,
        assignedCode = null,
        isOpenCodeLinkEnabled = false,
        cancelLockDurationInMinutes = DEFAULT_CANCEL_LOCK_DURATION_IN_MINUTES,
        isEmergencyTaskEnabled = config.emergency,
        alarmLabel = config.label,
        gentleWakeUpDurationInSeconds = DEFAULT_GENTLE_WAKE_UP_DURATION_IN_SECONDS,
        temporaryMuteDurationInSeconds = DEFAULT_TEMPORARY_MUTE_DURATION_IN_SECONDS,
        skipAlarmUntilTimeInMillis = config.skipUntil,
        einkOptions = EInkAlarmOptions()
    ).withSyncedConfig(config)

    companion object {
        private const val CONFIG_DEBOUNCE_MILLIS = 3_000L
        private const val LONG_POLL_SECONDS = 20
        private const val BLE_ADVERT_MILLIS = 10 * 60 * 1000L
        private const val BLE_SCAN_FIRST_RETRY_MILLIS = 5_000L
        private const val BLE_SCAN_MAX_RETRY_MILLIS = 30_000L
        private const val POST_ATTEMPTS = 12
        private const val MAX_FETCH_PAGES = 20
    }
}

/** The shared part of an alarm. */
fun Alarm.toSyncedConfig(): SyncedAlarmConfig = SyncedAlarmConfig(
    hour = alarmHourOfDay,
    minute = alarmMinute,
    days = (repeatingMode as? Alarm.RepeatingMode.Days)?.repeatingDaysOfWeek
        ?.map { it.value }?.distinct()?.sorted() ?: emptyList(),
    enabled = isAlarmEnabled,
    label = alarmLabel,
    emergency = isEmergencyTaskEnabled,
    snoozes = snoozeConfig.snoozeMode.numberOfSnoozes,
    snoozeMinutes = snoozeConfig.snoozeMode.snoozeDurationInMinutes,
    skipUntil = skipAlarmUntilTimeInMillis,
    chain = einkOptions.chainDelaysMinutes,
    doNotLeave = einkOptions.isDoNotLeaveEnabled,
    powerOffGuard = einkOptions.isPowerOffGuardEnabled,
    blockVolumeDown = einkOptions.isBlockVolumeDownEnabled,
    keepRingerOn = einkOptions.isKeepRingerOnEnabled
)

/**
 * Applies the shared part; ringtone, volume, codes, "require code", the dismiss method and the
 * beacon / earbud ticks stay as they are (doc/adr/0002).
 */
fun Alarm.withSyncedConfig(config: SyncedAlarmConfig): Alarm = copy(
    alarmHourOfDay = config.hour,
    alarmMinute = config.minute,
    repeatingMode = if (config.days.isEmpty()) {
        Alarm.RepeatingMode.Once
    } else {
        Alarm.RepeatingMode.Days(config.days.distinct().sorted().map { DayOfWeek.of(it) })
    },
    isAlarmEnabled = config.enabled,
    alarmLabel = config.label,
    isEmergencyTaskEnabled = config.emergency,
    snoozeConfig = snoozeConfig.copy(
        snoozeMode = Alarm.SnoozeMode(config.snoozes, config.snoozeMinutes),
        numberOfSnoozesLeft = if (snoozeConfig.isAlarmSnoozed) {
            snoozeConfig.numberOfSnoozesLeft.coerceAtMost(config.snoozes)
        } else {
            config.snoozes
        }
    ),
    skipAlarmUntilTimeInMillis = config.skipUntil,
    einkOptions = einkOptions.copy(
        chainDelaysMinutes = config.chain,
        isDoNotLeaveEnabled = config.doNotLeave,
        isPowerOffGuardEnabled = config.powerOffGuard,
        isBlockVolumeDownEnabled = config.blockVolumeDown,
        isKeepRingerOnEnabled = config.keepRingerOn
    )
)
