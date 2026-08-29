package com.personaltrack.data.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `values-fr/` etc. don't exist yet in this wave (see AGENTS.md's knowledge index / the i18n
 * plan), so these only exercise [AppLocale]'s own bookkeeping — never `getString` on a
 * language-specific resource.
 */
@RunWith(RobolectricTestRunner::class)
class AppLocaleTest {
    @Config(sdk = [29])
    @Test
    fun `below API 33, apply persists the choice, current reads it back, and wrap carries it into a Configuration`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val recreateNeeded = AppLocale.apply(context, AppLanguage.FR)

        assertTrue("apply() must ask the caller to recreate below API 33", recreateNeeded)
        assertEquals(AppLanguage.FR, AppLocale.current(context))

        val wrapped = AppLocale.wrap(context)
        assertEquals("fr", wrapped.resources.configuration.locales[0].language)
    }

    @Config(sdk = [29])
    @Test
    fun `below API 33, current defaults to SYSTEM and localized re-wraps a fresh Context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        assertEquals(AppLanguage.SYSTEM, AppLocale.current(context))

        AppLocale.apply(context, AppLanguage.DE)
        val localized = AppLocale.localized(context)
        assertEquals("de", localized.resources.configuration.locales[0].language)
    }

    // API 33+: LocaleManager.applicationLocales owns the choice; wrap()/localized() are no-ops there.
    // Robolectric's ShadowLocaleManager intercepts the real LocaleManager transparently (it is a
    // system service Robolectric shadows, not something this test needs to look up explicitly), so
    // calling AppLocale through the real android.app.LocaleManager API is enough — no shadow-specific
    // import required.
    @Config(sdk = [33])
    @Test
    fun `on API 33+, apply delegates to LocaleManager and does not ask for a recreate`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val recreateNeeded = AppLocale.apply(context, AppLanguage.FR)

        assertFalse("LocaleManager applies the change itself on API 33+", recreateNeeded)
        assertEquals(AppLanguage.FR, AppLocale.current(context))
    }

    @Config(sdk = [33])
    @Test
    fun `on API 33+, wrap and localized are no-ops and SYSTEM clears the override`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        AppLocale.apply(context, AppLanguage.ES)
        assertEquals(AppLanguage.ES, AppLocale.current(context))
        assertEquals(context, AppLocale.wrap(context))
        assertEquals(context, AppLocale.localized(context))

        AppLocale.apply(context, AppLanguage.SYSTEM)
        assertEquals(AppLanguage.SYSTEM, AppLocale.current(context))
    }
}
