package com.openvideo.app.core.player

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import com.openvideo.app.data.model.VideoItem

internal class BackgroundPlaybackProgress(
    private val player: Player,
    private val video: VideoItem,
    private val save: (VideoItem, Long, Boolean) -> Unit
) : Player.Listener, Runnable {
    private val handler = Handler(Looper.getMainLooper())
    private var lastPosition = player.currentPosition
    private var lastEnded = player.playbackState == Player.STATE_ENDED

    fun start() {
        player.addListener(this)
        if (player.isPlaying) handler.postDelayed(this, INTERVAL_MS)
    }

    fun stop() {
        handler.removeCallbacks(this)
        player.removeListener(this)
        checkpoint()
    }

    override fun run() {
        checkpoint()
        if (player.isPlaying) handler.postDelayed(this, INTERVAL_MS)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        handler.removeCallbacks(this)
        if (isPlaying) handler.postDelayed(this, INTERVAL_MS) else checkpoint()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) checkpoint()
    }

    private fun checkpoint() {
        if (player.currentMediaItem?.localConfiguration?.uri != video.uri) return
        val ended = player.playbackState == Player.STATE_ENDED
        if (!ended && player.playbackState != Player.STATE_READY) return
        val position = if (ended) 0L else player.currentPosition
        if (position == lastPosition && ended == lastEnded) return
        lastPosition = position
        lastEnded = ended
        save(video, position, ended)
    }

    private companion object {
        const val INTERVAL_MS = 5_000L
    }
}
