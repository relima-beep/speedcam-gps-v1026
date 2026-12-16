package com.speedcam.gps

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** GoPro via Open GoPro v10.43: UUID:er, kommandon, igenkanning, tillstand, synk. */
class GoProLogicTest {

    // ---------- UUID-konstanter ----------

    @Test
    fun `tjansten ar FEA6 i 128-bitars form`() {
        assertEquals("0000fea6-0000-1000-8000-00805f9b34fb", GoProLogic.SERVICE_UUID)
        assertEquals("fea6", GoProLogic.SERVICE_UUID_SHORT)
        assertTrue(GoProLogic.SERVICE_UUID.contains(GoProLogic.SERVICE_UUID_SHORT))
    }

    @Test
    fun `karakteristikerna foljer Open GoPro-numreringen 72 till 77`() {
        assertEquals(
            "b5f90072-aa8d-11e3-9046-0002a5d5c51b",
            GoProLogic.COMMAND_CHARACTERISTIC_UUID,
        )
        assertEquals(
            "b5f90073-aa8d-11e3-9046-0002a5d5c51b",
            GoProLogic.COMMAND_RESPONSE_CHARACTERISTIC_UUID,
        )
        assertEquals(
            "b5f90074-aa8d-11e3-9046-0002a5d5c51b",
            GoProLogic.SETTINGS_CHARACTERISTIC_UUID,
        )
        assertEquals(
            "b5f90075-aa8d-11e3-9046-0002a5d5c51b",
            GoProLogic.SETTINGS_RESPONSE_CHARACTERISTIC_UUID,
        )
        assertEquals(
            "b5f90076-aa8d-11e3-9046-0002a5d5c51b",
            GoProLogic.QUERY_CHARACTERISTIC_UUID,
        )
        assertEquals(
            "b5f90077-aa8d-11e3-9046-0002a5d5c51b",
            GoProLogic.QUERY_RESPONSE_CHARACTERISTIC_UUID,
        )
        val all = listOf(
            GoProLogic.SERVICE_UUID,
            GoProLogic.COMMAND_CHARACTERISTIC_UUID,
            GoProLogic.COMMAND_RESPONSE_CHARACTERISTIC_UUID,
            GoProLogic.SETTINGS_CHARACTERISTIC_UUID,
            GoProLogic.SETTINGS_RESPONSE_CHARACTERISTIC_UUID,
            GoProLogic.QUERY_CHARACTERISTIC_UUID,
            GoProLogic.QUERY_RESPONSE_CHARACTERISTIC_UUID,
        )
        assertEquals(all.size, all.toSet().size)
    }

    @Test
    fun `stodda modeller namner HERO9 Black och nyare`() {
        assertTrue(GoProLogic.SUPPORTED_MODELS.contains("HERO9 Black"))
        assertTrue(GoProLogic.SUPPORTED_MODELS.contains("Open GoPro"))
    }

    // ---------- Kommandobytes ----------

    @Test
    fun `shutter start och stopp har ratt bytes`() {
        assertArrayEquals(byteArrayOf(0x03, 0x01, 0x01, 0x01), GoProLogic.shutterStartCommand())
        assertArrayEquals(byteArrayOf(0x03, 0x01, 0x01, 0x00), GoProLogic.shutterStopCommand())
    }

    @Test
    fun `videolage har ratt bytes`() {
        assertArrayEquals(byteArrayOf(0x03, 0x02, 0x01, 0x00), GoProLogic.videoModeCommand())
    }

    @Test
    fun `kommandon ar kopior som kan muteras utan att paverka nasta anrop`() {
        val first = GoProLogic.shutterStartCommand()
        val second = GoProLogic.shutterStartCommand()
        assertNotSame(first, second)
        first[3] = 0x00
        assertArrayEquals(byteArrayOf(0x03, 0x01, 0x01, 0x01), GoProLogic.shutterStartCommand())
        assertArrayEquals(byteArrayOf(0x03, 0x01, 0x01, 0x01), second)
    }

