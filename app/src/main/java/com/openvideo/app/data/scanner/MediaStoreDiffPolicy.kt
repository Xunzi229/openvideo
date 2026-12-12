package com.openvideo.app.data.scanner

import com.openvideo.app.data.model.VideoItem

data class MediaStoreDiff(
    val removedIds: Set<Long>,
    val addedIds: Set<Long>,
    val changedIds: Set<Long>
) {
    val mutationCount: Int get() = removedIds.size + addedIds.size + changedIds.size
}

object MediaStoreDiffPolicy {

    fun diff(
        previous: Map<Long, MediaStoreIndexEntry>,
        current: Map<Long, MediaStoreIndexEntry>
    ): MediaStoreDiff = diff(previous, current) { before, after -> before == after }

    internal inline fun <Previous : Any> diff(
        previous: Map<Long, Previous>,
        current: Map<Long, MediaStoreIndexEntry>,
        matches: (Previous, MediaStoreIndexEntry) -> Boolean
    ): MediaStoreDiff {
        val removedIds = previous.keys.filterTo(mutableSetOf()) { it !in current }
        val addedIds = mutableSetOf<Long>()
        val changedIds = mutableSetOf<Long>()
        current.forEach { (id, entry) ->
            val before = previous[id]
            if (before == null) addedIds.add(id)
            else if (!matches(before, entry)) changedIds.add(id)
        }
        return MediaStoreDiff(
            removedIds = removedIds,
            addedIds = addedIds,
            changedIds = changedIds
        )
    }

    fun mergeCachedVideos(
        cache: Map<Long, VideoItem>,
        diff: MediaStoreDiff,
        updatedVideos: Map<Long, VideoItem>
    ): List<VideoItem> {
        val merged = cache.toMutableMap()
        diff.removedIds.forEach { merged.remove(it) }
        updatedVideos.forEach { (id, video) -> merged[id] = video }
        return merged.values.sortedByDescending { it.dateAdded }
    }
}
