package com.vela.player.player

import android.content.Context
import android.net.Uri
import android.util.Rational
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class PlayerPlaybackState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val playWhenReady: Boolean = false,
    val playbackState: Int = Player.STATE_IDLE,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1.0f,
    val isAudioDisabledForUltraSpeed: Boolean = false,
    val isMutedByUser: Boolean = false,
    val videoAspectRatio: Rational = Rational(16, 9)
)

/**
 * Wraps AndroidX Media3 ExoPlayer for smooth offline playback, exact 1x–10x speed control,
 * and PiP aspect ratio tracking.
 */
@OptIn(UnstableApi::class)
class VelaPlayerController(context: Context) {

    /** Shared HTTP factory so per-stream headers (Referer/User-Agent) can be swapped in before each load. */
    private val httpDataSourceFactory = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context.applicationContext)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(
                DefaultDataSource.Factory(context.applicationContext, httpDataSourceFactory)
            )
        )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .setUsage(C.USAGE_MEDIA)
                .build(),
            /* handleAudioFocus = */ true
        )
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    private val _state = MutableStateFlow(PlayerPlaybackState())
    val state: StateFlow<PlayerPlaybackState> = _state.asStateFlow()

    private var userVolumeBeforeMute: Float = 1f

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncSnapshot()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            syncSnapshot()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            syncSnapshot()
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            syncSnapshot()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                val pixelRatio = videoSize.pixelWidthHeightRatio.takeIf { it > 0f } ?: 1f
                val displayWidth = (videoSize.width * pixelRatio).toInt().coerceAtLeast(1)
                val safeRatio = clampForAndroidPip(displayWidth, videoSize.height)
                _state.value = _state.value.copy(videoAspectRatio = safeRatio)
            }
        }
    }

    init {
        exoPlayer.addListener(listener)
    }

    fun loadMedia(
        pathOrUri: String,
        resumePositionMs: Long = 0L,
        headers: Map<String, String> = emptyMap(),
        isHls: Boolean = false,
        title: String? = null
    ) {
        val uri = if (pathOrUri.startsWith("content://") || pathOrUri.startsWith("file://") || pathOrUri.startsWith("http")) {
            Uri.parse(pathOrUri)
        } else {
            Uri.fromFile(File(pathOrUri))
        }
        httpDataSourceFactory.setDefaultRequestProperties(headers)
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title?.takeIf { it.isNotBlank() } ?: "VelaPlayer")
                    .build()
            )
            .apply {
                if (isHls || pathOrUri.contains(".m3u8", ignoreCase = true)) {
                    setMimeType(MimeTypes.APPLICATION_M3U8)
                }
            }
            .build()
        exoPlayer.setMediaItem(mediaItem)
        exoPlayer.prepare()
        if (resumePositionMs > 0L) {
            exoPlayer.seekTo(resumePositionMs)
        }
        exoPlayer.playWhenReady = true
        syncSnapshot()
    }

    fun togglePlayPause() {
        if (exoPlayer.playbackState == Player.STATE_ENDED) {
            exoPlayer.seekTo(0L)
            exoPlayer.playWhenReady = true
        } else if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        } else {
            exoPlayer.play()
        }
        syncSnapshot()
    }

    fun seekTo(positionMs: Long) {
        val duration = exoPlayer.duration
        val clamped = if (duration > 0L) {
            positionMs.coerceIn(0L, duration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        exoPlayer.seekTo(clamped)
        syncSnapshot()
    }

    fun seekBy(deltaMs: Long) {
        val duration = exoPlayer.duration
        val upper = if (duration > 0L) duration else Long.MAX_VALUE
        val clamped = (exoPlayer.currentPosition + deltaMs).coerceIn(0L, upper)
        exoPlayer.seekTo(clamped)
        syncSnapshot()
    }

    fun replayFromStart() {
        exoPlayer.seekTo(0L)
        exoPlayer.playWhenReady = true
        if (exoPlayer.playbackState == Player.STATE_IDLE) {
            exoPlayer.prepare()
        }
        exoPlayer.play()
        syncSnapshot()
    }

    fun toggleMute() {
        val currentlyMuted = _state.value.isMutedByUser
        if (currentlyMuted) {
            exoPlayer.volume = userVolumeBeforeMute.coerceIn(0f, 1f)
            _state.value = _state.value.copy(isMutedByUser = false)
        } else {
            userVolumeBeforeMute = exoPlayer.volume
            exoPlayer.volume = 0f
            _state.value = _state.value.copy(isMutedByUser = true)
        }
    }

    /**
     * Supports all 8 requested presets: 1x, 1.25x, 1.5x, 1.75x, 2x, 4x, 5x, 10x.
     *
     * Media3's DefaultAudioSink clamps playback speed to 8.0f while the audio renderer
     * is active. For speeds > 8.0f (10x), we disable C.TRACK_TYPE_AUDIO so the video
     * renderer runs at true 10.0x wall-clock speed, and immediately re-enable audio
     * when returning to <= 8.0f.
     */
    fun setSpeed(speed: Float) {
        val disableAudioForUltraSpeed = speed > MEDIA3_AUDIO_SINK_MAX_SPEED
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, disableAudioForUltraSpeed)
            .build()
        exoPlayer.playbackParameters = PlaybackParameters(speed, 1.0f)
        _state.value = _state.value.copy(
            speed = speed,
            isAudioDisabledForUltraSpeed = disableAudioForUltraSpeed
        )
    }

    fun pollPosition() {
        val current = exoPlayer.currentPosition.coerceAtLeast(0L)
        val total = exoPlayer.duration.coerceAtLeast(0L)
        val prev = _state.value
        if (prev.currentPositionMs != current || prev.durationMs != total) {
            _state.value = prev.copy(
                currentPositionMs = current,
                durationMs = total
            )
        }
    }

    fun syncSnapshot() {
        _state.value = _state.value.copy(
            isPlaying = exoPlayer.isPlaying,
            isBuffering = exoPlayer.playbackState == Player.STATE_BUFFERING,
            playWhenReady = exoPlayer.playWhenReady,
            playbackState = exoPlayer.playbackState,
            currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
            durationMs = exoPlayer.duration.coerceAtLeast(0L)
        )
    }

    fun release() {
        exoPlayer.removeListener(listener)
        exoPlayer.release()
    }

    companion object {
        const val SKIP_STEP_SECONDS = 10
        const val SKIP_STEP_MS = SKIP_STEP_SECONDS * 1_000L
        val SPEED_PRESETS: List<Float> = listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 4f, 5f, 10f)
        private const val MEDIA3_AUDIO_SINK_MAX_SPEED = 8.0f

        /**
         * Android PictureInPictureParams rejects ratios outside [0.418410, 2.39].
         */
        fun clampForAndroidPip(width: Int, height: Int): Rational {
            val ratio = width.toFloat() / height.toFloat()
            return when {
                ratio < 0.45f -> Rational(9, 20)
                ratio > 2.35f -> Rational(235, 100)
                else -> Rational(width, height)
            }
        }
    }
}
