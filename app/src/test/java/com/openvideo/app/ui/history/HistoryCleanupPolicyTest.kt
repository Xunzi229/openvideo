package com.openvideo.app.ui.history

import com.openvideo.app.data.local.HistoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryCleanupPolicyTest {

    @Test
    fun removesHistoryWhenFileIsMissingAndNotInLatestScan() {
        val stale = history(videoId = 9L, path = "/gone.mp4")
        val ids = HistoryCleanupPolicy.videoIdsToRemove(
            history = listOf(stale),
            scannedVideoIds = setOf(1L),
            scannedPaths = setOf("/kept.mp4"),
            localFileExists = { false }
        )

        assertEquals(listOf(9L), ids)
    }

    @Test
    fun keepsHistoryWhenLocalFileStillExists() {
        val ids = HistoryCleanupPolicy.videoIdsToRemove(
            history = listOf(history(videoId = 2L, path = "/offline.mp4")),
            scannedVideoIds = emptySet(),
            scannedPaths = emptySet(),
            localFileExists = { true }
        )

        assertTrue(ids.isEmpty())
    }

    @Test
    fun keepsHistoryWhenVideoStillAppearsInLatestScan() {
        val ids = HistoryCleanupPolicy.videoIdsToRemove(
            history = listOf(history(videoId = 3L, path = "/scan-only.mp4")),
            scannedVideoIds = setOf(3L),
            scannedPaths = emptySet(),
            localFileExists = { false }
        )

        assertTrue(ids.isEmpty())
    }

    @Test
    fun keepsHistoryWhenPathStillAppearsInLatestScan() {
        val ids = HistoryCleanupPolicy.videoIdsToRemove(
            history = listOf(history(videoId = 4L, path = "/Movies\\episode.mp4")),
            scannedVideoIds = emptySet(),
            scannedPaths = setOf("/Movies/episode.mp4"),
            localFileExists = { false }
        )

        assertTrue(ids.isEmpty())
    }

    @Test
    fun keepsHistoryWhenMediaIdentityStillAppearsInLatestScan() {
        val ids = HistoryCleanupPolicy.videoIdsToRemove(
            history = listOf(history(videoId = 5L, mediaIdentityId = 90L, path = "/old/episode.mp4")),
            scannedVideoIds = setOf(50L),
            scannedPaths = setOf("/new/episode.mp4"),
            activeMediaIdentityIds = setOf(90L),
            localFileExists = { false }
        )

        assertTrue(ids.isEmpty())
    }

    @Test
    fun localScanOnlyPrunesMissingMediaStoreRowsAndLocalFiles() {
        val ids = HistoryCleanupPolicy.videoIdsToRemove(
            history = listOf(
                history(1, "content://media/external/video/media/1"),
                history(2, "https://example.org/video.mp4"),
                history(3, "content://com.android.providers.downloads.documents/document/3"),
                history(4, "file:///Movies/A%20B.mp4")
            ),
            scannedVideoIds = emptySet(), scannedPaths = emptySet(),
            localFileExists = { it.endsWith("A B.mp4") }
        )
        assertEquals(listOf(1L), ids)
    }

    private fun history(
        videoId: Long,
        path: String,
        mediaIdentityId: Long? = null
    ) = HistoryEntity(
        videoId = videoId,
        mediaIdentityId = mediaIdentityId,
        title = "Video",
        path = path,
        duration = 100_000,
        lastPosition = 10_000,
        timestamp = 1_000
    )
}
