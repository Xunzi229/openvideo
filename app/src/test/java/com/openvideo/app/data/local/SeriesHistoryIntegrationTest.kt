package com.openvideo.app.data.local

import android.app.Application
import android.net.Uri
import androidx.room.Room
import com.openvideo.app.core.metadata.MediaSmartListType
import com.openvideo.app.core.prefs.WebDavCredentialStore
import com.openvideo.app.data.model.VideoItem
import com.openvideo.app.data.repository.VideoRepository
import com.openvideo.app.data.scanner.VideoScanner
import com.openvideo.app.ui.history.HistoryContinueWatchingLabels
import com.openvideo.app.ui.history.HistoryContinueWatchingPolicy
import com.openvideo.app.ui.home.HomeSmartListBuilder
import com.openvideo.app.ui.local.LocalContinuePlaybackPolicy
import com.openvideo.app.ui.series.SeriesEpisodeUiState
import com.openvideo.app.ui.series.SeriesEpisodeWatchState
import com.openvideo.app.ui.sources.SourceRecentPlaybackLabels
import com.openvideo.app.ui.sources.SourceRecentPlaybackPolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class SeriesHistoryIntegrationTest {
    @Test fun completedAndNewVideosAgreeAcrossHistorySeriesAndSmartLists() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, VideoDatabase::class.java).allowMainThreadQueries().build()
        try {
            val seriesDao = db.seriesEpisodeDao()
            val seriesId = seriesDao.insertSeries(SeriesEntity(title = "Show", normalizedTitleKey = "show",
                folderPath = "/show", createdAt = 1, updatedAt = 1))
            val media = identity(1)
            val identityId = db.mediaIdentityDao().insertIdentity(media)
            seriesDao.upsertEpisode(EpisodeEntity(seriesId = seriesId, identityId = identityId, episodeStart = 1,
                confidence = "HIGH", rule = "test", createdAt = 1, updatedAt = 1))
            val video = VideoItem(1, media.title, media.currentPath, Uri.parse(media.currentPath), 120000, 1024, 640, 480, 0, null)
            for (completed in listOf(false, true)) {
                val row = HistoryEntity(1, identityId, video.title, video.path, video.duration, 0, 1, completed = completed)
                db.historyDao().save(row, preserveProgress = false)
                val history = db.historyDao().getAllWithIdentityFallback().first()
                val episode = SeriesEpisodeUiState.from(seriesDao.getPlayableEpisodesForSeries(seriesId).first().single())
                assertEquals(if (completed) SeriesEpisodeWatchState.COMPLETED else SeriesEpisodeWatchState.UNWATCHED,
                    episode.watchStatus.state)
                val recent = HistoryContinueWatchingPolicy.buildItems(history, HistoryContinueWatchingLabels.englishDefaults(), 2) { true }
                val sources = SourceRecentPlaybackPolicy.buildItems(history, emptyList(), SourceRecentPlaybackLabels.englishDefaults(), 1) { true }
                assertEquals(if (completed) "Completed" else "0%", recent.single().progressLabel)
                assertEquals(recent.single().progressLabel, sources.single().detailLabel)
                val lists = HomeSmartListBuilder.build(listOf(video), history).map { it.type }
                assertEquals(completed, MediaSmartListType.COMPLETED in lists)
                assertFalse(MediaSmartListType.IN_PROGRESS in lists)
                assertNull(LocalContinuePlaybackPolicy.latestPlayableVideoId(history, setOf(1L), setOf(video.path)))
            }
        } finally { db.close() }
    }

    @Test fun movedVideoUsesLatestSettingsAndMergesOldRowsOnNextSave() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, VideoDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = VideoRepository(VideoScanner(context), db.historyDao(), db.favoriteDao(), db.playlistDao(),
                db.mediaIdentityDao(), db.mediaSourceDao(), db.seriesEpisodeDao(), db.networkRecentItemDao(), WebDavCredentialStore(context))
            val identityId = db.mediaIdentityDao().insertIdentity(identity(1))
            val first = HistoryEntity(1, identityId, "old", identity(1).currentPath, 120000, 10000, 1)
            db.historyDao().upsert(first)
            db.historyDao().upsert(first.copy(videoId = 2, path = identity(2).currentPath, lastPosition = 42000, speed = 1.5f, timestamp = 2))
            val moved = identity(3).copy(identityId = identityId, title = "renamed")
            db.mediaIdentityDao().updateIdentity(moved)
            val history = repo.getHistory().first()
            val latest = history.single()
            assertEquals(latest, repo.getHistory(3))
            assertNull(repo.getHistory(1))
            assertEquals(3L, latest.videoId)
            assertEquals(moved.currentPath, latest.path)
            assertEquals("renamed", latest.title)
            assertEquals(42000L, latest.lastPosition)
            assertEquals(1.5f, latest.speed)
            val video = VideoItem(3, moved.title, moved.currentPath, Uri.parse(moved.currentPath), 120001, 1024, 640, 480, 0, null)
            assertTrue(HomeSmartListBuilder.build(listOf(video), history).any { it.type == MediaSmartListType.IN_PROGRESS })
            repo.saveHistory(video, 50000, 1.5f, "fit", "off", "", true, -1, -1, false)
            val saved = db.historyDao().getAll().first().single()
            assertEquals(identityId, saved.mediaIdentityId)
            assertEquals(3L, saved.videoId)
            assertEquals(50000L, saved.lastPosition)
            db.historyDao().save(saved.copy(lastPosition = 0, timestamp = saved.timestamp + 1), preserveProgress = true)
            assertEquals(50000L, repo.getHistory(3)!!.lastPosition)
        } finally { db.close() }
    }

    @Test fun rescanningSeriesPreservesAllEpisodesAndTheirIds() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, VideoDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.seriesEpisodeDao()
            val series = SeriesEntity(title = "Show", normalizedTitleKey = "show", folderPath = "/show", createdAt = 1, updatedAt = 1)
            val seriesId = dao.insertSeries(series)
            val episodeIds = (1..2).map { n ->
                val identity = db.mediaIdentityDao().insertIdentity(identity(n.toLong()))
                assertEquals(seriesId, dao.insertSeries(series.copy(updatedAt = n.toLong())))
                dao.upsertEpisode(EpisodeEntity(seriesId = seriesId, identityId = identity, episodeStart = n,
                    confidence = "HIGH", rule = "test", createdAt = 1, updatedAt = 1))
            }
            dao.insertSeries(series.copy(seriesId = seriesId, title = "Updated", updatedAt = 5))
            val episodes = dao.getEpisodesForSeries(seriesId).first()
            assertEquals(listOf(1, 2), episodes.map { it.episodeStart })
            assertEquals(episodeIds, episodes.map { it.episodeId })
            assertEquals("Updated", dao.getAllSeries().first().single().title)
        } finally { db.close() }
    }

    @Test fun metadataFreePlaybackHistoryKeepsIdentityAcrossMediaStoreIdChange() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, VideoDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = VideoRepository(VideoScanner(context), db.historyDao(), db.favoriteDao(), db.playlistDao(),
                db.mediaIdentityDao(), db.mediaSourceDao(), db.seriesEpisodeDao(), db.networkRecentItemDao(), WebDavCredentialStore(context))
            val identityId = db.mediaIdentityDao().insertIdentity(identity(1))
            val video = VideoItem(1, "movie", "content://media/external/video/media/1",
                Uri.parse("content://media/external/video/media/1"), 120000, 0, 0, 0, 0, null)
            repo.saveHistory(video, 42000, 1f, "fit", "off", "", true, -1, -1, false)
            assertEquals(identityId, db.historyDao().getByVideoId(1)!!.mediaIdentityId)
            db.mediaIdentityDao().updateIdentity(identity(2).copy(identityId = identityId))
            assertEquals(42000L, repo.getHistory(2)!!.lastPosition)
            // Same numeric ID but a different source must not steal an identity.
            repo.saveHistory(video.copy(id = 2), 1000, 1f, "fit", "off", "", true, -1, -1, false)
            assertNull(db.historyDao().getByVideoId(2)!!.mediaIdentityId)
        } finally { db.close() }
    }

    @Test fun playlistReordersAndAppendsAfterMediaStoreIdChanges() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, VideoDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.playlistDao()
            val identityId = db.mediaIdentityDao().insertIdentity(identity(101))
            val original = PlaylistVideoEntity(0, 101, identityId, "Original", "/original.mp4", 120000, 0)
            val playlist = dao.addToQuickPlaylist("Quick Playlist", original)
            dao.addToQuickPlaylist("Quick Playlist", original.copy(videoId = 5, mediaIdentityId = null))
            db.mediaIdentityDao().updateIdentity(identity(202).copy(identityId = identityId))
            val resolved = dao.getVideosOnce(playlist).first()
            assertEquals(202L, resolved.videoId)
            dao.updatePositions(listOf(resolved.copy(position = 5)))
            assertEquals(listOf(5L, 202L), dao.getVideosOnce(playlist).map { it.videoId })
            dao.addToQuickPlaylist("Quick Playlist", original.copy(videoId = 202))
            val rows = dao.getVideosOnce(playlist)
            assertEquals(listOf(5L, 202L), rows.map { it.videoId })
            assertEquals(6, rows.last().position)
        } finally { db.close() }
    }

    private fun identity(id: Long) = MediaIdentityEntity(currentVideoId = id, title = "movie",
        currentPath = "content://media/external/video/media/$id", normalizedPathKey = "/movie$id.mp4",
        normalizedTitleKey = "movie", sizeBytes = 1024, durationMs = 120000, width = 640, height = 480,
        modifiedTime = 1, firstSeen = 1, lastSeen = 1)
}
