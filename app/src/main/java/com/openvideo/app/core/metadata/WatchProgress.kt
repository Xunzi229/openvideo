package com.openvideo.app.core.metadata

import kotlin.math.roundToInt

enum class WatchState { NOT_STARTED, IN_PROGRESS, COMPLETED }

object WatchProgress {
    private const val ENDING_WINDOW_MS = 10_000L

    fun state(positionMs: Long?, durationMs: Long, completed: Boolean = false): WatchState {
        if (completed) return WatchState.COMPLETED
        if (positionMs == null || positionMs <= 0L) return WatchState.NOT_STARTED
        if (durationMs > 0L && positionMs >= durationMs - minOf(ENDING_WINDOW_MS, durationMs / 10)) {
            return WatchState.COMPLETED
        }
        return WatchState.IN_PROGRESS
    }

    fun percent(positionMs: Long, durationMs: Long): Int =
        if (durationMs <= 0L) 0 else (positionMs.toDouble() / durationMs * 100).roundToInt().coerceIn(0, 100)
}