    // ---------- Igenkanning ----------

    @Test
    fun `FEA6 i annonsen racker oavsett namn`() {
        assertTrue(GoProLogic.isGoProAdvertisement(null, listOf(GoProLogic.SERVICE_UUID)))
        assertTrue(GoProLogic.isGoProAdvertisement("Okand enhet", listOf(GoProLogic.SERVICE_UUID)))
        assertTrue(
            GoProLogic.isGoProAdvertisement(
                null,
                listOf("180f", GoProLogic.SERVICE_UUID),
            ),
        )
    }

    @Test
    fun `FEA6 kanns igen i kort form och med versaler`() {
        assertTrue(GoProLogic.isGoProAdvertisement(null, listOf("fea6")))
        assertTrue(GoProLogic.isGoProAdvertisement(null, listOf("FEA6")))
        assertTrue(GoProLogic.isGoProAdvertisement(null, listOf("0000FEA6")))
        assertTrue(
            GoProLogic.isGoProAdvertisement(
                null,
                listOf("0000FEA6-0000-1000-8000-00805F9B34FB"),
            ),
        )
    }

    @Test
    fun `GoPro-namn kanns igen utan tjanst i annonsen`() {
        assertTrue(GoProLogic.isGoProAdvertisement("GoPro 1234", null))
        assertTrue(GoProLogic.isGoProAdvertisement("gopro", emptyList()))
        assertTrue(GoProLogic.isGoProAdvertisement("GoPro MAX", null))
        assertTrue(GoProLogic.isGoProAdvertisement("  GoPro 9876  ", null))
    }

    @Test
    fun `aldre GP-serienummernamn kanns igen`() {
        assertTrue(GoProLogic.isGoProAdvertisement("GP12345678", null))
        assertTrue(GoProLogic.isGoProAdvertisement("GP1234", null))
    }

    @Test
    fun `HERO-modellnamn kanns igen`() {
        assertTrue(GoProLogic.isGoProAdvertisement("HERO9 Black", null))
        assertTrue(GoProLogic.isGoProAdvertisement("HERO 11 Black", null))
        assertTrue(GoProLogic.isGoProAdvertisement("HERO12 Black", null))
        assertTrue(GoProLogic.isGoProAdvertisement("HERO Black", null))
    }

    @Test
    fun `andra enheter kanns inte igen som GoPro`() {
        assertFalse(GoProLogic.isGoProAdvertisement(null, null))
        assertFalse(GoProLogic.isGoProAdvertisement("", emptyList()))
        assertFalse(GoProLogic.isGoProAdvertisement("   ", null))
        assertFalse(GoProLogic.isGoProAdvertisement("Min telefon", listOf("180f", "180a")))
        assertFalse(GoProLogic.isGoProAdvertisement("GPS Tracker", null))
        assertFalse(GoProLogic.isGoProAdvertisement("GP12", null))
        assertFalse(GoProLogic.isGoProAdvertisement("Hero", null))
        assertFalse(GoProLogic.isGoProAdvertisement("Pulsklocka", listOf("180d")))
    }

    // ---------- Tillstandsmaskin ----------

    private fun next(
        state: GoProLogic.GoProState,
        event: GoProLogic.GoProEvent,
    ) = GoProLogic.nextState(state, event)

    @Test
    fun `normalvagen av - skanning - ansluter - ansluten - spelar in - ansluten`() {
        var state = GoProLogic.GoProState.OFF
        state = next(state, GoProLogic.GoProEvent.ENABLE)
        assertEquals(GoProLogic.GoProState.SCANNING, state)
        state = next(state, GoProLogic.GoProEvent.DEVICE_FOUND)
        assertEquals(GoProLogic.GoProState.CONNECTING, state)
        state = next(state, GoProLogic.GoProEvent.CONNECTED)
        assertEquals(GoProLogic.GoProState.CONNECTED, state)
        state = next(state, GoProLogic.GoProEvent.RECORDING_STARTED)
        assertEquals(GoProLogic.GoProState.RECORDING, state)
        state = next(state, GoProLogic.GoProEvent.RECORDING_STOPPED)
        assertEquals(GoProLogic.GoProState.CONNECTED, state)
    }

