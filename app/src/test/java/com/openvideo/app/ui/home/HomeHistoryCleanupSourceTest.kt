package com.openvideo.app.ui.home

import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class HomeHistoryCleanupSourceTest {

    @Test
    fun repositoryDelegatesStaleHistoryRemovalToCleanupPolicy() {
        val source = String(Files.readAllBytes(repositorySource()))

        assertTrue(source.contains("if (hasFullAccess && (previous == null || previous.keys.any { it !in current }))"))
        assertTrue(source.contains("pruneStaleHistory(videos)"))
        assertTrue(source.contains("activeHistoryIdentityIds("))
        assertTrue(source.contains("mediaIdentityDao.getByIdentityIds"))
        assertTrue(source.contains("activeMediaIdentityIds = activeMediaIdentityIds"))
        assertTrue(source.contains("HistoryCleanupPolicy.videoIdsToRemove"))
        assertTrue(source.contains("historyDao.deleteByVideoIds(it)"))
    }

    private fun repositorySource(): Path =
        moduleSource("data", "repository", "VideoRepository.kt")

    private fun moduleSource(vararg segments: String): Path {
        val relativePath = Paths.get("src", "main", "java", "com", "openvideo", "app", *segments)
        return sequenceOf(relativePath, Paths.get("app").resolve(relativePath)).first(Files::exists)
    }
}
