package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Språkval, profiler och startguide (v10.37). */
class I18nProfileTest {

    // ---- Språk ----

    @Test fun allRequiredLanguagesExist() {
        val codes = AppLanguage.entries.map { it.code }
        for (code in listOf(
            "sv", "en", "zh", "ar", "ru", "de", "fr", "es", "pt", "it",
            "nl", "pl", "tr", "hi", "ja", "ko",
        )) {
            assertTrue("saknar språk $code", code in codes)
        }
        assertTrue(AppLanguage.ARABIC.rtl)
        assertFalse(AppLanguage.SWEDISH.rtl)
    }

    @Test fun everyKeyHasAllTranslationsNonBlank() {
        assertTrue(L10n.keys().size > 200)
        for (key in L10n.keys()) {
            val translations = L10n.translationsFor(key)
            assertEquals("nyckel $key", L10n.TRANSLATED.size, translations?.size)
            assertTrue(
                "tom översättning för $key",
                translations!!.all { it.isNotBlank() },
            )
        }
    }

    @Test fun translationAndFallback() {
        assertEquals("Settings", L10n.translate(AppLanguage.ENGLISH, "Inställningar"))
        assertEquals("设置", L10n.translate(AppLanguage.CHINESE, "Inställningar"))
        assertEquals("الإعدادات", L10n.translate(AppLanguage.ARABIC, "Inställningar"))
        assertEquals("Настройки", L10n.translate(AppLanguage.RUSSIAN, "Inställningar"))
        // Svenska och okänd text faller tillbaka på originalet.
        assertEquals("Inställningar", L10n.translate(AppLanguage.SWEDISH, "Inställningar"))
        assertEquals("okänd text", L10n.translate(AppLanguage.GERMAN, "okänd text"))
    }

    @Test fun systemLanguageResolution() {
        assertEquals(
            AppLanguage.SWEDISH,
            L10n.resolve(AppLanguage.SYSTEM, "sv"),
        )
        assertEquals(
            AppLanguage.ARABIC,
            L10n.resolve(AppLanguage.SYSTEM, "ar-EG"),
        )
        // Okänt systemspråk -> engelska, aldrig tomt.
        assertEquals(
            AppLanguage.ENGLISH,
            L10n.resolve(AppLanguage.SYSTEM, "xx"),
        )
        assertEquals(
            AppLanguage.ENGLISH,
            L10n.resolve(AppLanguage.SYSTEM, null),
        )
        // Explicit val vinner alltid över systemet.
        assertEquals(
            AppLanguage.KOREAN,
            L10n.resolve(AppLanguage.KOREAN, "sv"),
        )
    }

    @Test fun formatTemplatesInAllLanguages() {
        for (language in AppLanguage.entries) {
            val text = L10n.format(language, "Profil: %s", "Bil")
            assertTrue(text.contains("Bil"))
            assertFalse(text.contains("%s"))
        }
        assertEquals(
            "START BUFFER (2 MIN)",
            L10n.format(AppLanguage.ENGLISH, "STARTA BUFFERT (%d MIN)", 2),
        )
    }

    @Test fun notesExistInSwedishAndTranslations() {
        for (key in listOf(
            "note_export", "note_dashcam", "note_guard", "note_camera",
            "note_quality", "note_live", "film_legend",
        )) {
            assertTrue(L10n.note(AppLanguage.SWEDISH, key).length > 20)
            assertTrue(L10n.note(AppLanguage.ENGLISH, key).length > 20)
            assertNotEquals(
                L10n.note(AppLanguage.SWEDISH, key),
                L10n.note(AppLanguage.ARABIC, key),
            )
        }
    }

    // ---- Profiler ----

    private val current = mapOf(
        "video_settings:buffer_mode" to "b:true",
        "video_settings:quality_level" to "i:2",
        "video_settings:pro_test_unlock" to "b:true",
        "speedcam_camera:camera_id" to "s:0",
        "okänd:nyckel" to "b:true",
    )

    @Test fun profileSettingsExcludeGlobals() {
        val filtered = ProfileLogic.filterProfileSettings(current)
        assertEquals(3, filtered.size)
        assertFalse(filtered.keys.any { "pro_test_unlock" in it })
        assertTrue(ProfileLogic.isProfileKey("video_settings:buffer_minutes"))
        assertFalse(ProfileLogic.isProfileKey("video_settings:language"))
        assertFalse(ProfileLogic.isProfileKey("video_settings:onboarding_done"))
    }

