package com.vela.player.data.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class MediaSyncResult(
    val inserted: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0,
    val skippedNoPermission: Boolean = false
)

/**
 * Keeps the Room library aligned with MediaStore. Observes video/audio changes,
 * diffs by MediaStore _ID, and never deletes rows unless a full successful query ran.
 */
@OptIn(FlowPreview::class)
class MediaLibrarySync(
    private val context: Context,
    private val mediaDao: MediaDao,
    private val scope: CoroutineScope
) {
    private val mutex = Mutex()
    private val manualTriggers = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    @Volatile private var observing = false

    fun startObservingIfPermitted() {
        if (!hasAnyMediaAccess()) return
        if (observing) {
            requestSync()
            return
        }
        observing = true
        scope.launch(Dispatchers.IO) {
            mergeLegacyDuplicates()
        }
        scope.launch {
            val observerChanges = callbackFlow {
                val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        trySend(Unit)
                    }
                }
                val resolver = context.contentResolver
                resolver.registerContentObserver(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    true,
                    observer
                )
                resolver.registerContentObserver(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    true,
                    observer
                )
                trySend(Unit)
                awaitClose { resolver.unregisterContentObserver(observer) }
            }
            merge(observerChanges, manualTriggers)
                .debounce(SYNC_DEBOUNCE_MS)
                .collect { sync() }
        }
    }

    fun requestSync() {
        manualTriggers.tryEmit(Unit)
    }

    suspend fun sync(): MediaSyncResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!hasAnyMediaAccess()) {
                return@withLock MediaSyncResult(skippedNoPermission = true)
            }
            mergeLegacyDuplicates()

            val videoRows = queryCollection(
                collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                mediaType = MediaType.VIDEO,
                extraSelection = null
            )
            val audioSelection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "${MediaStore.Audio.Media.IS_MUSIC} != 0"
            } else {
                "${MediaStore.Audio.Media.IS_MUSIC} != 0"
            }
            val audioRows = queryCollection(
                collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                mediaType = MediaType.AUDIO,
                extraSelection = audioSelection
            )

            if (videoRows == null && audioRows == null) {
                return@withLock MediaSyncResult(skippedNoPermission = true)
            }

            val storeItems = (videoRows.orEmpty() + audioRows.orEmpty())
                .filterNot { isTempDownloadName(it.displayName) }
            val storeById = storeItems.associateBy { it.mediaStoreId }

            val index = mediaDao.getSyncIndex()
            val byStoreId = index.filter { it.mediaStoreId != null }.associateBy { it.mediaStoreId!! }
            val pathRows = index.filter { it.mediaStoreId == null }

            var inserted = 0
            var updated = 0
            val toInsert = mutableListOf<MediaItemEntity>()

            for (item in storeItems) {
                val existing = byStoreId[item.mediaStoreId]
                if (existing == null) {
                    toInsert += item.toEntity()
                } else if (
                    existing.dateModifiedSec != item.dateModifiedSec ||
                    existing.fileSizeBytes != item.sizeBytes ||
                    existing.filePath != item.contentUri
                ) {
                    mediaDao.updateSyncedMetadata(
                        id = existing.id,
                        title = existing.title.ifBlank { item.title },
                        filePath = item.contentUri,
                        thumbnailPath = item.contentUri,
                        durationMs = item.durationMs,
                        fileSizeBytes = item.sizeBytes,
                        resolutionLabel = item.resolutionLabel,
                        dateModifiedSec = item.dateModifiedSec,
                        relativePath = item.relativePath,
                        displayName = item.displayName,
                        mediaStoreId = item.mediaStoreId
                    )
                    updated++
                }
            }
            if (toInsert.isNotEmpty()) {
                val ids = mediaDao.insertAll(toInsert)
                inserted = ids.count { it != -1L }
            }

            var removed = 0
            val canDelete = hasFullMediaAccess() && videoRows != null && audioRows != null
            if (canDelete) {
                val missing = byStoreId.keys.filter { it !in storeById }
                if (missing.isNotEmpty()) {
                    mediaDao.deleteByMediaStoreIds(missing)
                    removed += missing.size
                }
                for (row in pathRows) {
                    if (!row.filePath.startsWith("content://") && !File(row.filePath).exists()) {
                        mediaDao.deleteById(row.id)
                        removed++
                    }
                }
            }

            MediaSyncResult(inserted = inserted, updated = updated, removed = removed)
        }
    }

    suspend fun mergeLegacyDuplicates() = withContext(Dispatchers.IO) {
        if (!hasAnyMediaAccess()) return@withContext
        val rows = mediaDao.getAllRows()
        for (row in rows) {
            if (row.filePath.startsWith("content://")) continue
            val storeId = lookupMediaStoreId(row.filePath) ?: continue
            val uri = contentUriFor(storeId, row.parsedMediaType)
            val duplicate = mediaDao.getByMediaStoreId(storeId)
            if (duplicate != null && duplicate.id != row.id) {
                val keepDownload = row.sourcePlatform != MediaSource.LOCAL.name
                if (keepDownload) {
                    mediaDao.mergeDuplicateRows(row.id, duplicate.id, storeId, uri)
                } else {
                    mediaDao.mergeDuplicateRows(duplicate.id, row.id, storeId, uri)
                }
            } else {
                mediaDao.updateSyncedMetadata(
                    id = row.id,
                    title = row.title,
                    filePath = uri,
                    thumbnailPath = uri,
                    durationMs = row.durationMs,
                    fileSizeBytes = row.fileSizeBytes,
                    resolutionLabel = row.resolutionLabel,
                    dateModifiedSec = row.dateModifiedSec,
                    relativePath = row.relativePath,
                    displayName = row.displayName ?: File(row.filePath).name,
                    mediaStoreId = storeId
                )
            }
        }
    }

    fun hasAnyMediaAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            granted(Manifest.permission.READ_MEDIA_VIDEO) ||
                granted(Manifest.permission.READ_MEDIA_AUDIO) ||
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        } else {
            granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    fun hasFullMediaAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            granted(Manifest.permission.READ_MEDIA_VIDEO) &&
                granted(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private data class StoreItem(
        val mediaStoreId: Long,
        val contentUri: String,
        val title: String,
        val displayName: String,
        val durationMs: Long,
        val sizeBytes: Long,
        val dateModifiedSec: Long,
        val dateAddedSec: Long,
        val relativePath: String?,
        val resolutionLabel: String,
        val mediaType: MediaType
    ) {
        fun toEntity(): MediaItemEntity = MediaItemEntity(
            title = title,
            filePath = contentUri,
            thumbnailPath = contentUri,
            mediaType = mediaType.name,
            sourcePlatform = MediaSource.LOCAL.name,
            resolutionLabel = resolutionLabel,
            durationMs = durationMs,
            fileSizeBytes = sizeBytes,
            createdAtEpochMs = if (dateAddedSec > 0) dateAddedSec * 1000L else System.currentTimeMillis(),
            mediaStoreId = mediaStoreId,
            dateModifiedSec = dateModifiedSec,
            relativePath = relativePath,
            displayName = displayName
        )
    }

    private fun queryCollection(
        collection: Uri,
        mediaType: MediaType,
        extraSelection: String?
    ): List<StoreItem>? {
        val projection = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        if (mediaType == MediaType.VIDEO) {
            projection += MediaStore.Video.Media.DURATION
            projection += MediaStore.Video.Media.HEIGHT
            projection += MediaStore.Video.Media.WIDTH
        } else {
            projection += MediaStore.Audio.Media.DURATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection += MediaStore.MediaColumns.RELATIVE_PATH
        } else {
            projection += MediaStore.MediaColumns.DATA
        }

        return try {
            context.contentResolver.query(
                collection,
                projection.toTypedArray(),
                extraSelection,
                null,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val durationCol = cursor.getColumnIndex(
                    if (mediaType == MediaType.VIDEO) MediaStore.Video.Media.DURATION
                    else MediaStore.Audio.Media.DURATION
                )
                val heightCol = if (mediaType == MediaType.VIDEO) {
                    cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                } else {
                    -1
                }
                val widthCol = if (mediaType == MediaType.VIDEO) {
                    cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
                } else {
                    -1
                }
                val relativeCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                } else {
                    -1
                }
                val dataCol = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                } else {
                    -1
                }

                val items = ArrayList<StoreItem>(cursor.count)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol) ?: "Device media"
                    val height = if (heightCol >= 0) cursor.getInt(heightCol) else 0
                    val width = if (widthCol >= 0) cursor.getInt(widthCol) else 0
                    val shortSide = listOf(width, height).filter { it > 0 }.minOrNull() ?: height
                    val relative = when {
                        relativeCol >= 0 -> cursor.getString(relativeCol)
                        dataCol >= 0 -> cursor.getString(dataCol)?.substringBeforeLast('/', missingDelimiterValue = "")
                        else -> null
                    }
                    items += StoreItem(
                        mediaStoreId = id,
                        contentUri = ContentUris.withAppendedId(collection, id).toString(),
                        title = displayName.substringBeforeLast('.'),
                        displayName = displayName,
                        durationMs = if (durationCol >= 0) cursor.getLong(durationCol).coerceAtLeast(0L) else 0L,
                        sizeBytes = cursor.getLong(sizeCol).coerceAtLeast(0L),
                        dateModifiedSec = cursor.getLong(modifiedCol).coerceAtLeast(0L),
                        dateAddedSec = cursor.getLong(addedCol).coerceAtLeast(0L),
                        relativePath = relative,
                        resolutionLabel = when {
                            mediaType == MediaType.AUDIO -> "Audio"
                            shortSide > 0 -> "${shortSide}p"
                            else -> "Video"
                        },
                        mediaType = mediaType
                    )
                }
                items
            }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun lookupMediaStoreId(absolutePath: String): Long? {
        val collections = listOf(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        )
        for (collection in collections) {
            val id = context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DATA} = ?",
                arrayOf(absolutePath),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
            if (id != null) return id
        }
        return null
    }

    private fun contentUriFor(mediaStoreId: Long, type: MediaType): String {
        val collection = if (type == MediaType.AUDIO) {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        return ContentUris.withAppendedId(collection, mediaStoreId).toString()
    }

    companion object {
        private const val SYNC_DEBOUNCE_MS = 750L
        private val TEMP_NAME = Regex(
            """\.f\d+\.\w+$|\.temp\.|\.part$|\.ytdl$""",
            RegexOption.IGNORE_CASE
        )

        fun isTempDownloadName(name: String?): Boolean {
            if (name.isNullOrBlank()) return false
            return TEMP_NAME.containsMatchIn(name)
        }
    }
}
