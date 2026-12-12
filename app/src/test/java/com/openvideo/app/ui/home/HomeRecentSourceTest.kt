package com.openvideo.app.ui.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class HomeRecentSourceTest {

    @Test
    fun recentCategoryUsesFixedLatestPlaybackOrderWithoutGlobalSortControls() {
        val source = String(Files.readAllBytes(homeViewModelSource()))
        val recentVideosBody = source
            .substringAfter("private val recentVideosForFolderChips = ")
            .substringBefore("\n")

        assertTrue(recentVideosBody.contains("filteredRecentVideos(recentCategoryVideos)"))
        assertFalse(recentVideosBody.contains("filteredSortedVideos(recentCategoryVideos)"))
    }

    @Test
    fun filteredRecentVideosDoesNotDependOnSortFieldOrSortOrder() {
        val source = String(Files.readAllBytes(homeViewModelSource()))
        val methodBody = source
            .substringAfter("private fun filteredRecentVideos(")
            .substringBefore(".stateIn")

        assertFalse(methodBody.contains("_sortField"))
        assertFalse(methodBody.contains("_sortAsc"))
        assertFalse(methodBody.contains("SortField.NAME"))
        assertFalse(methodBody.contains("SortField.SIZE"))
        assertFalse(methodBody.contains("SortField.DURATION"))
        assertFalse(methodBody.contains("SortField.DATE"))
        assertTrue(methodBody.contains("LibraryQuery(list, query, filters)"))
        assertTrue(methodBody.contains(".libraryResults()"))
    }

    private fun homeViewModelSource(): Path {
        val relativePath = Paths.get(
            "src",
            "main",
            "java",
            "com",
            "openvideo",
            "app",
            "ui",
            "home",
            "HomeViewModel.kt"
        )
        return sequenceOf(
            relativePath,
            Paths.get("app").resolve(relativePath)
        ).first(Files::exists)
    }
}
