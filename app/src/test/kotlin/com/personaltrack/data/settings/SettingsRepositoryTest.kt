package com.personaltrack.data.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `coerceInterval maps legacy and current values to the nearest current choice`() {
        assertEquals(3, SettingsRepository.coerceInterval(1))
        assertEquals(12, SettingsRepository.coerceInterval(15))
        assertEquals(12, SettingsRepository.coerceInterval(30))
        assertEquals(12, SettingsRepository.coerceInterval(60))
        assertEquals(3, SettingsRepository.coerceInterval(3))
        assertEquals(7, SettingsRepository.coerceInterval(7))
        assertEquals(12, SettingsRepository.coerceInterval(12))
    }

    @Test
    fun `intervalSeconds defaults to 7 and coerces a legacy stored value on read`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val settings = SettingsRepository(context)

            assertEquals(7, settings.intervalSeconds.first { it == 7 })

            settings.setIntervalSeconds(30)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(12, settings.intervalSeconds.first { it == 12 })
        }
}
