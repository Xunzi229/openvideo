package com.openvideo.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface HistoryDao {

    @Query("SELECT * FROM play_history ORDER BY timestamp DESC")
    fun getAll(): Flow<List<HistoryEntity>>

    @Query(RESOLVED_HISTORY + " ORDER BY history.timestamp DESC, history.videoId DESC")
    fun getAllWithIdentityFallback(): Flow<List<HistoryEntity>>

    @Query(RESOLVED_HISTORY + """
        AND (history.videoId = :videoId OR history.mediaIdentityId = (
            SELECT identityId FROM media_identity WHERE currentVideoId = :videoId
        ))
        AND COALESCE(media.currentVideoId, history.videoId) = :videoId
        ORDER BY history.timestamp DESC, history.videoId DESC LIMIT 1
    """)
    suspend fun getResolvedByVideoId(videoId: Long): HistoryEntity?

    @Transaction
    suspend fun save(entity: HistoryEntity, preserveProgress: Boolean) {
        val previous = entity.mediaIdentityId?.let { getByMediaIdentityId(it) }
            ?: getByVideoId(entity.videoId)?.takeIf { it.mediaIdentityId == null && it.path == entity.path }
        if (previous != null && previous.timestamp > entity.timestamp) return
        entity.mediaIdentityId?.let { deleteOtherIds(it, entity.videoId) }
        val updated = if (preserveProgress && previous != null) {
            entity.copy(lastPosition = previous.lastPosition, completed = previous.completed)
        } else entity
        upsert(updated)
    }

    @Query("DELETE FROM play_history WHERE mediaIdentityId = :identityId AND videoId != :videoId")
    suspend fun deleteOtherIds(identityId: Long, videoId: Long)

    @Query("""
        UPDATE play_history SET lastPosition = :position, completed = :completed, timestamp = :timestamp
        WHERE videoId = :videoId AND path = :path AND timestamp <= :timestamp
    """)
    suspend fun updateProgress(videoId: Long, path: String, position: Long, completed: Boolean, timestamp: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: HistoryEntity)

    @Query("DELETE FROM play_history WHERE videoId = :videoId")
    suspend fun delete(videoId: Long)

    @Query("DELETE FROM play_history WHERE videoId IN (:ids)")
    suspend fun deleteByVideoIds(ids: List<Long>)

    @Query("SELECT * FROM play_history WHERE videoId = :videoId LIMIT 1")
    suspend fun getByVideoId(videoId: Long): HistoryEntity?

    @Query("SELECT * FROM play_history WHERE mediaIdentityId = :mediaIdentityId ORDER BY timestamp DESC, videoId DESC LIMIT 1")
    suspend fun getByMediaIdentityId(mediaIdentityId: Long): HistoryEntity?

    @Query("DELETE FROM play_history")
    suspend fun deleteAll()
}

private const val RESOLVED_HISTORY = """
    SELECT COALESCE(media.currentVideoId, history.videoId) AS videoId,
           history.mediaIdentityId, COALESCE(media.title, history.title) AS title,
           COALESCE(media.currentPath, history.path) AS path,
           COALESCE(media.durationMs, history.duration) AS duration,
           history.lastPosition, history.timestamp, history.speed, history.aspectRatioKey,
           history.contentFrameKey, history.externalSubtitleUri, history.subtitlesEnabled,
           history.audioTrackGroupIndex, history.audioTrackIndex, history.audioMuted, history.completed
    FROM play_history AS history
    LEFT JOIN media_identity AS media ON media.identityId = history.mediaIdentityId
    WHERE (history.mediaIdentityId IS NULL OR history.videoId = (
        SELECT latest.videoId FROM play_history AS latest
        WHERE latest.mediaIdentityId = history.mediaIdentityId
        ORDER BY latest.timestamp DESC, latest.videoId DESC LIMIT 1
    ))
"""
