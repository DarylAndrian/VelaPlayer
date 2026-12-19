package com.vela.player.data.downloader

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * JVM-friendly snapshot of one yt-dlp format row. Kept free of Android types so
 * grouping and selectors can be unit-tested with fixture lists.
 */
data class SourceFormat(
    val formatId: String?,
    val ext: String?,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val vcodec: String? = null,
    val acodec: String? = null,
    val tbr: Int = 0,
    val abr: Int = 0,
    val fileSize: Long = 0L,
    val fileSizeApprox: Long = 0L,
    val formatNote: String? = null
)

/**
 * Turns a link's real yt-dlp format list into de-duplicated Video / Audio choices.
 * Selectors name exact format ids and only fall back to a nearby height, never plain `best`.
 */
object FormatCatalog {

    fun buildChoices(formats: List<SourceFormat>): List<DownloadFormatChoice> {
        val usable = formats.filter { !it.formatId.isNullOrBlank() }
        val audioStreams = usable.filter { it.isAudioOnly() }
        val videoStreams = usable.filter { it.hasVideo() }
        val bestAudio = audioStreams.maxWithOrNull(
            compareBy<SourceFormat> { it.ext.equals("m4a", ignoreCase = true) }
                .thenBy { it.abr }
                .thenBy { it.tbr }
        )

        val videoChoices = videoStreams
            .groupBy { videoGroupKey(it) }
            .map { (_, group) -> group.maxWith(compareBy<SourceFormat> { it.tbr }.thenBy { estimatedBytes(it) }) }
            .sortedWith(
                compareByDescending<SourceFormat> { shortSide(it) }
                    .thenByDescending { fpsBucket(it.fps) }
                    .thenByDescending { it.tbr }
            )
            .map { video -> toVideoChoice(video, bestAudio) }

        val audioChoices = audioStreams
            .groupBy { audioGroupKey(it) }
            .map { (_, group) -> group.maxWith(compareBy<SourceFormat> { it.abr }.thenBy { estimatedBytes(it) }) }
            .sortedByDescending { it.abr.takeIf { abr -> abr > 0 } ?: it.tbr }
            .take(4)
            .map { toAudioChoice(it) }

        return videoChoices + audioChoices
    }

    fun imageChoice(): DownloadFormatChoice = DownloadFormatChoice(
        id = "IMAGE",
        kind = DownloadFormatKind.IMAGE,
        label = "Save Image(s)",
        subtitle = "Original resolution",
        formatSelector = ""
    )

    private fun toVideoChoice(video: SourceFormat, bestAudio: SourceFormat?): DownloadFormatChoice {
        val short = shortSide(video)
        val fps = fpsBucket(video.fps)
        val id = video.formatId!!
        val muxed = video.hasAudio()
        val audioId = bestAudio?.formatId
        val selector = when {
            muxed -> "$id/best[height<=?${video.height.coerceAtLeast(short)}][height>=?${(short - 16).coerceAtLeast(1)}]"
            !audioId.isNullOrBlank() ->
                "$id+$audioId/$id+bestaudio/bestvideo[height<=?${video.height}][height>=?${(video.height - 16).coerceAtLeast(1)}]+bestaudio"
            else ->
                "$id/bestvideo[height<=?${video.height}][height>=?${(video.height - 16).coerceAtLeast(1)}]+bestaudio"
        }
        val size = estimatedBytes(video) + if (!muxed) estimatedBytes(bestAudio) else 0L
        val codec = listOfNotNull(cleanCodec(video.vcodec), video.ext).distinct().joinToString(" · ")
        val dims = if (video.width > 0 && video.height > 0) "${video.width}×${video.height}" else "${short}p"
        val fpsLabel = if (fps >= 50) " · ${fps}fps" else ""
        return DownloadFormatChoice(
            id = "v-$id",
            kind = DownloadFormatKind.VIDEO,
            label = "${short}p$fpsLabel",
            subtitle = listOfNotNull(dims, codec.takeIf { it.isNotBlank() }, formatSize(size)).joinToString(" · "),
            formatSelector = selector,
            shortSide = short,
            width = video.width.takeIf { it > 0 },
            height = video.height.takeIf { it > 0 },
            fps = fps.takeIf { it > 0 },
            vcodec = cleanCodec(video.vcodec),
            acodec = cleanCodec(video.acodec) ?: cleanCodec(bestAudio?.acodec),
            container = video.ext,
            bitrateKbps = video.tbr.takeIf { it > 0 },
            estimatedBytes = size.takeIf { it > 0L }
        )
    }

