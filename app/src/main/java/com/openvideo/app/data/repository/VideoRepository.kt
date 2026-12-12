package com.openvideo.app.data.repository

import android.app.PendingIntent
import androidx.room.withTransaction
import com.openvideo.app.core.metadata.EpisodeMatch
import com.openvideo.app.core.metadata.EpisodeMatchConfidence
import com.openvideo.app.core.metadata.EpisodeNameParser
import com.openvideo.app.core.metadata.LocalArtworkCandidateScanner
import com.openvideo.app.core.metadata.LocalArtworkFinder
import com.openvideo.app.core.mediaid.MediaFingerprint
import com.openvideo.app.core.mediaid.MediaFingerprintPolicy
import com.openvideo.app.core.mediaid.MediaIdentityCandidate
import com.openvideo.app.core.mediaid.MediaIdentityMatchDecision
import com.openvideo.app.core.mediaid.MediaIdentityMatcher
import com.openvideo.app.core.mediaid.MediaPathNormalizer
import com.openvideo.app.core.network.NetworkRecentUrlPolicy
import com.openvideo.app.core.network.WebDavConnectionPolicy
import com.openvideo.app.core.prefs.WebDavCredentialStore
import com.openvideo.app.data.local.EpisodeEntity
import com.openvideo.app.data.local.FavoriteDao
import com.openvideo.app.data.local.FavoriteEntity
import com.openvideo.app.data.local.HistoryDao
import com.openvideo.app.data.local.HistoryEntity
import com.openvideo.app.data.local.MediaIdentityDao
import com.openvideo.app.data.local.MediaIdentityEntity
import com.openvideo.app.data.local.MediaPathHistoryEntity
import com.openvideo.app.data.local.MediaSourceDao
import com.openvideo.app.data.local.MediaSourceEntity
import com.openvideo.app.data.local.NetworkRecentItemDao
import com.openvideo.app.data.local.NetworkRecentItemEntity
import com.openvideo.app.data.local.PlaylistDao
import com.openvideo.app.data.local.PlaylistVideoEntity
import com.openvideo.app.data.local.SeriesEntity
import com.openvideo.app.data.local.SeriesEpisodeDao
import com.openvideo.app.data.local.SeriesEpisodePlaybackEntity
import com.openvideo.app.data.local.VideoDatabase
import com.openvideo.app.data.model.VideoItem
import com.openvideo.app.data.scanner.VideoDeleteResult
import com.openvideo.app.data.scanner.VideoScanOutcome
import com.openvideo.app.data.scanner.VideoScanner
import com.openvideo.app.ui.history.HistoryCleanupPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VideoRepository @Inject constructor(
    private val videoScanner: VideoScanner,
    private val database: VideoDatabase,
    private val webDavCredentialStore: WebDavCredentialStore
) {

    private val historyDao: HistoryDao = database.historyDao()
    private val favoriteDao: FavoriteDao = database.favoriteDao()
    private val playlistDao: PlaylistDao = database.playlistDao()
    private val mediaIdentityDao: MediaIdentityDao = database.mediaIdentityDao()
    private val mediaSourceDao: MediaSourceDao = database.mediaSourceDao()
    private val seriesEpisodeDao: SeriesEpisodeDao = database.seriesEpisodeDao()
    private val networkRecentItemDao: NetworkRecentItemDao = database.networkRecentItemDao()
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var synchronizedVideos: Map<Long, VideoItem>? = null
    private var synchronizedFullAccess = false

    private val sharedScanResults = videoScanner.scanVideos()
        .onEach { outcome ->
            if (outcome is VideoScanOutcome.Success) {
                syncMediaIdentities(outcome.videos, outcome.hasFullAccess)
            } else if (outcome == VideoScanOutcome.PermissionDenied) {
                synchronizedVideos = null
            }
        }
        .shareIn(
            scope = repositoryScope,
            started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000, replayExpirationMillis = 0),
            replay = 1
        )

    fun refreshLocalVideos() = videoScanner.requestRefresh()

    fun refreshLocalAccessIfNeeded() {
        if (videoScanner.needsAccessRefresh(sharedScanResults.replayCache.lastOrNull())) refreshLocalVideos()
    }

    fun scanLocalVideos(): Flow<VideoScanOutcome> = sharedScanResults

    fun getAllSeries(): Flow<List<SeriesEntity>> = seriesEpisodeDao.getAllSeries()

    fun getEpisodesForSeries(seriesId: Long): Flow<List<EpisodeEntity>> =
        seriesEpisodeDao.getEpisodesForSeries(seriesId)

    fun getPlayableEpisodesForSeries(seriesId: Long): Flow<List<SeriesEpisodePlaybackEntity>> =
        seriesEpisodeDao.getPlayableEpisodesForSeries(seriesId)

    private suspend fun syncMediaIdentities(videos: List<VideoItem>, hasFullAccess: Boolean) {
        val previous = synchronizedVideos.takeIf { synchronizedFullAccess == hasFullAccess }
        val changed = if (previous == null) videos else videos.filter { previous[it.id] != it }
        if (previous != null && changed.isEmpty() && videos.size == previous.size) return
        synchronizedVideos = null
        val current = videos.associateBy { it.id }
        val scannedIds = current.keys.takeIf { hasFullAccess }
        val now = System.currentTimeMillis()
        val artwork = mutableMapOf<String, List<String>>()
        val series = mutableMapOf<Pair<String, String>, SeriesEntity>()
        val missingBySize = mutableMapOf<Long, Boolean>()
        for (batch in changed.chunked(SYNC_BATCH_SIZE)) {
            val entries = batch.mapNotNull { video -> prepareVideo(video, artwork) }
            if (entries.isNotEmpty()) {
                database.withTransaction { syncBatch(entries, scannedIds, now, series, missingBySize) }
            }
        }
        if (hasFullAccess && (previous == null || previous.keys.any { it !in current })) {
            pruneStaleHistory(videos)
        }
        synchronizedVideos = current
        synchronizedFullAccess = hasFullAccess
    }

    private data class ScanEntry(
        val video: VideoItem,
        val fingerprint: MediaFingerprint,
        val episode: EpisodeMatch?,
        val posterPath: String?
    ) {
        fun identity(now: Long) = MediaIdentityEntity(
            currentVideoId = video.id,
            title = video.title,
            currentPath = video.path,
            normalizedPathKey = fingerprint.normalizedPathKey,
            normalizedTitleKey = fingerprint.normalizedTitleKey,
            sizeBytes = fingerprint.sizeBytes,
            durationMs = fingerprint.durationMs,
            width = fingerprint.width,
            height = fingerprint.height,
            modifiedTime = fingerprint.timestamp,
            firstSeen = now,
            lastSeen = now
        )
    }

    private fun prepareVideo(video: VideoItem, artwork: MutableMap<String, List<String>>): ScanEntry? {
        val fingerprint = MediaFingerprintPolicy.fromFields(
            title = video.title,
            pathOrUri = video.libraryPath,
            sizeBytes = video.size,
            durationMs = video.duration,
            width = video.width,
            height = video.height,
            timestamp = video.dateModified * MILLIS_PER_SECOND
        ) ?: return null
        val normalizedPath = MediaPathNormalizer.normalize(video.libraryPath) ?: return null
        val match = EpisodeNameParser.parse(
            fileName = normalizedPath.fileName,
            parentFolderName = parentFolderName(normalizedPath.displayPath)
        )?.takeUnless { it.confidence == EpisodeMatchConfidence.LOW }
        val poster = if (match == null) null else LocalArtworkFinder.find(
            videoPath = video.libraryPath,
            candidatePaths = artwork.getOrPut(normalizedPath.parentKey) {
                LocalArtworkCandidateScanner.candidatesNear(video.libraryPath)
            }
        )
        return ScanEntry(video, fingerprint, match, poster)
    }

    private suspend fun syncBatch(
        entries: List<ScanEntry>,
        scannedIds: Set<Long>?,
        now: Long,
        series: MutableMap<Pair<String, String>, SeriesEntity>,
        missingBySize: MutableMap<Long, Boolean>
    ) {
        val candidates = mediaIdentityDao.scanCandidates(
            entries.map { it.video.id },
            entries.map { it.fingerprint.normalizedPathKey }
        )
        val byId = candidates.associateBy { it.currentVideoId }
        val occupiedPaths = candidates.mapTo(HashSet()) { it.normalizedPathKey }
        val unknown = entries.filter { entry ->
            entry.video.id !in byId && entry.fingerprint.normalizedPathKey !in occupiedPaths
        }
        if (scannedIds != null) {
            val sizes = unknown.map { it.video.size }.distinct().filterNot(missingBySize::containsKey)
            if (sizes.isNotEmpty()) {
                sizes.forEach { missingBySize[it] = false }
                mediaIdentityDao.identitySizes(sizes).forEach { row ->
                    if (row.currentVideoId !in scannedIds) missingBySize[row.sizeBytes] = true
                }
            }
        }
        val fresh = unknown.filter { missingBySize[it.video.size] != true }
        val inserted = if (fresh.isEmpty()) emptyMap() else {
            val ids = mediaIdentityDao.insertNewIdentities(fresh.map { it.identity(now) })
            fresh.indices.associate { fresh[it].video.id to ids[it] }
        }
        val paths = mutableListOf<MediaPathHistoryEntity>()
        val episodes = mutableMapOf<Long, ScanEntry>()
        entries.forEach { entry ->
            val video = entry.video
            val existing = byId[video.id]
            var writePath = true
            val identityId = inserted[video.id]?.takeIf { it > 0L } ?: when {
                existing != null && existing.normalizedPathKey == entry.fingerprint.normalizedPathKey -> {
                    val updated = entry.identity(now).copy(identityId = existing.identityId, firstSeen = existing.firstSeen)
                    writePath = updated.copy(lastSeen = existing.lastSeen) != existing
                    if (writePath) mediaIdentityDao.updateIdentity(updated)
                    existing.identityId
                }
                else -> syncMovedOrConflictingIdentity(entry, scannedIds, now) ?: return@forEach
            }
            if (writePath) {
                paths += MediaPathHistoryEntity(identityId, video.path, entry.fingerprint.normalizedPathKey, now, true)
            }
            if (entry.episode != null) episodes[identityId] = entry
        }
        if (paths.isNotEmpty()) mediaIdentityDao.upsertPathHistories(paths)
        if (episodes.isNotEmpty()) {
            val previous = seriesEpisodeDao.getEpisodesByIdentityIds(episodes.keys.toList()).associateBy { it.identityId }
            val updates = episodes.mapNotNull { (identityId, entry) ->
                syncSeriesEpisode(entry, identityId, now, series, previous[identityId])
            }
            if (updates.isNotEmpty()) seriesEpisodeDao.upsertEpisodes(updates)
        }
    }

    private suspend fun syncMovedOrConflictingIdentity(entry: ScanEntry, scannedIds: Set<Long>?, now: Long): Long? {
        val entity = when (val match = resolveMediaIdentity(entry.video, entry.fingerprint, scannedIds)) {
            is MediaIdentityMatchDecision.Matched -> {
                val previous = mediaIdentityDao.getByIdentityId(match.identityId) ?: return null
                entry.identity(now).copy(identityId = previous.identityId, firstSeen = previous.firstSeen)
            }
            is MediaIdentityMatchDecision.Conflict -> return null
            MediaIdentityMatchDecision.NoMatch -> entry.identity(now)
        }
        return mediaIdentityDao.upsertIdentity(entity)
    }

    private suspend fun syncSeriesEpisode(
        entry: ScanEntry,
        identityId: Long,
        now: Long,
        series: MutableMap<Pair<String, String>, SeriesEntity>,
        existingEpisode: EpisodeEntity?
    ): EpisodeEntity? {
        val match = entry.episode ?: return null
        val folderPath = entry.fingerprint.normalizedPathKey.substringBeforeLast('/', "")
        val normalizedTitleKey = match.title.lowercase(Locale.ROOT)
        val key = normalizedTitleKey to folderPath
        val existingSeries = series[key] ?: seriesEpisodeDao.getSeriesByKey(normalizedTitleKey, folderPath)
        val poster = resolveSeriesPosterPath(existingSeries?.posterPath, entry.posterPath)
        val row = SeriesEntity(
            seriesId = existingSeries?.seriesId ?: 0L,
            title = match.title,
            normalizedTitleKey = normalizedTitleKey,
            folderPath = folderPath,
            posterPath = poster,
            createdAt = existingSeries?.createdAt ?: now,
            updatedAt = now
        )
        val savedSeries = when {
            existingSeries == row -> row
            existingSeries != null && existingEpisode?.seriesId == existingSeries.seriesId &&
                existingSeries.copy(updatedAt = now) == row -> existingSeries
            else -> row.copy(seriesId = seriesEpisodeDao.insertSeries(row))
        }
        series[key] = savedSeries
        val episode = EpisodeEntity(
            episodeId = existingEpisode?.episodeId ?: 0L,
            seriesId = savedSeries.seriesId,
            identityId = identityId,
            season = match.season,
            episodeStart = match.episodeStart,
            episodeEnd = match.episodeEnd,
            episodeTitle = "",
            confidence = match.confidence.name,
            rule = match.rule,
            createdAt = existingEpisode?.createdAt ?: now,
            updatedAt = now
        )
        return episode.takeUnless { existingEpisode?.copy(updatedAt = now) == it }
    }

    private fun resolveSeriesPosterPath(existingPosterPath: String?, discoveredPosterPath: String?): String? {
        if (!discoveredPosterPath.isNullOrBlank()) return discoveredPosterPath
        return existingPosterPath
            ?.takeIf { it.startsWith("content://", ignoreCase = true) || File(it).exists() }
    }

    private fun parentFolderName(displayPath: String): String? =
        displayPath.substringBeforeLast('/', missingDelimiterValue = "")
            .substringAfterLast('/')
            .takeIf { it.isNotBlank() }

    private suspend fun resolveMediaIdentity(
        video: VideoItem,
        fingerprint: MediaFingerprint,
        scannedIds: Set<Long>? = null
    ): MediaIdentityMatchDecision {
        val exactCandidates = listOfNotNull(
            mediaIdentityDao.getByCurrentVideoId(video.id),
            mediaIdentityDao.getByNormalizedPathKey(fingerprint.normalizedPathKey)
        ).distinctBy { it.identityId }.map { it.toIdentityCandidate() }
        val exact = MediaIdentityMatcher.match(video.id, fingerprint, exactCandidates)
        if (exact != MediaIdentityMatchDecision.NoMatch || scannedIds == null) return exact

        // Only consider a move if the old ID is absent from the full library.
        val missingCandidates = mediaIdentityDao.findFingerprintCandidates(
            sizeBytes = fingerprint.sizeBytes,
            durationMs = fingerprint.durationMs,
            width = fingerprint.width,
            height = fingerprint.height
        ).filter { it.currentVideoId !in scannedIds }.map { it.toIdentityCandidate() }
        return MediaIdentityMatcher.match(video.id, fingerprint, missingCandidates)
    }

    private suspend fun resolveMediaIdentityId(video: VideoItem): Long? {
        // Playback snapshots may lack scanner metadata. Reuse only an existing
        // identity for the same ID AND source, rather than inventing a fingerprint.
        val current = mediaIdentityDao.getByCurrentVideoId(video.id)
        if (current != null && (current.currentPath == video.path || current.currentPath == video.uri.toString()) &&
            (video.size <= 0L || current.sizeBytes == video.size)
        ) return current.identityId
        if (video.size <= 0L) return null
        val fingerprint = MediaFingerprintPolicy.fromFields(
            title = video.title,
            pathOrUri = video.libraryPath,
            sizeBytes = video.size,
            durationMs = video.duration,
            width = video.width,
            height = video.height,
            timestamp = video.dateModified * MILLIS_PER_SECOND
        ) ?: return null

        return when (val decision = resolveMediaIdentity(video, fingerprint)) {
            is MediaIdentityMatchDecision.Matched -> decision.identityId
            is MediaIdentityMatchDecision.Conflict -> null
            MediaIdentityMatchDecision.NoMatch -> null
        }
    }

    private fun MediaIdentityEntity.toIdentityCandidate(): MediaIdentityCandidate =
        MediaIdentityCandidate(
            identityId = identityId,
            currentVideoId = currentVideoId,
            fingerprint = MediaFingerprint(
                normalizedPathKey = normalizedPathKey,
                normalizedTitleKey = normalizedTitleKey,
                sizeBytes = sizeBytes,
                durationMs = durationMs,
                width = width,
                height = height,
                timestamp = modifiedTime
            )
        )

    // History
    fun getHistory(): Flow<List<HistoryEntity>> = historyDao.getAllWithIdentityFallback().distinctUntilChanged()

    fun getMediaSources(): Flow<List<MediaSourceEntity>> = mediaSourceDao.getAll()

    suspend fun getMediaSource(sourceId: Long): MediaSourceEntity? = mediaSourceDao.getById(sourceId)

    fun getWebDavCredentials(sourceId: Long): WebDavCredentialStore.Credentials? =
        webDavCredentialStore.read(sourceId)

    suspend fun deleteMediaSource(sourceId: Long) {
        webDavCredentialStore.delete(sourceId)
        mediaSourceDao.delete(sourceId)
    }

    fun getNetworkRecentUrls(): Flow<List<NetworkRecentItemEntity>> = networkRecentItemDao.getAll()

    suspend fun recordNetworkRecentUrl(normalizedUrl: String, title: String) {
        val now = System.currentTimeMillis()
        val displayUrl = NetworkRecentUrlPolicy.displayUrlFor(normalizedUrl)
        val displayTitle = title.ifBlank { NetworkRecentUrlPolicy.titleFor(normalizedUrl) }
        val existing = networkRecentItemDao.getByNormalizedUrl(normalizedUrl)
        networkRecentItemDao.upsert(
            existing?.copy(
                uri = normalizedUrl,
                displayUrl = displayUrl,
                title = displayTitle,
                lastPlayedAt = now,
                updatedAt = now
            ) ?: NetworkRecentItemEntity(
                uri = normalizedUrl,
                normalizedUrl = normalizedUrl,
                displayUrl = displayUrl,
                title = displayTitle,
                lastPlayedAt = now
            )
        )
        val existingSource = mediaSourceDao.getByTypeAndUrl(type = "url", normalizedUrl = normalizedUrl)
        mediaSourceDao.upsert(
            existingSource?.copy(
                name = displayTitle,
                url = normalizedUrl,
                displayUrl = displayUrl,
                lastUsedAt = now,
                updatedAt = now
            ) ?: MediaSourceEntity(
                type = "url",
                name = displayTitle,
                url = normalizedUrl,
                normalizedUrl = normalizedUrl,
                displayUrl = displayUrl,
                lastUsedAt = now,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    suspend fun addWebDavSource(
        baseUrl: String,
        name: String,
        username: String,
        password: String
    ): Long {
        val validation = WebDavConnectionPolicy.validateBaseUrl(baseUrl)
        require(validation is WebDavConnectionPolicy.Validation.Valid) { "Invalid WebDAV base URL" }
        val credentials = WebDavConnectionPolicy.validateCredentials(username, password)
        require(credentials is WebDavConnectionPolicy.CredentialValidation.Valid) { "Invalid WebDAV credentials" }

        val now = System.currentTimeMillis()
        val normalizedBaseUrl = validation.normalizedBaseUrl
        val displayName = name.trim().ifBlank { WebDavConnectionPolicy.displayNameFor(normalizedBaseUrl) }
        val existing = mediaSourceDao.getByTypeAndUrl(type = MEDIA_SOURCE_TYPE_WEBDAV, normalizedUrl = normalizedBaseUrl)
        val sourceId = mediaSourceDao.upsert(
            existing?.copy(
                name = displayName,
                url = normalizedBaseUrl,
                normalizedUrl = normalizedBaseUrl,
                displayUrl = normalizedBaseUrl,
                lastUsedAt = now,
                updatedAt = now
            ) ?: MediaSourceEntity(
                type = MEDIA_SOURCE_TYPE_WEBDAV,
                name = displayName,
                url = normalizedBaseUrl,
                normalizedUrl = normalizedBaseUrl,
                displayUrl = normalizedBaseUrl,
                lastUsedAt = now,
                createdAt = now,
                updatedAt = now
            )
        )
        val resolvedSourceId = if (sourceId > 0L) sourceId else existing?.sourceId ?: sourceId
        webDavCredentialStore.save(
            sourceId = resolvedSourceId,
            username = username,
            password = password
        )
        return resolvedSourceId
    }

    suspend fun clearNetworkRecentUrls() = networkRecentItemDao.deleteAll()

    fun saveBackgroundProgress(video: VideoItem, position: Long, completed: Boolean) {
        val timestamp = System.currentTimeMillis()
        repositoryScope.launch {
            historyDao.updateProgress(video.id, video.path, position, completed, timestamp)
        }
    }

    suspend fun saveHistory(
        video: VideoItem,
        position: Long,
        speed: Float,
        aspectRatioKey: String,
        contentFrameKey: String,
        externalSubtitleUri: String,
        subtitlesEnabled: Boolean,
        audioTrackGroupIndex: Int,
        audioTrackIndex: Int,
        audioMuted: Boolean,
        completed: Boolean = false,
        preserveProgress: Boolean = false
    ) {
        val timestamp = System.currentTimeMillis()
        historyDao.save(
            HistoryEntity(
                videoId = video.id,
                mediaIdentityId = resolveMediaIdentityId(video),
                title = video.title,
                path = video.path,
                duration = video.duration,
                lastPosition = if (completed) 0L else position.coerceAtLeast(0L),
                completed = completed,
                timestamp = timestamp,
                speed = speed,
                aspectRatioKey = aspectRatioKey,
                contentFrameKey = contentFrameKey,
                externalSubtitleUri = externalSubtitleUri,
                subtitlesEnabled = subtitlesEnabled,
                audioTrackGroupIndex = audioTrackGroupIndex,
                audioTrackIndex = audioTrackIndex,
                audioMuted = audioMuted
            ),
            preserveProgress = preserveProgress
        )
    }

    suspend fun getHistory(videoId: Long): HistoryEntity? =
        historyDao.getResolvedByVideoId(videoId)

    suspend fun clearHistory() = historyDao.deleteAll()

    private suspend fun pruneStaleHistory(scannedVideos: List<VideoItem>) {
        val history = historyDao.getAll().first()
        if (history.isEmpty()) return
        val scannedVideoIds = scannedVideos.map { it.id }.toSet()
        val scannedPaths = scannedVideos.map { it.path.trim().replace('\\', '/').trimEnd('/') }.toSet()
        val activeMediaIdentityIds = activeHistoryIdentityIds(
            history = history,
            scannedVideoIds = scannedVideoIds
        )
        val staleIds = HistoryCleanupPolicy.videoIdsToRemove(
            history = history,
            scannedVideoIds = scannedVideoIds,
            scannedPaths = scannedPaths,
            activeMediaIdentityIds = activeMediaIdentityIds,
            localFileExists = { path -> File(path).exists() }
        )
        staleIds.chunked(500).forEach { historyDao.deleteByVideoIds(it) }
    }

    private suspend fun activeHistoryIdentityIds(
        history: List<HistoryEntity>,
        scannedVideoIds: Set<Long>
    ): Set<Long> {
        val identityIds = history.mapNotNull { it.mediaIdentityId }.distinct()
        if (identityIds.isEmpty()) return emptySet()
        return identityIds.chunked(500).flatMap { mediaIdentityDao.getByIdentityIds(it) }
            .filter { it.currentVideoId in scannedVideoIds }
            .map { it.identityId }
            .toSet()
    }

    // Favorites
    fun getFavorites(): Flow<List<FavoriteEntity>> = favoriteDao.getAllWithIdentityFallback()

    suspend fun toggleFavorite(video: VideoItem) {
        val identityId = resolveMediaIdentityId(video)
        if (favoriteDao.isFavorite(video.id)) {
            favoriteDao.delete(video.id)
        } else if (identityId != null && favoriteDao.isFavoriteByMediaIdentityId(identityId)) {
            favoriteDao.deleteByMediaIdentityId(identityId)
        } else {
            favoriteDao.insert(
                FavoriteEntity(
                    videoId = video.id,
                    mediaIdentityId = identityId,
                    title = video.title,
                    path = video.path,
                    duration = video.duration,
                    timestamp = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun isFavorite(videoId: Long): Boolean =
        favoriteDao.isFavorite(videoId) || mediaIdentityDao.getByCurrentVideoId(videoId)
            ?.let { identity -> favoriteDao.isFavoriteByMediaIdentityId(identity.identityId) } == true

    suspend fun addToQuickPlaylist(video: VideoItem): Long =
        playlistDao.addToQuickPlaylist(
            QUICK_PLAYLIST_NAME,
            PlaylistVideoEntity(
                playlistId = 0,
                videoId = video.id,
                mediaIdentityId = resolveMediaIdentityId(video),
                videoTitle = video.title,
                videoPath = video.path,
                videoDuration = video.duration
            )
        )

    fun deleteVideo(video: VideoItem): Boolean {
        return videoScanner.deleteVideo(video.uri)
    }

    fun deleteVideos(videos: List<VideoItem>): VideoDeleteResult {
        return videoScanner.deleteVideos(videos.map { it.uri })
    }

    fun createDeleteRequest(videos: List<VideoItem>): PendingIntent? {
        return videoScanner.createDeleteRequest(videos.map { it.uri })
    }

    private companion object {
        const val QUICK_PLAYLIST_NAME = "Quick Playlist"
        const val SYNC_BATCH_SIZE = 200
        const val MILLIS_PER_SECOND = 1_000L
        const val MEDIA_SOURCE_TYPE_WEBDAV = "webdav"
    }
}
