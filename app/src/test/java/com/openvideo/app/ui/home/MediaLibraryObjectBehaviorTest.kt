package com.openvideo.app.ui.home

import android.app.Application
import android.net.Uri
import com.openvideo.app.core.metadata.MediaSmartListType
import com.openvideo.app.data.local.HistoryEntity
import com.openvideo.app.data.model.VideoItem
import com.openvideo.app.ui.local.VideoFolderGrouper
import com.openvideo.app.ui.player.PlayerEpisodeOrderingPolicy
import com.openvideo.app.ui.playlist.PlaylistInsertion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28], application = Application::class)
class MediaLibraryObjectBehaviorTest {
    private fun video(id: Long, folder: String = "Movies") = VideoItem(id, "Episode $id", "content://media/$id", Uri.parse("content://media/$id"),
        100_000, 2_000_000_000, 3840, 2160, id * 100, null, "/$folder/$id.mp4", id * 200)

    @Test fun visibleVideosUseLibraryPaths() {
        val first = video(1)
        val second = video(2, "Hidden")
        val third = video(3, "Other")
        val videos = listOf(first, second, third)
        assertEquals(listOf(first, third), MediaLibraryPolicy.visibleVideos(videos, listOf("/Hidden")))
        assertEquals(listOf(first), MediaLibraryPolicy.visibleVideos(videos, listOf("/Hidden"), "/Movies"))
        assertFalse(MediaLibraryPolicy.shouldExposeStoredFallback(" ", emptyList()) { fail("blank path reached filesystem"); true })
        assertFalse(MediaLibraryPolicy.shouldExposeStoredFallback("/missing", emptyList()) { false })
    }

    @Test fun libraryQueriesCoalesceTypingAndClearWithoutWaitingForAnotherInput() = runBlocking {
        val queries = flowOf("a", "ab", "  abc ", "abc").librarySearchQueries().toList()
        assertEquals(listOf("abc"), queries)
        val cleared = flowOf("not finished", "   ", "next").librarySearchQueries().toList()
        assertEquals(listOf("", "next"), cleared)
    }

    @Test fun latestLibraryQueryCancelsAnInProgressBackgroundFilter() = runBlocking {
        val caller = Thread.currentThread()
        val started = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val item = video(1)
        var reads = 0
        val large = object : AbstractList<VideoItem>() {
            override val size = 10_000
            override fun get(index: Int): VideoItem {
                check(Thread.currentThread() !== caller)
                if (index == 0) {
                    started.complete(Unit)
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                }
                reads++
                return item
            }
        }
        val filters = MediaLibraryAdvancedFilters()
        val latest = listOf(video(2))
        val results = withTimeout(10_000) {
            flow {
                emit(LibraryQuery(large, "Episode", filters))
                started.await()
                release.countDown()
                emit(LibraryQuery(latest, "", filters))
            }.libraryResults().toList()
        }
        assertEquals(listOf(latest), results)
        assertTrue(reads < large.size)
    }

    @Test fun librarySortIsStableAndRecentResultsKeepTheirOriginalOrder() = runBlocking {
        val videos = listOf(video(3).copy(title = "beta"), video(2).copy(title = "Alpha"), video(1).copy(title = "alpha"))
        val request = LibraryQuery(videos, "", MediaLibraryAdvancedFilters())
        assertSame(videos, request.applyLibraryFilters())
        assertSame(videos, request.copy(field = SortField.DATE).applyLibraryFilters())
        assertEquals(videos.reversed(), request.copy(field = SortField.DATE, ascending = true).applyLibraryFilters())
        assertEquals(listOf(2L, 1L, 3L), request.copy(field = SortField.NAME, ascending = true).applyLibraryFilters().map { it.id })
        assertEquals(videos.drop(1), request.copy(query = "alpha", filters = MediaLibraryAdvancedFilters(formatExtension = "mp4")).applyLibraryFilters())
    }

    @Test fun folderGroupingAndPlaylistInsertionPreservePlaybackIdentity() {
        val videos = listOf(video(1), video(3), video(2, "Other"))
        val folders = VideoFolderGrouper.groupVideos(videos)
        assertEquals(listOf("Movies", "Other"), folders.map { it.name })
        assertEquals(listOf(2, 1), folders.map { it.videoCount })
        assertEquals(listOf(3L, 1L), folders.first().videos.map { it.id })
        assertEquals("/Movies", folders.first().key)
        assertFalse(folders.first().isPinned)
        assertEquals(VideoFolderGrouper.UNKNOWN_FOLDER_NAME, VideoFolderGrouper.folderName("/"))
        val row = PlaylistInsertion.createEntry(10, emptyList(), videos[0], 42)!!
        assertEquals("content://media/1", row.videoPath)
        assertEquals(42L, row.mediaIdentityId)
        assertEquals(100_000L, row.videoDuration)
        assertNull(PlaylistInsertion.createEntry(10, listOf(row), videos[0]))
    }

    @Test fun smartListsUseLatestHistoryAndReturnOriginalVideoObjects() {
        val videos = listOf(video(1), video(2), video(3))
        fun history(id: Long, position: Long, timestamp: Long, subtitle: String = "") = HistoryEntity(
            videoId = id, title = "title", path = "content://media/$id", duration = 100_000,
            lastPosition = position, timestamp = timestamp, externalSubtitleUri = subtitle)
        val sections = HomeSmartListBuilder.build(videos, listOf(history(1, 95_000, 1), history(1, 50_000, 2, "content://subtitle/1"), history(2, 95_000, 3)))
        assertEquals(listOf(3L, 2L, 1L), sections.first().videos.map { it.id })
        assertEquals(listOf(videos[0]), sections.single { it.type == MediaSmartListType.IN_PROGRESS }.videos)
        assertEquals(listOf(videos[1]), sections.single { it.type == MediaSmartListType.COMPLETED }.videos)
        assertEquals(listOf(videos[0]), sections.single { it.type == MediaSmartListType.WITH_SUBTITLES }.videos)
        assertTrue(HomeSmartListBuilder.build(videos, emptyList(), limit = 0).isEmpty())
        assertTrue(HomeSmartListBuilder.build(emptyList(), emptyList()).isEmpty())
    }

    @Test fun episodeOrderingUsesTitlesAndPreservesQueuesWithoutEpisodeSignal() {
        val ordered = listOf(video(1).copy(title = "Show S01E01"), video(2).copy(title = "Show S01E02"))
        assertEquals(ordered, PlayerEpisodeOrderingPolicy.orderSameFolderQueue(ordered.reversed()))
        val movies = listOf(video(2).copy(title = "Z movie"), video(1).copy(title = "A movie"))
        assertSame(movies, PlayerEpisodeOrderingPolicy.orderQueueIfEligible(movies))
        val paths = ordered.map { it.copy(title = "", libraryPath = "/Movies/Show S01E0${it.id}.mp4") }
        assertEquals(paths, PlayerEpisodeOrderingPolicy.orderQueueIfEligible(paths.reversed()))
    }
}
