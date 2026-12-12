package com.openvideo.app.data.local

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class HistoryMigrationTest {
    @Test fun upgradeKeepsPlaybackMemoryAndDistinguishesNewZeroPositions() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val name = "history-migration-test.db"
        fun open() = Room.databaseBuilder(context, VideoDatabase::class.java, name)
            .addMigrations(*DatabaseMigrations.ALL).allowMainThreadQueries().build()
        val original = open()
        try {
            val sql = original.openHelper.writableDatabase
            sql.execSQL("DROP TABLE play_history")
            sql.execSQL("""CREATE TABLE play_history (
                videoId INTEGER PRIMARY KEY NOT NULL, mediaIdentityId INTEGER, title TEXT NOT NULL,
                path TEXT NOT NULL, duration INTEGER NOT NULL, lastPosition INTEGER NOT NULL,
                timestamp INTEGER NOT NULL, speed REAL NOT NULL, aspectRatioKey TEXT NOT NULL,
                contentFrameKey TEXT NOT NULL, externalSubtitleUri TEXT NOT NULL, subtitlesEnabled INTEGER NOT NULL,
                audioTrackGroupIndex INTEGER NOT NULL, audioTrackIndex INTEGER NOT NULL, audioMuted INTEGER NOT NULL)""")
            sql.execSQL("CREATE INDEX index_play_history_mediaIdentityId ON play_history(mediaIdentityId)")
            sql.execSQL("""INSERT INTO play_history VALUES
                (1, NULL, 'ended', '/one', 60000, 0, 1, 1, 'fit', 'off', '', 1, -1, -1, 0),
                (2, 20, 'paused', '/two', 60000, 20000, 2, 1.5, 'fit', 'off', 'sub', 1, 0, 1, 0)""")
            sql.version = 10
        } finally { original.close() }
        val database = open()
        try {
            val dao = database.historyDao()
            assertTrue(dao.getByVideoId(1)!!.completed)
            val paused = requireNotNull(dao.getByVideoId(2))
            assertFalse(paused.completed)
            assertEquals(20L, paused.mediaIdentityId)
            assertEquals(20000L, paused.lastPosition)
            assertEquals("sub", paused.externalSubtitleUri)
            assertEquals(1.5f, paused.speed)
            dao.upsert(HistoryEntity(3, null, "new", "/three", 60000, 0, 3))
            assertFalse(dao.getByVideoId(3)!!.completed)
        } finally { database.close() }
    }
}
