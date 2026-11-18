package com.personaltrack.stats.smoothing

/**
 * Every tuning constant of [RobustTrackSmoother], in one place, each with the reason for its value.
 * Values were chosen against the synthetic evaluation in `SmootherEvaluationTest` (walk, slow walk,
 * stop-and-go, bike, car; 1 s and 7 s sampling; 2 % multipath outliers); retune there, not here.
 */
internal object SmoothingModel {
    // --- Runs ---------------------------------------------------------------------------------

    /** Past this, the constant-velocity link between two fixes is fiction and the track is cut into
     *  independent runs. Same horizon as the 0.20 display smoother this one replaced, so a 7 s
     *  cadence missing one fix (14 s) is still bridged. */
    const val MAX_GAP_MILLIS = 15_000L

    /** A gap over [MAX_GAP_MILLIS] stays inside a run when the Doppler reads still at both ends and the
     *  two fixes lie within this distance... */
    const val STATIONARY_BRIDGE_MIN_METERS = 30.0

    /** ...or this many times the worse of their reported accuracies, if larger. */
    const val STATIONARY_BRIDGE_ACCURACY_FACTOR = 3.0

    /**
     * Doppler speed sigma at either end of a stationary bridge, at most. A receiver at rest reads its
     * speed to a few tenths of a metre per second; pre-0.21 trips stored no speed accuracy, and with
     * [FALLBACK_SPEED_ACCURACY_MPS] the zero-velocity update was too weak to hold a stop whose fixes
     * scatter 20-40 m: on a real backup the drawn length of such stops fell from 26 to 5 km with it.
     */
    const val STILL_SPEED_SIGMA_MPS = 0.2

    /**
     * Step a stationary bridge is modelled as. Its real length (18-200 s) would spread minutes of
     * process noise over a receiver that did not move; 15 s drew three times the stationary length of
     * 5 s on the bench's sparse-stop scenarios (and twice on a real backup), because 6 m between two
     * fixes still read as motion.
     */
    const val STATIONARY_BRIDGE_STEP_MILLIS = 5_000L

    /** Below three points a run has no interior: the endpoints would carry the whole estimate and
     *  the robust residuals would be meaningless. Such runs come back raw. */
    const val MIN_RUN_POINTS = 3

    /** An isolated far fix ([IsolatedFixes]): a short run whose two joins both exceed this... */
    const val ISOLATED_MIN_JOIN_METERS = 100.0

    /** ...and this many times its worst reported accuracy (a sound fix stays within about 2)... */
    const val ISOLATED_ACCURACY_FACTOR = 5.0

    /** ...and this many times the straight line between its two neighbours: out and back, not a
     *  detour the neighbours confirm. */
    const val ISOLATED_BYPASS_FACTOR = 2.0

    /** At a standstill (every fix of the run reports a Doppler speed under [LOW_SPEED_LINEARIZATION_MPS]
     *  and neither neighbour reports more) the joins need only exceed this... */
    const val ISOLATED_STILL_MIN_JOIN_METERS = 50.0

    /** ...and this many times the run's worst reported accuracy: a fix whose own Doppler and its
     *  neighbours' say nobody moved cannot be a real excursion, only a far fix. */
    const val ISOLATED_STILL_ACCURACY_FACTOR = 3.0

    /** A run of up to this many points can be an isolated far fix: under [MIN_RUN_POINTS] always, this
     *  long only at a standstill, where three fixes out and back together are no more a real excursion
     *  than one (a run this short has too few neighbours to outvote them). */
    const val ISOLATED_MAX_RUN_POINTS = 3

    /** A run-end jump at a standstill ([RunInputs]): longer than this... */
    const val STILL_JUMP_MIN_METERS = 50.0

    /** ...and faster than this, where the Doppler at both ends reads under
     *  [LOW_SPEED_LINEARIZATION_MPS]. */
    const val STILL_JUMP_MIN_SPEED_MPS = 15.0

    /** Duplicate or out-of-order timestamps would make the predicted covariance singular. */
    const val MIN_STEP_SECONDS = 0.001

    // --- Position measurement -----------------------------------------------------------------

    /** `R = accuracy^2` per axis. Android's accuracy is a 68 % *radius*, about 1.5 per-axis sigmas,
     *  so this is deliberately conservative: it leaves margin for the optimistic accuracies of urban
     *  multipath, and the robust kernel constants below are expressed in this same unit. */
    const val FALLBACK_ACCURACY_METERS = 20.0

    /** An optimistic (or zero) accuracy must not pin the estimate to a single fix. */
    const val MIN_ACCURACY_METERS = 1.0

    /** Correlation time of a fused fix's error (see [RunInputs] `correlationInflation`). */
    const val ERROR_CORRELATION_SECONDS = 3.0

    // --- Doppler velocity measurement ---------------------------------------------------------

