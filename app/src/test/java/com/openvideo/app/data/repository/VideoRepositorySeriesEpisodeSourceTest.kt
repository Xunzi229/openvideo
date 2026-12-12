package com.openvideo.app.data.repository

import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class VideoRepositorySeriesEpisodeSourceTest {

    @Test
    fun repositoryMaterializesSeriesEpisodesAfterIdentitySync() {
        val source = repositorySource()

        assertTrue(source.contains("private val seriesEpisodeDao: SeriesEpisodeDao"))
        assertTrue(source.contains("syncSeriesEpisode(entry, identityId, now, series, previous[identityId])"))
        assertTrue(source.contains("EpisodeNameParser.parse"))
        assertTrue(source.contains("MediaPathNormalizer.normalize(video.libraryPath)"))
        assertTrue(source.contains("parentFolderName = parentFolderName(normalizedPath.displayPath)"))
        assertTrue(source.contains("seriesEpisodeDao.getSeriesByKey"))
        assertTrue(source.contains("seriesEpisodeDao.insertSeries"))
        assertTrue(source.contains("seriesEpisodeDao.getEpisodesByIdentityIds(episodes.keys.toList())"))
        assertTrue(source.contains("seriesEpisodeDao.upsertEpisodes(updates)"))
        assertTrue(source.contains("confidence = match.confidence.name"))
        assertTrue(source.contains("rule = match.rule"))
    }

    @Test
    fun repositoryStoresLocalSeriesPosterPathDuringSeriesMaterialization() {
        val source = repositorySource()

        assertTrue(source.contains("LocalArtworkCandidateScanner.candidatesNear(video.libraryPath)"))
        assertTrue(source.contains("LocalArtworkFinder.find("))
        assertTrue(source.contains("artwork.getOrPut(normalizedPath.parentKey)"))
        assertTrue(source.contains("val poster = resolveSeriesPosterPath(existingSeries?.posterPath, entry.posterPath)"))
        assertTrue(source.contains("posterPath = poster"))
    }

    @Test
    fun repositoryDoesNotAutoMaterializeLowConfidenceEpisodeMatches() {
        val source = repositorySource()
        val syncBlock = source
            .substringAfter("private fun prepareVideo")
            .substringBefore("private fun resolveSeriesPosterPath")

        assertTrue(source.contains("import com.openvideo.app.core.metadata.EpisodeMatchConfidence"))
        assertTrue(syncBlock.contains("takeUnless { it.confidence == EpisodeMatchConfidence.LOW }"))
        assertTrue(syncBlock.contains("val match = entry.episode ?: return"))
        assertTrue(syncBlock.indexOf("val match = entry.episode ?: return") <
            syncBlock.indexOf("seriesEpisodeDao.getSeriesByKey"))
    }

    @Test
    fun repositoryKeepsSeriesEpisodeMaterializationSeparateFromIdentityConflictHandling() {
        val source = repositorySource()
        val syncBlock = source
            .substringAfter("private suspend fun syncMediaIdentities")
            .substringBefore("private suspend fun syncSeriesEpisode")

        assertTrue(syncBlock.contains("MediaIdentityMatchDecision.Conflict -> return null"))
        assertTrue(syncBlock.contains("?: return@forEach"))
        assertTrue(syncBlock.contains("syncSeriesEpisode(entry, identityId, now, series, previous[identityId])"))
    }

    @Test
    fun repositoryExposesSeriesEpisodeFlowsForDetailScreens() {
        val source = repositorySource()

        assertTrue(source.contains("fun getAllSeries(): Flow<List<SeriesEntity>>"))
        assertTrue(source.contains("fun getEpisodesForSeries(seriesId: Long): Flow<List<EpisodeEntity>>"))
        assertTrue(source.contains("seriesEpisodeDao.getAllSeries()"))
        assertTrue(source.contains("seriesEpisodeDao.getEpisodesForSeries(seriesId)"))
    }

    @Test
    fun repositoryExposesPlayableSeriesEpisodesForPlayerQueue() {
        val source = repositorySource()

        assertTrue(source.contains("fun getPlayableEpisodesForSeries(seriesId: Long): Flow<List<SeriesEpisodePlaybackEntity>>"))
        assertTrue(source.contains("seriesEpisodeDao.getPlayableEpisodesForSeries(seriesId)"))
    }

    private fun repositorySource(): String =
        String(Files.readAllBytes(sourceFile()))

    private fun sourceFile(): Path {
        val relativePath = Paths.get(
            "src",
            "main",
            "java",
            "com",
            "openvideo",
            "app",
            "data",
            "repository",
            "VideoRepository.kt"
        )
        return sequenceOf(relativePath, Paths.get("app").resolve(relativePath)).first(Files::exists)
    }
}
