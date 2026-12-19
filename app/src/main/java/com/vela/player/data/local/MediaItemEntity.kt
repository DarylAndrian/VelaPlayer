package com.vela.player.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class MediaType(val label: String) {
    VIDEO("Video"),
    AUDIO("Audio"),
    IMAGE("Image");

    companion object {
        fun fromString(value: String): MediaType =
            entries.firstOrNull { it.name == value } ?: VIDEO
    }
}

enum class MediaSource(val label: String) {
    YOUTUBE("YouTube"),
    INSTAGRAM("Instagram"),
    DAILYMOTION("Dailymotion"),
    LOCAL("Device");

    companion object {
        fun fromString(value: String): MediaSource =
            entries.firstOrNull { it.name == value } ?: LOCAL
    }
}

@Entity(
    tableName = "media_items",
    indices = [
        Index(value = ["filePath"], unique = true),
        Index(value = ["mediaStoreId"], unique = true),
        Index(value = ["isStarred"]),
        Index(value = ["createdAtEpochMs"])
    ]
)
data class MediaItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val title: String,
    val filePath: String,
    val thumbnailPath: String? = null,
    val mediaType: String = MediaType.VIDEO.name,
    val sourcePlatform: String = MediaSource.LOCAL.name,
    val sourceUrl: String? = null,
    val resolutionLabel: String? = null,
    val durationMs: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val isStarred: Boolean = false,
    val lastPositionMs: Long = 0L,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val mediaStoreId: Long? = null,
    val dateModifiedSec: Long = 0L,
    val relativePath: String? = null,
    val displayName: String? = null,
    val isHidden: Boolean = false
) {
    val parsedMediaType: MediaType get() = MediaType.fromString(mediaType)
    val parsedSource: MediaSource get() = MediaSource.fromString(sourcePlatform)
}

data class MediaSyncRow(
    val id: Long,
    val mediaStoreId: Long?,
    val dateModifiedSec: Long,
    val fileSizeBytes: Long,
    val filePath: String,
    val isHidden: Boolean,
    val sourcePlatform: String,
    val isStarred: Boolean,
    val lastPositionMs: Long,
    val createdAtEpochMs: Long,
    val title: String,
    val sourceUrl: String?,
    val resolutionLabel: String?,
    val mediaType: String
)