    /** Speed sigma when the fix stored a speed but no speed accuracy: conservative, so an
     *  unqualified speed still helps without overruling the positions. */
    const val FALLBACK_SPEED_ACCURACY_MPS = 1.0

    /** Some chipsets report near-zero speed accuracy; below this the velocity would be treated as
     *  exact and a single glitch would bend the track. */
    const val MIN_SPEED_ACCURACY_MPS = 0.1

    /**
     * Below this Doppler speed the bearing is ignored, even when stored. Fused providers hold or
     * freeze the last heading at walking-stop speeds, so a bearing there is not a measurement of the
     * current direction. The speed alone still constrains the velocity (see [LOW_SPEED_LINEARIZATION_MPS]).
     */
    const val BEARING_MIN_SPEED_MPS = 1.0

    /**
     * Heading error that remains however fast the receiver moves (heading smoothing and latency in
     * the provider). The rest of the bearing variance is `(speedSigma / speed)^2`: that is what a
     * velocity *vector* measured with isotropic noise `speedSigma` looks like in polar form, and it
     * makes the bearing weaker as the speed drops. Cross-track velocity variance is therefore
     * `speedSigma^2 + (speed * floor)^2`.
     */
    const val BEARING_FLOOR_RADIANS = 5.0 * Math.PI / 180.0

    /**
     * Speed-only constraint (no usable bearing): below this linearisation speed the direction of
     * motion is unknown, so the reading acts as an isotropic low-velocity constraint (the zero
     * velocity update); above it, as a constraint on the velocity magnitude along the estimated
     * direction (an EKF linearisation, re-linearised on the smoothed velocity on every pass).
     */
    const val LOW_SPEED_LINEARIZATION_MPS = 0.5

    // --- Bearing consistency ([BearingConsistency], which justifies each value) ---------------

    /** A chord judges a bearing once at least this many times the sum of its ends' accuracies long. */
    const val CHORD_SIGMAS = 3.0

    /** Longest stretch a chord may span. */
    const val MAX_BASELINE_MILLIS = 30_000L

    /** A bearing further than this outside the bracket of its two chords' headings is rejected. */
    const val TOLERANCE_DEG = 45.0

    /** A wider bracket (a U-turn between the chords) gives no verdict. */
    const val MAX_BRACKET_DEG = 120.0

    /** Chord length over the Doppler distance of its fixes outside this range gives no verdict. */
    const val MIN_PATH_RATIO = 0.5
    const val MAX_PATH_RATIO = 2.0

    /** The bearing stream is broken when at least this share of its tested bearings is rejected... */
    const val BROKEN_SHARE = 0.25

    /** ...out of at least this many. */
    const val MIN_TESTED = 5

    /** Least time between two tested bearings. */
    const val TEST_SPACING_SECONDS = 5.0

    // --- Process noise (continuous white-noise acceleration, per axis) ------------------------

    /** Apparent regime from the highest Doppler speed within this many points either side: a max,
     *  so a braking or turning moment keeps the higher-dynamics noise of the regime around it. */
    const val REGIME_HALF_WINDOW_POINTS = 3

    const val WALK_MAX_SPEED_MPS = 2.5
    const val CYCLE_MAX_SPEED_MPS = 8.0

    /**
     * Acceleration sigmas, m/s^2, deliberately below the peak accelerations of each regime (a 5 m/s
     * bike turn of radius 10 m is 2.5 m/s^2, a 30 m roundabout at 10 m/s 3.3 m/s^2): with a Doppler
     * velocity at every fix the turn is carried by the velocity measurements, and a turn the Doppler
     * sees between two sparse fixes raises `q` on its own ([MANEUVER_Q_SCALE]). These only set how
     * hard straight stretches are smoothed. Doubling cycle/drive cost 4 % RMS in the evaluation for
     * no measurable corner gain.
     */
    const val WALK_ACCELERATION_SIGMA = 0.5
    const val CYCLE_ACCELERATION_SIGMA = 1.0
    const val DRIVE_ACCELERATION_SIGMA = 2.0

    /** Stillness regime (see [ProcessNoise]): below this smoothed speed over the whole window. */
    const val STILL_MAX_SPEED_MPS = 0.3

    /** A parked receiver: the model may still absorb the slow wander of the fixes' correlated error,
     *  not their second-to-second noise. */
    const val STILL_ACCELERATION_SIGMA = 0.05