    @Test
    fun `avstangning gar till OFF fran alla tillstand`() {
        for (state in GoProLogic.GoProState.values()) {
            assertEquals(
                GoProLogic.GoProState.OFF,
                next(state, GoProLogic.GoProEvent.DISABLE),
            )
        }
    }

    @Test
    fun `bruten anslutning gar tillbaka till skanning for ateranslutning`() {
        assertEquals(
            GoProLogic.GoProState.SCANNING,
            next(GoProLogic.GoProState.CONNECTING, GoProLogic.GoProEvent.DISCONNECTED),
        )
        assertEquals(
            GoProLogic.GoProState.SCANNING,
            next(GoProLogic.GoProState.CONNECTED, GoProLogic.GoProEvent.DISCONNECTED),
        )
        assertEquals(
            GoProLogic.GoProState.SCANNING,
            next(GoProLogic.GoProState.RECORDING, GoProLogic.GoProEvent.DISCONNECTED),
        )
    }

    @Test
    fun `fel gar till ERROR och retry eller enable borjar om med skanning`() {
        for (state in listOf(
            GoProLogic.GoProState.SCANNING,
            GoProLogic.GoProState.CONNECTING,
            GoProLogic.GoProState.CONNECTED,
            GoProLogic.GoProState.RECORDING,
        )) {
            assertEquals(
                GoProLogic.GoProState.ERROR,
                next(state, GoProLogic.GoProEvent.ERROR_OCCURRED),
            )
        }
        assertEquals(
            GoProLogic.GoProState.SCANNING,
            next(GoProLogic.GoProState.ERROR, GoProLogic.GoProEvent.RETRY),
        )
        assertEquals(
            GoProLogic.GoProState.SCANNING,
            next(GoProLogic.GoProState.ERROR, GoProLogic.GoProEvent.ENABLE),
        )
    }

    @Test
    fun `ogiltiga overgangar lamnar tillstandet oforandrat`() {
        // Inspelning kan inte starta utan anslutning.
        assertEquals(
            GoProLogic.GoProState.OFF,
            next(GoProLogic.GoProState.OFF, GoProLogic.GoProEvent.RECORDING_STARTED),
        )
        assertEquals(
            GoProLogic.GoProState.SCANNING,
            next(GoProLogic.GoProState.SCANNING, GoProLogic.GoProEvent.RECORDING_STARTED),
        )
        assertEquals(
            GoProLogic.GoProState.CONNECTING,
            next(GoProLogic.GoProState.CONNECTING, GoProLogic.GoProEvent.RECORDING_STARTED),
        )
        // Ansluten-händelse utan pågående anslutning ignoreras.
        assertEquals(
            GoProLogic.GoProState.OFF,
            next(GoProLogic.GoProState.OFF, GoProLogic.GoProEvent.CONNECTED),
        )
        assertEquals(
            GoProLogic.GoProState.SCANNING,
            next(GoProLogic.GoProState.SCANNING, GoProLogic.GoProEvent.CONNECTED),
        )
        // Redan ansluten: ny enhet/enable/retry ändrar ingenting.
        assertEquals(
            GoProLogic.GoProState.CONNECTED,
            next(GoProLogic.GoProState.CONNECTED, GoProLogic.GoProEvent.DEVICE_FOUND),
        )
        assertEquals(
            GoProLogic.GoProState.CONNECTED,
            next(GoProLogic.GoProState.CONNECTED, GoProLogic.GoProEvent.ENABLE),
        )
        assertEquals(
            GoProLogic.GoProState.CONNECTED,
            next(GoProLogic.GoProState.CONNECTED, GoProLogic.GoProEvent.RETRY),
        )
        // Stopp utan inspelning, dubbel start, dubbelt fel: oförändrat.
        assertEquals(
            GoProLogic.GoProState.CONNECTED,
            next(GoProLogic.GoProState.CONNECTED, GoProLogic.GoProEvent.RECORDING_STOPPED),
        )
        assertEquals(
            GoProLogic.GoProState.RECORDING,
            next(GoProLogic.GoProState.RECORDING, GoProLogic.GoProEvent.RECORDING_STARTED),
        )
        assertEquals(
            GoProLogic.GoProState.ERROR,
            next(GoProLogic.GoProState.ERROR, GoProLogic.GoProEvent.ERROR_OCCURRED),
        )
        assertEquals(
            GoProLogic.GoProState.OFF,
            next(GoProLogic.GoProState.OFF, GoProLogic.GoProEvent.ERROR_OCCURRED),
        )
        // Frånkoppling när inget är anslutet ändrar ingenting.
        assertEquals(
            GoProLogic.GoProState.OFF,
            next(GoProLogic.GoProState.OFF, GoProLogic.GoProEvent.DISCONNECTED),
        )
        assertEquals(
            GoProLogic.GoProState.SCANNING,
            next(GoProLogic.GoProState.SCANNING, GoProLogic.GoProEvent.DISCONNECTED),
        )
    }

