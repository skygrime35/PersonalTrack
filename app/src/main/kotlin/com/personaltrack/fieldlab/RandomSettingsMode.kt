package com.personaltrack.fieldlab

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import com.personaltrack.data.settings.RecordingSettings
import com.personaltrack.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * Random settings mode (preprod field test): while [State.enabled], every 20 to 60 minutes
 * ([RandomSettingsPlanner]) a new combination of interval, ultra-precision and auto-pause is written through
 * [SettingsRepository.setRecordingSettings], the path a user change takes, so a running recording reacts exactly as
 * to the user.
 *
 * **Scheduler.** The due time is persisted ([State.nextChangeAtMillis], wall clock, so it survives process death and a
 * reboot) and [start] runs a coroutine in the app scope that sleeps at most [MAX_SLEEP_MILLIS] at a time and applies the
 * change once due ([applyIfDue]); [tick] (called on every delivered fix while recording) catches a sleep the CPU's deep
 * sleep stretched. No AlarmManager: an exact alarm needs the SCHEDULE_EXACT_ALARM grant and a receiver in the shipped
 * manifest, an inexact one drifts by many minutes in Doze, and neither is needed while the foreground recording service
 * keeps the process and its fix callbacks alive. Outside a recording a due change applies when the process next runs.
 *
 * [consumeRandomMarker] tells the field log whether a settings change it observes came from here.
 */
class RandomSettingsMode(
    private val store: DataStore<Preferences>,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
) {
    data class State(val enabled: Boolean, val nextChangeAtMillis: Long?)

    private object Keys {
        val enabled = booleanPreferencesKey("random_settings_enabled")
        val nextChangeAt = longPreferencesKey("random_settings_next_change_at")
    }

    val state: Flow<State> =
        store.data.map { State(it[Keys.enabled] ?: false, it[Keys.nextChangeAt]) }.distinctUntilChanged()

    private val mutex = Mutex()

    /** The combination this mode last wrote and when; see [consumeRandomMarker]. */
    @Volatile
    private var pendingRandom: Pair<RecordingSettings, Long>? = null

    /** Starts the scheduler loop (once, in the app scope). */
    fun start(): Job =
        scope.launch {
            state.collectLatest { st ->
                if (!st.enabled) return@collectLatest
                val due = st.nextChangeAtMillis
                if (due == null) {
                    withContext(NonCancellable) { scheduleNext() }
                    return@collectLatest
                }
                while (due > clock()) delay(minOf(due - clock(), MAX_SLEEP_MILLIS))
                withContext(NonCancellable) { applyIfDue() }
            }
        }

    suspend fun setEnabled(enabled: Boolean) {
        mutex.withLock {
            store.edit {
                it[Keys.enabled] = enabled
                if (enabled) {
                    it[Keys.nextChangeAt] = clock() + RandomSettingsPlanner.nextDelayMillis(random)
                } else {
                    it.remove(
                        Keys.nextChangeAt,
                    )
                }
            }
        }
    }

    /** Applies a new combination now and schedules the next one (the section's "change now"). */
    suspend fun changeNow(): RecordingSettings = mutex.withLock { applyAndReschedule() }

    /** Applies a new combination when enabled and due; true when it did. */
    suspend fun applyIfDue(): Boolean =
        mutex.withLock {
            val st = state.first()
            val due = st.nextChangeAtMillis
            if (!st.enabled || due == null || clock() < due) return@withLock false
            applyAndReschedule()
            true
        }

    /** Non-blocking [applyIfDue], for the recording service's fix callback. */
    fun tick() {
        scope.launch { applyIfDue() }
    }

    /** True when [observed] is the combination this mode wrote within [MARKER_VALID_MILLIS] (then forgotten, so a later
     *  equal user change, or one long after a write no recording observed, is not mistaken for it). */
    fun consumeRandomMarker(observed: RecordingSettings): Boolean {
        val (written, at) = pendingRandom ?: return false
        if (written != observed || clock() - at > MARKER_VALID_MILLIS) return false
        pendingRandom = null
        return true
    }

    private suspend fun scheduleNext() {
        mutex.withLock { store.edit { it[Keys.nextChangeAt] = clock() + RandomSettingsPlanner.nextDelayMillis(random) } }
    }

    private suspend fun applyAndReschedule(): RecordingSettings {
        val next = RandomSettingsPlanner.nextCombination(random, settings.recordingSettings.first())
        pendingRandom = next to clock()
        settings.setRecordingSettings(next)
        store.edit { it[Keys.nextChangeAt] = clock() + RandomSettingsPlanner.nextDelayMillis(random) }
        return next
    }

    companion object {
        /** Longest single sleep of the loop: bounds the lateness a deep-sleep-stretched delay can add when no fix ticks. */
        const val MAX_SLEEP_MILLIS = 60_000L

        /** How long a write stays attributable to this mode: the settings flow re-emits within milliseconds. */
        const val MARKER_VALID_MILLIS = 10_000L
    }
}