    /**
     * A stretch the Doppler reports still ([RunInputs.dopplerStill]) for at least this long is a parked
     * receiver whose fixes wander, not a pause in a walk: inside it the position is held constant
     * ([LONG_STILL_ACCELERATION_SIGMA], [LONG_STILL_SPEED_SIGMA_MPS]) and the drawn stop collapses to a
     * point instead of following the wander. Real fused fixes indoors wander 4-9 m per axis over minutes
     * at an optimistic 3.0 m accuracy, smoothly enough (1 s steps of 5-7 cm) to read as slow motion to
     * [STILL_ACCELERATION_SIGMA]. The bound is five times the longest Doppler dip of a real walk (11 s),
     * and sits at the end of the 40-60 s stops at whose ends a stiffer stillness applied to every
     * Doppler-still window drew hooks on the bench's held-out walks (with the window's 3-fix margins a stop
     * must last about 66 s at 1 Hz). Bench: 60 s and 90 s collapse the indoor stops alike; 60 s also
     * calms the real 1 Hz walks' stops a little (TUNING walk heading jitter 6.46 -> 6.44 deg), held-out
     * walks are unchanged either way.
     */
    const val LONG_STILL_MILLIS = 60_000L

    /** A long stillness also needs the raw fixes to have moved less than this over every
     *  [LONG_STILL_DRIFT_SPAN_MILLIS] of it (0.5 m/s): a device reporting a still Doppler while it moves
     *  must not have its path collapsed. */
    const val LONG_STILL_MAX_DRIFT_METERS = 30.0
    const val LONG_STILL_DRIFT_SPAN_MILLIS = 60_000L

    /** Acceleration sigma between two points of a long stillness: near zero, the position is a constant. */
    const val LONG_STILL_ACCELERATION_SIGMA = 1.0e-5

    /** Zero-velocity update inside a long stillness, whatever the Doppler reads (its 0.07 m/s bias at
     *  rest is not a velocity). */
    const val LONG_STILL_SPEED_SIGMA_MPS = 0.001

    /** A Doppler velocity change counts as a manoeuvre beyond this many sigmas of its own noise
     *  (about 2 % false alarms on a straight for a 2D Rayleigh-distributed noise norm). */
    const val MANEUVER_NOISE_FACTOR = 2.0

    /**
     * `q = scale * excess^2 / dt` for a manoeuvre the Doppler saw ([ProcessNoise]). With scale 1 the
     * step's velocity noise is exactly the measured change, but its position noise
     * (`excess * dt / sqrt(3)`) assumes the change is spread evenly over the step, whereas a corner
     * takes 2-3 s of a 7 s step and can displace the path by up to `excess * dt / 2`. Scale 3 gives
     * `excess * dt` at one sigma: the worst case fits comfortably, straights are untouched.
     */
    const val MANEUVER_Q_SCALE = 3.0

    /** No Doppler speed anywhere near the point (old or imported data): the legacy smoother's value,
     *  which covers walking to driving with a single number. */
    const val DEFAULT_ACCELERATION_SIGMA = 1.5

    // --- Initial state ------------------------------------------------------------------------

    /** Effectively uninformative, so the first fix's own robust weight decides its influence. */
    const val INITIAL_POSITION_VARIANCE = 1.0e8

    /** Must span every speed a run can start at (same value as the legacy smoother). */
    const val INITIAL_SPEED_SIGMA_MPS = 25.0

    // --- Robust reweighting (IRLS) ------------------------------------------------------------

    /**
     * Forward + backward passes per run. The first is a plain (all weights 1) smoother, the second
     * uses Huber weights from its residuals, the third Cauchy weights from the second's. Huber is
     * convex, so it reaches the right basin from the plain start; Cauchy is redescending, so a
     * 30-80 m multipath excursion ends up with almost no influence instead of a bounded one.
     */
    const val PASSES = 3

    /** Huber threshold on the normalised residual `|residual| / sigma`. With sigma the (conservative)
     *  accuracy, a correctly reported inlier stays under 2 about 99 % of the time. */
    const val HUBER_THRESHOLD = 2.0

    /** Cauchy scale, same unit: weight 0.69 at 1, 0.36 at 2, 0.08 at 5, 0.02 at 10. A typical inlier
     *  (normalised residual ~0.8 under the conservative accuracy) keeps ~0.8; a 30-80 m excursion
     *  reported at 10-20 m ends near 0.1. 2.0 left outliers at twice that weight and cost 1 % RMS. */
    const val CAUCHY_SCALE = 1.5

    /** Keeps `R / weight` finite. */
    const val MIN_WEIGHT = 1.0e-4

    // --- Incremental tail smoothing -----------------------------------------------------------

    /** History re-smoothed before the requested tail so that its start sees nearly the same past a
     *  full pass would. 60 s: past that age a smoothed point moves by at most 0.25 m when later fixes
     *  arrive (evaluation scenarios), so an older prefix can be frozen at no visible cost. */
    const val TAIL_OVERLAP_MILLIS = 60_000L

    /** At sparse cadences 60 s is only a few fixes; never fewer than this many. */
    const val MIN_TAIL_OVERLAP_POINTS = 10
}
