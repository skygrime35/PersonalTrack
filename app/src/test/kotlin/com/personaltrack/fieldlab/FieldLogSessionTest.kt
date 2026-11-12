package com.personaltrack.fieldlab

import android.content.Context
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.LifecycleService
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.recording.FixPipeline
import com.personaltrack.recording.TrackPointProcessor.RawFix
import com.personaltrack.stats.TrackPresenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** [FieldLogSession] driven the way `RecordingService` drives it, and [FieldLab.exportTrip] on the log it wrote. */
@RunWith(RobolectricTestRunner::class)
class FieldLogSessionTest {
    class TestService : LifecycleService()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = PersonalTrackDatabase.build(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** [FieldLab] installs its [CrashCapture] as the JVM-wide default handler: put the previous one back. */
    private val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()

    @get:Rule
    val tmp = TemporaryFolder()

    private val settings by lazy { SettingsRepository(context, store("settings")) }
    private val lab by lazy {
        FieldLab(context, settings, database.tripDao(), database.waypointDao(), TrackPresenter(), scope, store("field_lab"))
    }

    private fun store(name: String) = PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "$name.preferences_pb") }

    @After
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(defaultHandler)
        scope.cancel()
        database.close()
    }

    private fun idleMain() {
        repeat(40) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun location(ts: Long): Location =
        Location("fused").apply {
            time = ts
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            latitude = 48.1
            longitude = 2.2
            altitude = 130.5
            accuracy = 4.5f
            verticalAccuracyMeters = 6f
            speed = 1.25f
            speedAccuracyMetersPerSecond = 0.4f
            bearing = 91f
            bearingAccuracyDegrees = 12f
        }

    @Test
    fun `logs lifecycle, settings, fixes and purges into the trip file, then exports them`() {
        val tripId = runBlocking { database.tripDao().insertTrip(TripEntity(name = "t", startTs = 1_000)) }
        val service = Robolectric.buildService(TestService::class.java).create().get()
        val session = FieldLogSession(service, lab, settings)
        session.onServiceCreated()
        session.onStartCommand(sticky = true)
        session.onTripAdopted(tripId)
        idleMain()
        assertNotNull(lab.activeLog)
        val pipeline = FixPipeline()
        val fix = location(2_000)
        val outcome = pipeline.onFix(RawFix(48.1, 2.2, 2_000, 4.5f, speedMps = 1.25f), 7_000)
        session.onFix(fix, outcome, 7_000)
        session.onPurge(1_500, 3)
        session.onLocationAvailability(false)
        session.onDestroy()
        assertNull(lab.activeLog)

        val lines = lab.files.forTrip(tripId).readLines()
        val types = lines.map { it.substringAfter("{\"t\":\"").substringBefore('"') }
        assertEquals(listOf("session", "service", "service"), types.take(3))
        assertTrue(lines[2], lines[2].contains("\"ev\":\"start\",\"sticky\":true"))
        assertTrue(types.containsAll(listOf("settings", "location", "battery", "fix", "purge", "service")))
        assertTrue(lines.any { it.startsWith("{\"t\":\"settings\"") && it.contains("\"src\":\"start\",\"interval\":3") })
        val fixLine = lines.single { it.startsWith("{\"t\":\"fix\"") }
        val expected =
            listOf(
                "\"time\":2000", "\"alt\":130.5", "\"acc\":4.5", "\"vacc\":6.0", "\"spd\":1.25", "\"sacc\":0.4",
                "\"brg\":91.0", "\"bacc\":12.0", "\"prov\":\"fused\"", "\"int\":7000", "\"res\":\"stored\"",
            )
        expected.forEach { assertTrue("$it in $fixLine", fixLine.contains(it)) }
        assertTrue(lines.last().contains("\"ev\":\"destroy\""))

        runBlocking { database.tripDao().insertPoint(TrackPointEntity(tripId = tripId, ts = 2_000, lat = 48.1, lon = 2.2, segment = 0)) }
        val zip = ByteArrayOutputStream().also { assertTrue(runBlocking { lab.exportTrip(tripId, it) }) }.toByteArray()
        val entries = HashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            generateSequence { z.nextEntry }.forEach { entries[it.name] = z.readBytes().toString(Charsets.UTF_8) }
        }
        assertEquals(setOf("trip.gpx", "fieldlog.ndjson", "manifest.json"), entries.keys)
        assertTrue(entries.getValue("trip.gpx").contains("<trkpt"))
        assertEquals(lines.joinToString("\n", postfix = "\n"), entries["fieldlog.ndjson"])
        assertTrue(entries.getValue("manifest.json").contains("\"settings_at_start\":{\"t\":\"settings\""))
    }

    @Test
    fun `a service that never adopts a trip writes its records to the service log`() {
        val service = Robolectric.buildService(TestService::class.java).create().get()
        val session = FieldLogSession(service, lab, settings)
        session.onServiceCreated()
        session.onStartCommand(sticky = false)
        session.onDestroy()
        assertEquals(3, lab.files.serviceLog.readLines().size)
    }

    @Test
    fun `a crash flushes the trip log, records its stack in the exit log and reaches the previous handler`() {
        var chained: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, e -> chained = e }
        val tripId = runBlocking { database.tripDao().insertTrip(TripEntity(name = "t", startTs = 1_000)) }
        val service = Robolectric.buildService(TestService::class.java).create().get()
        val session = FieldLogSession(service, lab, settings)
        session.onTripAdopted(tripId)
        idleMain()
        session.onLocationAvailability(false)
        assertTrue(lab.files.forTrip(tripId).readLines().none { it.contains("\"ev\":\"availability\"") })

        val boom = IllegalStateException("boom")
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), boom)

        assertSame(boom, chained)
        assertTrue(lab.files.forTrip(tripId).readLines().any { it.contains("\"ev\":\"availability\"") })
        val crash = lab.files.exitLog.readLines().single { it.startsWith("{\"t\":\"crash\"") }
        assertTrue(crash, crash.contains("\"exc\":\"java.lang.IllegalStateException\",\"msg\":\"boom\""))
        session.onDestroy()
    }
}
