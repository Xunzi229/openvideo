package com.openvideo.app.ui.local

import com.openvideo.app.core.metadata.WatchProgress
import com.openvideo.app.core.metadata.WatchState
import com.openvideo.app.data.local.HistoryEntity

object LocalContinuePlaybackPolicy {

    fun latestPlayableVideoId(
        history: List<HistoryEntity>,
        visibleVideoIds: Set<Long>,
        visibleVideoPaths: Set<String>
    ): Long? {
        return history
            .sortedByDescending { it.timestamp }
            .firstOrNull { item ->
                WatchProgress.state(item.lastPosition, item.duration, item.completed) == WatchState.IN_PROGRESS &&
                    (item.videoId in visibleVideoIds || item.path in visibleVideoPaths)
            }
            ?.videoId
    }
}
