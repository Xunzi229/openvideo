package com.openvideo.app.ui.playlist

import androidx.room.withTransaction
import com.openvideo.app.data.local.VideoDatabase
import com.openvideo.app.data.local.PlaylistEntity
import com.openvideo.app.data.local.MediaIdentityDao
import com.openvideo.app.data.model.VideoItem
import javax.inject.Inject

class PlaylistEditor @Inject constructor(
    private val database: VideoDatabase,
    private val mediaIdentityDao: MediaIdentityDao
) {

    private val playlistDao = database.playlistDao()

    suspend fun addToPlaylist(playlistId: Long, video: VideoItem): Boolean = database.withTransaction {
        val existing = playlistDao.getVideosOnce(playlistId)
        val mediaIdentityId = mediaIdentityDao.getByCurrentVideoId(video.id)?.identityId
        val entry = PlaylistInsertion.createEntry(playlistId, existing, video, mediaIdentityId) ?: return@withTransaction false

        playlistDao.insertVideo(entry)
        touchPlaylist(playlistId)
        true
    }

    suspend fun createPlaylistWithVideo(name: String, video: VideoItem): Long = database.withTransaction {
        val playlistId = playlistDao.insert(PlaylistEntity(name = name))
        addToPlaylist(playlistId, video)
        playlistId
    }

    private suspend fun touchPlaylist(playlistId: Long) {
        playlistDao.getById(playlistId)?.let { playlist ->
            playlistDao.update(playlist.copy(updatedAt = System.currentTimeMillis()))
        }
    }
}
