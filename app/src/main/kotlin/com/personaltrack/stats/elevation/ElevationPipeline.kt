package com.personaltrack.stats.elevation

import com.personaltrack.recording.BarometricAltimeter
import kotlin.math.abs

/** One recorded fix, reduced to what elevation correction needs. Deliberately not a Room entity:
 * the pipeline is a pure engine and must stay callable from tests, from a GPX import, or from a
 * live recording buffer, none of which own a `TrackPointEntity`.
 */
data class ElevationSample(
    val lat: Double,
    val lon: Double,
    val timestampMillis: Long,
    /** Raw GNSS altitude, height above the WGS84 ellipsoid — what `Location.altitude` returns. */
    val gpsAltitudeEllipsoidMeters: Double? = null,
    /** `Location.getVerticalAccuracyMeters`, a 68 % confidence radius; null when unreported. */
    val verticalAccuracyMeters: Float? = null,
    /** Nearest barometer reading, ultra mode only. */
    val pressureHpa: Float? = null,
)

/** Where a corrected altitude came from — it sets how much that value can be trusted. */
enum class ElevationSource {
    /** Geoid-corrected GNSS altitude: always available outdoors, tens of metres of noise. */
    GPS_MSL,

    /** Bilinear DEM sample: no drift, ~3-6 m RMSE, blind to bridges and below-cell relief. */
    DEM,

    /** Barometric shape re-anchored on an absolute source: the best fine vertical resolution. */
    BAROMETER,

    /** No altitude could be derived for this point. */
    NONE,
}

/** Per-point corrected altitude and its provenance, parallel to the input list. */
data class ElevationTrack(
    val altitudesMeters: List<Double?>,
    val sources: List<ElevationSource>,
)

/**
 * Derives corrected mean-sea-level altitudes from stored fixes. Nothing here mutates what was
 * recorded: raw GNSS altitude stays in the database exactly as the chipset reported it, and every
 * correction is recomputed from it on read, so improving this engine improves old trips too.
 *
 * Four signals, each used for what it is actually good at:
 * - **[Geoid]** removes the systematic ellipsoid-to-MSL bias (~+45 m over France). Always applied.
 * - **[DemSampler]** replaces the noisy per-fix altitude with terrain elevation, except when the
 *   two disagree by more than [BRIDGE_CANOPY_GUARD_METERS] — a viaduct deck, a tunnel or dense
 *   canopy, where the DEM describes something other than where the user is.
 * - **[BarometricAltimeter]** owns fine vertical movement when pressure was recorded, re-anchored
 *   on the DEM/GPS level by slow recalibration so weather drift cannot accumulate.
 * - **Vertical accuracy** weights how strongly a GPS-derived value is trusted, both as a
 *   recalibration anchor and inside the smoothing window.
 *
 * Deliberately not fused with a Kalman filter: OpenTracks, the closest comparable app, does not,
 * and the sources here are complementary rather than competing measurements of one state.
 */
class ElevationPipeline(
    private val geoid: Geoid? = null,
    private val dem: DemSampler? = null,
) {
    private data class Anchor(val meters: Double, val source: ElevationSource)

    /** Corrects [samples] in place order; the result lists are always the same length as the input. */
    fun correct(samples: List<ElevationSample>): ElevationTrack {
        if (samples.isEmpty()) return ElevationTrack(emptyList(), emptyList())
        val anchors = samples.map(::anchorFor)
        val altitudes = anchors.mapTo(ArrayList(samples.size)) { it?.meters }
        val sources = anchors.mapTo(ArrayList(samples.size)) { it?.source ?: ElevationSource.NONE }
        if (samples.count { it.pressureHpa != null } >= MIN_PRESSURE_SAMPLES) {
            applyBarometer(samples, anchors, altitudes, sources)
        }
        ElevationSmoothing.smoothGpsRuns(altitudes, sources, samples)
        return ElevationTrack(altitudes, sources)
    }

    /**
     * The absolute reference for one sample, before any barometer: the DEM where it is credible,
     * the geoid-corrected GPS altitude otherwise.
     *
     * The bridge/canopy guard needs both values in the same datum, so it only runs when a geoid is
     * available; without one the GPS branch is still an ellipsoid height and the comparison would
     * measure the undulation instead of a disagreement, rejecting the DEM everywhere in Europe.
     */
    private fun anchorFor(sample: ElevationSample): Anchor? {
        val gpsMsl =
            sample.gpsAltitudeEllipsoidMeters?.let { raw ->
                geoid?.mslFromEllipsoid(raw, sample.lat, sample.lon) ?: raw
            }
        val demMsl = dem?.elevationMslAt(sample.lat, sample.lon)
        return when {
            demMsl != null && gpsMsl != null && geoid != null ->
                if (abs(demMsl - gpsMsl) > BRIDGE_CANOPY_GUARD_METERS) {
                    Anchor(gpsMsl, ElevationSource.GPS_MSL)
                } else {
                    Anchor(demMsl, ElevationSource.DEM)
                }
            demMsl != null -> Anchor(demMsl, ElevationSource.DEM)
            gpsMsl != null -> Anchor(gpsMsl, ElevationSource.GPS_MSL)
            else -> null
        }
    }

    /**
     * Overwrites every point that carries a pressure reading with the barometric altitude,
     * recalibrated point by point onto the anchors. The first anchor snaps the level; later ones
     * nudge it, weighted down when the anchor is a GPS fix rather than the DEM and further down
     * when that fix reports poor vertical accuracy.
     *
     * Points with no pressure reading keep their anchor value and source, so a sensor gap degrades
     * to DEM/GPS rather than to a fabricated interpolation.
     */
    private fun applyBarometer(
        samples: List<ElevationSample>,
        anchors: List<Anchor?>,
        altitudes: MutableList<Double?>,
        sources: MutableList<ElevationSource>,
    ) {
        val altimeter = BarometricAltimeter()
        samples.forEachIndexed { index, sample ->
            val pressure = sample.pressureHpa
            if (pressure != null) altimeter.onSample(pressure.toDouble(), sample.timestampMillis)
            val anchor = anchors[index]
            if (anchor != null) altimeter.recalibrate(anchor.meters, anchorWeight(anchor, sample.verticalAccuracyMeters))
            val barometric = altimeter.smoothedAltitudeMeters
            if (pressure != null && barometric != null) {
                altitudes[index] = barometric
                sources[index] = ElevationSource.BAROMETER
            }
        }
    }

    /** How hard one anchor pulls the barometric level: full weight for a DEM sample, less for GPS. */
    private fun anchorWeight(
        anchor: Anchor,
        verticalAccuracyMeters: Float?,
    ): Double =
        when (anchor.source) {
            ElevationSource.DEM -> BarometricAltimeter.SLOW_RECALIBRATION_WEIGHT
            else -> BarometricAltimeter.SLOW_RECALIBRATION_WEIGHT * ElevationSmoothing.verticalAccuracyWeight(verticalAccuracyMeters)
        }

    companion object {
        /**
         * Beyond this gap between the DEM and the GPS altitude, the DEM is describing the ground
         * under a viaduct, the roof of a tunnel or a forest canopy rather than the user's own
         * altitude, so snapping to it would invent a dip that never happened. Sized well above the
         * DEM's own 3-6 m RMSE and above ordinary GPS vertical noise, and below the depth of the
         * bridge/tunnel cases it exists to catch. Field-tuning candidate.
         */
        const val BRIDGE_CANOPY_GUARD_METERS = 40.0

        /** Fewer readings than this is a sensor hiccup, not a usable barometric track. */
        const val MIN_PRESSURE_SAMPLES = 3
    }
}
