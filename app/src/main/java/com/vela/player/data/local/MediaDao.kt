package com.vela.player.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
abstract class MediaDao {
    @Query("SELECT * FROM media_items WHERE isHidden = 0 ORDER BY createdAtEpochMs DESC")
    abstract fun observeAll(): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE isStarred = 1 AND isHidden = 0 ORDER BY createdAtEpochMs DESC")
    abstract fun observeStarred(): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE id = :id LIMIT 1")
    abstract fun observeById(id: Long): Flow<MediaItemEntity?>

    @Query("SELECT * FROM media_items WHERE id = :id LIMIT 1")
    abstract suspend fun getById(id: Long): MediaItemEntity?

    @Query("SELECT * FROM media_items WHERE id IN (:ids)")
    abstract suspend fun getByIds(ids: List<Long>): List<MediaItemEntity>

    @Query("SELECT * FROM media_items WHERE mediaType != 'IMAGE' AND isHidden = 0 ORDER BY createdAtEpochMs DESC")
    abstract suspend fun getPlayable(): List<MediaItemEntity>

    @Query("SELECT * FROM media_items WHERE filePath = :filePath LIMIT 1")
    abstract suspend fun getByFilePath(filePath: String): MediaItemEntity?

    @Query("SELECT * FROM media_items WHERE mediaStoreId = :mediaStoreId LIMIT 1")
    abstract suspend fun getByMediaStoreId(mediaStoreId: Long): MediaItemEntity?

    @Query("SELECT * FROM media_items")
    abstract suspend fun getAllRows(): List<MediaItemEntity>

