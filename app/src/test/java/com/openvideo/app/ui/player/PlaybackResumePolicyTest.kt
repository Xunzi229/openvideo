package com.openvideo.app.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackResumePolicyTest {
    @Test
    fun onlyColdSessionsWithProgressEnabledReadSavedPosition() {
        assertEquals(true, PlaybackResumePolicy.shouldRestore(rememberProgress = true, warmResume = false))
        assertEquals(false, PlaybackResumePolicy.shouldRestore(rememberProgress = true, warmResume = true))
        assertEquals(false, PlaybackResumePolicy.shouldRestore(rememberProgress = false, warmResume = false))
    }

    @Test
    fun shortClipsCanResumeBeforeTheirFinalTenPercent() {
        assertEquals(4_000L, PlaybackResumePolicy.restoreTarget(4_000, 8_000))
        assertNull(PlaybackResumePolicy.restoreTarget(7_200, 8_000))
    }

    @Test
    fun restoresSavedPositionBeforeTheEndingWindow() {
        val target = PlaybackResumePolicy.restoreTarget(
            savedPositionMs = 120_000,
            durationMs = 300_000
        )

        assertEquals(120_000L, target)
    }

    @Test
    fun doesNotRestoreWhenSavedPositionIsNearTheEnd() {
        val target = PlaybackResumePolicy.restoreTarget(
            savedPositionMs = 295_000,
            durationMs = 300_000
        )

        assertNull(target)
    }

    @Test
    fun restoresWhenDurationIsNotKnownYet() {
        val target = PlaybackResumePolicy.restoreTarget(
            savedPositionMs = 42_000,
            durationMs = 0
        )

        assertEquals(42_000L, target)
    }

    @Test
    fun ignoresInvalidSavedPositions() {
        assertNull(PlaybackResumePolicy.restoreTarget(savedPositionMs = 0, durationMs = 300_000))
        assertNull(PlaybackResumePolicy.restoreTarget(savedPositionMs = -1, durationMs = 300_000))
    }
}
