package com.personaltrack.recording

import android.content.Context
import android.location.Location
import com.personaltrack.recording.sensors.FusedLocationSource
import com.personaltrack.recording.sensors.GnssQuality
import com.personaltrack.recording.sensors.GnssQualityMonitor
import com.personaltrack.recording.sensors.LocationSource
import com.personaltrack.recording.sensors.PressureSensor
import com.personaltrack.recording.sensors.RawGpsLocationSource
import com.personaltrack.recording.sensors.StillnessSensor
import com.personaltrack.recording.sensors.isStale
import com.personaltrack.data.settings.LocationSource as LocationSourceSetting

/**
 * Lifecycle holder for every hardware feed [RecordingService] listens to, so the service itself stays
 * a thin orchestrator: the location source (swappable between the fused provider and raw GNSS, see
 * [LocationSourceSetting]), the GNSS status monitor, the accelerometer stillness feed and the
 * barometer.
 *
 * Three distinct lifetimes, deliberately not merged:
 *  - **location** ([startLocation]/[stopLocation]) is re-requested whenever the interval, the
 *    precision mode or the chosen source changes — the source instance itself is cached per kind, so
 *    an ordinary interval change reuses it and only a real source switch builds a new one;
 *  - **ambient** ([startAmbient]/[stopAmbient]) — GNSS status and stillness — runs for as long as the
 *    service records, in every mode: both are cheap (a status callback the chipset already produces,
 *    and a ~16 Hz batched accelerometer) and both feed gates that matter at any sampling rate;
 *  - **barometer** ([setBarometerEnabled]) is ultra-precision only, since it exists purely to give the
 *    read-time elevation pipeline a pressure sample next to each stored point.
 *
 * Every reader below reports *absence* honestly rather than a plausible default: [freshGnssQuality]
 * returns null on a stale snapshot, [imuStill] null when no accelerometer feed is running, and
 * [pressureHpa] null whenever the barometer is off — [PressureSensor.latestHpa] keeps its last sample
 * after `stop()`, which would otherwise leak a minutes-old reading into points recorded long after
 * ultra-precision was turned back off.
 */
internal class RecordingSensors(private val context: Context) {
    private val gnssMonitor = GnssQualityMonitor(context)
    private val stillness = StillnessSensor(context)
    private val pressure = PressureSensor(context)

    private var activeSource: LocationSource? = null
    private var activeKind: LocationSourceSetting? = null
    private var stillnessActive = false
    private var barometerActive = false

    /**
     * Requests fixes from the source matching [kind], replacing any pending request (the underlying
     * [LocationSource.start] stops itself first). Returns what [LocationSource.start] returned: false
     * means nothing is pending — fine location not granted, or the underlying provider disabled — and
     * the caller must handle that rather than assume fixes will arrive.
     */
    fun startLocation(
        kind: LocationSourceSetting,
        intervalMillis: Long,
        minUpdateIntervalMillis: Long,
        waitForAccurateLocation: Boolean,
        onFix: (Location) -> Unit,
    ): Boolean = sourceFor(kind).start(intervalMillis, minUpdateIntervalMillis, waitForAccurateLocation, onFix)

    fun stopLocation() {
        activeSource?.stop()
    }

    /** GNSS status and stillness: started for the whole recording session, whatever the precision mode. */
    fun startAmbient() {
        gnssMonitor.start()
        stillnessActive = stillness.start()
    }

    fun stopAmbient() {
        gnssMonitor.stop()
        stillness.stop()
        stillnessActive = false
    }

    /** Ultra-precision only (see the class doc): the barometer runs solely to stamp stored points. */
    fun setBarometerEnabled(enabled: Boolean) {
        if (enabled) {
            barometerActive = pressure.start()
        } else {
            pressure.stop()
            barometerActive = false
        }
    }

    fun stopAll() {
        stopLocation()
        stopAmbient()
        setBarometerEnabled(false)
    }

    /** Latest GNSS snapshot, or null when none has arrived yet or the last one is stale relative to
     *  [nowElapsedMillis] (same `SystemClock.elapsedRealtime()` basis [GnssQualityMonitor] stamps with). */
    fun freshGnssQuality(nowElapsedMillis: Long): GnssQuality? = gnssMonitor.latest?.takeUnless { it.isStale(nowElapsedMillis) }

    /** True when the accelerometer says the device is motionless, false when it says otherwise, null
     *  when there is no feed to ask (no accelerometer, or registration refused) — the three cases
     *  [AutoPauseDetector.onFix]'s `imuStill` parameter distinguishes. */
    val imuStill: Boolean?
        get() = if (stillnessActive) stillness.isStill else null

    /** Most recent barometer sample, null unless the barometer is currently running and has produced one. */
    val pressureHpa: Float?
        get() = if (barometerActive) pressure.latestHpa else null

    /** Reuses the cached source while the kind is unchanged; a real switch stops the old one first. */
    private fun sourceFor(kind: LocationSourceSetting): LocationSource {
        val current = activeSource
        if (current != null && activeKind == kind) return current
        current?.stop()
        val created =
            when (kind) {
                LocationSourceSetting.FUSED -> FusedLocationSource(context)
                LocationSourceSetting.RAW_GPS -> RawGpsLocationSource(context)
            }
        activeSource = created
        activeKind = kind
        return created
    }
}
