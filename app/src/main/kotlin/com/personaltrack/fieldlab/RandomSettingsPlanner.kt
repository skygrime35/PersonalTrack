package com.personaltrack.fieldlab

import com.personaltrack.data.settings.RecordingSettings
import com.personaltrack.data.settings.SettingsRepository
import kotlin.random.Random

/**
 * The draws of the random settings mode ([RandomSettingsMode]), pure: the next combination of the GPS interval
 * (3, 7 or 12 s), ultra-precision and auto-pause (12 combinations, never the one in force), and the delay before the
 * draw after it (uniform over [MIN_DELAY_MILLIS]..[MAX_DELAY_MILLIS]). Ultra-precision samples at 1 s whatever the interval,
 * so the three ultra combinations sample alike; they still differ in the interval the service returns to.
 */
object RandomSettingsPlanner {
    const val MIN_DELAY_MILLIS = 20L * 60_000
    const val MAX_DELAY_MILLIS = 60L * 60_000

    val COMBINATIONS: List<RecordingSettings> =
        SettingsRepository.INTERVAL_CHOICES.flatMap { interval ->
            listOf(false, true).flatMap { ultra -> listOf(false, true).map { autoPause -> RecordingSettings(interval, ultra, autoPause) } }
        }

    fun nextCombination(
        random: Random,
        current: RecordingSettings?,
    ): RecordingSettings = COMBINATIONS.filter { it != current }.random(random)

    fun nextDelayMillis(random: Random): Long = random.nextLong(MIN_DELAY_MILLIS, MAX_DELAY_MILLIS + 1)
}
