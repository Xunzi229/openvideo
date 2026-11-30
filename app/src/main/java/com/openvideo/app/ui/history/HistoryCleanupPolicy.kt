package com.openvideo.app.ui.history

import com.openvideo.app.data.local.HistoryEntity

object HistoryCleanupPolicy {

    fun videoIdsToRemove(
        history: List<HistoryEntity>,
        scannedVideoIds: Set<Long>,
        scannedPaths: Set<String>,
        activeMediaIdentityIds: Set<Long> = emptySet(),
        localFileExists: (String) -> Boolean
    ): List<Long> {
        return history.mapNotNull { entity ->
            if (entity.videoId in scannedVideoIds || entity.mediaIdentityId in activeMediaIdentityIds ||
                normalizePath(entity.path) in scannedPaths
            ) return@mapNotNull null

            val path = entity.path
            val missing = when {
                mediaStoreVideo.matches(path) -> true
                path.startsWith("file://", ignoreCase = true) -> {
                    val filePath = runCatching { java.net.URI(path).takeIf { it.authority.isNullOrEmpty() }?.path }.getOrNull()
                    filePath != null && !localFileExists(filePath)
                }
                path.startsWith('/') -> !localFileExists(path)
                else -> false // A local scan cannot establish availability of other sources.
            }
            entity.videoId.takeIf { missing }
        }
    }

    private val mediaStoreVideo = Regex("content://media/external/video/media/[0-9]+")

    private fun normalizePath(path: String): String =
        path.trim().replace('\\', '/').trimEnd('/')
}
