package com.personaltrack.recording

import android.location.Location
import androidx.lifecycle.LifecycleService
import com.personaltrack.BuildConfig
import com.personaltrack.data.AppContainer
import com.personaltrack.fieldlab.FieldLogSession

/**
 * What [RecordingService] reports to the preprod field log ([FieldLogSession]): the only hooks the service carries for
 * it, every one a no-op by default. [create] returns [NONE] unless `BuildConfig.FIELD_LAB` (true in the `preprod`
 * build type only): the constant folds the session away in release and debug, and R8 strips its classes from the
 * release APK.
 */
interface RecordingProbe {
    fun onServiceCreated() {}

    /** [sticky]: the system restarted the service after a kill (null intent). */
    fun onStartCommand(sticky: Boolean) {}

    fun onTripAdopted(tripId: Long) {}

    fun onFix(
        location: Location,
        outcome: FixPipeline.Outcome,
        intervalMillis: Long,
    ) {}

    /** The pre-pause jitter was deleted: every stored point after [afterTs], [count] of them. */
    fun onPurge(
        afterTs: Long,
        count: Int,
    ) {}

    fun onLocationAvailability(available: Boolean) {}

    fun onPermissionLost() {}

    fun onDestroy() {}

    companion object {
        val NONE: RecordingProbe = object : RecordingProbe {}

        fun create(
            service: LifecycleService,
            container: AppContainer,
        ): RecordingProbe {
            if (!BuildConfig.FIELD_LAB) return NONE
            val lab = container.fieldLab ?: return NONE
            return FieldLogSession(service, lab, container.settings)
        }
    }
}
