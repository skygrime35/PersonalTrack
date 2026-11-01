package com.personaltrack.data.settings

/**
 * The three settings the recording service reacts to, read from one DataStore snapshot
 * ([SettingsRepository.recordingSettings]) so a change written in one edit ([SettingsRepository.setRecordingSettings])
 * is seen as one change, never as a half-applied mix.
 */
data class RecordingSettings(
    val intervalSeconds: Int,
    val ultraPrecision: Boolean,
    val autoPause: Boolean,
)