    @Test fun settingsSerializationRoundTrip() {
        val settings = mapOf(
            "video_settings:buffer_mode" to "b:true",
            "live_settings:url" to "s:rtmps://exempel.se/live;nyckel=1|2",
            "speedcam_camera:lens_facing" to "i:1",
        )
        val decoded = ProfileLogic.decodeSettings(ProfileLogic.encodeSettings(settings))
        assertEquals(settings, decoded)
        assertEquals(emptyMap<String, String>(), ProfileLogic.decodeSettings(null))
        assertEquals(emptyMap<String, String>(), ProfileLogic.decodeSettings("trasigt"))
    }

    @Test fun profilesSerializationRoundTrip() {
        val profiles = listOf(
            UserProfile("standard", "Standard", current),
            UserProfile("p2", "Bil | test", mapOf("video_settings:focus_mode" to "i:1")),
        )
        val decoded = ProfileLogic.decodeProfiles(ProfileLogic.encodeProfiles(profiles))
        assertEquals(2, decoded.size)
        assertEquals("Bil | test", decoded[1].name)
        // Globala val följer aldrig med i serialiseringen.
        assertFalse(decoded[0].settings.keys.any { "pro_test_unlock" in it })
        assertEquals(emptyList<UserProfile>(), ProfileLogic.decodeProfiles(""))
        assertEquals(emptyList<UserProfile>(), ProfileLogic.decodeProfiles(null))
    }

    @Test fun migrationKeepsExistingSettingsAndAddsPresets() {
        val (profiles, activeId) = ProfileLogic.ensureProfiles(
            null, null, current, "Standard", Triple("Bil", "Motorcykel", "Parkering"))
        assertEquals("standard", activeId)
        assertEquals(4, profiles.size)
        val standard = profiles.first { it.id == "standard" }
        assertEquals("i:2", standard.settings["video_settings:quality_level"])
        assertEquals("s:0", standard.settings["speedcam_camera:camera_id"])
        assertTrue(profiles.any { it.name == "Motorcykel" })
        assertTrue(profiles.any { it.name == "Parkering" })
    }

    @Test fun migrationKeepsExistingProfilesUntouched() {
        val existing = listOf(UserProfile("p9", "Min profil", current))
        val (profiles, activeId) = ProfileLogic.ensureProfiles(
            ProfileLogic.encodeProfiles(existing), "p9", emptyMap(),
            "Standard", Triple("Bil", "Motorcykel", "Parkering"))
        assertEquals(1, profiles.size)
        assertEquals("p9", activeId)
        // Okänd aktiv id faller tillbaka på första profilen.
        val (_, fallbackId) = ProfileLogic.ensureProfiles(
            ProfileLogic.encodeProfiles(existing), "saknas", emptyMap(),
            "Standard", Triple("Bil", "Motorcykel", "Parkering"))
        assertEquals("p9", fallbackId)
    }

    @Test fun switchProfileSavesCurrentAndAppliesTarget() {
        val profiles = listOf(
            UserProfile("a", "Bil", mapOf("video_settings:quality_level" to "i:1")),
            UserProfile("b", "Parkering", mapOf(
                "video_settings:parking_mode" to "b:true",
                "video_settings:quality_level" to "i:0",
            )),
        )
        val now = mapOf(
            "video_settings:quality_level" to "i:2",
            "video_settings:pro_test_unlock" to "b:true",
        )
        val (updated, applied) = ProfileLogic.switchProfile(profiles, "a", "b", now)
        // Gamla profilen fick nuvarande inställningar (utan globala).
        assertEquals("i:2", updated.first { it.id == "a" }
            .settings["video_settings:quality_level"])
        assertFalse(updated.first { it.id == "a" }
            .settings.keys.any { "pro_test_unlock" in it })
        // Målprofilens inställningar tillämpas.
        assertEquals("b:true", applied["video_settings:parking_mode"])
        assertEquals("i:0", applied["video_settings:quality_level"])
    }

    @Test fun profileNamesAndIds() {
        val profiles = listOf(UserProfile("p1", "Bil"), UserProfile("p3", "Parkering"))
        assertTrue(ProfileLogic.nameTaken(profiles, "bil"))
        assertFalse(ProfileLogic.nameTaken(profiles, "Bil", exceptId = "p1"))
        assertEquals("p4", ProfileLogic.nextId(profiles))
        assertEquals("Min profil", ProfileLogic.sanitizeName("  Min   profil  "))
        assertEquals("", ProfileLogic.sanitizeName(null))
    }

    @Test fun presetsAreValidProfileSettings() {
        val presets = ProfileLogic.presetProfiles(Triple("Bil", "Motorcykel", "Parkering"))
        assertEquals(3, presets.size)
        for (preset in presets) {
            assertTrue(preset.settings.isNotEmpty())
            assertTrue(preset.settings.keys.all { ProfileLogic.isProfileKey(it) })
            assertTrue(preset.settings.values.all { ProfileLogic.decodeValue(it) != null })
        }
        // Parkeringsprofilen slår på parkeringsläget.
        val parking = presets.first { it.name == "Parkering" }
        assertEquals("b:true", parking.settings["video_settings:parking_mode"])
    }

