package com.personaltrack.data.settings

import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import java.util.Locale

/**
 * The app's display language, independent of [com.personaltrack.core.UnitSystem]. SYSTEM
 * (default) follows the device language; the other four force a specific language regardless of
 * the device setting.
 */
enum class AppLanguage(val tag: String?) {
    SYSTEM(null),
    EN("en"),
    FR("fr"),
    ES("es"),
    DE("de"),
    ;

    companion object {
        fun fromTag(tag: String?): AppLanguage = entries.firstOrNull { it.tag == tag } ?: SYSTEM
    }
}

/**
 * Per-app language selection, without appcompat.
 *
 * On API 33+ ([Build.VERSION_CODES.TIRAMISU]) this delegates entirely to the platform's
 * [LocaleManager]: the system persists the choice and re-applies it to every Context in the app
 * (Activity, Service, ...) on its own, so [wrap] and [localized] are no-ops there. Below API 33,
 * there is no per-app language framework, so the choice is persisted in a dedicated
 * [SharedPreferences] file ("app_locale", read synchronously — DataStore is async and can't back
 * `attachBaseContext`) and applied by hand: [wrap] for `attachBaseContext`, [localized] for a
 * fresh Context on a long-lived component (the recording notification, the Quick Settings tile)
 * that isn't recreated when the language changes while it's alive.
 *
 * Callers must never read the display language via `Locale.getDefault()` — on API 33+ that still
 * reflects the *device* locale, not this app's per-app override. Use [AppLocale.locale] (or, in
 * Compose, `LocalConfiguration.current.locales[0]` — see
 * `com.personaltrack.ui.common.rememberAppLocale`) instead.
 */
object AppLocale {
    private const val PREFS_NAME = "app_locale"
    private const val KEY_LANGUAGE = "language"

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The language currently in effect: [LocaleManager] on API 33+, [PREFS_NAME] below that. */
    fun current(context: Context): AppLanguage =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
            val tag = if (locales.isEmpty) null else locales[0].language
            AppLanguage.fromTag(tag)
        } else {
            AppLanguage.fromTag(prefs(context).getString(KEY_LANGUAGE, null))
        }

    /**
     * Applies [language] as the app's language.
     *
     * On API 33+, [LocaleManager] recreates every visible Activity itself; this returns false and
     * the caller does nothing further. Below API 33, this only persists the choice and updates
     * [Locale.setDefault]; the caller must recreate its own Activity for the change to become
     * visible (a running Service picks it up on its next [localized] call) — this returns true.
     */
    fun apply(
        context: Context,
        language: AppLanguage,
    ): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val list = language.tag?.let { LocaleList.forLanguageTags(it) } ?: LocaleList.getEmptyLocaleList()
            context.getSystemService(LocaleManager::class.java).applicationLocales = list
            false
        } else {
            prefs(context).edit { putString(KEY_LANGUAGE, language.tag) }
            Locale.setDefault(resolveLocale(language))
            true
        }

    /**
     * Wraps [base] with a Configuration carrying the stored language, for `attachBaseContext` on
     * API 29-32 (below the per-app language framework). No-op on API 33+, where the system already
     * applies [LocaleManager]'s locale to every Context in the app.
     */
    fun wrap(base: Context): Context =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            base
        } else {
            applyConfigurationLocale(base, current(base))
        }

    /**
     * A fresh [Context] configured for the current language, for call sites that hold onto a
     * Context across a language change without being recreated themselves (the recording
     * notification, the Quick Settings tile). Safe to call at every API level.
     */
    fun localized(context: Context): Context =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context
        } else {
            applyConfigurationLocale(context, current(context))
        }

    /** The locale actually in effect for [context] — never `Locale.getDefault()`. */
    fun locale(context: Context): Locale = context.resources.configuration.locales[0]

    private fun resolveLocale(language: AppLanguage): Locale = language.tag?.let { Locale.forLanguageTag(it) } ?: systemLocale()

    /** The device's own locale, unaffected by this app's per-app override — used to resolve SYSTEM. */
    private fun systemLocale(): Locale = Resources.getSystem().configuration.locales[0]

    private fun applyConfigurationLocale(
        context: Context,
        language: AppLanguage,
    ): Context {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(resolveLocale(language))
        return context.createConfigurationContext(configuration)
    }
}
