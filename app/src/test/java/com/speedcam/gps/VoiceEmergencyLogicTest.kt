package com.speedcam.gps

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceEmergencyLogicTest {

    private fun assertSaveClip(text: String?) =
        assertEquals(
            "borde trigga: $text",
            VoiceCommandLogic.Command.SAVE_CLIP,
            VoiceCommandLogic.match(text),
        )

    private fun assertNoCommand(text: String?) =
        assertNull("borde INTE trigga: $text", VoiceCommandLogic.match(text))

    // ---- Röstkommando: träffar ----

    @Test
    fun swedishPhrasesMatch() {
        assertSaveClip("spara klipp")
        assertSaveClip("spara klippet")
        assertSaveClip("lås klipp")
        assertSaveClip("lås klippet")
        assertSaveClip("låsa klippet")
        assertSaveClip("spara videon")
        assertSaveClip("spara filmen")
        assertSaveClip("spara inspelningen")
        assertSaveClip("lås segmentet")
        assertSaveClip("behåll klippet")
        assertSaveClip("markera klipp")
        assertSaveClip("skydda klippet")
    }

    @Test
    fun englishPhrasesMatch() {
        assertSaveClip("save clip")
        assertSaveClip("save video")
        assertSaveClip("lock clip")
        assertSaveClip("lock the video")
        assertSaveClip("save the recording")
        assertSaveClip("keep this clip")
        assertSaveClip("mark clip")
        assertSaveClip("protect the footage")
    }

    @Test
    fun casePunctuationAndExtraWordsTolerated() {
        assertSaveClip("SPARA KLIPP!")
        assertSaveClip("Spara klippet.")
        assertSaveClip("spara-klipp")
        assertSaveClip("kan du spara klippet nu tack")
        assertSaveClip("snälla, lås det här klippet")
        assertSaveClip("hey speedcam save this clip please")
        assertSaveClip("okej spara mitt klipp")
        assertSaveClip("spara ner klippet")
    }

    @Test
    fun bareSaveMatchesButOnlyAsCommand() {
        assertSaveClip("spara")
        assertSaveClip("save")
        assertSaveClip("spara nu")
        assertSaveClip("save please")
        assertSaveClip("snälla spara")
        assertSaveClip("kan du spara")
        assertSaveClip("spara det")
        assertSaveClip("save it")
        assertSaveClip("spara det nu tack")
    }

    @Test
    fun asciiAndJoinedVariantsMatch() {
        // Taligenkänning som tappar diakriter eller mellanslag.
        assertSaveClip("las klipp")
        assertSaveClip("lasa klippet")
        assertSaveClip("sparaklipp")
        assertSaveClip("saveclip")
        assertSaveClip("lockclip")
    }

    @Test
    fun matchAnyUsesRecognizerAlternatives() {
        assertEquals(
            VoiceCommandLogic.Command.SAVE_CLIP,
            VoiceCommandLogic.matchAny(listOf("spara pengar", "spara klipp")),
        )
        assertNull(VoiceCommandLogic.matchAny(listOf("hej", "kör försiktigt")))
        assertNull(VoiceCommandLogic.matchAny(emptyList()))
        assertNull(VoiceCommandLogic.matchAny(null))
    }

    @Test
    fun normalizeLowercasesAndStripsPunctuation() {
        assertEquals("spara klipp", VoiceCommandLogic.normalize("  SPARA,  Klipp! "))
        assertEquals("dont save", VoiceCommandLogic.normalize("Don't save"))
        assertEquals("lås klipp", VoiceCommandLogic.normalize("LÅS KLIPP"))
        assertEquals("", VoiceCommandLogic.normalize(null))
        assertEquals("", VoiceCommandLogic.normalize("   "))
    }

    // ---- Röstkommando: inga träffar ----

    @Test
    fun saveOtherThingsDoesNotTrigger() {
        // Kärnan i avvägningen: verb + annat substantiv är inget kommando.
        assertNoCommand("spara pengar")
        assertNoCommand("spara tid")
        assertNoCommand("save money")
        assertNoCommand("save the date")
        assertNoCommand("lås dörren")
        assertNoCommand("lock the door")
        assertNoCommand("lock screen")
    }

    @Test
    fun bareLockAndStatementsDoNotTrigger() {
        // Ensamt lås/lock gäller minst lika gärna bildörrarna.
        assertNoCommand("lås")
        assertNoCommand("lock")
        assertNoCommand("lås nu")
        // Påståenden och önskemål, inte kommandon.
        assertNoCommand("jag vill spara")
        assertNoCommand("sparar klipp")
        assertNoCommand("jag sparar pengar")
        assertNoCommand("klippet är bra")
    }

    @Test
    fun negationsAndUnlockDoNotTrigger() {
        assertNoCommand("spara inte klippet")
        assertNoCommand("inte spara klippet")
        assertNoCommand("kan du inte spara")
        assertNoCommand("don't save the clip")
        assertNoCommand("do not lock clip")
        assertNoCommand("never save clip")
        // Låsa UPP är motsatsen till att låsa.
        assertNoCommand("lås upp klippet")
        assertNoCommand("läs klipp")
    }

    @Test
    fun emptyAndUnrelatedDoNotTrigger() {
        assertNoCommand(null)
        assertNoCommand("")
        assertNoCommand("   ")
        assertNoCommand("kör försiktigt nu")
        assertNoCommand("hur långt är det kvar")
    }

    // ---- Nödlarm: grind ----

    @Test
    fun alertRequiresProEnabledContactAndIncident() {
        val phone = "070-123 45 67"
        assertTrue(
            EmergencyLogic.shouldPrepareAlert(
                isPro = true, enabled = true,
                emergencyContactPhone = phone, incidentDetected = true,
            ),
        )
        // Varje villkor för sig stänger grinden.
        assertFalse(
            EmergencyLogic.shouldPrepareAlert(
                isPro = false, enabled = true,
                emergencyContactPhone = phone, incidentDetected = true,
            ),
        )
        assertFalse(
            EmergencyLogic.shouldPrepareAlert(
                isPro = true, enabled = false,
                emergencyContactPhone = phone, incidentDetected = true,
            ),
        )
        assertFalse(
            EmergencyLogic.shouldPrepareAlert(
                isPro = true, enabled = true,
                emergencyContactPhone = null, incidentDetected = true,
            ),
        )
        assertFalse(
            EmergencyLogic.shouldPrepareAlert(
                isPro = true, enabled = true,
                emergencyContactPhone = "  ", incidentDetected = true,
            ),
        )
        assertFalse(
            EmergencyLogic.shouldPrepareAlert(
                isPro = true, enabled = true,
                emergencyContactPhone = phone, incidentDetected = false,
            ),
        )
        // Ogiltigt nummer räknas som ingen kontakt.
        assertFalse(
            EmergencyLogic.shouldPrepareAlert(
                isPro = true, enabled = true,
                emergencyContactPhone = "ring mamma", incidentDetected = true,
            ),
        )
    }

    // ---- Nödlarm: telefonnummer ----

    @Test
    fun phoneValidationAcceptsSwedishAndInternational() {
        assertTrue(EmergencyLogic.isValidPhoneNumber("0701234567"))
        assertTrue(EmergencyLogic.isValidPhoneNumber("070-123 45 67"))
        assertTrue(EmergencyLogic.isValidPhoneNumber("+46 70 123 45 67"))
        assertTrue(EmergencyLogic.isValidPhoneNumber("0046701234567"))
        assertTrue(EmergencyLogic.isValidPhoneNumber("+46 (0)70 123 45 67"))
        assertTrue(EmergencyLogic.isValidPhoneNumber("08-123 456"))
    }

    @Test
    fun phoneValidationRejectsGarbage() {
        assertFalse(EmergencyLogic.isValidPhoneNumber(null))
        assertFalse(EmergencyLogic.isValidPhoneNumber(""))
        assertFalse(EmergencyLogic.isValidPhoneNumber("112"))
        assertFalse(EmergencyLogic.isValidPhoneNumber("070123"))
        assertFalse(EmergencyLogic.isValidPhoneNumber("070-ABC 45 67"))
        assertFalse(EmergencyLogic.isValidPhoneNumber("+46+701234567"))
        assertFalse(EmergencyLogic.isValidPhoneNumber("+4670123456789012345"))
        assertFalse(EmergencyLogic.isValidPhoneNumber("*#06#"))
    }

    @Test
    fun phoneNormalization() {
        assertEquals("0701234567", EmergencyLogic.normalizePhoneNumber("070-123 45 67"))
        assertEquals("+46701234567", EmergencyLogic.normalizePhoneNumber("+46 70 123 45 67"))
        assertEquals("+46701234567", EmergencyLogic.normalizePhoneNumber("0046 70 123 45 67"))
        // Trunk-nollan i internationellt format tas bort.
        assertEquals("+46701234567", EmergencyLogic.normalizePhoneNumber("+46 (0)70 123 45 67"))
        assertNull(EmergencyLogic.normalizePhoneNumber("inte ett nummer"))
        assertNull(EmergencyLogic.normalizePhoneNumber(null))
    }

    // ---- Nödlarm: position och kartlänk ----

    @Test
    fun coordinatesAndMapsLink() {
        assertEquals(
            "59.329300, 18.068600",
            EmergencyLogic.formatCoordinates(59.3293, 18.0686),
        )
        assertEquals(
            "https://maps.google.com/?q=59.329300,18.068600",
            EmergencyLogic.mapsLink(59.3293, 18.0686),
        )
        // Södra/västra halvklotet formateras med minustecken.
        assertEquals(
            "https://maps.google.com/?q=-33.868800,151.209300",
            EmergencyLogic.mapsLink(-33.8688, 151.2093),
        )
    }

    @Test
    fun invalidPositionIsUnknownNeverFaked() {
        assertNull(EmergencyLogic.formatCoordinates(null, 18.0686))
        assertNull(EmergencyLogic.formatCoordinates(59.3293, null))
        assertNull(EmergencyLogic.mapsLink(null, null))
        // 0,0 är saknad GPS-fix, inte en position att larma om.
        assertNull(EmergencyLogic.mapsLink(0.0, 0.0))
        assertNull(EmergencyLogic.mapsLink(91.0, 18.0))
        assertNull(EmergencyLogic.mapsLink(59.0, 181.0))
        assertNull(EmergencyLogic.mapsLink(Double.NaN, 18.0))
        assertNull(EmergencyLogic.mapsLink(59.0, Double.POSITIVE_INFINITY))
        assertFalse(EmergencyLogic.hasValidPosition(0.0, 0.0))
        assertTrue(EmergencyLogic.hasValidPosition(59.3293, 18.0686))
    }

    // ---- Nödlarm: larmtext ----

    @Test
    fun defaultTemplateBuildsSwedishAlert() {
        val text = EmergencyLogic.buildAlertText(
            latitude = 59.3293,
            longitude = 18.0686,
            timeText = "2026-12-17 00:30:00",
        )
        assertTrue(text.contains("nödlarm"))
        assertTrue(text.contains("Tid: 2026-12-17 00:30:00"))
        assertTrue(text.contains("Position: 59.329300, 18.068600"))
        assertTrue(text.contains("Karta: https://maps.google.com/?q=59.329300,18.068600"))
        assertTrue(text.contains("ring 112"))
        // Inga platshållare får bli kvar i standardmallen.
        assertFalse(text.contains("{"))
    }

    @Test
    fun customTemplateAndEnglishAliases() {
        val text = EmergencyLogic.buildAlertText(
            template = "Hjälp! {time} vid {coordinates}. {mapsLink}",
            latitude = 59.3293,
            longitude = 18.0686,
            timeText = "00:30",
        )
        assertEquals(
            "Hjälp! 00:30 vid 59.329300, 18.068600. " +
                "https://maps.google.com/?q=59.329300,18.068600",
            text,
        )
        // Tom mall faller tillbaka på standardmallen.
        val fallback = EmergencyLogic.buildAlertText(
            template = "  ",
            latitude = 59.3293,
            longitude = 18.0686,
            timeText = "00:30",
        )
        assertTrue(fallback.contains("nödlarm"))
        // Okänd platshållare lämnas synlig så skrivfelet märks.
        val typo = EmergencyLogic.buildAlertText(
            template = "Position: {kordinater}",
            latitude = 59.3293,
            longitude = 18.0686,
            timeText = "00:30",
        )
        assertEquals("Position: {kordinater}", typo)
    }

    @Test
    fun missingGpsAndTimeAreHonestInText() {
        val text = EmergencyLogic.buildAlertText(
            latitude = null,
            longitude = null,
            timeText = null,
        )
        assertTrue(text.contains("Tid: ${EmergencyLogic.UNKNOWN_TIME_TEXT}"))
        assertTrue(text.contains(EmergencyLogic.UNKNOWN_POSITION_TEXT))
        assertTrue(text.contains(EmergencyLogic.UNKNOWN_MAPS_TEXT))
        assertFalse(text.contains("maps.google.com"))
        assertFalse(text.contains("0.000000"))
    }

    @Test
    fun epochOverloadFormatsTime() {
        val text = EmergencyLogic.buildAlertText(
            template = "Tid: {tid}",
            latitude = 59.3293,
            longitude = 18.0686,
            epochMs = 1_700_000_000_000L,
            timeZone = TimeZone.getTimeZone("UTC"),
        )
        assertEquals("Tid: 2023-11-14 22:13:20", text)
        val unknown = EmergencyLogic.buildAlertText(
            template = "Tid: {tid}",
            latitude = 59.3293,
            longitude = 18.0686,
            epochMs = null,
            timeZone = TimeZone.getTimeZone("UTC"),
        )
        assertEquals("Tid: ${EmergencyLogic.UNKNOWN_TIME_TEXT}", unknown)
    }

    // ---- Nödlarm: hela kedjan ----

    @Test
    fun prepareAlertReturnsNormalizedRecipientAndMessage() {
        val alert = EmergencyLogic.prepareAlert(
            isPro = true,
            enabled = true,
            emergencyContactPhone = "+46 (0)70-123 45 67",
            incidentDetected = true,
            latitude = 59.3293,
            longitude = 18.0686,
            timeText = "2026-12-17 00:30:00",
        )
        assertEquals("+46701234567", alert?.phoneNumber)
        assertEquals("https://maps.google.com/?q=59.329300,18.068600", alert?.mapsLink)
        assertTrue(alert!!.message.contains("59.329300, 18.068600"))
    }

    @Test
    fun prepareAlertNullWhenGateClosed() {
        // Utan Pro förbereds inget larm, även vid incident.
        assertNull(
            EmergencyLogic.prepareAlert(
                isPro = false,
                enabled = true,
                emergencyContactPhone = "0701234567",
                incidentDetected = true,
                latitude = 59.3293,
                longitude = 18.0686,
                timeText = "00:30",
            ),
        )
        // Utan GPS förbereds larmet ändå, men utan kartlänk.
        val noGps = EmergencyLogic.prepareAlert(
            isPro = true,
            enabled = true,
            emergencyContactPhone = "0701234567",
            incidentDetected = true,
            latitude = null,
            longitude = null,
            timeText = "00:30",
        )
        assertNull(noGps?.mapsLink)
        assertTrue(noGps!!.message.contains(EmergencyLogic.UNKNOWN_POSITION_TEXT))
    }
}