    // ---- Onboarding ----

    @Test fun onboardingOnlyForFreshInstall() {
        assertTrue(OnboardingLogic.shouldShow(onboardingDone = false, hasExistingData = false))
        // Uppgradering med befintliga data tvingas aldrig genom guiden.
        assertFalse(OnboardingLogic.shouldShow(onboardingDone = false, hasExistingData = true))
        assertFalse(OnboardingLogic.shouldShow(onboardingDone = true, hasExistingData = false))
    }

    @Test fun onboardingStepsClamp() {
        assertEquals(1, OnboardingLogic.nextStep(0))
        assertEquals(3, OnboardingLogic.nextStep(3))
        assertEquals(0, OnboardingLogic.previousStep(0))
        assertEquals(2, OnboardingLogic.previousStep(3))
        assertTrue(OnboardingLogic.isLastStep(3))
        assertFalse(OnboardingLogic.isLastStep(2))
    }

    // ---- v10.38: systemstandard, guard, staged guide ----

    @Test fun systemResolutionIgnoresProcessDefaultLocale() {
        // Regression (fynd 1): förra explicita valet (arabiska) fick
        // inte styra Systemstandard via Locale.getDefault(). Källan är
        // systemets språk, som skickas in explicit.
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar"))
            assertEquals(
                AppLanguage.SWEDISH,
                L10n.resolve(AppLanguage.SYSTEM, "sv"),
            )
            assertEquals(
                AppLanguage.ENGLISH,
                L10n.resolve(AppLanguage.SYSTEM, "en"),
            )
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test fun billingCacheAloneStillShowsOnboarding() {
        // Regression (fynd 4): enbart billing-cache (pro_entitlement
        // ingår inte i hasExistingData) är inte befintliga data, så
        // en avbruten första guide kommer tillbaka vid nästa start.
        val onlyBillingCache = OnboardingLogic.hasExistingData(
            hasVideoSettings = false,
            hasCameraSettings = false,
            hasSegmentIndex = false,
        )
        assertFalse(onlyBillingCache)
        assertTrue(OnboardingLogic.shouldShow(
            onboardingDone = false, hasExistingData = onlyBillingCache))
        // Verkliga appdata räknas fortfarande som uppgradering.
        assertTrue(OnboardingLogic.hasExistingData(true, false, false))
        assertTrue(OnboardingLogic.hasExistingData(false, true, false))
        assertTrue(OnboardingLogic.hasExistingData(false, false, true))
    }

    @Test fun onboardingSettingsComeFromStagedProfile() {
        val fallback = OnboardingLogic.Settings(
            lensMode = 0, quality = 1, bufferOn = true, bufferMinutes = 2,
            autostartDrive = false, cameraWarning = true, speedWarning = true,
        )
        val profileSettings = mapOf(
            "video_settings:lens_mode" to "i:2",
            "video_settings:buffer_minutes" to "i:5",
            "video_settings:autostart_drive" to "b:true",
            "video_settings:camera_warning" to "trasigt",
        )
        val settings = OnboardingLogic.settingsFromProfile(profileSettings, fallback)
        assertEquals(2, settings.lensMode)
        assertEquals(5, settings.bufferMinutes)
        assertTrue(settings.autostartDrive)
        // Saknade/trasiga nycklar faller tillbaka, profilen tillämpas inte.
        assertEquals(1, settings.quality)
        assertTrue(settings.bufferOn)
        assertTrue(settings.cameraWarning)
        assertEquals(
            fallback,
            OnboardingLogic.settingsFromProfile(emptyMap(), fallback),
        )
    }

    private fun guardState(
        recording: Boolean = false,
        sessionActive: Boolean = false,
        frontFinalizing: Boolean = false,
        extraFinalizing: Boolean = false,
        parkingGuardActive: Boolean = false,
        pendingExports: Int = 0,
    ) = ChangeGuardLogic.State(
        recording, sessionActive, frontFinalizing, extraFinalizing,
        parkingGuardActive, pendingExports,
    )

    @Test fun profileSwitchBlockedByRecordingAndFinalizing() {
        assertEquals(
            ChangeGuardLogic.Block.NONE,
            ChangeGuardLogic.profileSwitchBlock(guardState()),
        )
        assertEquals(
            ChangeGuardLogic.Block.RECORDING,
            ChangeGuardLogic.profileSwitchBlock(guardState(recording = true)),
        )
        assertEquals(
            ChangeGuardLogic.Block.RECORDING,
            ChangeGuardLogic.profileSwitchBlock(guardState(sessionActive = true)),
        )
        // Fynd 6: front-/extralinsfil som fortfarande avslutas.
        assertEquals(
            ChangeGuardLogic.Block.FINALIZING,
            ChangeGuardLogic.profileSwitchBlock(guardState(frontFinalizing = true)),
        )
        assertEquals(
            ChangeGuardLogic.Block.FINALIZING,
            ChangeGuardLogic.profileSwitchBlock(guardState(extraFinalizing = true)),
        )
        // Aktiv vakt/export blockerar inte profilbyte (vakten synkas).
        assertEquals(
            ChangeGuardLogic.Block.NONE,
            ChangeGuardLogic.profileSwitchBlock(
                guardState(parkingGuardActive = true, pendingExports = 2)),
        )
    }

    @Test fun languageAndOnboardingBlockedByGuardAndExport() {
        // Fynd 2/3/6: språkbyte och startguide återskapar aktiviteten.
        for (block in listOf(
            ChangeGuardLogic::languageSwitchBlock,
            ChangeGuardLogic::onboardingBlock,
        )) {
            assertEquals(ChangeGuardLogic.Block.NONE, block(guardState()))
            assertEquals(
                ChangeGuardLogic.Block.RECORDING,
                block(guardState(recording = true)),
            )
            assertEquals(
                ChangeGuardLogic.Block.FINALIZING,
                block(guardState(frontFinalizing = true)),
            )
            assertEquals(
                ChangeGuardLogic.Block.PARKING_GUARD,
                block(guardState(parkingGuardActive = true)),
            )
            assertEquals(
                ChangeGuardLogic.Block.EXPORTING,
                block(guardState(pendingExports = 1)),
            )
        }
    }

    @Test fun deleteActiveProfileBlockedLikeSwitch() {
        assertEquals(
            ChangeGuardLogic.Block.FINALIZING,
            ChangeGuardLogic.deleteProfileBlock(
                isActive = true, guardState(extraFinalizing = true)),
        )
        assertEquals(
            ChangeGuardLogic.Block.RECORDING,
            ChangeGuardLogic.deleteProfileBlock(
                isActive = true, guardState(sessionActive = true)),
        )
        // Inaktiv profil rör varken kamera eller inställningar.
        assertEquals(
            ChangeGuardLogic.Block.NONE,
            ChangeGuardLogic.deleteProfileBlock(
                isActive = false, guardState(recording = true)),
        )
    }

    @Test fun guardSyncsOffWhenProfileDisablesParking() {
        // Fynd 3A: Parkering -> Bil med armerad vakt stänger av vakten.
        assertEquals(
            ChangeGuardLogic.GuardAction.STOP_GUARD,
            ChangeGuardLogic.guardActionAfterProfileApply(
                parkingModeEnabled = false,
                parkingGuardActive = true,
                recordingOrSession = false,
            ),
        )
        // Parkeringsläge på: vakten lämnas orörd (auto-vakt armerar).
        assertEquals(
            ChangeGuardLogic.GuardAction.KEEP,
            ChangeGuardLogic.guardActionAfterProfileApply(true, true, false),
        )
        // Ingen vakt aktiv: inget att stänga av.
        assertEquals(
            ChangeGuardLogic.GuardAction.KEEP,
            ChangeGuardLogic.guardActionAfterProfileApply(false, false, false),
        )
        // Under inspelning rörs vakten inte av profilbytet.
        assertEquals(
            ChangeGuardLogic.GuardAction.KEEP,
            ChangeGuardLogic.guardActionAfterProfileApply(false, true, true),
        )
    }

    @Test fun newV1038StringsExistInAllLanguages() {
        for (key in listOf(
            "Stoppa inspelningen först",
            "Vänta tills inspelningen avslutats helt först",
            "Stäng av parkeringsvakten först",
            "Vänta tills videoexporten är klar först",
            "Ta bort",
            "Ta bort profilen %s?",
            "Profilen och dess inställningar tas bort.",
            "Profilen tas bort och %s blir aktiv profil.",
            "SpeedCam inspelning och vakt",
            "Visas medan SpeedCam spelar in eller vaktar",
        )) {
            val translations = L10n.translationsFor(key)
            assertEquals(key, L10n.TRANSLATED.size, translations?.size)
            assertTrue(key, translations!!.all { it.isNotBlank() })
            // Platshållare ska stämma i alla språk.
            val placeholders = key.count { it == '%' }
            assertTrue(
                key,
                translations.all { it.count { c -> c == '%' } == placeholders },
            )
        }
        assertTrue(
            L10n.format(AppLanguage.ENGLISH, "Ta bort profilen %s?", "Bil")
                .contains("Bil"),
        )
    }
}