    @Test
    fun `isConnected bara for CONNECTED och RECORDING`() {
        assertFalse(GoProLogic.isConnected(GoProLogic.GoProState.OFF))
        assertFalse(GoProLogic.isConnected(GoProLogic.GoProState.SCANNING))
        assertFalse(GoProLogic.isConnected(GoProLogic.GoProState.CONNECTING))
        assertTrue(GoProLogic.isConnected(GoProLogic.GoProState.CONNECTED))
        assertTrue(GoProLogic.isConnected(GoProLogic.GoProState.RECORDING))
        assertFalse(GoProLogic.isConnected(GoProLogic.GoProState.ERROR))
    }

    // ---------- Shutter-synk ----------

    @Test
    fun `synk kraver paslaget stod`() {
        for (state in GoProLogic.GoProState.values()) {
            assertFalse(GoProLogic.shouldSyncShutter(false, state, appRecording = true))
            assertFalse(GoProLogic.shouldSyncShutter(false, state, appRecording = false))
        }
    }

    @Test
    fun `synk nar appen spelar in men kameran inte gor det`() {
        assertTrue(
            GoProLogic.shouldSyncShutter(
                true,
                GoProLogic.GoProState.CONNECTED,
                appRecording = true,
            ),
        )
    }

    @Test
    fun `synk nar kameran spelar in men appen inte gor det`() {
        assertTrue(
            GoProLogic.shouldSyncShutter(
                true,
                GoProLogic.GoProState.RECORDING,
                appRecording = false,
            ),
        )
    }

    @Test
    fun `ingen synk nar lagen redan ar sammade`() {
        assertFalse(
            GoProLogic.shouldSyncShutter(
                true,
                GoProLogic.GoProState.CONNECTED,
                appRecording = false,
            ),
        )
        assertFalse(
            GoProLogic.shouldSyncShutter(
                true,
                GoProLogic.GoProState.RECORDING,
                appRecording = true,
            ),
        )
    }

    @Test
    fun `ingen synk utan anslutning`() {
        for (state in listOf(
            GoProLogic.GoProState.OFF,
            GoProLogic.GoProState.SCANNING,
            GoProLogic.GoProState.CONNECTING,
            GoProLogic.GoProState.ERROR,
        )) {
            assertFalse(GoProLogic.shouldSyncShutter(true, state, appRecording = true))
            assertFalse(GoProLogic.shouldSyncShutter(true, state, appRecording = false))
        }
    }
}
