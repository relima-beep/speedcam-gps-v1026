package com.speedcam.gps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumenterade tester: kräver emulator/enhet.
 * Körs i GitHub Actions med emulatorsteget i docs/TESTNING.md,
 * eller lokalt med: gradle connectedDebugAndroidTest
 *
 * OBS: kör på emulator, inte på telefon med riktiga inspelningar –
 * SegmentStoreTest använder ett eget testindex och rör inte riktiga filer,
 * men appstartstestet kan visa behörighetsdialoger.
 */
@RunWith(AndroidJUnit4::class)
class AppInstrumentedTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun appStartsWithoutCrash() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(activity.isFinishing)
                assertNotNull(activity.window.decorView)
                assertEquals("com.speedcam.gps.stabilizertest", activity.packageName)
            }
        }
    }

    @Test
    fun manifestDeclaresRequiredPermissions() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val permissions = info.requestedPermissions?.toSet().orEmpty()
        val required = setOf(
            "android.permission.CAMERA",
            "android.permission.RECORD_AUDIO",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.INTERNET",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_CAMERA",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "android.permission.FOREGROUND_SERVICE_LOCATION",
            "android.permission.POST_NOTIFICATIONS",
        )
        assertTrue("saknade behörigheter: ${required - permissions}", permissions.containsAll(required))
    }

    @Test
    fun recordingServiceDeclaredNotExportedWithTypes() {
        val info = context.packageManager.getServiceInfo(
            android.content.ComponentName(context, RecordingService::class.java),
            0,
        )
        assertFalse(info.exported)
        if (Build.VERSION.SDK_INT >= 29) {
            val types = info.foregroundServiceType
            assertTrue(types and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA != 0)
            assertTrue(types and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION != 0)
        }
    }

    @Test
    fun recordingServiceStartsAndStops() {
        // Starta aktiviteten först så appen är i förgrunden (krav för
        // foreground service med kamera/mikrofon på nyare Android).
        ActivityScenario.launch(MainActivity::class.java).use {
            RecordingService.start(context, "Test")
            Thread.sleep(500)
            RecordingService.stop(context)
            Thread.sleep(200)
        }
    }

    @Test
    fun segmentStoreRegisterLockAndLoop() {
        val prefsName = "segment_index_test"
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val store = SegmentStore(context, prefsName)
        val old = Uri.parse("content://media/external/video/media/900001")
        val locked = Uri.parse("content://media/external/video/media/900002")
        val newest = Uri.parse("content://media/external/video/media/900003")
        store.register(old, locked = false, sizeBytes = 600)
        store.register(locked, locked = true, sizeBytes = 600)
        store.register(newest, locked = false, sizeBytes = 600)
        assertEquals(3, store.records().size)
        assertTrue(store.isLocked(locked))
        assertFalse(store.isLocked(old))

        // Lås i efterhand (incident) ska fastna.
        store.lock(old)
        assertTrue(store.isLocked(old))

        // Loop med gräns 700: bara det olåsta nyaste segmentet får väljas,
        // låsta rörs aldrig även om totalen förblir över gränsen.
        store.enforceLoop(limitBytes = 700, protectedUris = emptySet())
        val remaining = store.records().map { it.uri }.toSet()
        assertTrue(old.toString() in remaining)
        assertTrue(locked.toString() in remaining)
        assertFalse(newest.toString() in remaining)
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun segmentStoreSurvivesCorruptIndex() {
        val prefsName = "segment_index_test_corrupt"
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit().putString("records_v1", "{inte json!!").commit()
        val store = SegmentStore(context, prefsName)
        // Korrupt index ger tom lista, inte krasch – och låsta filer som
        // tappats ur indexet raderas aldrig av loopen (säker riktning).
        assertTrue(store.records().isEmpty())
        val uri = Uri.parse("content://media/external/video/media/900010")
        store.register(uri, locked = true, sizeBytes = 123)
        assertEquals(1, store.records().size)
        assertTrue(store.isLocked(uri))
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun settingsRoundTripAndDefaults() {
        val prefs = context.getSharedPreferences(SettingsLogic.PREFS_NAME, Context.MODE_PRIVATE)
        // Spara undan befintliga värden och återställ efteråt.
        val backup = prefs.all.toMap()
        try {
            prefs.edit().clear().commit()
            assertEquals(
                SettingsLogic.DEFAULT_KEEP_ORIGINAL,
                prefs.getBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, SettingsLogic.DEFAULT_KEEP_ORIGINAL),
            )
            assertEquals(
                SettingsLogic.DEFAULT_SEGMENT_MINUTES,
                prefs.getInt(SettingsLogic.KEY_SEGMENT_MINUTES, SettingsLogic.DEFAULT_SEGMENT_MINUTES),
            )
            prefs.edit()
                .putBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, false)
                .putInt(SettingsLogic.KEY_SEGMENT_MINUTES, 5)
                .putBoolean(SettingsLogic.KEY_PARKING_MODE, true)
                .commit()
            assertFalse(prefs.getBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, true))
            assertEquals(5, prefs.getInt(SettingsLogic.KEY_SEGMENT_MINUTES, 3))
            assertTrue(prefs.getBoolean(SettingsLogic.KEY_PARKING_MODE, false))
        } finally {
            val editor = prefs.edit().clear()
            for ((key, value) in backup) {
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                }
            }
            editor.commit()
        }
    }

    @Test
    fun mainActivityIsLauncher() {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(context.packageName)
        val resolved = context.packageManager.queryIntentActivities(intent, 0)
        assertTrue(resolved.any { it.activityInfo.name == MainActivity::class.java.name })
    }
}
