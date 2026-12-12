package com.openvideo.app.ui.player

import com.openvideo.app.core.metadata.WatchProgress
import com.openvideo.app.core.metadata.WatchState

object PlaybackResumePolicy {
    fun shouldRestore(rememberProgress: Boolean, warmResume: Boolean): Boolean =
        rememberProgress && !warmResume

    fun restoreTarget(savedPositionMs: Long, durationMs: Long): Long? =
        savedPositionMs.takeIf { WatchProgress.state(it, durationMs) == WatchState.IN_PROGRESS }
}