    @Query(
        """
        SELECT id, mediaStoreId, dateModifiedSec, fileSizeBytes, filePath, isHidden,
               sourcePlatform, isStarred, lastPositionMs, createdAtEpochMs, title,
               sourceUrl, resolutionLabel, mediaType
        FROM media_items
        """
    )
    abstract suspend fun getSyncIndex(): List<MediaSyncRow>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertIgnore(item: MediaItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertAll(items: List<MediaItemEntity>): List<Long>

    @Query("UPDATE media_items SET isStarred = :starred WHERE id = :id")
    abstract suspend fun setStarred(id: Long, starred: Boolean)

    @Query("UPDATE media_items SET lastPositionMs = :positionMs WHERE id = :id")
    abstract suspend fun updatePlaybackPosition(id: Long, positionMs: Long)

    @Query("UPDATE media_items SET isHidden = :hidden WHERE id = :id")
    abstract suspend fun setHidden(id: Long, hidden: Boolean)

    @Query("DELETE FROM media_items WHERE id = :id")
    abstract suspend fun deleteById(id: Long)

    @Query("DELETE FROM media_items WHERE mediaStoreId IN (:ids)")
    abstract suspend fun deleteByMediaStoreIds(ids: List<Long>)

    @Query("SELECT COUNT(*) FROM media_items WHERE isHidden = 0")
    abstract fun observeTotalCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM media_items WHERE isStarred = 1 AND isHidden = 0")
    abstract fun observeStarredCount(): Flow<Int>

    @Query(
        """
        UPDATE media_items SET
            title = :title,
            filePath = :filePath,
            thumbnailPath = :thumbnailPath,
            durationMs = :durationMs,
            fileSizeBytes = :fileSizeBytes,
            resolutionLabel = :resolutionLabel,
            dateModifiedSec = :dateModifiedSec,
            relativePath = :relativePath,
            displayName = :displayName,
            mediaStoreId = :mediaStoreId
        WHERE id = :id
        """
    )
    abstract suspend fun updateSyncedMetadata(
        id: Long,
        title: String,
        filePath: String,
        thumbnailPath: String?,
        durationMs: Long,
        fileSizeBytes: Long,
        resolutionLabel: String?,
        dateModifiedSec: Long,
        relativePath: String?,
        displayName: String?,
        mediaStoreId: Long?
    )

    @Query(
        """
        UPDATE media_items SET
            title = :title,
            filePath = :filePath,
            thumbnailPath = :thumbnailPath,
            mediaType = :mediaType,
            sourcePlatform = :sourcePlatform,
            sourceUrl = :sourceUrl,
            resolutionLabel = :resolutionLabel,
            durationMs = :durationMs,
            fileSizeBytes = :fileSizeBytes,
            mediaStoreId = :mediaStoreId,
            dateModifiedSec = :dateModifiedSec,
            relativePath = :relativePath,
            displayName = :displayName,
            isHidden = 0
        WHERE id = :id
        """
    )
    abstract suspend fun updateDownloadRegistration(
        id: Long,
        title: String,
        filePath: String,
        thumbnailPath: String?,
        mediaType: String,
        sourcePlatform: String,
        sourceUrl: String?,
        resolutionLabel: String?,
        durationMs: Long,
        fileSizeBytes: Long,
        mediaStoreId: Long?,
        dateModifiedSec: Long,
        relativePath: String?,
        displayName: String?
    )

    @Query(
        """
        UPDATE media_items SET
            isStarred = :starred,
            lastPositionMs = :positionMs,
            createdAtEpochMs = :createdAt
        WHERE id = :id
        """
    )
    abstract suspend fun restoreUserState(id: Long, starred: Boolean, positionMs: Long, createdAt: Long)

    /**
     * Insert or update without SQLite REPLACE, so the row id, stars, and resume
     * position survive a re-download of the same file.
     */
    @Transaction
    open suspend fun upsertPreservingUserState(item: MediaItemEntity): Long {
        val existing = item.mediaStoreId?.let { getByMediaStoreId(it) }
            ?: getByFilePath(item.filePath)
        return if (existing != null) {
            updateDownloadRegistration(
                id = existing.id,
                title = item.title,
                filePath = item.filePath,
                thumbnailPath = item.thumbnailPath,
                mediaType = item.mediaType,
                sourcePlatform = item.sourcePlatform,
                sourceUrl = item.sourceUrl,
                resolutionLabel = item.resolutionLabel,
                durationMs = item.durationMs,
                fileSizeBytes = item.fileSizeBytes,
                mediaStoreId = item.mediaStoreId ?: existing.mediaStoreId,
                dateModifiedSec = item.dateModifiedSec,
                relativePath = item.relativePath ?: existing.relativePath,
                displayName = item.displayName ?: existing.displayName
            )
            existing.id
        } else {
            insertIgnore(item)
        }
    }

    /**
     * Register a finished download. If live sync already inserted the same MediaStore
     * id, keep that row's id/stars/position and stamp the download metadata onto it.
     */
    @Transaction
    open suspend fun registerDownload(item: MediaItemEntity): Long {
        val byStore = item.mediaStoreId?.let { getByMediaStoreId(it) }
        val byPath = getByFilePath(item.filePath)
        val existing = byStore ?: byPath
        if (existing != null) {
            if (byStore != null && byPath != null && byStore.id != byPath.id) {
                val starred = byStore.isStarred || byPath.isStarred
                val position = maxOf(byStore.lastPositionMs, byPath.lastPositionMs)
                val created = minOf(byStore.createdAtEpochMs, byPath.createdAtEpochMs)
                deleteById(byPath.id)
                updateDownloadRegistration(
                    id = byStore.id,
                    title = item.title,
                    filePath = item.filePath,
                    thumbnailPath = item.thumbnailPath,
                    mediaType = item.mediaType,
                    sourcePlatform = item.sourcePlatform,
                    sourceUrl = item.sourceUrl,
                    resolutionLabel = item.resolutionLabel,
                    durationMs = item.durationMs,
                    fileSizeBytes = item.fileSizeBytes,
                    mediaStoreId = item.mediaStoreId,
                    dateModifiedSec = item.dateModifiedSec,
                    relativePath = item.relativePath,
                    displayName = item.displayName
                )
                restoreUserState(byStore.id, starred, position, created)
                return byStore.id
            }
            updateDownloadRegistration(
                id = existing.id,
                title = item.title,
                filePath = item.filePath,
                thumbnailPath = item.thumbnailPath,
                mediaType = item.mediaType,
                sourcePlatform = item.sourcePlatform,
                sourceUrl = item.sourceUrl,
                resolutionLabel = item.resolutionLabel,
                durationMs = item.durationMs,
                fileSizeBytes = item.fileSizeBytes,
                mediaStoreId = item.mediaStoreId ?: existing.mediaStoreId,
                dateModifiedSec = item.dateModifiedSec,
                relativePath = item.relativePath ?: existing.relativePath,
                displayName = item.displayName ?: existing.displayName
            )
            return existing.id
        }
        return insertIgnore(item)
    }

    @Transaction
    open suspend fun mergeDuplicateRows(keepId: Long, dropId: Long, mediaStoreId: Long, contentUri: String) {
        val keep = getById(keepId) ?: return
        val drop = getById(dropId) ?: return
        val starred = keep.isStarred || drop.isStarred
        val position = maxOf(keep.lastPositionMs, drop.lastPositionMs)
        val created = minOf(keep.createdAtEpochMs, drop.createdAtEpochMs)
        deleteById(dropId)
        updateDownloadRegistration(
            id = keep.id,
            title = keep.title,
            filePath = contentUri,
            thumbnailPath = contentUri,
            mediaType = keep.mediaType,
            sourcePlatform = keep.sourcePlatform,
            sourceUrl = keep.sourceUrl,
            resolutionLabel = keep.resolutionLabel ?: drop.resolutionLabel,
            durationMs = if (keep.durationMs > 0) keep.durationMs else drop.durationMs,
            fileSizeBytes = if (keep.fileSizeBytes > 0) keep.fileSizeBytes else drop.fileSizeBytes,
            mediaStoreId = mediaStoreId,
            dateModifiedSec = maxOf(keep.dateModifiedSec, drop.dateModifiedSec),
            relativePath = keep.relativePath ?: drop.relativePath,
            displayName = keep.displayName ?: drop.displayName
        )
        restoreUserState(keep.id, starred, position, created)
    }
}