    private fun toAudioChoice(audio: SourceFormat): DownloadFormatChoice {
        val id = audio.formatId!!
        val kbps = (audio.abr.takeIf { it > 0 } ?: audio.tbr).takeIf { it > 0 }
        val ext = audio.ext ?: "m4a"
        val size = estimatedBytes(audio)
        return DownloadFormatChoice(
            id = "a-$id",
            kind = DownloadFormatKind.AUDIO_ONLY,
            label = if (kbps != null) "Audio ${kbps}kbps" else "Audio",
            subtitle = listOfNotNull(ext.uppercase(), cleanCodec(audio.acodec), formatSize(size)).joinToString(" · "),
            formatSelector = "$id/bestaudio[ext=$ext]/bestaudio",
            acodec = cleanCodec(audio.acodec),
            container = ext,
            bitrateKbps = kbps,
            estimatedBytes = size.takeIf { it > 0L }
        )
    }

    private fun videoGroupKey(format: SourceFormat): String =
        "${shortSide(format)}@${fpsBucket(format.fps)}"

    private fun audioGroupKey(format: SourceFormat): String {
        val kbps = format.abr.takeIf { it > 0 } ?: format.tbr
        val bucket = when {
            kbps <= 0 -> 0
            else -> (kbps / 16.0).roundToInt() * 16
        }
        return "${format.ext ?: "audio"}@$bucket"
    }

    fun shortSide(format: SourceFormat): Int {
        val sides = listOf(format.width, format.height).filter { it > 0 }
        return sides.minOrNull() ?: format.height
    }

    private fun fpsBucket(fps: Int): Int = when {
        fps <= 0 -> 30
        fps >= 50 -> 60
        else -> 30
    }

    private fun estimatedBytes(format: SourceFormat?): Long {
        if (format == null) return 0L
        return when {
            format.fileSize > 0L -> format.fileSize
            format.fileSizeApprox > 0L -> format.fileSizeApprox
            else -> 0L
        }
    }

    private fun formatSize(bytes: Long): String? {
        if (bytes <= 0L) return null
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format("%.1f MB", mb) else "${(bytes / 1024L).coerceAtLeast(1L)} KB"
    }

    private fun cleanCodec(raw: String?): String? {
        val value = raw?.trim()?.lowercase().orEmpty()
        if (value.isEmpty() || value == "none" || value == "null") return null
        return value.substringBefore('.').substringBefore(',')
    }

    private fun SourceFormat.hasVideo(): Boolean {
        val codec = vcodec?.lowercase().orEmpty()
        if (codec == "none") return false
        return height > 0 || width > 0 || codec.isNotBlank()
    }

    private fun SourceFormat.hasAudio(): Boolean {
        val codec = acodec?.lowercase().orEmpty()
        return codec.isNotBlank() && codec != "none"
    }

    private fun SourceFormat.isAudioOnly(): Boolean {
        if (hasVideo() && (height > 0 || width > 0)) return false
        return hasAudio() || (vcodec?.lowercase() == "none")
    }

    fun nearestChoice(
        choices: List<DownloadFormatChoice>,
        preferredShortSide: Int
    ): DownloadFormatChoice? {
        val videos = choices.filter { it.kind == DownloadFormatKind.VIDEO }
        if (videos.isEmpty()) return choices.firstOrNull()
        return videos.minByOrNull { abs((it.shortSide ?: 0) - preferredShortSide) }
    }
}
