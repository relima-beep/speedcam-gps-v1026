package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Molnvalvet (v10.51): kö, omförsök, nätverk, retention, verifiering. */
class CloudLogicTest {

    private fun item(
        name: String = "SpeedCam_EDITED_MANUELL_HUD_1.mp4",
        size: Long = 50_000_000L,
        status: CloudLogic.CloudStatus = CloudLogic.CloudStatus.QUEUED,
        enqueuedAt: Long = 1_000L,
        uploadedAt: Long = 0L,
    ) = CloudLogic.QueueItem(
        id = CloudLogic.itemId(name, size),
        sourceUri = "content://media/external/video/media/1",
        fileName = name,
        mimeType = "video/mp4",
        sizeBytes = size,
        sha256 = "abc123",
        objectPath = "user-1/2026-12/$name",
        status = status,
        enqueuedAtMs = enqueuedAt,
        uploadedAtMs = uploadedAt,
    )

    @Test fun defaultsAreOffAndWifiOnly() {
        assertFalse(CloudLogic.DEFAULT_ENABLED)
        assertTrue(CloudLogic.DEFAULT_WIFI_ONLY)
        assertEquals(90L, CloudLogic.RETENTION_DAYS)
    }

    @Test fun mayUploadRequiresEverything() {
        val wifi = CloudLogic.NetworkKind.WIFI
        assertTrue(CloudLogic.mayUpload(true, true, true, true, true, wifi))
        assertFalse(CloudLogic.mayUpload(false, true, true, true, true, wifi))
        assertFalse(CloudLogic.mayUpload(true, false, true, true, true, wifi))
        assertFalse(CloudLogic.mayUpload(true, true, false, true, true, wifi))
        assertFalse(CloudLogic.mayUpload(true, true, true, false, true, wifi))
        assertFalse(CloudLogic.mayUpload(true, true, true, true, true,
            CloudLogic.NetworkKind.NONE))
    }

    @Test fun wifiOnlyBlocksMobileData() {
        assertFalse(CloudLogic.mayUpload(true, true, true, true, true,
            CloudLogic.NetworkKind.MOBILE))
        assertTrue(CloudLogic.mayUpload(true, true, true, true, false,
            CloudLogic.NetworkKind.MOBILE))
        assertTrue(CloudLogic.mayUpload(true, true, true, true, false,
            CloudLogic.NetworkKind.OTHER))
    }

    @Test fun enqueueNeverDuplicates() {
        val a = item()
        val queue = CloudLogic.enqueue(CloudLogic.enqueue(emptyList(), a), a)
        assertEquals(1, queue.size)
        val other = item(name = "rapport.html", size = 12_000L)
        assertEquals(2, CloudLogic.enqueue(queue, other).size)
    }

    @Test fun nextDueRespectsBackoffAndOrder() {
        val old = item(name = "a.mp4", enqueuedAt = 100L)
        val newer = item(name = "b.mp4", enqueuedAt = 200L)
        val waiting = item(name = "c.mp4", enqueuedAt = 50L)
            .copy(nextAttemptAtMs = 10_000L)
        val done = item(name = "d.mp4", enqueuedAt = 10L,
            status = CloudLogic.CloudStatus.UPLOADED, uploadedAt = 500L)
        val queue = listOf(newer, waiting, done, old)
        assertEquals("a.mp4", CloudLogic.nextDue(queue, 1_000L)?.fileName)
        assertEquals("c.mp4", CloudLogic.nextDue(
            listOf(waiting), 10_000L)?.fileName)
        assertNull(CloudLogic.nextDue(listOf(done), 99_000L))
    }

    @Test fun failureBackoffThenFinalFailure() {
        var current = item()
        val delays = mutableListOf<Long>()
        repeat(CloudLogic.MAX_ATTEMPTS - 1) { attempt ->
            current = CloudLogic.afterFailure(current, "HTTP 500", 0L)
            assertEquals(CloudLogic.CloudStatus.QUEUED, current.status)
            delays += current.nextAttemptAtMs
            assertEquals(attempt + 1, current.attempts)
        }
        assertEquals(listOf(60_000L, 300_000L, 900_000L, 3_600_000L), delays)
        current = CloudLogic.afterFailure(current, "HTTP 500", 0L)
        assertEquals(CloudLogic.CloudStatus.FAILED, current.status)
        assertEquals("HTTP 500", current.lastError)
    }

    @Test fun successSetsUploadedAndExpiry() {
        val done = CloudLogic.afterSuccess(item(), 1_000_000L)
        assertEquals(CloudLogic.CloudStatus.UPLOADED, done.status)
        assertEquals(1_000_000L + CloudLogic.RETENTION_MS, done.expiresAtMs)
        assertFalse(done.isExpired(done.expiresAtMs - 1))
        assertTrue(done.isExpired(done.expiresAtMs))
    }

