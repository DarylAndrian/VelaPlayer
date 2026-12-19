package com.vela.player.data.downloader

enum class DownloadPlatform(val label: String) {
    YOUTUBE("YouTube"),
    INSTAGRAM("Instagram"),
    DAILYMOTION("Dailymotion"),
    UNSUPPORTED("Unsupported")
}

enum class DownloadFormatKind {
    VIDEO,
    AUDIO_ONLY,
    IMAGE
}

data class DownloadFormatChoice(
    val id: String,
    val kind: DownloadFormatKind,
    val label: String,
    val subtitle: String,
    val formatSelector: String,
    val shortSide: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val fps: Int? = null,
    val vcodec: String? = null,
    val acodec: String? = null,
    val container: String? = null,
    val bitrateKbps: Int? = null,
    val estimatedBytes: Long? = null
) {
    val isAudioOnly: Boolean get() = kind == DownloadFormatKind.AUDIO_ONLY
    val isImage: Boolean get() = kind == DownloadFormatKind.IMAGE
}

data class AnalyzedMedia(
    val url: String,
    val platform: DownloadPlatform,
    val title: String,
    val author: String? = null,
    val thumbnailUrl: String? = null,
    val durationSec: Long = 0L,
    val formatChoices: List<DownloadFormatChoice> = emptyList(),
    val imageUrls: List<String> = emptyList(),
    val requiresInstagramLogin: Boolean = false,
    val errorMessage: String? = null,
    /** Direct ad-free stream (HLS) resolved by yt-dlp, when the platform supports instant watching. */
    val streamUrl: String? = null,
    val streamHeaders: Map<String, String> = emptyMap()
)

enum class DownloadStatus(val label: String) {
    QUEUED("Queued"),
    DOWNLOADING("Downloading"),
    MERGING("Processing"),
    COMPLETED("Saved"),
    FAILED("Failed")
}

data class DownloadJob(
    val id: String,
    val title: String,
    val sourceUrl: String,
    val platform: DownloadPlatform,
    val choice: DownloadFormatChoice,
    val thumbnailUrl: String? = null,
    val imageUrls: List<String> = emptyList(),
    val progress: Float = 0f,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val statusDetail: String = "Waiting to start",
    val outputPath: String? = null
)
