package com.openvideo.app.ui.history

import com.openvideo.app.core.metadata.WatchProgress
import com.openvideo.app.core.metadata.WatchState
import com.openvideo.app.data.local.HistoryEntity

data class HistoryContinueWatchingItem(
    val entity: HistoryEntity,
    val watchedTimeLabel: String,
    val progressLabel: String,
    val isAvailable: Boolean
)

object HistoryContinueWatchingPolicy {

    fun buildItems(
        history: List<HistoryEntity>,
        labels: HistoryContinueWatchingLabels,
        nowMs: Long,
        isAvailable: (HistoryEntity) -> Boolean
    ): List<HistoryContinueWatchingItem> {
        return history.map { entity ->
            val available = isAvailable(entity)
            HistoryContinueWatchingItem(
                entity = entity,
                watchedTimeLabel = relativeTimeLabel(labels, nowMs, entity.timestamp),
                progressLabel = progressLabel(labels, entity, available),
                isAvailable = available
            )
        }
    }

    private fun progressLabel(
        labels: HistoryContinueWatchingLabels,
        entity: HistoryEntity,
        available: Boolean
    ): String {
        if (!available) return labels.missingFile
        if (WatchProgress.state(entity.lastPosition, entity.duration, entity.completed) == WatchState.COMPLETED) return labels.completed
        return labels.progressPercent(WatchProgress.percent(entity.lastPosition, entity.duration))
    }

    private fun relativeTimeLabel(
        labels: HistoryContinueWatchingLabels,
        nowMs: Long,
        timestampMs: Long
    ): String {
        val delta = (nowMs - timestampMs).coerceAtLeast(0L)
        val minutes = delta / 60_000L
        val hours = delta / 3_600_000L
        val days = delta / 86_400_000L
        return when {
            minutes < 1L -> labels.justNow
            minutes < 60L -> labels.minutesAgo(minutes)
            hours < 24L -> labels.hoursAgo(hours)
            else -> labels.daysAgo(days)
        }
    }
}
