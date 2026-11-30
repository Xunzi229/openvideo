package com.openvideo.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {

    @Query("SELECT * FROM playlists ORDER BY updatedAt DESC")
    fun getAll(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun getById(id: Long): PlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(playlist: PlaylistEntity): Long

    @Update
    suspend fun update(playlist: PlaylistEntity)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(PLAYLIST_VIDEOS)
    fun getVideos(playlistId: Long): Flow<List<PlaylistVideoEntity>>

    @Query(PLAYLIST_VIDEOS)
    suspend fun getVideosOnce(playlistId: Long): List<PlaylistVideoEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVideo(video: PlaylistVideoEntity)

    @Transaction
    suspend fun updatePositions(videos: List<PlaylistVideoEntity>) {
        for (video in videos) {
            updatePosition(video.playlistId, video.videoId, video.mediaIdentityId, video.position)
        }
    }

    @Query(
        """
        DELETE FROM playlist_videos
        WHERE playlistId = :playlistId
            AND (
                videoId = :videoId
                OR mediaIdentityId IN (
                    SELECT identityId FROM media_identity WHERE currentVideoId = :videoId
                )
            )
        """
    )
    suspend fun removeVideo(playlistId: Long, videoId: Long)

    @Query("DELETE FROM playlist_videos WHERE playlistId = :playlistId")
    suspend fun clearVideos(playlistId: Long)

    @Query("""
        UPDATE playlist_videos SET position = :position
        WHERE playlistId = :playlistId AND (
            (:identityId IS NOT NULL AND mediaIdentityId = :identityId) OR
            (:identityId IS NULL AND mediaIdentityId IS NULL AND videoId = :videoId)
        )
    """)
    suspend fun updatePosition(playlistId: Long, videoId: Long, identityId: Long?, position: Int)

    @Transaction
    suspend fun addToQuickPlaylist(name: String, entry: PlaylistVideoEntity): Long {
        val id = findPlaylistId(name) ?: insert(PlaylistEntity(name = name))
        val existing = getStoredVideo(id, entry.videoId)
        insertVideo(entry.copy(
            playlistId = id,
            videoId = existing?.videoId ?: entry.videoId,
            mediaIdentityId = entry.mediaIdentityId ?: existing?.mediaIdentityId,
            position = nextPosition(id)
        ))
        return id
    }

    @Query("""
        SELECT playlist_videos.* FROM playlist_videos
        LEFT JOIN media_identity ON media_identity.identityId = playlist_videos.mediaIdentityId
        WHERE playlistId = :playlistId AND COALESCE(media_identity.currentVideoId, videoId) = :videoId
        LIMIT 1
    """)
    suspend fun getStoredVideo(playlistId: Long, videoId: Long): PlaylistVideoEntity?

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_videos WHERE playlistId = :playlistId")
    suspend fun nextPosition(playlistId: Long): Int

    @Query("SELECT id FROM playlists WHERE name = :name ORDER BY updatedAt DESC LIMIT 1")
    suspend fun findPlaylistId(name: String): Long?
}

private const val PLAYLIST_VIDEOS = """
SELECT
    playlist_videos.playlistId AS playlistId,
    COALESCE(media_identity.currentVideoId, playlist_videos.videoId) AS videoId,
    playlist_videos.mediaIdentityId AS mediaIdentityId,
    COALESCE(media_identity.title, playlist_videos.videoTitle) AS videoTitle,
    COALESCE(media_identity.currentPath, playlist_videos.videoPath) AS videoPath,
    COALESCE(media_identity.durationMs, playlist_videos.videoDuration) AS videoDuration,
    playlist_videos.position AS position
FROM playlist_videos
LEFT JOIN media_identity ON playlist_videos.mediaIdentityId = media_identity.identityId
WHERE playlist_videos.playlistId = :playlistId
ORDER BY playlist_videos.position
"""
