package com.vela.player.data.downloader

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import com.vela.player.data.local.MediaDao
import com.vela.player.data.local.MediaItemEntity
import com.vela.player.data.local.MediaSource
import com.vela.player.data.local.MediaType
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates queued and active on-device downloads using yt-dlp + ffmpeg (video/audio)
 * and OkHttp (Instagram images/carousels), persisting finished files into Room.
 */
class DownloadRepository(
    private val context: Context,
    private val mediaDao: MediaDao,
    private val cookieStore: InstagramCookieStore,
    private val instagramExtractor: InstagramMediaExtractor
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeCoroutines = ConcurrentHashMap<String, Job>()
    private val jobStamps = ConcurrentHashMap<String, Long>()

    private val _jobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    val jobs: StateFlow<List<DownloadJob>> = _jobs.asStateFlow()

    fun enqueueDownload(analyzed: AnalyzedMedia, choice: DownloadFormatChoice): DownloadJob {
        val jobId = UUID.randomUUID().toString()
        val job = DownloadJob(
            id = jobId,
            title = analyzed.title,
            sourceUrl = analyzed.url,
            platform = analyzed.platform,
            choice = choice,
            thumbnailUrl = analyzed.thumbnailUrl,
            imageUrls = analyzed.imageUrls,
            status = DownloadStatus.QUEUED,
            statusDetail = "Starting ${choice.label}..."
        )
        _jobs.update { listOf(job) + it }
        DownloadForegroundService.startForJob(context, jobId)
        return job
    }

    fun executeJob(jobId: String, onProgressNotify: (DownloadJob) -> Unit, onAllIdle: () -> Unit) {
        val existing = _jobs.value.firstOrNull { it.id == jobId } ?: run {
            if (activeCoroutines.isEmpty()) onAllIdle()
            return
        }
        if (activeCoroutines.containsKey(jobId)) return

        val coroutineJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (existing.choice.isImage) {
                    runImageDownload(existing, onProgressNotify)
                } else {
                    runYtDlpDownload(existing, onProgressNotify)
                }
            } catch (ce: CancellationException) {
                markCancelled(jobId)
                throw ce
            } catch (ce: YoutubeDL.CanceledException) {
                markCancelled(jobId)
            } catch (t: Throwable) {
                val msg = t.message?.take(140) ?: "Download failed"
                updateJob(jobId) {
                    it.copy(status = DownloadStatus.FAILED, statusDetail = msg)
                }?.also(onProgressNotify)
            } finally {
                activeCoroutines.remove(jobId)
                jobStamps.remove(jobId)
                if (activeCoroutines.isEmpty()) {
                    onAllIdle()
                }
            }
        }
        val previous = activeCoroutines.putIfAbsent(jobId, coroutineJob)
        if (previous != null) {
            coroutineJob.cancel()
            return
        }
        coroutineJob.start()
    }

    fun cancelJob(jobId: String) {
        YoutubeDL.getInstance().destroyProcessById(jobId)
        activeCoroutines.remove(jobId)?.cancel()
        markCancelled(jobId, "Cancelled by user")
    }

    private fun markCancelled(jobId: String, detail: String = "Cancelled") {
        updateJob(jobId) {
            it.copy(status = DownloadStatus.FAILED, statusDetail = detail)
        }
        jobStamps[jobId]?.let { stamp -> cleanupPartialFiles(stamp) }
    }

    private fun cleanupPartialFiles(stamp: Long) {
        val stampText = stamp.toString()
        listOf("Videos", "Audio", "Images").forEach { folder ->
            val dir = getMediaOutputDir(folder)
            dir.listFiles()
                ?.filter { file ->
                    file.isFile && file.name.contains(stampText) && isIncompleteDownloadName(file.name)
                }
                ?.forEach { runCatching { it.delete() } }
        }
    }

    fun dismissJob(jobId: String) {
        _jobs.update { list -> list.filterNot { it.id == jobId } }
    }

    private suspend fun runImageDownload(
        job: DownloadJob,
        onProgressNotify: (DownloadJob) -> Unit
    ) {
        updateJob(job.id) {
            it.copy(status = DownloadStatus.DOWNLOADING, progress = 5f, statusDetail = "Fetching images...")
        }
        val imageUrls = job.imageUrls.ifEmpty {
            instagramExtractor.extractImages(job.sourceUrl).imageUrls
        }
        if (imageUrls.isEmpty()) {
            throw IllegalStateException("No downloadable Instagram images found. Try logging in to Instagram.")
        }

        val outDir = getMediaOutputDir("Images")
        val safeBase = sanitizeFilename(job.title)
        var savedCount = 0
        var lastPath: String? = null

        imageUrls.forEachIndexed { index, imgUrl ->
            val downloaded = instagramExtractor.downloadImageToFile(
                imgUrl,
                File(outDir, "${safeBase}_${System.currentTimeMillis()}_${index + 1}")
            )
            val file = downloaded
            if (file != null && file.exists()) {
                savedCount++
                lastPath = file.absolutePath
                val scanned = scanFileAwait(file)
                val storeId = scanned?.let { ContentUris.parseId(it).takeIf { id -> id > 0L } }
                mediaDao.registerDownload(
                    MediaItemEntity(
                        title = if (imageUrls.size > 1) "${job.title} (${index + 1}/${imageUrls.size})" else job.title,
                        filePath = scanned?.toString() ?: file.absolutePath,
                        thumbnailPath = scanned?.toString() ?: file.absolutePath,
                        mediaType = MediaType.IMAGE.name,
                        sourcePlatform = MediaSource.INSTAGRAM.name,
                        sourceUrl = job.sourceUrl,
                        resolutionLabel = "Image",
                        fileSizeBytes = file.length(),
                        createdAtEpochMs = System.currentTimeMillis(),
                        mediaStoreId = storeId,
                        displayName = file.name
                    )
                )
            }
            val pct = ((index + 1).toFloat() / imageUrls.size.toFloat()) * 100f
            updateJob(job.id) {
                it.copy(
                    status = DownloadStatus.DOWNLOADING,
                    progress = pct,
                    statusDetail = "Saved $savedCount of ${imageUrls.size} images"
                )
            }?.also(onProgressNotify)
        }

        if (savedCount == 0) {
            throw IllegalStateException("Could not save Instagram image files.")
        }

        updateJob(job.id) {
            it.copy(
                status = DownloadStatus.COMPLETED,
                progress = 100f,
                statusDetail = "Saved $savedCount image${if (savedCount > 1) "s" else ""}",
                outputPath = lastPath
            )
        }?.also(onProgressNotify)
    }

    private suspend fun runYtDlpDownload(
        job: DownloadJob,
        onProgressNotify: (DownloadJob) -> Unit
    ) {
        val folderName = if (job.choice.isAudioOnly) "Audio" else "Videos"
        val outDir = getMediaOutputDir(folderName)
        val stamp = System.currentTimeMillis()
        jobStamps[job.id] = stamp
        val safeTitle = sanitizeFilename(job.title)
        val outputTemplate = File(outDir, "${safeTitle}_$stamp.%(ext)s").absolutePath

        val request = YoutubeDLRequest(job.sourceUrl).apply {
            addOption("-o", outputTemplate)
            addOption("--no-playlist")
            addOption("--no-mtime")
            if (job.platform == DownloadPlatform.DAILYMOTION) {
                addOption("--concurrent-fragments", "4")
            }
            if (job.platform == DownloadPlatform.INSTAGRAM) {
                cookieStore.getCookieFileIfPresent()?.let { cookieFile ->
                    addOption("--cookies", cookieFile.absolutePath)
                }
            }
            addOption("-f", job.choice.formatSelector)
            if (job.choice.isAudioOnly) {
                if (!job.choice.container.equals("m4a", ignoreCase = true)) {
                    addOption("-x")
                    addOption("--audio-format", "m4a")
                }
                addOption("--embed-thumbnail")
                addOption("--add-metadata")
            } else {
                addOption("--merge-output-format", "mp4")
            }
        }

        updateJob(job.id) {
            it.copy(status = DownloadStatus.DOWNLOADING, progress = 1f, statusDetail = "Connecting...")
        }?.also(onProgressNotify)

        val beforeFiles = outDir.listFiles()?.map { it.absolutePath }?.toSet().orEmpty()

        YoutubeDL.getInstance().execute(request, job.id) { progress, etaSeconds, _ ->
            val clamped = progress.coerceIn(0f, 100f)
            val status = if (clamped >= 99.5f) DownloadStatus.MERGING else DownloadStatus.DOWNLOADING
            val detail = if (status == DownloadStatus.MERGING) {
                "Muxing media..."
            } else if (etaSeconds > 0) {
                "${clamped.toInt()}% • ${etaSeconds}s left"
            } else {
                "${clamped.toInt()}%"
            }
            updateJob(job.id) {
                it.copy(status = status, progress = clamped, statusDetail = detail)
            }?.also(onProgressNotify)
        }

        val producedFile = outDir.listFiles()
            ?.filter { file ->
                file.isFile &&
                    file.name.contains(stamp.toString()) &&
                    !isIncompleteDownloadName(file.name)
            }
            ?.maxByOrNull { it.lastModified() }
            ?: outDir.listFiles()
                ?.filter { file ->
                    file.isFile &&
                        file.absolutePath !in beforeFiles &&
                        !isIncompleteDownloadName(file.name)
                }
                ?.maxByOrNull { it.lastModified() }
            ?: throw IllegalStateException("Download completed but output file was not found.")

        val scanned = scanFileAwait(producedFile)
        val storeId = scanned?.let { runCatching { ContentUris.parseId(it) }.getOrNull()?.takeIf { id -> id > 0L } }
        val durationMs = extractDurationMs(producedFile)
        val storedPath = scanned?.toString() ?: producedFile.absolutePath

        val mediaEntity = MediaItemEntity(
            title = job.title,
            filePath = storedPath,
            thumbnailPath = if (job.choice.isAudioOnly) {
                saveRemoteThumbnail(job.thumbnailUrl, stamp) ?: job.thumbnailUrl
            } else {
                storedPath
            },
            mediaType = if (job.choice.isAudioOnly) MediaType.AUDIO.name else MediaType.VIDEO.name,
            sourcePlatform = when (job.platform) {
                DownloadPlatform.YOUTUBE -> MediaSource.YOUTUBE.name
                DownloadPlatform.INSTAGRAM -> MediaSource.INSTAGRAM.name
                DownloadPlatform.DAILYMOTION -> MediaSource.DAILYMOTION.name
                DownloadPlatform.UNSUPPORTED -> MediaSource.LOCAL.name
            },
            sourceUrl = job.sourceUrl,
            resolutionLabel = realResolutionLabel(producedFile, job.choice),
            durationMs = durationMs,
            fileSizeBytes = producedFile.length(),
            createdAtEpochMs = System.currentTimeMillis(),
            mediaStoreId = storeId,
            displayName = producedFile.name
        )
        mediaDao.registerDownload(mediaEntity)

        updateJob(job.id) {
            it.copy(
                status = DownloadStatus.COMPLETED,
                progress = 100f,
                statusDetail = "Saved to Offline Gallery",
                outputPath = producedFile.absolutePath
            )
        }?.also(onProgressNotify)
    }

    private fun updateJob(jobId: String, transform: (DownloadJob) -> DownloadJob): DownloadJob? {
        var updated: DownloadJob? = null
        _jobs.update { list ->
            list.map { item ->
                if (item.id == jobId) {
                    transform(item).also { updated = it }
                } else {
                    item
                }
            }
        }
        return updated
    }

    private fun getMediaOutputDir(subFolder: String): File {
        val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val preferred = File(publicDownloads, "VelaPlayer/$subFolder")
        if (preferred.exists() || preferred.mkdirs()) {
            if (preferred.canWrite()) return preferred
        }
        // Scoped storage safe fallback inside app external files
        val fallback = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "VelaPlayer/$subFolder")
        fallback.mkdirs()
        return fallback
    }

    private fun realResolutionLabel(file: File, choice: DownloadFormatChoice): String {
        if (choice.isAudioOnly) return choice.label
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val short = listOf(width, height).filter { it > 0 }.minOrNull()
            if (short != null) "${short}p" else choice.label
        } catch (_: Throwable) {
            choice.label
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun extractDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private suspend fun scanFileAwait(file: File): Uri? = suspendCancellableCoroutine { cont ->
        runCatching {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                null
            ) { _, uri ->
                if (cont.isActive) cont.resume(uri)
            }
        }.onFailure {
            if (cont.isActive) cont.resume(null)
        }
    }

    companion object {
        private val TEMP_DOWNLOAD_NAME = Regex(
            """\.f\d+\.\w+$|\.temp\.|\.part$|\.ytdl$|\.part-frag""",
            RegexOption.IGNORE_CASE
        )

        fun isIncompleteDownloadName(name: String): Boolean = TEMP_DOWNLOAD_NAME.containsMatchIn(name)
    }

    private suspend fun saveRemoteThumbnail(url: String?, stamp: Long): String? {
        if (url.isNullOrBlank() || !url.startsWith("http")) return url
        val dir = getMediaOutputDir("Audio")
        val target = File(dir, "thumb_$stamp.jpg")
        val saved = instagramExtractor.downloadImageToFile(url, File(dir, "thumb_$stamp"))
        return saved?.absolutePath ?: target.takeIf { it.exists() }?.absolutePath
    }

    private fun sanitizeFilename(raw: String): String {
        val cleaned = raw.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(56)
        return cleaned.ifBlank { "VelaMedia" }
    }

    suspend fun updateYtDlpEngine(): YoutubeDL.UpdateStatus? = withContext(Dispatchers.IO) {
        YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._STABLE)
    }
}
