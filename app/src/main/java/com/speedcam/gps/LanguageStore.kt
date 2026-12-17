package com.speedcam.gps

import android.content.Context
import android.content.res.Resources

/**
 * Globala val som aldrig ingår i profiler (v10.37): språk och
 * onboarding-status. Pro/testupplåsning lagras separat och är också
 * global.
 */
object LanguageStore {
    const val PREFS_NAME = "speedcam_global"
    const val KEY_LANGUAGE = "language"
    const val KEY_ONBOARDING_DONE = "onboarding_done"

    fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Användarens språkval (SYSTEM om inget valt). */
    fun choice(context: Context): AppLanguage =
        AppLanguage.fromCode(prefs(context).getString(KEY_LANGUAGE, null))

    fun setChoice(context: Context, language: AppLanguage) {
        prefs(context).edit().putString(KEY_LANGUAGE, language.code).apply()
    }

    /**
     * Telefonens systemspråk (v10.38). Läses alltid från systemets
     * resurser, aldrig från Locale.getDefault(): aktivitetens
     * attachBaseContext skriver över processens default-locale med
     * valt språk, så default-locale kan vara förra explicita valet
     * (t.ex. arabiska) och "Systemstandard" fastnade då på det.
     * Aktivitetens egen konfiguration är också överskriven med valt
     * språk och duger inte som systemkälla.
     */
    fun systemLanguageCode(): String? =
        Resources.getSystem().configuration.locales[0]?.language

    /** Språket "Systemstandard" ger just nu (för etiketter i UI:t). */
    fun systemDefaultLanguage(): AppLanguage =
        L10n.resolve(AppLanguage.SYSTEM, systemLanguageCode())

    /** Effektivt språk efter systemfallback. */
    fun effective(context: Context): AppLanguage =
        L10n.resolve(choice(context), systemLanguageCode())

    /** Översätter svensk originaltext till effektivt språk. */
    fun tr(context: Context, source: String): String =
        L10n.translate(effective(context), source)

    /** Översätter och formaterar med argument (v10.45, PiP-felorsak). */
    fun trf(context: Context, template: String, vararg args: Any?): String =
        runCatching { String.format(tr(context, template), *args) }
            .getOrDefault(tr(context, template))

    fun onboardingDone(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONBOARDING_DONE, false)

    fun setOnboardingDone(context: Context) {
        prefs(context).edit().putBoolean(KEY_ONBOARDING_DONE, true).apply()
    }
}