    @Test fun expiredItemsOnlyUploadedPastRetention() {
        val now = 200L * 24 * 3600 * 1000
        val expired = item(name = "old.mp4",
            status = CloudLogic.CloudStatus.UPLOADED,
            uploadedAt = now - CloudLogic.RETENTION_MS - 1)
        val fresh = item(name = "new.mp4",
            status = CloudLogic.CloudStatus.UPLOADED, uploadedAt = now)
        val queued = item(name = "q.mp4")
        val result = CloudLogic.expiredItems(listOf(expired, fresh, queued), now)
        assertEquals(listOf("old.mp4"), result.map { it.fileName })
    }

    @Test fun verifyFullSizeOnlyAndMismatch() {
        assertEquals(CloudLogic.Verification.FULL,
            CloudLogic.verify(100L, "ABC", 100L, "abc"))
        assertEquals(CloudLogic.Verification.SIZE_ONLY,
            CloudLogic.verify(100L, "abc", 100L, null))
        assertEquals(CloudLogic.Verification.MISMATCH,
            CloudLogic.verify(100L, "abc", 99L, "abc"))
        assertEquals(CloudLogic.Verification.MISMATCH,
            CloudLogic.verify(100L, "abc", 100L, "def"))
        assertEquals(CloudLogic.Verification.MISMATCH,
            CloudLogic.verify(100L, "abc", null, "abc"))
    }

    @Test fun objectPathIsUserScopedAndSanitized() {
        val path = CloudLogic.objectPath(
            "user-123", "../SpeedCam EDITED.mp4", 1_797_000_000_000L)
        assertTrue(path.startsWith("user-123/"))
        assertFalse(path.contains(".."))
        assertFalse(path.contains(' '))
        assertTrue(path.endsWith(".mp4"))
    }

    @Test fun queueRoundTripsThroughPersistence() {
        val items = listOf(
            item(),
            item(name = "rapport|test.html", size = 42L).copy(
                status = CloudLogic.CloudStatus.FAILED,
                attempts = 5, lastError = "HTTP 500: fel|rad\nny"),
        )
        val decoded = CloudLogic.decodeQueue(CloudLogic.encodeQueue(items))
        assertEquals(items, decoded)
        assertTrue(CloudLogic.decodeQueue(null).isEmpty())
        assertTrue(CloudLogic.decodeQueue("trasig rad").isEmpty())
    }

    @Test fun stuckUploadingIsRecoveredToQueue() {
        val stuck = item(status = CloudLogic.CloudStatus.UPLOADING)
            .copy(nextAttemptAtMs = 999_999L)
        val done = item(name = "done.mp4",
            status = CloudLogic.CloudStatus.UPLOADED, uploadedAt = 5L)
        val recovered = CloudLogic.recoverStuck(listOf(stuck, done))
        assertEquals(CloudLogic.CloudStatus.QUEUED, recovered[0].status)
        assertEquals(0L, recovered[0].nextAttemptAtMs)
        assertEquals(done, recovered[1])
        assertEquals(stuck.fileName,
            CloudLogic.nextDue(recovered, 1_000L)?.fileName)
    }

    @Test fun badgeKeysPerStatus() {
        assertNull(CloudLogic.badgeKey(null))
        assertEquals("☁ uppladdat", CloudLogic.badgeKey(
            item(status = CloudLogic.CloudStatus.UPLOADED, uploadedAt = 1L)))
        assertEquals("☁ väntar på uppladdning", CloudLogic.badgeKey(item()))
        assertEquals("☁ uppladdning misslyckades", CloudLogic.badgeKey(
            item(status = CloudLogic.CloudStatus.FAILED)))
    }

    @Test fun serverUrlAndEmailValidation() {
        assertTrue(CloudLogic.isValidServerUrl("https://abc.supabase.co"))
        assertFalse(CloudLogic.isValidServerUrl("http://abc.supabase.co"))
        assertFalse(CloudLogic.isValidServerUrl("https://"))
        assertEquals("https://abc.supabase.co",
            CloudLogic.normalizeServerUrl(" https://abc.supabase.co/ "))
        assertTrue(CloudLogic.isValidEmail("oleg@example.se"))
        assertFalse(CloudLogic.isValidEmail("oleg@"))
        assertFalse(CloudLogic.isValidEmail("oleg example.se"))
    }

    @Test fun cloudVaultIsProLocked() {
        assertTrue(ProLogic.cloudVaultLocked(isPro = false))
        assertFalse(ProLogic.cloudVaultLocked(isPro = true))
        assertTrue(ProLogic.ProFeature.entries.any {
            it == ProLogic.ProFeature.CLOUD_VAULT
        })
    }
}
