package com.openvideo.app.ui.series

import android.content.Context
import com.openvideo.app.R
import com.openvideo.app.core.metadata.WatchProgress
import com.openvideo.app.core.metadata.WatchState

enum class SeriesEpisodeWatchState {
    UNWATCHED,
    IN_PROGRESS,
    COMPLETED
}

data class SeriesEpisodeWatchStatus(
    val state: SeriesEpisodeWatchState,
    val progressPercent: Int? = null
)

data class SeriesEpisodeWatchStatusLabels(
    val unwatched: String,
    val completed: String,
    val progressPercent: (Int) -> String,
    val missingFile: String = "Missing file"
) {
    companion object {
        fun from(context: Context): SeriesEpisodeWatchStatusLabels =
            SeriesEpisodeWatchStatusLabels(
                unwatched = context.getString(R.string.series_episode_unwatched),
                completed = context.getString(R.string.history_continue_completed),
                progressPercent = { percent ->
                    context.getString(R.string.history_continue_progress_percent, percent)
                },
                missingFile = context.getString(R.string.history_continue_missing_file)
            )
    }
}

object SeriesEpisodeWatchStatusPolicy {
    fun status(historyLastPositionMs: Long?, durationMs: Long, completed: Boolean = false): SeriesEpisodeWatchStatus =
        when (WatchProgress.state(historyLastPositionMs, durationMs, completed)) {
            WatchState.NOT_STARTED -> SeriesEpisodeWatchStatus(SeriesEpisodeWatchState.UNWATCHED)
            WatchState.COMPLETED -> SeriesEpisodeWatchStatus(SeriesEpisodeWatchState.COMPLETED)
            WatchState.IN_PROGRESS -> SeriesEpisodeWatchStatus(
                SeriesEpisodeWatchState.IN_PROGRESS,
                WatchProgress.percent(historyLastPositionMs ?: 0L, durationMs)
            )
        }

    fun label(
        status: SeriesEpisodeWatchStatus,
        labels: SeriesEpisodeWatchStatusLabels,
        isAvailable: Boolean = true
    ): String {
        if (!isAvailable) return labels.missingFile
        return when (status.state) {
        SeriesEpisodeWatchState.UNWATCHED -> labels.unwatched
        SeriesEpisodeWatchState.COMPLETED -> labels.completed
        SeriesEpisodeWatchState.IN_PROGRESS -> labels.progressPercent(status.progressPercent ?: 0)
        }
    }
}
