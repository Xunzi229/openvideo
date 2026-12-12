package com.openvideo.app.core.media

import android.content.ContentResolver
import androidx.annotation.WorkerThread
import androidx.core.net.toUri
import java.io.IOException

class MediaAvailabilityResolver(private val resolver: ContentResolver) {
    @WorkerThread
    fun isReadable(pathOrUri: String): Boolean {
        val source = pathOrUri.trim()
        if (!source.startsWith("content://", ignoreCase = true)) return LocalMediaUriPolicy.isPlayable(source)
        return try {
            resolver.openAssetFileDescriptor(source.toUri(), "r")?.use { true } ?: false
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }
}
